package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for the MCP output shaping: annotation compaction, gene list filtering and paging,
 * provenance, and the result size cap. They run on JSON fixtures shaped like the REST bodies, so no
 * database is needed.
 */
public class McpCompactionTest {
    private final ObjectMapper mapper = new ObjectMapper();

    // ---- annotation compaction ----

    @Test
    public void compactAnnotationKeepsTheSummaryFields() throws Exception {
        ObjectNode compact = McpCompaction.compactAnnotation(somaticBody(), 5);
        assertEquals("compact", compact.get("detail").asText());
        assertEquals("BRAF", compact.at("/query/hugoSymbol").asText());
        assertEquals("V600E", compact.at("/query/alteration").asText());
        assertEquals("Melanoma", compact.at("/query/tumorType").asText());
        assertEquals("GRCh37", compact.at("/query/referenceGenome").asText());
        assertTrue("blank query fields are dropped", compact.at("/query/consequence").isMissingNode());
        assertEquals("7:g.140453136A>T", compact.at("/query/hgvs").asText());
        assertEquals("Oncogenic", compact.get("oncogenic").asText());
        assertEquals("Gain-of-function", compact.get("mutationEffect").asText());
        assertTrue(compact.get("hotspot").asBoolean());
        assertFalse(compact.get("vus").asBoolean());
        assertEquals("LEVEL_1", compact.get("highestSensitiveLevel").asText());
        assertEquals("LEVEL_R1", compact.get("highestResistanceLevel").asText());
        assertEquals("LEVEL_Dx2", compact.get("highestDiagnosticImplicationLevel").asText());
        assertEquals("LEVEL_Px1", compact.get("highestPrognosticImplicationLevel").asText());
        assertEquals("LEVEL_Fda2", compact.get("highestFdaLevel").asText());
        assertEquals("The BRAF V600E mutation is known to be oncogenic.", compact.get("variantSummary").asText());
        assertEquals("v9.9", compact.get("dataVersion").asText());
        assertEquals(1, compact.get("diagnosticImplicationsTotal").asInt());
        assertEquals(0, compact.get("prognosticImplicationsTotal").asInt());
        // Long text and evidence lists are left out.
        assertNull(compact.get("geneSummary"));
        assertNull(compact.get("diagnosticImplications"));
        assertTrue(mapper.writeValueAsBytes(compact).length < mapper.writeValueAsBytes(somaticBody()).length);
    }

    @Test
    public void compactTreatmentsAreOrderedByLevelWithStableTies() {
        ObjectNode compact = McpCompaction.compactAnnotation(somaticBody(), 50);
        List<String> order = new ArrayList<>();
        for (JsonNode treatment : compact.get("treatments")) {
            order.add(treatment.get("level").asText() + ":" + treatment.get("drugs").asText());
        }
        assertEquals(Arrays.asList(
            "LEVEL_R1:Drug R1",
            "LEVEL_1:Dabrafenib + Trametinib",
            "LEVEL_1:Vemurafenib + Cobimetinib",
            "LEVEL_2:Drug 2",
            "LEVEL_3A:Drug 3A",
            "LEVEL_3B:Drug 3B",
            "LEVEL_4:Drug 4",
            "LEVEL_R2:Drug R2",
            "UNKNOWN_LEVEL:Drug ?"), order);
        assertEquals(9, compact.get("treatmentsTotal").asInt());
        assertEquals(9, compact.get("treatmentsReturned").asInt());
        assertFalse(compact.get("treatmentsTruncated").asBoolean());
    }

    @Test
    public void compactTreatmentsAreCutToTheLimitWithExplicitCounts() {
        ObjectNode compact = McpCompaction.compactAnnotation(somaticBody(), 3);
        ArrayNode treatments = (ArrayNode) compact.get("treatments");
        assertEquals(3, treatments.size());
        assertEquals("LEVEL_R1", treatments.get(0).get("level").asText());
        assertEquals("LEVEL_1", treatments.get(2).get("level").asText());
        assertEquals(9, compact.get("treatmentsTotal").asInt());
        assertEquals(3, compact.get("treatmentsReturned").asInt());
        assertTrue(compact.get("treatmentsTruncated").asBoolean());

        compact = McpCompaction.compactAnnotation(somaticBody(), 0);
        assertEquals(0, compact.get("treatments").size());
        assertTrue(compact.get("treatmentsTruncated").asBoolean());
    }

    @Test
    public void compactTreatmentHasDrugsLevelsAndCancerType() {
        JsonNode first = McpCompaction.compactAnnotation(somaticBody(), 5).at("/treatments/1");
        assertEquals("Dabrafenib + Trametinib", first.get("drugs").asText());
        assertEquals("LEVEL_1", first.get("level").asText());
        assertEquals("LEVEL_Fda2", first.get("fdaLevel").asText());
        assertEquals("Melanoma", first.get("cancerType").asText());
        assertEquals("V600E", first.at("/alterations/0").asText());
        assertNull("pmids and descriptions are left out", first.get("pmids"));
        assertNull(first.get("description"));
        // Falls back to the main type when the cancer type has no subtype.
        assertEquals("All Solid Tumors", McpCompaction.compactAnnotation(somaticBody(), 5).at("/treatments/0/cancerType").asText());
    }

