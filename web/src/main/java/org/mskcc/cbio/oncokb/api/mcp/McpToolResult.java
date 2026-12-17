package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Builds {@code tools/call} results so each payload is sent exactly once.
 * <ul>
 *     <li>An object payload goes in {@code structuredContent}; the text content is only a short
 *     summary pointing at it.</li>
 *     <li>A {@link Markdown} document is the text content, with no {@code structuredContent}:
 *     clients that show the model only one of the two would otherwise hide the document.</li>
 * </ul>
 * Some clients pass only the text content to the model. The summary therefore has to be safe on its
 * own: it starts with any validation error, names the call, the highest levels and the row counts, says which evidence is resistance,
 * what is only counted, and what was cut, and tells the model not to guess the rest. These come
 * first; the free-text variant summary goes last, so shortening the text never drops them.
 */
final class McpToolResult {
    private static final int MAX_LISTED_FIELDS = 12;

    /** Longest text content, in UTF-8 bytes. */
    static final int MAX_TEXT_BYTES = 930;
    /** Bytes of the result cap kept for the text content and the result envelope. */
    static final int TEXT_RESERVE_BYTES = 1024;
    static final String ERROR_INVALID_REQUEST = "invalid_request";
    static final String ERROR_INTERNAL = "internal";

    /** Longest gene, alteration or tumor type repeated in the summary, in UTF-8 bytes. */
    private static final int MAX_SUBJECT_PART_BYTES = 45;

    /** Most validation messages repeated in the summary, and how much of each end of a long one. */
    private static final int MAX_ERRORS_IN_TEXT = 2;
    private static final int ERROR_HEAD_BYTES = 50;
    private static final int ERROR_TAIL_CHARS = 150;

    /** Less room than this is not worth a piece of the variant summary. */
    private static final int MIN_SUMMARY_BYTES = 40;

    /** A tool's return value when the result is a document rather than data. */
    static final class Markdown {
        final String text;
        final String uri;

        Markdown(String text, String uri) {
            this.text = text;
            this.uri = uri;
        }
    }

    private McpToolResult() {
    }

