package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The text content on its own, as a client that drops {@code structuredContent} shows it to the
 * model: it must not mislead about resistance, VUS, tumor type, what was only counted or what was
 * cut.
 */
public class McpToolTextTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void compactTextSaysWhatIsResistanceAndWhatIsOnlyCounted() throws Exception {
        String text = text(McpCompaction.compactAnnotation(body(30, 12), 5));
        assertFalse(text, text.contains("INVALID INPUT"));
        assertTrue(text, text.startsWith("BRAF V600E: oncogenic Oncogenic; highest sensitive level LEVEL_1; "
            + "highest resistance level LEVEL_R1 (resistance: not a recommended treatment); "));
        assertTrue(text, text.contains("30 therapeutic evidence rows (20 sensitivity, 10 resistance), 5 returned, highest level first"));
        assertTrue(text, text.contains("12 diagnostic and 3 prognostic evidence rows (counts only; see detail=full)"));
        assertTrue(text, text.contains("no tumor type given, so evidence is from any tumor type"));
        assertTrue(text, text.contains("data version v9.9"));
        assertTrue(text, text.contains("if you cannot see it, say so and do not guess drugs"));
        assertFalse("rows are not copied into the text", text.contains("Drug"));
    }

    @Test
    public void fullTextCountsEveryRowAndNamesTheResistanceLevels() throws Exception {
        ObjectNode full = McpProvenance.apply(McpCompaction.fullAnnotation(body(300, 2)), "v9.9");
        String text = text(full.deepCopy());
        assertTrue(text, text.contains("300 therapeutic evidence rows, 100 of them resistance (LEVEL_R1, LEVEL_R2)"));
        assertTrue(text, text.contains("2 diagnostic and 3 prognostic evidence rows"));
        assertFalse(text, text.contains("counts only"));

        ObjectNode cut = McpResultCap.apply(mapper, full, McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile);
        int kept = cut.get("treatments").size();
        assertTrue(kept > 0 && kept < 300);
        text = text(cut);
        assertTrue(text, text.contains("300 therapeutic evidence rows, only the first " + kept + " returned"));
        assertTrue(text, text.contains("The result was cut to fit the size limit"));
    }

    @Test
    public void vusAndMissingEntriesAreToldApart() throws Exception {
        ObjectNode vus = body(0, 0).put("oncogenic", "Unknown").put("vus", true);
        String text = text(McpCompaction.compactAnnotation(vus, 5));
        assertTrue(text, text.contains("VUS, which does not mean benign"));
        assertFalse(text, text.contains("no OncoKB entry"));

        ObjectNode absent = body(0, 0).put("oncogenic", "Unknown").put("variantExist", false);
        text = text(McpCompaction.compactAnnotation(absent, 5));
        assertTrue(text, text.contains("no OncoKB entry for this exact variant"));
        assertFalse(text, text.contains("VUS"));
    }

    private static final String MISMATCH = "BRAF A600E: The reference amino acid at position 600 is V instead of A on the OncoKB GRCh37 canonical transcript.";
    private static final String OUT_OF_RANGE = "BRAF V9999E: position 9999 exceeds the BRAF GRCh37 canonical protein length of 766.";

    /** OncoKB leaves an invalid variant unannotated, which must not read as "no entry". */
    @Test
    public void invalidVariantIsReportedFirstAndNotAsAMissingEntry() throws Exception {
        for (String[] error : new String[][]{{"REFERENCE_ALLELE_MISMATCH", MISMATCH}, {"POSITION_OUT_OF_RANGE", OUT_OF_RANGE}}) {
            ObjectNode body = invalid(error[0], error[1]);
            for (ObjectNode payload : Arrays.asList(McpCompaction.compactAnnotation(body, 5), McpCompaction.fullAnnotation(body))) {
                assertEquals(body.get("errors"), payload.get("errors"));
                String text = text(payload);
                assertTrue(text, text.startsWith("INVALID INPUT: " + error[1] + " The variant does not match the reference sequence or is malformed; check the input. This does not show whether OncoKB has an entry"));
                assertFalse(text, text.contains("no OncoKB entry"));
                // Defaults, not findings.
                assertFalse(text, text.contains("Unknown"));
                assertFalse(text, text.contains("evidence row"));
                assertTrue(text, text.contains(McpProvenance.DISCLAIMER));
            }
        }
        ObjectNode valid = body(1, 0);
        valid.putArray("errors");
        assertFalse("no empty errors list in a compact result", McpCompaction.compactAnnotation(valid, 5).has("errors"));
    }

    @Test
    public void validationErrorsSurviveTheSizeCap() throws Exception {
        // The message repeats the input, so a long fusion name makes a long message with its reason last.
        String name = repeat('A', 20000) + "-B-C Fusion";
        String reason = " does not follow HGNC fusion nomenclature. Use :: to separate fusion gene partners.";
        ObjectNode body = invalid("AMBIGUOUS_FUSION_SEPARATOR", name + reason);
        ((ObjectNode) body.get("query")).put("alteration", name);
        for (ObjectNode payload : Arrays.asList(McpCompaction.compactAnnotation(body, 5), McpCompaction.fullAnnotation(body))) {
            ObjectNode cut = McpResultCap.apply(mapper, McpProvenance.apply(payload, "v9.9"), McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile);
            assertTrue(McpResultCap.size(mapper, cut) <= McpResultCap.MIN_PAYLOAD_BYTES);
            assertEquals("AMBIGUOUS_FUSION_SEPARATOR", cut.at("/errors/0/type").asText());
            assertTrue(cut.at("/errors/0/message").asText().endsWith(reason));
            assertTrue("the cut is recorded", cut.at("/truncation/cuts").has("/errors/0/message"));
            String text = text(cut);
            assertTrue(text, text.startsWith("INVALID INPUT: AAA"));
            assertTrue(text, text.contains(reason));
            assertFalse("a tumor type does not shorten the caller's input", text.contains("tumor type"));
            assertOnlyPortion(text);
        }
        // The last resort omits the data but still says the input was invalid.
        ObjectNode huge = McpCompaction.fullAnnotation(invalid("REFERENCE_ALLELE_MISMATCH", MISMATCH));
        for (int i = 0; i < 600; i++) {
            huge.put("field" + i, i);
        }
        ObjectNode omitted = McpResultCap.apply(mapper, McpProvenance.apply(huge, "v9.9"), McpResultCap.MIN_PAYLOAD_BYTES);
        assertFalse(omitted.has("query"));
        assertEquals(MISMATCH, omitted.at("/errors/0/message").asText());
        String text = text(omitted);
        assertTrue(text, text.startsWith("INVALID INPUT: " + MISMATCH));
        assertTrue(text, text.contains("was omitted"));
    }

    /** HGVS and genomic lookups report a variant that could not be placed here, not in errors. */
    @Test
    public void unplacedVariantIsNotAMissingEntry() throws Exception {
        ObjectNode body = body(0, 0).put("oncogenic", "Unknown").put("variantExist", false).put("geneExist", false);
        ObjectNode query = (ObjectNode) body.get("query");
        query.removeAll();
        query.put("hgvsInfo", "Genome Nexus was not able to annotate this variant.");
        for (ObjectNode payload : Arrays.asList(McpCompaction.compactAnnotation(body, 5), McpCompaction.fullAnnotation(body))) {
            String text = text(payload);
            assertTrue(text, text.startsWith("Genome Nexus was not able to annotate this variant, so check the input"));
            assertFalse(text, text.contains("no OncoKB entry"));
            assertFalse(text, text.contains("gene not found"));
        }
    }

    @Test
    public void textNamesTheLimitThatCutTheTreatments() throws Exception {
        // Neither limit.
        String text = text(compact(4, 5, null, 0));
        assertTrue(text, text.contains("The compact summary is in structuredContent"));
        assertFalse(text, text.contains("treatmentLimit"));
        assertFalse(text, text.contains("complete result"));

        // treatmentLimit only: raising it helps until it is at its maximum.
        text = text(compact(30, 5, null, 0));
        assertTrue(text, text.contains("5 returned, highest level first (limited by treatmentLimit; raise it for more)"));
        assertFalse(text, text.contains("size limit"));
        assertOnlyPortion(text);
        text = text(compact(60, 50, null, 0));
        assertTrue(text, text.contains("treatmentLimit is at its maximum; to see others, pass a tumor type"));
        assertFalse(text, text.contains("raise it"));
        assertOnlyPortion(text);
        text = text(compact(60, 50, "MEL", 0));
        assertFalse("one was already given", text.contains("pass a tumor type"));

        // Size cap only.
        ObjectNode cut = compact(45, 50, null, McpResultCap.MIN_PAYLOAD_BYTES);
        text = text(cut);
        assertTrue(text, text.contains(cut.get("treatments").size() + " returned, highest level first (cut by the size limit; raising treatmentLimit will not help)"));
        assertTrue(text, text.contains("For more therapeutic rows, pass a tumor type."));
        assertFalse("already compact", text.contains("detail=compact"));
        assertOnlyPortion(text);

        // The size cap cut something other than the rows treatmentLimit let through.
        ObjectNode longSummary = body(30, 0).put("variantSummary", repeat('s', 5000));
        text = text(McpResultCap.apply(mapper, McpProvenance.apply(McpCompaction.compactAnnotation(longSummary, 2), "v9.9"),
            McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile));
        assertTrue(text, text.contains("2 returned, highest level first (limited by treatmentLimit 2)"));
        assertOnlyPortion(text);

        // Both, below and at the maximum.
        for (int limit : new int[]{40, 50}) {
            text = text(compact(300, limit, null, McpResultCap.MIN_PAYLOAD_BYTES));
            assertTrue(text, text.contains("(cut by treatmentLimit " + limit + " and the size limit; raising treatmentLimit will not help)"));
            assertOnlyPortion(text);
        }
    }

    @Test
    public void fullTextIsCompleteOnlyWhenNothingWasCut() throws Exception {
        ObjectNode full = McpProvenance.apply(McpCompaction.fullAnnotation(body(300, 2)), "v9.9");
        String text = text(full.deepCopy());
        assertTrue(text, text.contains("The complete result is in structuredContent"));
        text = text(McpResultCap.apply(mapper, full, McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile));
        assertTrue(text, text.contains("For more therapeutic rows, use detail=compact with treatmentLimit=50 or pass a tumor type."));
        assertOnlyPortion(text);

        full = McpProvenance.apply(McpCompaction.fullAnnotation(body(0, 300)), "v9.9");
        ObjectNode cut = McpResultCap.apply(mapper, full, McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile);
        text = text(cut);
        assertTrue(text, text.contains("300 diagnostic and 3 prognostic evidence rows, only " + cut.get("diagnosticImplications").size() + " and 3 returned"));
        assertOnlyPortion(text);
    }

    /** Every mix of cut arrays: compact returns no diagnostic or prognostic rows, so it is never the advice for those. */
    @Test
    public void adviceFollowsTheArraysThatWereCutAndTheUnusedArguments() throws Exception {
        String compact = "For more therapeutic rows, use detail=compact with treatmentLimit=50";
        // No tumor type yet: that is what narrows every kind.
        assertAdvice(40, 0, 0, null, true, compact + " or pass a tumor type.");
        assertAdvice(0, 300, 0, null, true, "For more diagnostic rows, keep detail=full and pass a tumor type.");
        assertAdvice(0, 0, 300, null, true, "For more prognostic rows, keep detail=full and pass a tumor type.");
        assertAdvice(0, 150, 150, null, true, "For more diagnostic and prognostic rows, keep detail=full and pass a tumor type.");
        assertAdvice(40, 60, 60, null, true, compact + " or pass a tumor type. For more diagnostic and prognostic rows, keep detail=full and pass a tumor type.");
        // Tumor type given: evidenceType is left, for the tools that have it.
        assertAdvice(40, 0, 0, "MEL", true, compact + " or filter by evidenceType.");
        assertAdvice(0, 300, 0, "MEL", true, "For more diagnostic rows, keep detail=full and set evidenceType=DIAGNOSTIC_IMPLICATION.");
        assertAdvice(0, 150, 150, "MEL", true,
            "For more diagnostic and prognostic rows, keep detail=full and set evidenceType=DIAGNOSTIC_IMPLICATION or PROGNOSTIC_IMPLICATION.");
        // Neither is left.
        assertAdvice(40, 0, 0, "MEL", false, compact + ".");
        assertAdvice(0, 300, 0, "MEL", false, "");
        assertAdvice(40, 60, 60, "MEL", false, compact + ".");
        // More rows already returned than compact could.
        String text = text(McpResultCap.apply(mapper, McpProvenance.apply(McpCompaction.fullAnnotation(body(900, 0)), "v9.9"), 20_000, NO_FILTER), NO_FILTER);
        assertFalse(text, text.contains("detail=compact"));
        assertTrue(text, text.contains("For more therapeutic rows, pass a tumor type."));
    }

    /** The advice in the text and in the truncation message, for a full result with this many rows of each kind. */
    private void assertAdvice(int treatments, int diagnostic, int prognostic, String tumorType, boolean evidenceType, String expected) throws Exception {
        ObjectNode body = body(treatments, diagnostic);
        ((ObjectNode) body.get("query")).put("tumorType", tumorType);
        ArrayNode implications = body.putArray("prognosticImplications");
        for (int i = 0; i < prognostic; i++) {
            implications.addObject().put("levelOfEvidence", "LEVEL_Px1");
        }
        // Pad every row alike, so every non-empty array has to be cut.
        for (String field : Arrays.asList("treatments", "diagnosticImplications", "prognosticImplications")) {
            for (int i = 0; i < body.get(field).size(); i++) {
                ((ObjectNode) body.get(field).get(i)).put("description", repeat('d', 150));
            }
        }
        McpCutAdvice advice = new McpCutAdvice(evidenceType);
        ObjectNode cut = McpResultCap.apply(mapper, McpProvenance.apply(McpCompaction.fullAnnotation(body), "v9.9"), McpResultCap.MIN_PAYLOAD_BYTES, advice);
        assertTrue(McpResultCap.size(mapper, cut) <= McpResultCap.MIN_PAYLOAD_BYTES);
        assertEquals(treatments > 0, cut.at("/truncation/cuts").has("/treatments"));
        assertEquals(diagnostic > 0, cut.at("/truncation/cuts").has("/diagnosticImplications"));
        assertEquals(prognostic > 0, cut.at("/truncation/cuts").has("/prognosticImplications"));
        String message = cut.at("/truncation/message").asText();
        String text = text(cut, advice);
        assertTrue(message, message.endsWith("describe what is left." + (expected.isEmpty() ? "" : " " + expected)));
        assertTrue(text, text.contains("see truncation.cuts. " + (expected.isEmpty() ? "" : expected + " ") + "Only the returned portion"));
        assertTrue(text, text.endsWith(McpProvenance.DISCLAIMER) || text.contains(McpProvenance.DISCLAIMER + " "));
    }

    /** Core's messages and summaries repeat the input, which can hold line breaks and bidi controls. */
    @Test
    public void callerTextCannotPutControlOrFormatCharactersInTheText() throws Exception {
        for (String bad : Arrays.asList("\n", "\r\n", "\u202e", "\u2066", "\u2069", "\u061c", "\u200b", "\u2028", "\u0007", "\ufeff")) {
            String name = "AAA-BBB-" + bad + "CCC Fusion";
            String reason = " does not follow HGNC fusion nomenclature. Use :: to separate fusion gene partners, as HGNC gene symbols may contain hyphens.";
            ObjectNode invalid = invalid("AMBIGUOUS_FUSION_SEPARATOR", name + reason);
            ((ObjectNode) invalid.get("query")).put("alteration", name).put("hugoSymbol", "BR" + bad + "AF");
            ObjectNode valid = body(1, 0).put("variantSummary", "The " + name + " is unknown.");
            ((ObjectNode) valid.get("query")).put("alteration", name).put("tumorType", "M" + bad + "EL").put("hgvsInfo", "x" + bad);
            valid.put("variantExist", false);
            for (ObjectNode body : Arrays.asList(invalid, valid)) {
                for (ObjectNode payload : Arrays.asList(McpCompaction.compactAnnotation(body, 5), McpCompaction.fullAnnotation(body))) {
                    String text = text(payload);
                    assertClean(text);
                    assertTrue(text, text.contains("AAA-BBB-" + bad.replaceAll("(?s).", "?") + "CCC Fusion"));
                    assertTrue(text, body == valid || text.contains(reason));
                    assertEquals("the data is as REST returns it", body.get("errors"), payload.get("errors"));
                    assertEquals(name, payload.at("/query/alteration").asText());
                }
            }
        }
        ObjectNode error = McpToolResult.error(mapper, McpToolResult.ERROR_INVALID_REQUEST, "entrezGeneId \"1\" and hugoSymbol \"A\n\u202eB\" are not the same gene.",
            mapper.createObjectNode(), McpSettings.MIN_RESULT_BYTES);
        assertEquals("entrezGeneId \"1\" and hugoSymbol \"A??B\" are not the same gene.", error.at("/content/0/text").asText());
    }

    private static void assertClean(String text) {
        assertFalse(text, text.matches("(?s).*[\\u061c\\u200b-\\u200f\\u2028-\\u202e\\u2060-\\u206f].*"));
        text.codePoints().forEach(c -> assertFalse(Integer.toHexString(c) + " in " + text,
            Character.isISOControl(c) || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029));
    }

    @Test
    public void cutGeneListIsNotCalledComplete() throws Exception {
        ArrayNode genes = mapper.createArrayNode();
        for (int i = 0; i < 300; i++) {
            genes.addObject().put("hugoSymbol", "GENE" + i);
        }
        ObjectNode page = McpCompaction.pageGenes(genes, new McpCompaction.GenePage(null, null, 200, null, false), gene -> false);
        String text = text(page.deepCopy());
        assertTrue(text, text.contains("The returned page is in structuredContent"));
        assertFalse(text, text.contains("complete result"));

        ObjectNode cut = McpResultCap.apply(mapper, McpProvenance.apply(page, "v9.9"), McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile);
        int returned = cut.get("genes").size();
        text = text(cut);
        assertTrue(text, text.contains("call again with offset " + returned + " and limit " + returned));
        assertFalse(text, text.contains("tumor type"));
        assertOnlyPortion(text);

        // One gene that cannot fit: no page to go to, and no advice to turn off evidence that is off.
        ArrayNode huge = mapper.createArrayNode();
        ObjectNode gene = huge.addObject();
        for (int i = 0; i < 600; i++) {
            gene.put("field" + i, i);
        }
        huge.addObject().put("hugoSymbol", "B");
        for (boolean evidence : new boolean[]{true, false}) {
            page = McpCompaction.pageGenes(huge, new McpCompaction.GenePage(null, null, 1, null, evidence), g -> false);
            cut = McpResultCap.apply(mapper, McpProvenance.apply(page, "v9.9"), McpResultCap.MIN_PAYLOAD_BYTES, NO_FILTER);
            assertEquals(evidence, cut.get("recovery").asText().contains("includeEvidence=false"));
            assertFalse(cut.at("/truncation/message").asText().contains("nextOffset"));
        }
    }

    private static void assertOnlyPortion(String text) {
        assertTrue(text, text.contains("Only the returned portion is in structuredContent"));
        assertFalse(text, text.contains("complete result"));
    }

    /** A compact result with {@code treatmentLimit} applied, then the size cap unless it is 0. */
    private ObjectNode compact(int treatments, int treatmentLimit, String tumorType, int maxBytes) throws Exception {
        ObjectNode body = body(treatments, 0);
        ((ObjectNode) body.get("query")).put("tumorType", tumorType);
        ObjectNode payload = McpProvenance.apply(McpCompaction.compactAnnotation(body, treatmentLimit), "v9.9");
        return maxBytes == 0 ? payload : McpResultCap.apply(mapper, payload, maxBytes, McpCompaction::reconcile);
    }

    /** What core returns for a variant that fails validation: gene-level content and defaults. */
    private ObjectNode invalid(String type, String message) {
        ObjectNode body = mapper.createObjectNode();
        body.putObject("query").put("hugoSymbol", "BRAF").put("alteration", message.substring(5, message.indexOf(':', 5))).putNull("tumorType");
        body.put("geneExist", true).put("variantExist", false).put("oncogenic", "Unknown").put("vus", false).put("dataVersion", "v9.9");
        body.putArray("errors").addObject().put("type", type).put("message", message);
        body.putArray("treatments");
        body.putArray("diagnosticImplications");
        body.putArray("prognosticImplications");
        return body;
    }

    @Test
    public void germlineTextSaysGermline() throws Exception {
        ObjectNode body = (ObjectNode) mapper.readTree("{\"query\":{\"hugoSymbol\":\"BRCA1\",\"alteration\":\"E1250*\"},"
            + "\"geneExist\":true,\"variantExist\":true,\"pathogenic\":\"Pathogenic\",\"treatments\":[]}");
        String text = text(McpCompaction.compactAnnotation(body, 5));
        assertTrue(text, text.startsWith("BRCA1 E1250*: pathogenic Pathogenic (germline); "));
        assertFalse(text, text.contains("oncogenic"));
    }

    /** The free-text summary used to come first, so a long one pushed these out of the text. */
    @Test
    public void longValuesNeverPushOutTheWarnings() throws Exception {
        ObjectNode body = body(300, 12).put("variantSummary", repeat('s', 5000)).put("penetrance", "High").put("vus", true)
            .put("variantExist", false).put("pathogenic", "VUS with Special Interpretation");
        ObjectNode query = (ObjectNode) body.get("query");
        query.put("hugoSymbol", repeat('G', 500)).put("alteration", repeat('"', 500));
        body.putObject("mutationEffect").put("knownEffect", "Likely Gain-of-function");
        for (String tumorType : Arrays.asList("", repeat('\u00e9', 500))) {
            query.put("tumorType", tumorType);
            ObjectNode cut = McpResultCap.apply(mapper, McpProvenance.apply(McpCompaction.compactAnnotation(body, 50), "v9.9"),
                McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile);
            ObjectNode result = McpToolResult.success(mapper, cut, McpSettings.MIN_RESULT_BYTES, NO_FILTER);
            assertTrue(McpResultCap.size(mapper, result) <= McpSettings.MIN_RESULT_BYTES);
            String text = result.at("/content/0/text").asText();
            assertTrue(McpText.utf8Length(text) <= McpToolResult.MAX_TEXT_BYTES);
            for (String needed : Arrays.asList("(resistance: not a recommended treatment)", "does not mean benign",
                "100 resistance)", "counts only", "The result was cut to fit the size limit", McpProvenance.DISCLAIMER)) {
                assertTrue(needed + " not in: " + text, text.contains(needed));
            }
            assertTrue(text, tumorType.isEmpty() == text.contains("no tumor type given"));
        }
    }

    @Test
    public void anOmittedResultSaysSo() throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        for (int i = 0; i < 600; i++) {
            payload.put("field" + i, i);
        }
        McpProvenance.apply(payload, "v1");
        String text = text(McpResultCap.apply(mapper, payload, McpResultCap.MIN_PAYLOAD_BYTES));
        assertTrue(text, text.contains("exceeded the size limit and was omitted"));
        assertFalse(text, text.contains("complete result"));
        assertTrue(text, text.contains("data version v1"));
    }

    @Test
    public void markdownIsUnchangedUnlessItExceedsTheCap() throws Exception {
        McpToolResult.Markdown document = new McpToolResult.Markdown("# T\n\n" + repeat('"', 4000) + "\n", "oncokb://guides/t");
        ObjectNode result = McpToolResult.markdown(mapper, document, 32 * 1024);
        assertEquals(document.text, result.at("/content/0/text").asText());
        assertTrue("clients that prefer structuredContent must still show the text", result.path("structuredContent").isMissingNode());

        result = McpToolResult.markdown(mapper, document, McpSettings.MIN_RESULT_BYTES);
        assertTrue(McpResultCap.size(mapper, result) <= McpSettings.MIN_RESULT_BYTES);
        assertTrue(result.at("/content/0/text").asText().endsWith("The full guide is the resource oncokb://guides/t.]"));
    }

    private static final McpCutAdvice NO_FILTER = new McpCutAdvice(false);

    private String text(ObjectNode payload) {
        return text(payload, NO_FILTER);
    }

    private String text(ObjectNode payload, McpCutAdvice advice) {
        if (!payload.has(McpProvenance.FIELD)) {
            McpProvenance.apply(payload, "v9.9");
        }
        return McpToolResult.summarize(payload, advice);
    }

    /** A somatic REST body with one resistance row in every three treatments, and no tumor type. */
    private ObjectNode body(int treatmentCount, int diagnosticCount) {
        ObjectNode body = mapper.createObjectNode();
        body.putObject("query").put("hugoSymbol", "BRAF").put("alteration", "V600E").putNull("tumorType");
        body.put("geneExist", true).put("variantExist", true).put("oncogenic", "Oncogenic").put("vus", false).put("hotspot", true)
            .put("highestSensitiveLevel", "LEVEL_1").put("highestResistanceLevel", "LEVEL_R1").put("highestFdaLevel", "LEVEL_Fda2")
            .put("highestDiagnosticImplicationLevel", "LEVEL_Dx1").put("highestPrognosticImplicationLevel", "LEVEL_Px1")
            .put("variantSummary", "The BRAF V600E mutation is known to be oncogenic.").put("dataVersion", "v9.9");
        ArrayNode treatments = body.putArray("treatments");
        for (int i = 0; i < treatmentCount; i++) {
            treatments.addObject().put("level", i % 3 == 2 ? "LEVEL_R1" : "LEVEL_1").putArray("drugs").addObject().put("drugName", "Drug " + i);
        }
        ArrayNode diagnostic = body.putArray("diagnosticImplications");
        for (int i = 0; i < diagnosticCount; i++) {
            diagnostic.addObject().put("levelOfEvidence", "LEVEL_Dx1");
        }
        ArrayNode prognostic = body.putArray("prognosticImplications");
        for (int i = 0; i < 3; i++) {
            prognostic.addObject().put("levelOfEvidence", "LEVEL_Px1");
        }
        return body;
    }

    private static String repeat(char c, int n) {
        char[] chars = new char[n];
        Arrays.fill(chars, c);
        return new String(chars);
    }
}