    @Test
    public void cancerTypeNameReadsRestAndModelShapes() throws Exception {
        assertEquals("Melanoma", McpCompaction.cancerTypeName(mapper.readTree("{\"name\":\"Melanoma\",\"mainType\":{\"name\":\"Melanoma\"}}")));
        assertEquals("All Solid Tumors", McpCompaction.cancerTypeName(mapper.readTree("{\"name\":null,\"mainType\":{\"name\":\"All Solid Tumors\"}}")));
        assertEquals("Lung", McpCompaction.cancerTypeName(mapper.readTree("{\"subtype\":\"\",\"mainType\":\"Lung\"}")));
        assertNull(McpCompaction.cancerTypeName(mapper.readTree("{}")));
    }


    @Test
    public void compactRowsAreLabelledSensitivityOrResistance() {
        ObjectNode compact = McpCompaction.compactAnnotation(somaticBody(), 50);
        List<String> labels = new ArrayList<>();
        for (JsonNode treatment : compact.get("treatments")) {
            labels.add(treatment.get("level").asText() + "=" + treatment.path("evidence").asText("none"));
        }
        assertEquals(Arrays.asList("LEVEL_R1=resistance", "LEVEL_1=sensitivity", "LEVEL_1=sensitivity", "LEVEL_2=sensitivity",
            "LEVEL_3A=sensitivity", "LEVEL_3B=sensitivity", "LEVEL_4=sensitivity", "LEVEL_R2=resistance", "UNKNOWN_LEVEL=none"), labels);
        assertEquals(6, compact.get("sensitiveTreatmentsTotal").asInt());
        assertEquals(2, compact.get("resistanceTreatmentsTotal").asInt());
        assertEquals("resistance", McpCompaction.evidenceDirection("LEVEL_R1"));
        assertEquals("sensitivity", McpCompaction.evidenceDirection("LEVEL_3B"));
        assertNull(McpCompaction.evidenceDirection("LEVEL_Dx1"));
        assertNull(McpCompaction.evidenceDirection("nope"));
        assertNull(McpCompaction.evidenceDirection(null));
    }

    @Test
    public void treatmentCountsAreReconciledAfterTheCap() throws Exception {
        ObjectNode body = somaticBody();
        ArrayNode treatments = body.putArray("treatments");
        for (int i = 0; i < 50; i++) {
            ObjectNode treatment = treatment("LEVEL_1", null, "Melanoma", "Drug " + i);
            ArrayNode alterations = treatment.putArray("alterations");
            for (int j = 0; j < 10; j++) {
                alterations.add("ALTERATION_" + i + "_" + j);
            }
            treatments.add(treatment);
        }
        ObjectNode compact = McpProvenance.apply(McpCompaction.compactAnnotation(body, 50), null);
        assertEquals(50, compact.get("treatmentsReturned").asInt());
        assertFalse(compact.get("treatmentsTruncated").asBoolean());

        ObjectNode cut = McpResultCap.apply(mapper, compact, McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile);
        assertTrue(McpResultCap.size(mapper, cut) <= McpResultCap.MIN_PAYLOAD_BYTES);
        int kept = cut.get("treatments").size();
        assertTrue(kept > 0 && kept < 50);
        assertEquals(kept, cut.get("treatmentsReturned").asInt());
        assertTrue(cut.get("treatmentsTruncated").asBoolean());
        assertEquals(50, cut.get("treatmentsTotal").asInt());
        assertEquals(kept, cut.at("/truncation/cuts/~1treatments/returnedCount").asInt());
        String text = McpToolResult.summarize(cut, new McpCutAdvice(false));
        assertTrue(text, text.contains(kept + " returned"));
    }

