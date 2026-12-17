package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Enforces the size cap on a tool result payload. A payload whose UTF-8 serialization is larger
 * than the cap is cut down deterministically, and every cut is recorded in a {@value #FIELD} object
 * on the payload so data is never dropped silently.
 * <p>
 * Each pass lists the cuttable values (an array with elements, or a string longer than
 * {@value #MIN_STRING_CHARS} characters) from largest to smallest, ties in document order. It takes
 * them in turn and removes elements from the end of the array, or characters from the end of the
 * string (never splitting a code point), until the excess is gone or that value is used up. The
 * payload is walked once per pass, not once per cut, so the work stays close to linear in its size
 * even when thousands of equal values each have to be cut. After every pass the
 * {@link Reconciler} recomputes counts that depend on the cut arrays, and the payload is measured
 * again, so the counts always describe the final arrays. The {@value #FIELD} and
 * {@link McpProvenance#FIELD} objects are never cut, and validation errors are never removed (only a
 * very long message is shortened), because a result without them reads as a valid answer. If nothing cuttable is left and the payload is
 * still too large, it is replaced by the truncation note, the provenance and any validation errors.
 * <p>
 * The cap must be at least {@link #MIN_PAYLOAD_BYTES}; that always leaves room for the fallback,
 * so the result is guaranteed to fit.
 */
final class McpResultCap {
    static final String FIELD = "truncation";
    static final String STRING_MARKER = "... [truncated]";
    static final int MIN_STRING_CHARS = 200;
    static final String OMITTED_LINKS_FIELD = "omittedProvenanceLinks";
    private static final String GENE_LINK = "gene";
    /**
     * Smallest payload cap accepted. The fallback (truncation note plus provenance, including
     * oncokb.org links) is well under this.
     */
    static final int MIN_PAYLOAD_BYTES = 3 * 1024;
    /**
     * One pass is normally enough; another is needed only when reconciling added fields. Every pass
     * shrinks the payload, and this bounds the work regardless.
     */
    private static final int MAX_PASSES = 50;
    /**
     * What is kept of a long validation message. It repeats the caller's input first and gives the
     * reason last, so both ends are kept.
     */
    private static final int ERROR_HEAD_CHARS = 100;
    private static final int ERROR_TAIL_CHARS = 300;
    private static final int SHORT_ERROR_HEAD_CHARS = 30;
    private static final int SHORT_ERROR_TAIL_CHARS = 150;
    /** Least extra to remove per cut, for the note that records it. */
    private static final int MIN_RECORD_BYTES = 64;

    /**
     * Recomputes payload fields that depend on arrays the cap cut.
     */
    interface Reconciler {
        void reconcile(ObjectNode payload, JsonNode cuts);

        /** How the caller can get what was cut, for the truncation message; empty when nothing would help. */
        default String advice(JsonNode payload, JsonNode cuts) {
            return "";
        }
    }

    static final Reconciler NO_RECONCILE = (payload, cuts) -> {
    };

    private McpResultCap() {
    }

    static ObjectNode apply(ObjectMapper mapper, ObjectNode payload, int maxBytes) throws JsonProcessingException {
        return apply(mapper, payload, maxBytes, NO_RECONCILE);
    }

    /**
     * Cuts {@code payload} in place to at most {@code maxBytes} serialized bytes and returns it, or
     * its replacement when nothing else would fit.
     *
     * @throws IllegalArgumentException if {@code maxBytes} is below {@link #MIN_PAYLOAD_BYTES}
     */
    static ObjectNode apply(ObjectMapper mapper, ObjectNode payload, int maxBytes, Reconciler reconciler) throws JsonProcessingException {
        if (maxBytes < MIN_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("The result size cap must be at least " + MIN_PAYLOAD_BYTES + " bytes, got " + maxBytes);
        }
        int originalBytes = size(mapper, payload);
        if (originalBytes <= maxBytes) {
            return payload;
        }
        ObjectNode note = payload.objectNode();
        note.put("truncated", true);
        note.put("maxBytes", maxBytes);
        note.put("originalBytes", originalBytes);
        String message = "The result exceeded the " + maxBytes + "-byte limit, so the values listed in cuts were shortened, and the counts in the result describe what is left.";
        note.put("message", message);
        ObjectNode cuts = note.putObject("cuts");
        // The note goes before provenance so provenance stays last.
        JsonNode provenance = payload.remove(McpProvenance.FIELD);
        payload.set(FIELD, note);
        if (provenance != null) {
            payload.set(McpProvenance.FIELD, provenance);
        }

        shortenErrorMessages(payload, cuts);
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            int excess = size(mapper, payload) - maxBytes;
            if (excess <= 0) {
                return payload;
            }
            List<Candidate> candidates = new ArrayList<>();
            measure(mapper, payload, "", null, candidates, true);
            // Stable, so equal sizes keep document order.
            candidates.sort((x, y) -> Integer.compare(y.bytes, x.bytes));
            boolean changed = false;
            for (Candidate candidate : candidates) {
                if (excess <= 0) {
                    break;
                }
                // An array is larger than anything in it, so it comes first; if it was cut and the
                // excess remains, it is empty now and the values it held are gone.
                if (candidate.insideCutArray()) {
                    continue;
                }
                int saved = cut(mapper, candidate, excess, cuts);
                changed |= saved > 0;
                excess -= saved;
            }
            if (!changed) {
                break;
            }
            reconciler.reconcile(payload, cuts);
            String advice = reconciler.advice(payload, cuts);
            note.put("message", advice.isEmpty() ? message : message + " " + advice);
        }
        if (size(mapper, payload) > maxBytes) {
            // The data matters more than the advice, which the text content gives too.
            note.put("message", message);
        }
        if (size(mapper, payload) <= maxBytes) {
            return payload;
        }
        return fallback(mapper, note, payload.get(McpCompaction.ERRORS_FIELD), provenance, maxBytes);
    }

    private static void shortenErrorMessages(ObjectNode payload, ObjectNode cuts) {
        JsonNode errors = payload.path(McpCompaction.ERRORS_FIELD);
        for (int i = 0; errors.isArray() && i < errors.size(); i++) {
            String message = errors.get(i).path("message").asText();
            String shortened = shortenErrorMessage(message, ERROR_HEAD_CHARS, ERROR_TAIL_CHARS);
            if (!errors.get(i).isObject() || shortened.equals(message)) {
                continue;
            }
            ((ObjectNode) errors.get(i)).put("message", shortened);
            cuts.putObject("/" + McpCompaction.ERRORS_FIELD + "/" + i + "/message")
                .put("originalChars", message.length())
                .put("returnedChars", shortened.length() - STRING_MARKER.length() - 1);
        }
    }

    private static String shortenErrorMessage(String message, int headChars, int tailChars) {
        if (message.length() <= headChars + tailChars + STRING_MARKER.length() + 1) {
            return message;
        }
        return McpText.prefix(message, headChars) + STRING_MARKER + " " + McpText.suffix(message, tailChars);
    }

    /**
     * The truncation note, the validation errors and the provenance alone. Fits any cap of at least
     * {@link #MIN_PAYLOAD_BYTES} with ordinary links. The errors are placed before the links are
     * chosen, so a link never takes their room: if all of it does not fit, error messages are first
     * shortened to their reason. If oversized provenance links keep it from
     * fitting, links are dropped one at a time (largest first, the gene page last) and each dropped name is listed
     * in the note's {@value #OMITTED_LINKS_FIELD}; then the note's details are shortened, and the
     * size is checked once more.
     */
    private static ObjectNode fallback(ObjectMapper mapper, ObjectNode note, JsonNode errors, JsonNode provenance, int maxBytes) throws JsonProcessingException {
        note.remove("cuts");
        note.put("message", "The result exceeded the " + maxBytes + "-byte limit and could not be shortened to fit, so it was omitted. Send a shorter or narrower request.");
        ObjectNode replacement = note.objectNode();
        replacement.set(FIELD, note);
        boolean hasErrors = errors != null && errors.isArray() && errors.size() > 0;
        if (hasErrors) {
            replacement.set(McpCompaction.ERRORS_FIELD, errors);
        }
        if (provenance != null) {
            replacement.set(McpProvenance.FIELD, provenance);
        }
        if (hasErrors && size(mapper, replacement) > maxBytes) {
            for (JsonNode error : errors) {
                if (error.isObject() && error.path("message").isTextual()) {
                    ((ObjectNode) error).put("message", shortenErrorMessage(error.get("message").asText(), SHORT_ERROR_HEAD_CHARS, SHORT_ERROR_TAIL_CHARS));
                }
            }
        }
        JsonNode links = provenance == null ? null : provenance.get(McpProvenance.LINKS_FIELD);
        if (size(mapper, replacement) > maxBytes && links instanceof ObjectNode && links.size() > 0) {
            ObjectNode linkNode = (ObjectNode) links;
            ArrayNode omitted = note.putArray(OMITTED_LINKS_FIELD);
            note.put("message", note.get("message").asText() + " Provenance links listed in " + OMITTED_LINKS_FIELD + " were also left out to fit.");
            // Drop the largest other link first (ties: the first in document order), and the gene
            // page only as a last resort, so the links that fit are kept.
            List<String> order = new ArrayList<>();
            linkNode.fieldNames().forEachRemaining(order::add);
            boolean hasGene = order.remove(GENE_LINK);
            order.sort((a, b) -> Integer.compare(linkNode.get(b).asText().length(), linkNode.get(a).asText().length()));
            if (hasGene) {
                order.add(GENE_LINK);
            }
            for (String name : order) {
                if (size(mapper, replacement) <= maxBytes) {
                    break;
                }
                linkNode.remove(name);
                omitted.add(name);
            }
            if (linkNode.size() == 0) {
                ((ObjectNode) provenance).remove(McpProvenance.LINKS_FIELD);
            }
        }
        if (hasErrors) {
            // Not reachable with the one or two errors core reports; keeps the guarantee for any number.
            while (errors.size() > 1 && size(mapper, replacement) > maxBytes) {
                ((ArrayNode) errors).remove(errors.size() - 1);
            }
            if (size(mapper, replacement) > maxBytes && errors.get(0).isObject()) {
                ((ObjectNode) errors.get(0)).remove("message");
            }
        }
        if (size(mapper, replacement) > maxBytes) {
            note.remove("originalBytes");
            note.put("message", "Result omitted: too large.");
        }
        if (size(mapper, replacement) > maxBytes) {
            throw new IllegalStateException("Truncation fallback of " + size(mapper, replacement) + " bytes exceeds the " + maxBytes + "-byte cap");
        }
        return replacement;
    }

    /** An array or long string that can be cut, with where it is and its serialized size. */
    private static final class Candidate {
        JsonNode parent;
        String key;
        int index = -1;
        JsonNode node;
        String path;
        int bytes;
        /** The nearest array this value is in, if any. */
        Candidate enclosingArray;
        boolean cut;

        boolean insideCutArray() {
            for (Candidate array = enclosingArray; array != null; array = array.enclosingArray) {
                if (array.cut) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * The serialized size of {@code node}, adding every cuttable value in it to {@code candidates}
     * in document order (parents before children). Sizes are summed from the leaves up, so each
     * value is serialized once.
     */
    private static int measure(ObjectMapper mapper, JsonNode node, String path, Candidate enclosingArray,
                               List<Candidate> candidates, boolean root) throws JsonProcessingException {
        if (!node.isContainerNode()) {
            return size(mapper, node);
        }
        int bytes = 2 + Math.max(0, node.size() - 1);
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                bytes += size(mapper, TextNode.valueOf(field.getKey())) + 1;
                if (root && (FIELD.equals(field.getKey()) || McpProvenance.FIELD.equals(field.getKey())
                    || McpCompaction.ERRORS_FIELD.equals(field.getKey()))) {
                    bytes += size(mapper, field.getValue());
                } else {
                    bytes += measureChild(mapper, node, field.getKey(), -1, field.getValue(),
                        path + "/" + escape(field.getKey()), enclosingArray, candidates);
                }
            }
        } else {
            for (int i = 0; i < node.size(); i++) {
                bytes += measureChild(mapper, node, null, i, node.get(i), path + "/" + i, enclosingArray, candidates);
            }
        }
        return bytes;
    }

    private static int measureChild(ObjectMapper mapper, JsonNode parent, String key, int index, JsonNode node, String path,
                                    Candidate enclosingArray, List<Candidate> candidates) throws JsonProcessingException {
        boolean cuttable = (node.isArray() && node.size() > 0)
            || (node.isTextual() && node.asText().length() > MIN_STRING_CHARS && !node.asText().endsWith(STRING_MARKER));
        Candidate candidate = null;
        if (cuttable) {
            candidate = new Candidate();
            candidate.parent = parent;
            candidate.key = key;
            candidate.index = index;
            candidate.node = node;
            candidate.path = path;
            candidate.enclosingArray = enclosingArray;
            candidates.add(candidate);
        }
        int bytes = measure(mapper, node, path, node.isArray() && candidate != null ? candidate : enclosingArray, candidates, false);
        if (candidate != null) {
            candidate.bytes = bytes;
        }
        return bytes;
    }

    /**
     * Cuts one value by at least {@code excess} bytes plus what recording the cut takes, or uses it
     * up. Returns the net number of bytes saved; 0, with nothing changed, when the record would take
     * as much as the cut could save.
     */
    private static int cut(ObjectMapper mapper, Candidate candidate, int excess, ObjectNode cuts) throws JsonProcessingException {
        boolean array = candidate.node.isArray();
        ObjectNode record = cuts.has(candidate.path) ? (ObjectNode) cuts.get(candidate.path) : null;
        int before = record == null ? 0 : size(mapper, record);
        int recordBytes = 0;
        if (record == null) {
            // The most the new entry can take: the returned size never has more digits than the original.
            int original = array ? candidate.node.size() : candidate.node.asText().length();
            record = cuts.objectNode();
            record.put(array ? "originalCount" : "originalChars", original);
            record.put(array ? "returnedCount" : "returnedChars", original);
            recordBytes = size(mapper, TextNode.valueOf(candidate.path)) + 2 + size(mapper, record);
            if (candidate.bytes - (array ? 2 : STRING_MARKER.length() + 2) <= recordBytes) {
                return 0;
            }
            cuts.set(candidate.path, record);
        }
        int target = excess + Math.max(MIN_RECORD_BYTES, recordBytes);
        int after;
        if (array) {
            ArrayNode values = (ArrayNode) candidate.node;
            int removed = 0;
            while (values.size() > 0 && removed < target) {
                removed += size(mapper, values.get(values.size() - 1)) + 1;
                values.remove(values.size() - 1);
            }
            record.put("returnedCount", values.size());
            after = size(mapper, values);
        } else {
            String value = candidate.node.asText();
            // Characters are at least one byte, so cutting target chars removes at least target bytes.
            String kept = McpText.prefix(value, value.length() - target - STRING_MARKER.length());
            TextNode shortened = TextNode.valueOf(kept + STRING_MARKER);
            if (candidate.parent.isObject()) {
                ((ObjectNode) candidate.parent).set(candidate.key, shortened);
            } else {
                ((ArrayNode) candidate.parent).set(candidate.index, shortened);
            }
            record.put("returnedChars", kept.length());
            after = size(mapper, shortened);
        }
        candidate.cut = true;
        int recordGrowth = recordBytes > 0 ? recordBytes : size(mapper, record) - before;
        return candidate.bytes - after - recordGrowth;
    }

    static int size(ObjectMapper mapper, JsonNode node) throws JsonProcessingException {
        return mapper.writeValueAsBytes(node).length;
    }

    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }
}