    /**
     * A document as the text content, unchanged. Only if the whole result would exceed
     * {@code maxResultBytes} is its end cut, and then it says so.
     */
    static ObjectNode markdown(ObjectMapper mapper, Markdown document, int maxResultBytes) throws JsonProcessingException {
        ObjectNode result = mapper.createObjectNode();
        ObjectNode content = result.putArray("content").addObject().put("type", "text");
        content.put("text", document.text);
        result.put("isError", false);
        String marker = "\n\n[Cut to fit the result size limit. The full guide is the resource " + document.uri + ".]";
        int budget = McpText.utf8Length(document.text);
        int excess;
        while ((excess = McpResultCap.size(mapper, result) - maxResultBytes) > 0) {
            budget = Math.max(McpText.utf8Length(marker), budget - excess);
            content.put("text", McpText.truncateUtf8(document.text, budget, marker));
        }
        return result;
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
     * A one-paragraph, human-readable summary of an object payload, at most {@link #MAX_TEXT_BYTES}.
     * It never repeats the payload; the full data is in structuredContent.
     */
    static String summarize(JsonNode payload) {
        JsonNode truncation = payload.path(McpResultCap.FIELD);
        boolean cut = truncation.path("truncated").asBoolean(false);
        // The cap's last resort drops the data, and with it the list of cuts.
        boolean omitted = cut && !truncation.has("cuts");
        String problem = inputProblem(payload);

        StringBuilder tail = new StringBuilder();
        if (omitted) {
            tail.append("The result exceeded the size limit and was omitted; narrow the query. ");
        } else {
            if (cut) {
                tail.append("The result was cut to fit the size limit; see truncation.cuts. ").append(sizeLimitAdvice(payload));
            }
            tail.append(returnedPart(payload, cut)).append(" is in structuredContent; if you cannot see it, say so and do not guess drugs, genes or other details. ");
        }
        tail.append(McpProvenance.DISCLAIMER);

        if (!omitted && payload.path("query").isObject()) {
            String head = problem + annotationSubject(payload.get("query"));
            String facts = joinWithin(annotationFacts(payload), MAX_TEXT_BYTES - McpText.utf8Length(head) - McpText.utf8Length(tail.toString()) - 2);
            String text = head + (facts.isEmpty() ? "annotation returned" : facts) + ". " + tail;
            String summary = textOf(payload, "variantSummary");
            // Shortened on its own, so it never takes space from what comes before it.
            int room = MAX_TEXT_BYTES - McpText.utf8Length(text) - 1;
            return summary.isEmpty() || room < MIN_SUMMARY_BYTES ? text : text + " " + McpText.truncateUtf8(summary, room, McpText.ELLIPSIS);
        }
        StringBuilder text = new StringBuilder(problem);
        if (!omitted) {
            if (isGenePage(payload)) {
                text.append(genePage(payload));
            } else {
                text.append(fieldNames(payload));
            }
        }
        String dataVersion = textOf(payload.path(McpProvenance.FIELD), "dataVersion");
        if (!dataVersion.isEmpty()) {
            text.append("OncoKB data version ").append(dataVersion).append(". ");
        }
        return text.append(tail).toString();
    }

    /**
     * What is wrong with the queried variant, or an empty string. OncoKB leaves such a variant
     * unannotated, which otherwise looks the same as a valid variant it has no entry for.
     */
    private static String inputProblem(JsonNode payload) {
        JsonNode errors = payload.path(McpCompaction.ERRORS_FIELD);
        if (!hasErrors(payload)) {
            return "";
        }
        StringBuilder text = new StringBuilder("INVALID INPUT: ");
        for (int i = 0; i < Math.min(errors.size(), MAX_ERRORS_IN_TEXT); i++) {
            String message = textOf(errors.get(i), "message");
            if (message.isEmpty()) {
                message = textOf(errors.get(i), "type");
            } else if (message.length() > ERROR_HEAD_BYTES + ERROR_TAIL_CHARS) {
                message = McpText.truncateUtf8(message, ERROR_HEAD_BYTES, McpText.ELLIPSIS) + McpText.suffix(message, ERROR_TAIL_CHARS);
            }
            text.append(message).append(message.endsWith(".") ? " " : ". ");
        }
        text.append("The variant does not match the reference sequence or is malformed; check the input. ");
        if (!payload.path("variantExist").asBoolean(false)) {
            text.append("This does not show whether OncoKB has an entry for the intended variant. ");
        }
        return text.toString();
    }

    private static boolean hasErrors(JsonNode payload) {
        JsonNode errors = payload.path(McpCompaction.ERRORS_FIELD);
        return errors.isArray() && errors.size() > 0;
    }

    /** What structuredContent holds. Only a result nothing was left out of is called complete. */
    private static String returnedPart(JsonNode payload, boolean cut) {
        if (cut || payload.path("treatmentsTruncated").asBoolean(false)) {
            return "Only the returned portion";
        }
        if (isGenePage(payload)) {
            return "The returned page";
        }
        return McpCompaction.DETAIL_COMPACT.equals(textOf(payload, "detail")) ? "The compact summary" : "The complete result";
    }

    /** How to get what the size limit cut from an annotation; empty when nothing in the request would help. */
    private static String sizeLimitAdvice(JsonNode payload) {
        if (!payload.path("query").isObject()) {
            return "";
        }
        Iterator<String> cuts = payload.path(McpResultCap.FIELD).path("cuts").fieldNames();
        while (cuts.hasNext()) {
            String path = cuts.next();
            if (path.startsWith("/treatments") || path.startsWith("/diagnosticImplications") || path.startsWith("/prognosticImplications")) {
                return "To see more, " + (McpCompaction.DETAIL_FULL.equals(textOf(payload, "detail")) ? "use detail=compact or " : "") + narrower(payload) + ". ";
            }
        }
        return "";
    }

    private static String narrower(JsonNode payload) {
        return textOf(payload.path("query"), "tumorType").isEmpty() ? "pass a tumor type" : "filter by evidenceType if the tool has it";
    }

    private static boolean isGenePage(JsonNode payload) {
        return payload.path("genes").isArray() && payload.path("total").isInt();
    }

    private static String annotationSubject(JsonNode query) {
        String subject = join(shortText(query, "hugoSymbol"), shortText(query, "alteration"));
        if (subject.isEmpty()) {
            return "";
        }
        String tumorType = shortText(query, "tumorType");
        return subject + (tumorType.isEmpty() ? "" : " in " + tumorType) + ": ";
    }

    /** What the text says about an annotation, most important first. */
    private static List<String> annotationFacts(JsonNode payload) {
        List<String> facts = new ArrayList<>();
        boolean invalid = hasErrors(payload);
        boolean variantExists = payload.path("variantExist").asBoolean(false);
        if (invalid && !variantExists) {
            // Defaults such as "Unknown" and "0 rows" would read as findings about the variant.
            facts.add("not annotated");
            addFact(facts, payload, "dataVersion", "data version", "");
            return facts;
        }
        // Set when Genome Nexus could not place an HGVS or genomic change; a wrong reference allele is one reason.
        String unresolved = variantExists ? "" : StringUtils.removeEnd(textOf(payload.path("query"), "hgvsInfo"), ".");
        if (!unresolved.isEmpty()) {
            facts.add(unresolved + ", so check the input before reporting it as missing from OncoKB");
        }
        addFact(facts, payload, "oncogenic", "oncogenic", "");
        addFact(facts, payload, "pathogenic", "pathogenic", " (germline)");
        addFact(facts, payload, "highestSensitiveLevel", "highest sensitive level", "");
        addFact(facts, payload, "highestResistanceLevel", "highest resistance level", " (resistance: not a recommended treatment)");
        if (textOf(payload.path("query"), "tumorType").isEmpty()) {
            facts.add("no tumor type given, so evidence is from any tumor type");
        }
        if (payload.path("vus").asBoolean(false) || payload.path("VUS").asBoolean(false)) {
            facts.add("VUS, which does not mean benign");
        }
        if (!unresolved.isEmpty() || invalid) {
            // Not a valid lookup, so a missing gene or variant proves nothing.
        } else if (payload.path("geneExist").isBoolean() && !payload.path("geneExist").asBoolean()) {
            facts.add("gene not found in OncoKB");
        } else if (payload.path("variantExist").isBoolean() && !payload.path("variantExist").asBoolean()) {
            facts.add("no OncoKB entry for this exact variant");
        }
        addTreatments(facts, payload);
        addDiagnosticAndPrognostic(facts, payload);
        addFact(facts, payload, "highestDiagnosticImplicationLevel", "highest diagnostic level", "");
        addFact(facts, payload, "highestPrognosticImplicationLevel", "highest prognostic level", "");
        addFact(facts, payload, "dataVersion", "data version", "");
        JsonNode mutationEffect = payload.path("mutationEffect");
        String knownEffect = mutationEffect.isTextual() ? mutationEffect.asText().trim() : textOf(mutationEffect, "knownEffect");
        if (!knownEffect.isEmpty()) {
            facts.add("mutation effect " + knownEffect);
        }
        addFact(facts, payload, "penetrance", "penetrance", "");
        addFact(facts, payload, "highestFdaLevel", "highest FDA level", "");
        addFact(facts, payload, "hotspot", "hotspot", "");
        return facts;
    }

    private static void addTreatments(List<String> facts, JsonNode payload) {
        JsonNode treatments = payload.path("treatments");
        if (payload.path("treatmentsTotal").isInt()) {
            String fact = rows(payload.get("treatmentsTotal").asInt(), "therapeutic")
                + " (" + payload.path("sensitiveTreatmentsTotal").asInt() + " sensitivity, "
                + payload.path("resistanceTreatmentsTotal").asInt() + " resistance)";
            if (payload.path("treatmentsTruncated").asBoolean(false)) {
                int returned = payload.path("treatmentsReturned").asInt();
                fact += ", " + returned + " returned" + (returned > 0 ? ", highest level first (" : " (") + treatmentCutCause(payload) + ")";
            }
            facts.add(fact);
        } else if (treatments.isArray()) {
            // detail=full: the REST rows, which carry a level but no sensitivity/resistance label.
            int resistance = 0;
            for (JsonNode treatment : treatments) {
                if (McpCompaction.EVIDENCE_RESISTANCE.equals(McpCompaction.evidenceDirection(textOf(treatment, "level")))) {
                    resistance++;
                }
            }
            int total = originalCount(payload, "treatments");
            facts.add(rows(total, "therapeutic") + (treatments.size() < total ? ", only the first " + treatments.size() + " returned" : "")
                + (resistance > 0 ? ", " + resistance + " of them resistance (LEVEL_R1, LEVEL_R2)" : ""));
        }
    }

    /** Which limit left out treatments of a compact result, and what helps against that limit. */
    private static String treatmentCutCause(JsonNode payload) {
        // Before the size limit applied, treatmentLimit had let through this many.
        int allowed = originalCount(payload, "treatments");
        boolean limited = allowed < payload.path("treatmentsTotal").asInt();
        if (payload.path("treatmentsReturned").asInt() < allowed) {
            return (limited ? "cut by treatmentLimit " + allowed + " and the size limit" : "cut by the size limit")
                + "; raising treatmentLimit will not help";
        }
        if (payload.has(McpResultCap.FIELD)) {
            // Something else was cut to fit, so there is no room for more rows either.
            return "limited by treatmentLimit " + allowed;
        }
        return allowed < McpCompaction.MAX_TREATMENT_LIMIT ? "limited by treatmentLimit; raise it for more"
            : "treatmentLimit is at its maximum; to see others, " + narrower(payload);
    }

    private static void addDiagnosticAndPrognostic(List<String> facts, JsonNode payload) {
        if (payload.path("diagnosticImplicationsTotal").isInt() && payload.path("prognosticImplicationsTotal").isInt()) {
            int diagnostic = payload.get("diagnosticImplicationsTotal").asInt();
            int prognostic = payload.get("prognosticImplicationsTotal").asInt();
            facts.add(diagnostic + " diagnostic and " + prognostic + " prognostic evidence rows"
                + (diagnostic + prognostic > 0 ? " (counts only; see detail=full)" : ""));
        } else if (payload.path("diagnosticImplications").isArray() && payload.path("prognosticImplications").isArray()) {
            facts.add(originalCount(payload, "diagnosticImplications") + " diagnostic and "
                + originalCount(payload, "prognosticImplications") + " prognostic evidence rows"
                + (wasCut(payload, "diagnosticImplications") || wasCut(payload, "prognosticImplications")
                    ? ", only " + payload.get("diagnosticImplications").size() + " and " + payload.get("prognosticImplications").size() + " returned" : ""));
        }
    }

    /** The size of a top-level array before the result cap cut it. */
    private static int originalCount(JsonNode payload, String field) {
        return payload.path(McpResultCap.FIELD).path("cuts").path("/" + field).path("originalCount").asInt(payload.path(field).size());
    }

    private static boolean wasCut(JsonNode payload, String field) {
        return payload.path(field).size() < originalCount(payload, field);
    }

    private static String rows(int count, String kind) {
        return count + " " + kind + " evidence row" + (count == 1 ? "" : "s");
    }

    private static void addFact(List<String> facts, JsonNode payload, String field, String label, String note) {
        String value = textOf(payload, field);
        if (!value.isEmpty()) {
            facts.add(label + " " + value + note);
        }
    }

    /** Joins the facts that fit in {@code maxBytes}, in order; a fact is left out whole. */
    private static String joinWithin(List<String> facts, int maxBytes) {
        StringBuilder joined = new StringBuilder();
        for (String fact : facts) {
            String next = (joined.length() == 0 ? "" : "; ") + fact;
            if (McpText.utf8Length(joined.toString()) + McpText.utf8Length(next) <= maxBytes) {
                joined.append(next);
            }
        }
        return joined.toString();
    }

    private static String genePage(JsonNode payload) {
        StringBuilder text = new StringBuilder();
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
        return text.toString();
    }

    private static String fieldNames(JsonNode payload) {
        StringBuilder text = new StringBuilder();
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
        return text.append(". ").toString();
    }

    private static String shortText(JsonNode node, String field) {
        return McpText.truncateUtf8(textOf(node, field), MAX_SUBJECT_PART_BYTES, McpText.ELLIPSIS);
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
