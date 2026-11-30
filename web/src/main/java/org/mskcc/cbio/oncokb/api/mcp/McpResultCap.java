package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.Iterator;
import java.util.Map;

/**
 * Enforces the tool result size cap. A payload whose UTF-8 serialization is larger than the cap is
 * cut down deterministically, and every cut is recorded in a {@value #FIELD} object on the payload
 * so data is never dropped silently.
 * <p>
 * Each step takes the largest cuttable value (an array with elements, or a string longer than
 * {@value #MIN_STRING_CHARS} characters; ties go to the first in document order), and removes
 * elements from the end of the array, or characters from the end of the string, until the excess is
 * gone or that value is used up. Steps repeat until the payload fits. The {@value #FIELD} and
 * {@link McpProvenance#FIELD} objects are never cut. If nothing cuttable is left and the payload is
 * still too large, it is replaced by the truncation note and provenance alone.
 */
final class McpResultCap {
    static final String FIELD = "truncation";
    static final String STRING_MARKER = "... [truncated]";
    static final int MIN_STRING_CHARS = 200;
    private static final int MAX_STEPS = 1000;

    private McpResultCap() {
    }

    /**
     * Cuts {@code payload} in place to at most {@code maxBytes} serialized bytes, if possible, and
     * returns it (or its replacement when nothing else would fit).
     */
    static ObjectNode apply(ObjectMapper mapper, ObjectNode payload, int maxBytes) throws JsonProcessingException {
        int originalBytes = size(mapper, payload);
        if (originalBytes <= maxBytes) {
            return payload;
        }
        ObjectNode note = payload.objectNode();
        note.put("truncated", true);
        note.put("maxBytes", maxBytes);
        note.put("originalBytes", originalBytes);
        note.put("message", "The result exceeded the " + maxBytes + "-byte limit, so the values listed in cuts were shortened. "
            + "Narrow the query (filters, a smaller limit, or detail=compact) or page with offset to see the rest.");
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
        }
        if (size(mapper, payload) <= maxBytes) {
            return payload;
        }

        ObjectNode replacement = payload.objectNode();
        note.remove("cuts");
        note.put("message", "The result exceeded the " + maxBytes + "-byte limit and could not be shortened to fit, so it was omitted. Narrow the query.");
        replacement.set(FIELD, note);
        if (provenance != null) {
            replacement.set(McpProvenance.FIELD, provenance);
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
            int keep = Math.max(0, value.length() - target - STRING_MARKER.length());
            String shortened = value.substring(0, keep) + STRING_MARKER;
            if (candidate.parent.isObject()) {
                ((ObjectNode) candidate.parent).set(candidate.key, TextNode.valueOf(shortened));
            } else {
                ((ArrayNode) candidate.parent).set(candidate.index, TextNode.valueOf(shortened));
            }
            record.put("returnedChars", keep);
        }
    }

    static int size(ObjectMapper mapper, JsonNode node) throws JsonProcessingException {
        return mapper.writeValueAsBytes(node).length;
    }

    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }
}