    @Test
    public void cappedPagesContinueWithoutSkippingOrLooping() throws Exception {
        ArrayNode genes = mapper.createArrayNode();
        for (int i = 0; i < 40; i++) {
            genes.add(gene("G" + i, "ONCOGENE").put("summary", repeat('s', 300 + 10 * i)));
        }
        int cap = 6 * 1024;
        List<String> seen = new ArrayList<>();
        Integer offset = 0;
        int calls = 0;
        while (offset != null) {
            assertTrue("paging must terminate", ++calls <= 40);
            ObjectNode page = McpProvenance.apply(McpCompaction.pageGenes(genes,
                new McpCompaction.GenePage(null, null, 20, offset, true), gene -> true), "v1");
            page = McpResultCap.apply(mapper, page, cap, McpCompaction::reconcile);
            assertTrue(McpResultCap.size(mapper, page) <= cap);
            int returned = page.get("genes").size();
            assertEquals(returned, page.get("returned").asInt());
            assertTrue("a capped page still makes progress", returned > 0);
            for (JsonNode gene : page.get("genes")) {
                seen.add(gene.get("hugoSymbol").asText());
            }
            assertEquals(offset + returned < 40, page.get("hasMore").asBoolean());
            if (page.has("truncation")) {
                assertEquals(returned, page.get("suggestedLimit").asInt());
            }
            offset = page.has("nextOffset") ? page.get("nextOffset").asInt() : null;
            if (offset != null) {
                assertEquals(page.get("offset").asInt() + returned, offset.intValue());
            }
        }
        assertTrue("the cap cut at least one page", calls > 2);
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            expected.add("G" + i);
        }
        assertEquals("every gene exactly once, in order", expected, seen);
    }

    @Test
    public void pageWhereNoGeneFitsGivesRecoveryAndNoNextOffset() throws Exception {
        ArrayNode genes = mapper.createArrayNode();
        genes.add(gene("HUGE1", "ONCOGENE").put("summary", repeat('s', 20000)));
        genes.add(gene("SMALL", "ONCOGENE"));
        ObjectNode page = McpProvenance.apply(McpCompaction.pageGenes(genes,
            new McpCompaction.GenePage(null, null, 10, 0, true), gene -> true), "v1");
        page = McpResultCap.apply(mapper, page, McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile);
        assertTrue(McpResultCap.size(mapper, page) <= McpResultCap.MIN_PAYLOAD_BYTES);
        assertEquals(0, page.get("returned").asInt());
        assertTrue(page.get("hasMore").asBoolean());
        assertNull("no nextOffset, so a client cannot loop on offset 0", page.get("nextOffset"));
        assertNull(page.get("suggestedLimit"));
        assertTrue(page.get("recovery").asText().contains("includeEvidence=false"));
        String text = McpToolResult.summarize(page, new McpCutAdvice(false));
        assertTrue(text, text.contains("see recovery"));
    }

    @Test
    public void capBelowTheMinimumIsRejectedAndTheMinimumIsAlwaysHonoured() throws Exception {
        try {
            McpResultCap.apply(mapper, mapper.createObjectNode(), McpResultCap.MIN_PAYLOAD_BYTES - 1);
            fail("expected the cap to be rejected");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains(String.valueOf(McpResultCap.MIN_PAYLOAD_BYTES)));
        }
        // Worst case for the fallback: nothing cuttable, and long oncokb.org links in provenance.
        Map<String, String> links = new LinkedHashMap<>();
        links.put("gene", "https://www.oncokb.org/gene/" + repeat('G', 150) + "/somatic");
        links.put("alteration", "https://www.oncokb.org/gene/" + repeat('G', 150) + "/somatic/" + repeat('A', 150));
        links.put("cancerType", "https://www.oncokb.org/gene/" + repeat('G', 150) + "/somatic/" + repeat('A', 150) + "/" + repeat('C', 150));
        ObjectNode payload = McpProvenance.withLinks(mapper.createObjectNode(), links);
        for (int i = 0; i < 1000; i++) {
            payload.put("f" + i, i);
        }
        McpProvenance.apply(payload, "v1");
        ObjectNode cut = McpResultCap.apply(mapper, payload, McpResultCap.MIN_PAYLOAD_BYTES);
        assertTrue(McpResultCap.size(mapper, cut) <= McpResultCap.MIN_PAYLOAD_BYTES);
        assertEquals("provenance and its links survive", 3, cut.at("/provenance/oncokbLinks").size());
        assertEquals(McpProvenance.DISCLAIMER, cut.at("/provenance/disclaimer").asText());
    }

    @Test
    public void fallbackDropsOversizedProvenanceLinksExplicitlyAndKeepsTheGenePage() throws Exception {
        Map<String, String> links = new LinkedHashMap<>();
        links.put("gene", "https://www.oncokb.org/gene/BRAF/somatic");
        links.put("alteration", "https://www.oncokb.org/gene/BRAF/somatic/" + repeat('A', 4000));
        links.put("cancerType", "https://www.oncokb.org/gene/BRAF/somatic/V600E/Melanoma");
        ObjectNode payload = McpProvenance.withLinks(mapper.createObjectNode().put("oncogenic", "Oncogenic"), links);
        McpProvenance.apply(payload, "v1");
        ObjectNode cut = McpResultCap.apply(mapper, payload, McpResultCap.MIN_PAYLOAD_BYTES);

        assertTrue(McpResultCap.size(mapper, cut) <= McpResultCap.MIN_PAYLOAD_BYTES);
        assertTrue(cut.at("/truncation/truncated").asBoolean());
        assertEquals("https://www.oncokb.org/gene/BRAF/somatic", cut.at("/provenance/oncokbLinks/gene").asText());
        assertTrue(cut.at("/provenance/oncokbLinks/alteration").isMissingNode());
        assertEquals("links that fit are kept", "https://www.oncokb.org/gene/BRAF/somatic/V600E/Melanoma", cut.at("/provenance/oncokbLinks/cancerType").asText());
        assertEquals("[\"alteration\"]", cut.at("/truncation/omittedProvenanceLinks").toString());
        assertTrue(cut.at("/truncation/message").asText().contains("omittedProvenanceLinks"));
        assertEquals(McpProvenance.DISCLAIMER, cut.at("/provenance/disclaimer").asText());
        assertEquals("v1", cut.at("/provenance/dataVersion").asText());
    }

    /**
     * A long fusion name is in the query, the error and the alteration link. The link alone nearly
     * fills the smallest cap, and must give way to the error, whatever the length.
     */
    @Test
    public void fallbackNeverDropsValidationErrorsForLinks() throws Exception {
        String reason = " does not follow HGNC fusion nomenclature. Use :: to separate fusion gene partners, as HGNC gene symbols may contain hyphens.";
        int omitted = 0;
        for (int length = 1000; length <= 3500; length += 10) {
            String name = repeat('A', length) + "-B-C Fusion";
            ObjectNode body = mapper.createObjectNode();
            body.putObject("query").put("hugoSymbol", "BRAF").put("entrezGeneId", 673).put("alteration", name).put("referenceGenome", "GRCh37");
            body.put("geneExist", true).put("variantExist", false).put("oncogenic", "Unknown").put("dataVersion", "v4.25");
            body.putArray("errors").addObject().put("type", "AMBIGUOUS_FUSION_SEPARATOR").put("message", name + reason);
            body.putArray("treatments");
            Map<String, String> links = new LinkedHashMap<>();
            links.put("gene", "https://www.oncokb.org/gene/BRAF/somatic");
            links.put("alteration", "https://www.oncokb.org/gene/BRAF/somatic/" + repeat('A', length) + "-B-C%20Fusion");
            for (ObjectNode payload : Arrays.asList(McpCompaction.compactAnnotation(body, 5), McpCompaction.fullAnnotation(body))) {
                ObjectNode cut = McpResultCap.apply(mapper, McpProvenance.apply(McpProvenance.withLinks(payload, links), "v4.25"),
                    McpResultCap.MIN_PAYLOAD_BYTES, McpCompaction::reconcile);
                assertTrue(McpResultCap.size(mapper, cut) <= McpResultCap.MIN_PAYLOAD_BYTES);
                assertEquals(length + " A", "AMBIGUOUS_FUSION_SEPARATOR", cut.at("/errors/0/type").asText());
                assertTrue(length + " A: " + cut.at("/errors/0/message"), cut.at("/errors/0/message").asText().endsWith(reason));
                assertEquals("https://www.oncokb.org/gene/BRAF/somatic", cut.at("/provenance/oncokbLinks/gene").asText());
                omitted += cut.has("query") ? 0 : 1;
            }
        }
        assertTrue("the fallback was reached", omitted > 0);
    }

    @Test
    public void stringCutsKeepCodePointsWhole() throws Exception {
        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            emoji.appendCodePoint(0x1F9EC);
        }
        ObjectNode payload = mapper.createObjectNode().put("text", emoji.toString());
        McpProvenance.apply(payload, "v1");
        ObjectNode cut = McpResultCap.apply(mapper, payload, 6000);
        assertTrue(McpResultCap.size(mapper, cut) <= 6000);
        String text = cut.get("text").asText();
        assertTrue(text.endsWith(McpResultCap.STRING_MARKER));
        String kept = text.substring(0, text.length() - McpResultCap.STRING_MARKER.length());
        assertEquals("no split surrogate pair", 0, kept.length() % 2);
        assertEquals(kept.length() / 2, kept.codePointCount(0, kept.length()));
        assertEquals(kept.length(), cut.at("/truncation/cuts/~1text/returnedChars").asInt());
    }

    @Test
    public void textHelpersBoundEscapeAndKeepCodePoints() {
        assertEquals("BRAF", McpText.echo("BRAF"));
        assertEquals("a?b?c", McpText.echo("a\nb\u202Ec"));
        String echoed = McpText.echo(repeat('x', 500));
        assertEquals(McpText.MAX_ECHO_CODE_POINTS + McpText.ELLIPSIS.length(), echoed.length());
        String pair = new String(Character.toChars(0x1F9EC));
        assertEquals("a", McpText.prefix("a" + pair, 2));
        assertEquals("a" + pair, McpText.prefix("a" + pair, 3));
        String truncated = McpText.truncateUtf8(pair + pair + pair, 9, "~");
        assertEquals(pair + pair + "~", truncated);
        assertEquals("short", McpText.truncateUtf8("short", 100, "~"));
    }

    @Test
    public void compactGermlineAnnotation() throws Exception {
        ObjectNode body = (ObjectNode) mapper.readTree("{\"query\":{\"hugoSymbol\":\"BRCA1\",\"alteration\":\"E1250*\"},"
            + "\"geneExist\":true,\"pathogenic\":\"Pathogenic\",\"penetrance\":\"High\","
            + "\"genomicIndicators\":[{\"name\":\"Germline Heterozygous\",\"description\":\"x\"},{\"name\":\"Biallelic\"}],"
            + "\"treatments\":[],\"dataVersion\":\"v9.9\"}");
        ObjectNode compact = McpCompaction.compactAnnotation(body, 5);
        assertEquals("Pathogenic", compact.get("pathogenic").asText());
        assertEquals("High", compact.get("penetrance").asText());
        assertEquals("[\"Germline Heterozygous\",\"Biallelic\"]", compact.get("genomicIndicators").toString());
        assertEquals(0, compact.get("treatmentsTotal").asInt());
        assertFalse(compact.get("treatmentsTruncated").asBoolean());
    }

    @Test
    public void fullAnnotationIsTheRestBodyMarkedFull() {
        ObjectNode body = somaticBody();
        ObjectNode full = McpCompaction.fullAnnotation(body);
        assertEquals("full", full.get("detail").asText());
        full.remove("detail");
        assertEquals(body, full);
    }

    @Test
    public void detailAndTreatmentLimitArguments() throws Exception {
        assertEquals("compact", McpCompaction.detail(null));
        assertEquals("compact", McpCompaction.detail(" "));
        assertEquals("full", McpCompaction.detail("FULL"));
        expectToolError(() -> McpCompaction.detail("everything"), "Invalid value 'everything' for argument 'detail'");
        assertEquals(McpCompaction.DEFAULT_TREATMENT_LIMIT, McpCompaction.boundedTreatmentLimit(null));
        assertEquals(0, McpCompaction.boundedTreatmentLimit(0));
        assertEquals(50, McpCompaction.boundedTreatmentLimit(50));
        expectToolError(() -> McpCompaction.boundedTreatmentLimit(51), "treatmentLimit");
        expectToolError(() -> McpCompaction.boundedTreatmentLimit(-1), "treatmentLimit");
    }

    @Test
    public void realBrafV600eRestBodyCompactsAndFitsTheCap() throws Exception {
        File fixture = new File("../api_test/golang/expected_responses/protein_change/BRAF_V600E.json");
        Assume.assumeTrue("api_test fixture not found from " + new File(".").getAbsolutePath(), fixture.isFile());
        JsonNode rest = mapper.readTree(fixture);
        int restBytes = mapper.writeValueAsBytes(rest).length;

        ObjectNode compact = McpProvenance.apply(McpCompaction.compactAnnotation(rest, McpCompaction.DEFAULT_TREATMENT_LIMIT), null);
        int compactBytes = mapper.writeValueAsBytes(compact).length;
        System.out.println("BRAF V600E REST body " + restBytes + " bytes, compact MCP result " + compactBytes + " bytes");
        assertTrue(compactBytes + " vs " + restBytes, compactBytes * 5 < restBytes);
        assertEquals(rest.get("treatments").size(), compact.get("treatmentsTotal").asInt());
        assertEquals(McpCompaction.DEFAULT_TREATMENT_LIMIT, compact.get("treatments").size());
        assertEquals("LEVEL_1", compact.at("/treatments/0/level").asText());
        assertFalse(compact.at("/treatments/0/drugs").asText().isEmpty());
        assertFalse(compact.at("/treatments/0/cancerType").asText().isEmpty());
        assertEquals(rest.get("vus"), compact.get("vus"));
        assertEquals(rest.get("hotspot"), compact.get("hotspot"));
        assertEquals(rest.at("/mutationEffect/knownEffect").asText(), compact.get("mutationEffect").asText());

        ObjectNode full = McpProvenance.apply(McpCompaction.fullAnnotation(rest), null);
        ObjectNode capped = McpResultCap.apply(mapper, full.deepCopy(), McpSettings.DEFAULT_MAX_RESULT_BYTES);
        assertTrue(mapper.writeValueAsBytes(capped).length <= McpSettings.DEFAULT_MAX_RESULT_BYTES);
        if (mapper.writeValueAsBytes(full).length > McpSettings.DEFAULT_MAX_RESULT_BYTES) {
            assertTrue(capped.at("/truncation/truncated").asBoolean());
            System.out.println("BRAF V600E detail=full cut: " + capped.at("/truncation/cuts"));
        }
    }

    // ---- gene list paging and filtering ----

    @Test
    public void pagingBoundaries() throws Exception {
        JsonNode genes = genes(5);
        ObjectNode page = page(genes, null, null, 2, 0);
        assertPage(page, 5, 0, 2, 2, true, "G0,G1");
        assertEquals(2, page.get("nextOffset").asInt());

        page = page(genes, null, null, 2, 2);
        assertPage(page, 5, 2, 2, 2, true, "G2,G3");
        assertEquals(4, page.get("nextOffset").asInt());

        page = page(genes, null, null, 2, 4);
        assertPage(page, 5, 4, 2, 1, false, "G4");
        assertNull(page.get("nextOffset"));

        // A page that ends exactly at the last gene has no next page.
        assertPage(page(genes, null, null, 2, 3), 5, 3, 2, 2, false, "G3,G4");
        assertPage(page(genes, null, null, 5, 0), 5, 0, 5, 5, false, "G0,G1,G2,G3,G4");
        // Offsets at or past the end return nothing and no next page.
        assertPage(page(genes, null, null, 2, 5), 5, 5, 2, 0, false, "");
        assertPage(page(genes, null, null, 2, 50), 5, 50, 2, 0, false, "");
        assertPage(page(mapper.createArrayNode(), null, null, null, null), 0, 0, McpCompaction.DEFAULT_PAGE_LIMIT, 0, false, "");
    }

    @Test
    public void pagingDefaultsAndLimits() throws Exception {
        ObjectNode page = page(genes(McpCompaction.DEFAULT_PAGE_LIMIT + 1), null, null, null, null);
        assertEquals(McpCompaction.DEFAULT_PAGE_LIMIT, page.get("returned").asInt());
        assertTrue(page.get("hasMore").asBoolean());
        assertPage(page(genes(3), null, null, McpCompaction.MAX_PAGE_LIMIT, null), 3, 0, McpCompaction.MAX_PAGE_LIMIT, 3, false, "G0,G1,G2");
        expectToolError(() -> new McpCompaction.GenePage(null, null, 0, 0, false), "Argument 'limit' must be between 1 and 500.");
        expectToolError(() -> new McpCompaction.GenePage(null, null, McpCompaction.MAX_PAGE_LIMIT + 1, 0, false), "limit");
        expectToolError(() -> new McpCompaction.GenePage(null, null, 10, -1, false), "Argument 'offset' must not be negative.");
    }

    @Test
    public void filtersBySymbolAliasAndGeneType() throws Exception {
        ArrayNode genes = mapper.createArrayNode();
        genes.add(gene("BRAF", "ONCOGENE", "BRAF1"));
        genes.add(gene("TP53", "TSG", "P53"));
        genes.add(gene("NOTCH1", "ONCOGENE_AND_TSG"));
        genes.add(gene("KRAS", "ONCOGENE"));

        ObjectNode page = page(genes, Arrays.asList("braf", " p53 ", ""), null, null, null);
        assertPage(page, 2, 0, McpCompaction.DEFAULT_PAGE_LIMIT, 2, false, "BRAF,TP53");
        assertEquals(4, page.get("totalUnfiltered").asInt());

        assertPage(page(genes, null, Arrays.asList("ONCOGENE", "ONCOGENE_AND_TSG"), null, null), 3, 0, McpCompaction.DEFAULT_PAGE_LIMIT, 3, false, "BRAF,NOTCH1,KRAS");
        assertPage(page(genes, Collections.singletonList("KRAS"), Collections.singletonList("TSG"), null, null), 0, 0, McpCompaction.DEFAULT_PAGE_LIMIT, 0, false, "");
        // Filtering happens before paging, so totals and offsets are over the filtered list.
        assertPage(page(genes, null, Collections.singletonList("ONCOGENE"), 1, 1), 2, 1, 1, 1, false, "KRAS");
    }

    @Test
    public void evidenceIsDroppedUnlessRequestedAndLinksFollowTheRule() throws Exception {
        ArrayNode genes = mapper.createArrayNode();
        genes.add(gene("BRAF", "ONCOGENE").put("summary", "s").put("background", "b").put("oncokbAnnotated", true));
        genes.add(gene("XYZ1", "NEITHER").put("summary", "s").put("oncokbAnnotated", false));
        McpCompaction.GeneLinkRule annotatedOnly = gene -> gene.path("oncokbAnnotated").asBoolean(false);

        ObjectNode page = McpCompaction.pageGenes(genes, new McpCompaction.GenePage(null, null, null, null, false), annotatedOnly);
        assertFalse(page.get("evidenceIncluded").asBoolean());
        assertNull(page.at("/genes/0").get("summary"));
        assertNull(page.at("/genes/0").get("background"));
        assertEquals("https://www.oncokb.org/gene/BRAF", page.at("/genes/0/genePage").asText());
        assertNull(page.at("/genes/1").get("genePage"));
        assertEquals("the input is not changed", "s", genes.get(0).get("summary").asText());

        page = McpCompaction.pageGenes(genes, new McpCompaction.GenePage(null, null, null, null, true), gene -> true);
        assertTrue(page.get("evidenceIncluded").asBoolean());
        assertEquals("s", page.at("/genes/0/summary").asText());
        assertEquals("b", page.at("/genes/0/background").asText());
        assertEquals("https://www.oncokb.org/gene/XYZ1", page.at("/genes/1/genePage").asText());
    }

    @Test
    public void argumentsReadStringLists() throws Exception {
        McpArguments args = new McpArguments(mapper.readTree("{\"a\":[\"BRAF\",\" KRAS \",\"\"],\"b\":\"BRAF, KRAS,,\",\"c\":null}"),
            new java.util.HashSet<>(Arrays.asList("a", "b", "c", "d")));
        assertEquals(Arrays.asList("BRAF", "KRAS"), args.stringList("a"));
        assertEquals(Arrays.asList("BRAF", "KRAS"), args.stringList("b"));
        assertNull(args.stringList("c"));
        assertNull(args.stringList("d"));
        McpArguments nested = new McpArguments(mapper.readTree("{\"a\":[[\"BRAF\"]]}"), Collections.singleton("a"));
        expectToolError(() -> nested.stringList("a"), "must be an array of strings; element 0 is an array");
        McpArguments mixed = new McpArguments(mapper.readTree("{\"a\":[\"BRAF\",true,123,null]}"), Collections.singleton("a"));
        expectToolError(() -> mixed.stringList("a"), "element 1 is a boolean");
        McpArguments numbers = new McpArguments(mapper.readTree("{\"a\":[123]}"), Collections.singleton("a"));
        expectToolError(() -> numbers.stringList("a"), "element 0 is a number");
        McpArguments nulls = new McpArguments(mapper.readTree("{\"a\":[null]}"), Collections.singleton("a"));
        expectToolError(() -> nulls.stringList("a"), "element 0 is null");
        McpArguments scalar = new McpArguments(mapper.readTree("{\"a\":123}"), Collections.singleton("a"));
        expectToolError(() -> scalar.stringList("a"), "not a number");
    }

    // ---- provenance ----

    @Test
    public void provenanceHasVersionLinksCitationAndDisclaimerAndGoesLast() throws Exception {
        Map<String, String> links = new LinkedHashMap<>();
        links.put("gene", "https://www.oncokb.org/gene/BRAF/somatic");
        ObjectNode payload = McpProvenance.withLinks(mapper.createObjectNode().put("dataVersion", "v9.9"), links);
        payload.put("after", 1);
        McpProvenance.apply(payload, "v0.0");

        JsonNode provenance = payload.get("provenance");
        assertEquals("v9.9", provenance.get("dataVersion").asText());
        assertEquals("https://www.oncokb.org/gene/BRAF/somatic", provenance.at("/oncokbLinks/gene").asText());
        assertTrue(provenance.get("citation").asText().contains("OncoKB: A Precision Oncology Knowledge Base"));
        assertEquals("For research use only, not for clinical decision-making.", provenance.get("disclaimer").asText());
        List<String> fields = new ArrayList<>();
        payload.fieldNames().forEachRemaining(fields::add);
        assertEquals(Arrays.asList("dataVersion", "after", "provenance"), fields);
    }

    @Test
    public void provenanceDataVersionPrecedence() {
        ObjectNode explicit = mapper.createObjectNode().put("dataVersion", "v1");
        explicit.putObject("provenance").put("dataVersion", "v-requested");
        assertEquals("v-requested", McpProvenance.apply(explicit, "v-loaded").at("/provenance/dataVersion").asText());
        assertEquals("v1", McpProvenance.apply(mapper.createObjectNode().put("dataVersion", "v1"), "v-loaded").at("/provenance/dataVersion").asText());
        assertEquals("v-loaded", McpProvenance.apply(mapper.createObjectNode(), "v-loaded").at("/provenance/dataVersion").asText());
        ObjectNode unknown = McpProvenance.apply(mapper.createObjectNode().put("dataVersion", " "), null);
        assertEquals("unknown", unknown.at("/provenance/dataVersion").asText());
        assertTrue("empty links are left out", unknown.at("/provenance/oncokbLinks").isMissingNode());
    }

    // ---- result size cap ----

    @Test
    public void payloadUnderTheCapIsUntouched() throws Exception {
        ObjectNode payload = McpCompaction.compactAnnotation(somaticBody(), 5);
        // Pad past the minimum cap so the cap can be exactly the payload size.
        payload.put("geneSummary", repeat('p', McpResultCap.MIN_PAYLOAD_BYTES));
        McpProvenance.apply(payload, null);
        ObjectNode copy = payload.deepCopy();
        int size = McpResultCap.size(mapper, payload);
        assertEquals(copy, McpResultCap.apply(mapper, payload, size));
        assertNull(payload.get("truncation"));
    }

    @Test
    public void oversizedPayloadIsCutFromTheEndAndSaysSo() throws Exception {
        ObjectNode payload = McpProvenance.apply(McpCompaction.fullAnnotation(bigBody(200)), null);
        int original = McpResultCap.size(mapper, payload);
        int cap = 8 * 1024;
        assertTrue(original > cap);

        ObjectNode cut = McpResultCap.apply(mapper, payload.deepCopy(), cap);
        assertTrue(McpResultCap.size(mapper, cut) <= cap);
        JsonNode note = cut.get("truncation");
        assertTrue(note.get("truncated").asBoolean());
        assertEquals(cap, note.get("maxBytes").asInt());
        assertEquals(original, note.get("originalBytes").asInt());
        JsonNode treatmentsCut = note.at("/cuts/~1treatments");
        assertEquals(200, treatmentsCut.get("originalCount").asInt());
        int kept = treatmentsCut.get("returnedCount").asInt();
        assertEquals(kept, cut.get("treatments").size());
        assertTrue(kept > 0 && kept < 200);
        // The first treatments are kept, in order.
        for (int i = 0; i < kept; i++) {
            assertEquals("Drug " + i, cut.at("/treatments/" + i + "/drugs/0/drugName").asText());
        }
        // Everything else, and the provenance, is intact and still last.
        assertEquals("Oncogenic", cut.get("oncogenic").asText());
        assertEquals(payload.get("provenance"), cut.get("provenance"));
        List<String> fields = new ArrayList<>();
        cut.fieldNames().forEachRemaining(fields::add);
        assertEquals("provenance", fields.get(fields.size() - 1));
        assertEquals("truncation", fields.get(fields.size() - 2));
        // Deterministic.
        assertEquals(cut, McpResultCap.apply(mapper, payload.deepCopy(), cap));
    }

    @Test
    public void longStringsAreCutWhenNoArrayIsLeft() throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("geneSummary", repeat('a', 8000));
        payload.put("short", "kept");
        McpProvenance.apply(payload, "v1");
        ObjectNode cut = McpResultCap.apply(mapper, payload, 4000);
        assertTrue(McpResultCap.size(mapper, cut) <= 4000);
        String summary = cut.get("geneSummary").asText();
        assertTrue(summary.endsWith(McpResultCap.STRING_MARKER));
        JsonNode record = cut.at("/truncation/cuts/~1geneSummary");
        assertEquals(8000, record.get("originalChars").asInt());
        assertEquals(summary.length() - McpResultCap.STRING_MARKER.length(), record.get("returnedChars").asInt());
        assertEquals("kept", cut.get("short").asText());
    }

    @Test
    public void payloadThatCannotBeCutIsReplacedByTheNote() throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        for (int i = 0; i < 600; i++) {
            payload.put("field" + i, i);
        }
        McpProvenance.apply(payload, "v1");
        ObjectNode cut = McpResultCap.apply(mapper, payload, McpResultCap.MIN_PAYLOAD_BYTES);
        assertTrue(McpResultCap.size(mapper, cut) <= McpResultCap.MIN_PAYLOAD_BYTES);
        assertTrue(cut.at("/truncation/truncated").asBoolean());
        assertTrue(cut.at("/truncation/message").asText().contains("omitted"));
        assertEquals("v1", cut.at("/provenance/dataVersion").asText());
        assertEquals(2, cut.size());
    }

    // ---- fixtures and helpers ----

    private ObjectNode somaticBody() {
        ObjectNode body = mapper.createObjectNode();
        ObjectNode query = body.putObject("query");
        query.put("hugoSymbol", "BRAF").put("entrezGeneId", 673).put("alteration", "V600E").put("alterationType", "MUTATION")
            .put("tumorType", "Melanoma").put("referenceGenome", "GRCh37").put("consequence", "").putNull("svType")
            .put("hgvs", "7:g.140453136A>T");
        body.put("geneExist", true).put("variantExist", true).put("alleleExist", true).put("oncogenic", "Oncogenic");
        body.putObject("mutationEffect").put("knownEffect", "Gain-of-function").put("description", "long text").putObject("citations");
        body.put("highestSensitiveLevel", "LEVEL_1").put("highestResistanceLevel", "LEVEL_R1")
            .put("highestDiagnosticImplicationLevel", "LEVEL_Dx2").put("highestPrognosticImplicationLevel", "LEVEL_Px1")
            .put("highestFdaLevel", "LEVEL_Fda2").put("vus", false).put("hotspot", true);
        body.put("geneSummary", "BRAF is a kinase.").put("variantSummary", "The BRAF V600E mutation is known to be oncogenic.").put("tumorTypeSummary", "");
        body.putArray("diagnosticImplications").addObject().put("levelOfEvidence", "LEVEL_Dx2");
        body.putArray("prognosticImplications");
        ArrayNode treatments = body.putArray("treatments");
        // REST order deliberately differs from level order.
        treatments.add(treatment("LEVEL_3A", null, "Melanoma", "Drug 3A"));
        treatments.add(treatment("LEVEL_1", "LEVEL_Fda2", "Melanoma", "Dabrafenib", "Trametinib"));
        treatments.add(treatment("LEVEL_R2", null, "Melanoma", "Drug R2"));
        treatments.add(treatment("LEVEL_4", null, "Melanoma", "Drug 4"));
        treatments.add(treatment("UNKNOWN_LEVEL", null, "Melanoma", "Drug ?"));
        treatments.add(treatment("LEVEL_1", null, "Melanoma", "Vemurafenib", "Cobimetinib"));
        treatments.add(treatment("LEVEL_3B", null, "Melanoma", "Drug 3B"));
        treatments.add(treatment("LEVEL_2", null, "Melanoma", "Drug 2"));
        treatments.add(treatment("LEVEL_R1", null, null, "Drug R1"));
        body.put("dataVersion", "v9.9").put("lastUpdate", "01/01/2026");
        return body;
    }

    private ObjectNode bigBody(int treatmentCount) {
        ObjectNode body = somaticBody();
        ArrayNode treatments = body.putArray("treatments");
        for (int i = 0; i < treatmentCount; i++) {
            ObjectNode treatment = treatment("LEVEL_1", null, "Melanoma", "Drug " + i);
            treatment.put("description", repeat('d', 100));
            treatments.add(treatment);
        }
        return body;
    }

    private ObjectNode treatment(String level, String fdaLevel, String subtype, String... drugs) {
        ObjectNode treatment = mapper.createObjectNode();
        treatment.putArray("alterations").add("V600E");
        ArrayNode drugList = treatment.putArray("drugs");
        for (String drug : drugs) {
            drugList.addObject().put("drugName", drug).put("ncitCode", "C000");
        }
        treatment.put("level", level);
        if (fdaLevel != null) {
            treatment.put("fdaLevel", fdaLevel);
        } else {
            treatment.putNull("fdaLevel");
        }
        ObjectNode cancerType = treatment.putObject("levelAssociatedCancerType");
        // The REST shape (apiModels.TumorType): name is the subtype, mainType an object.
        cancerType.put("code", "MEL").put("name", subtype);
        cancerType.putObject("mainType").put("name", subtype == null ? "All Solid Tumors" : "Melanoma");
        treatment.putArray("pmids").add("123");
        treatment.put("description", "evidence text");
        return treatment;
    }

    private ArrayNode genes(int count) {
        ArrayNode genes = mapper.createArrayNode();
        for (int i = 0; i < count; i++) {
            genes.add(gene("G" + i, "ONCOGENE"));
        }
        return genes;
    }

    private ObjectNode gene(String symbol, String geneType, String... aliases) {
        ObjectNode gene = mapper.createObjectNode().put("hugoSymbol", symbol).put("geneType", geneType);
        ArrayNode aliasList = gene.putArray("geneAliases");
        for (String alias : aliases) {
            aliasList.add(alias);
        }
        return gene;
    }

    private static ObjectNode page(JsonNode genes, List<String> symbols, List<String> geneTypes, Integer limit, Integer offset) throws McpToolException {
        return McpCompaction.pageGenes(genes, new McpCompaction.GenePage(symbols, geneTypes, limit, offset, false), gene -> true);
    }

    private static void assertPage(ObjectNode page, int total, int offset, int limit, int returned, boolean hasMore, String symbols) {
        assertEquals("total", total, page.get("total").asInt());
        assertEquals("offset", offset, page.get("offset").asInt());
        assertEquals("limit", limit, page.get("limit").asInt());
        assertEquals("returned", returned, page.get("returned").asInt());
        assertEquals("hasMore", hasMore, page.get("hasMore").asBoolean());
        List<String> names = new ArrayList<>();
        for (JsonNode gene : page.get("genes")) {
            names.add(gene.get("hugoSymbol").asText());
        }
        assertEquals(symbols, String.join(",", names));
    }

    private interface ToolCall {
        Object run() throws McpToolException;
    }

    private static void expectToolError(ToolCall call, String messagePart) {
        try {
            call.run();
            fail("expected a tool error containing: " + messagePart);
        } catch (McpToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(messagePart));
        }
    }

    private static String repeat(char c, int n) {
        char[] chars = new char[n];
        Arrays.fill(chars, c);
        return new String(chars);
    }
}
