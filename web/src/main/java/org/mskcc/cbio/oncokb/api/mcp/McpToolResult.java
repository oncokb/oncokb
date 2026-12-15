package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Builds {@code tools/call} results so each payload is sent exactly once.
 * <ul>
 *     <li>An object payload goes in {@code structuredContent}; the text content is only a short
 *     summary pointing at it.</li>
 *     <li>Any other payload (a list, a scalar) cannot be {@code structuredContent}, which must be a
 *     JSON object, so it is sent once as serialized JSON text.</li>
 * </ul>
 */
final class McpToolResult {
    // Top-level annotation fields worth surfacing in the one-line summary, in display order.
    private static final String[][] SUMMARY_FIELDS = {
        {"oncogenic", "oncogenic"},
        {"pathogenic", "pathogenic"},
        {"penetrance", "penetrance"},
        {"highestSensitiveLevel", "highest sensitive level"},
        {"highestResistanceLevel", "highest resistance level"},
        {"highestDiagnosticImplicationLevel", "highest diagnostic level"},
        {"highestPrognosticImplicationLevel", "highest prognostic level"},
        {"highestFdaLevel", "highest FDA level"},
        {"hotspot", "hotspot"},
        {"dataVersion", "data version"},
    };
    private static final int MAX_LISTED_FIELDS = 12;

    /** Longest text content, in UTF-8 bytes. */
    static final int MAX_TEXT_BYTES = 800;
    /** Bytes of the result cap kept for the text content and the result envelope. */
    static final int TEXT_RESERVE_BYTES = 1024;
    static final String ERROR_INVALID_REQUEST = "invalid_request";
    static final String ERROR_INTERNAL = "internal";

    private McpToolResult() {
    }

    /**
     * A successful result: the payload (already provenance-stamped and capped to
     * {@code maxResultBytes - }{@link #TEXT_RESERVE_BYTES}) in structuredContent, and a bounded
     * summary as the text content. The whole result is at most {@code maxResultBytes}.
     */
    static ObjectNode success(ObjectMapper mapper, ObjectNode payload, int maxResultBytes) throws JsonProcessingException {
        ObjectNode result = mapper.createObjectNode();
        ObjectNode text = result.putArray("content").addObject().put("type", "text");
        text.put("text", McpText.truncateUtf8(summarize(payload), MAX_TEXT_BYTES, McpText.ELLIPSIS));
        result.set("structuredContent", payload);
        result.put("isError", false);
        return fitText(mapper, result, text, maxResultBytes);
    }

    /**
     * A tool execution error. The message is the text content, bounded to {@link #MAX_TEXT_BYTES};
     * structuredContent carries only the error kind and the provenance, so the message is not sent
     * twice. The whole result is at most {@code maxResultBytes}.
     *
     * @param kind {@value #ERROR_INVALID_REQUEST} or {@value #ERROR_INTERNAL}
     */
    static ObjectNode error(ObjectMapper mapper, String kind, String message, ObjectNode provenance, int maxResultBytes) throws JsonProcessingException {
        ObjectNode result = mapper.createObjectNode();
        ObjectNode text = result.putArray("content").addObject().put("type", "text");
        text.put("text", McpText.truncateUtf8(message == null ? "" : message, MAX_TEXT_BYTES, McpText.ELLIPSIS));
        ObjectNode structured = result.putObject("structuredContent");
        structured.putObject("error").put("kind", kind);
        structured.set(McpProvenance.FIELD, provenance);
        result.put("isError", true);
        return fitText(mapper, result, text, maxResultBytes);
    }

    /**
     * Shortens the text content until the whole result fits. The payload budget leaves
     * {@link #TEXT_RESERVE_BYTES} for the text and envelope, so this only bites when JSON escaping
     * makes the text larger than its UTF-8 length.
     */
    private static ObjectNode fitText(ObjectMapper mapper, ObjectNode result, ObjectNode textNode, int maxResultBytes) throws JsonProcessingException {
        int excess = McpResultCap.size(mapper, result) - maxResultBytes;
        while (excess > 0) {
            String text = textNode.get("text").asText();
            if (text.isEmpty()) {
                throw new IllegalStateException("Tool result of " + McpResultCap.size(mapper, result) + " bytes exceeds the " + maxResultBytes + "-byte cap");
            }
            textNode.put("text", McpText.truncateUtf8(text, Math.max(0, McpText.utf8Length(text) - excess - McpText.ELLIPSIS.length()), McpText.ELLIPSIS));
            if (textNode.get("text").asText().equals(text)) {
                textNode.put("text", "");
            }
            excess = McpResultCap.size(mapper, result) - maxResultBytes;
        }
        return result;
    }

