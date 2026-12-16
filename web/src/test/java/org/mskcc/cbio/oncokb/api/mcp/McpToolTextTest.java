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
        assertTrue(text, text.startsWith("BRAF V600E: oncogenic Oncogenic; highest sensitive level LEVEL_1; "
            + "highest resistance level LEVEL_R1 (resistance: not a recommended treatment); "));
        assertTrue(text, text.contains("30 therapeutic evidence rows (20 sensitivity, 10 resistance), 5 returned, highest level first"));
        assertTrue(text, text.contains("12 diagnostic and 3 prognostic evidence rows (counts only, use detail=full for the rows)"));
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
        assertTrue(text, text.contains("listed as a VUS, which does not mean benign"));
        assertFalse(text, text.contains("no OncoKB entry"));

        ObjectNode absent = body(0, 0).put("oncogenic", "Unknown").put("variantExist", false);
        text = text(McpCompaction.compactAnnotation(absent, 5));
        assertTrue(text, text.contains("no OncoKB entry for this exact variant"));
        assertFalse(text, text.contains("VUS"));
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
            ObjectNode result = McpToolResult.success(mapper, cut, McpSettings.MIN_RESULT_BYTES);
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

    private String text(ObjectNode payload) {
        if (!payload.has(McpProvenance.FIELD)) {
            McpProvenance.apply(payload, "v9.9");
        }
        return McpToolResult.summarize(payload);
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
