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
 * Each step takes the largest cuttable value (an array with elements, or a string longer than
 * {@value #MIN_STRING_CHARS} characters; ties go to the first in document order), and removes
 * elements from the end of the array, or characters from the end of the string (never splitting a
 * code point), until the excess is gone or that value is used up. After every step the
 * {@link Reconciler} recomputes counts that depend on the cut arrays, and the payload is measured
 * again, so the counts always describe the final arrays. The {@value #FIELD} and
 * {@link McpProvenance#FIELD} objects are never cut. If nothing cuttable is left and the payload is
 * still too large, it is replaced by the truncation note and provenance alone.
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
    private static final int MAX_STEPS = 1000;

    /**
     * Recomputes payload fields that depend on arrays the cap cut.
     */
    interface Reconciler {
        void reconcile(ObjectNode payload, JsonNode cuts);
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
        note.put("message", "The result exceeded the " + maxBytes + "-byte limit, so the values listed in cuts were shortened, and the counts in the result describe what is left. "
            + "Narrow the query (filters, a smaller limit, or detail=compact) or page with nextOffset to see the rest.");
        ObjectNode cuts = note.putObject("cuts");
        // The note goes before provenance so provenance stays last.
        JsonNode provenance = payload.remove(McpProvenance.FIELD);
        payload.set(FIELD, note);
        if (provenance != null) {
            payload.set(McpProvenance.FIELD, provenance);
        }

        for (int step = 0; step < MAX_STEPS; step++) {
            int excess = size(mapper, payload) - maxBytes;
            if (excess <= 0) {
                return payload;
            }
            Candidate candidate = new Candidate();
            findLargest(mapper, payload, "", candidate, true);
            if (candidate.node == null) {
                break;
            }
            cut(mapper, candidate, excess, cuts);
            reconciler.reconcile(payload, cuts);
        }
        if (size(mapper, payload) <= maxBytes) {
            return payload;
        }
        return fallback(mapper, note, provenance, maxBytes);
    }

    /**
     * The truncation note and provenance alone. Fits any cap of at least
     * {@link #MIN_PAYLOAD_BYTES} with ordinary links. If oversized provenance links keep it from
     * fitting, links are dropped one at a time (largest first, the gene page last) and each dropped name is listed
     * in the note's {@value #OMITTED_LINKS_FIELD}; then the note's details are shortened, and the
     * size is checked once more.
     */
    private static ObjectNode fallback(ObjectMapper mapper, ObjectNode note, JsonNode provenance, int maxBytes) throws JsonProcessingException {
        note.remove("cuts");
        note.put("message", "The result exceeded the " + maxBytes + "-byte limit and could not be shortened to fit, so it was omitted. Narrow the query.");
        ObjectNode replacement = note.objectNode();
        replacement.set(FIELD, note);
        if (provenance != null) {
            replacement.set(McpProvenance.FIELD, provenance);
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
        if (size(mapper, replacement) > maxBytes) {
            note.remove("originalBytes");
            note.put("message", "Result omitted: too large.");
        }
        if (size(mapper, replacement) > maxBytes) {
            throw new IllegalStateException("Truncation fallback of " + size(mapper, replacement) + " bytes exceeds the " + maxBytes + "-byte cap");
        }
        return replacement;
    }

    private static final class Candidate {
        JsonNode parent;
        String key;
        int index = -1;
        JsonNode node;
        String path;
        int bytes;
    }

    private static void findLargest(ObjectMapper mapper, JsonNode node, String path, Candidate best, boolean root) throws JsonProcessingException {
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                if (root && (FIELD.equals(field.getKey()) || McpProvenance.FIELD.equals(field.getKey()))) {
                    continue;
                }
                String childPath = path + "/" + escape(field.getKey());
                consider(mapper, node, field.getKey(), -1, field.getValue(), childPath, best);
                findLargest(mapper, field.getValue(), childPath, best, false);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                String childPath = path + "/" + i;
                consider(mapper, node, null, i, node.get(i), childPath, best);
                findLargest(mapper, node.get(i), childPath, best, false);
            }
        }
    }

    private static void consider(ObjectMapper mapper, JsonNode parent, String key, int index, JsonNode node, String path, Candidate best) throws JsonProcessingException {
        boolean cuttable = (node.isArray() && node.size() > 0)
            || (node.isTextual() && node.asText().length() > MIN_STRING_CHARS && !node.asText().endsWith(STRING_MARKER));
        if (!cuttable) {
            return;
        }
        int bytes = size(mapper, node);
        // Strictly larger only, so the first in document order wins ties.
        if (bytes > best.bytes) {
            best.parent = parent;
            best.key = key;
            best.index = index;
            best.node = node;
            best.path = path;
            best.bytes = bytes;
        }
    }

    private static void cut(ObjectMapper mapper, Candidate candidate, int excess, ObjectNode cuts) throws JsonProcessingException {
        ObjectNode record = cuts.has(candidate.path) ? (ObjectNode) cuts.get(candidate.path) : null;
        // Each cut also grows the note a little, so aim past the excess.
        int target = excess + 64;
        if (candidate.node.isArray()) {
            ArrayNode array = (ArrayNode) candidate.node;
            if (record == null) {
                record = cuts.putObject(candidate.path);
                record.put("originalCount", array.size());
            }
            int removed = 0;
            while (array.size() > 0 && removed < target) {
                removed += size(mapper, array.get(array.size() - 1)) + 1;
                array.remove(array.size() - 1);
            }
            record.put("returnedCount", array.size());
        } else {
            String value = candidate.node.asText();
            if (record == null) {
                record = cuts.putObject(candidate.path);
                record.put("originalChars", value.length());
            }
            // Characters are at least one byte, so cutting target chars removes at least target bytes.
            String kept = McpText.prefix(value, value.length() - target - STRING_MARKER.length());
            String shortened = kept + STRING_MARKER;
            if (candidate.parent.isObject()) {
                ((ObjectNode) candidate.parent).set(candidate.key, TextNode.valueOf(shortened));
            } else {
                ((ArrayNode) candidate.parent).set(candidate.index, TextNode.valueOf(shortened));
            }
            record.put("returnedChars", kept.length());
        }
    }

    static int size(ObjectMapper mapper, JsonNode node) throws JsonProcessingException {
        return mapper.writeValueAsBytes(node).length;
    }

    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }
}