    /**
     * A one-paragraph, human-readable summary of an object payload. It never repeats the payload;
     * the full data is in structuredContent.
     */
    static String summarize(JsonNode payload) {
        StringBuilder text = new StringBuilder();
        JsonNode query = payload.path("query");
        if (query.isObject()) {
            String subject = join(textOf(query, "hugoSymbol"), textOf(query, "alteration"));
            if (!subject.isEmpty()) {
                text.append(subject);
                String tumorType = textOf(query, "tumorType");
                if (!tumorType.isEmpty()) {
                    text.append(" in ").append(tumorType);
                }
                text.append(": ");
            }
            List<String> facts = new ArrayList<>();
            for (String[] field : SUMMARY_FIELDS) {
                String value = textOf(payload, field[0]);
                if (!value.isEmpty()) {
                    facts.add(field[1] + " " + value);
                }
            }
            JsonNode mutationEffect = payload.path("mutationEffect");
            String knownEffect = mutationEffect.isTextual() ? mutationEffect.asText().trim() : textOf(mutationEffect, "knownEffect");
            if (!knownEffect.isEmpty()) {
                facts.add("mutation effect " + knownEffect);
            }
            JsonNode treatments = payload.path("treatments");
            JsonNode treatmentsTotal = payload.path("treatmentsTotal");
            if (treatmentsTotal.isInt()) {
                int total = treatmentsTotal.asInt();
                String fact = total + " therapeutic evidence row" + (total == 1 ? "" : "s")
                    + " (" + payload.path("sensitiveTreatmentsTotal").asInt() + " sensitivity, "
                    + payload.path("resistanceTreatmentsTotal").asInt() + " resistance)";
                if (payload.path("treatmentsTruncated").asBoolean(false)) {
                    fact += ", " + payload.path("treatmentsReturned").asInt() + " returned, highest level first (each row is labelled sensitivity or resistance; raise treatmentLimit or use detail=full for more)";
                }
                facts.add(fact);
            } else if (treatments.isArray()) {
                facts.add(treatments.size() + " therapeutic evidence row" + (treatments.size() == 1 ? "" : "s"));
            }
            text.append(facts.isEmpty() ? "annotation returned" : String.join("; ", facts)).append(". ");
            String summary = textOf(payload, "variantSummary");
            if (!summary.isEmpty()) {
                text.append(summary).append(' ');
            }
        } else if (payload.path("genes").isArray() && payload.path("total").isInt()) {
            int offset = payload.path("offset").asInt();
            int returned = payload.path("returned").asInt();
            text.append("Returned ").append(returned).append(" of ").append(payload.path("total").asInt()).append(" matching genes");
            if (returned > 0) {
                text.append(" (").append(offset + 1).append('-').append(offset + returned).append(')');
            }
            if (payload.has("nextOffset")) {
                text.append("; more pages exist, call again with offset ").append(payload.path("nextOffset").asInt());
                if (payload.has("suggestedLimit")) {
                    text.append(" and limit ").append(payload.path("suggestedLimit").asInt());
                }
                text.append(". ");
            } else if (payload.path("hasMore").asBoolean(false)) {
                text.append("; more genes match but none fit the size limit at this offset, see recovery. ");
            } else {
                text.append("; no more pages. ");
            }
        } else {
            List<String> names = new ArrayList<>();
            Iterator<String> fields = payload.fieldNames();
            while (fields.hasNext() && names.size() < MAX_LISTED_FIELDS) {
                names.add(fields.next());
            }
            text.append("Returned ").append(payload.size()).append(" field").append(payload.size() == 1 ? "" : "s");
            if (!names.isEmpty()) {
                text.append(": ").append(String.join(", ", names));
                if (payload.size() > names.size()) {
                    text.append(", ...");
                }
            }
            text.append(". ");
        }
        if (payload.path(McpResultCap.FIELD).path("truncated").asBoolean(false)) {
            text.append("The result was cut to fit the size limit; see the truncation object. ");
        }
        text.append("The complete result is in structuredContent. ").append(McpProvenance.DISCLAIMER);
        return text.toString();
    }

    private static String textOf(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.isContainerNode()) {
            return "";
        }
        return value.asText().trim();
    }

    private static String join(String a, String b) {
        return (a + " " + b).trim();
    }
}
