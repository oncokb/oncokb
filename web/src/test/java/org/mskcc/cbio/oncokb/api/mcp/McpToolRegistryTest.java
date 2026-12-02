package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Before;
import org.junit.Test;
import org.mskcc.cbio.oncokb.apiModels.CuratedGene;
import org.mskcc.cbio.oncokb.model.CancerGene;
import org.mskcc.cbio.oncokb.model.Drug;
import org.mskcc.cbio.oncokb.model.GeneType;
import org.mskcc.cbio.oncokb.model.IndicatorQueryTreatment;
import org.mskcc.cbio.oncokb.model.LevelOfEvidence;
import org.mskcc.cbio.oncokb.model.Query;
import org.mskcc.cbio.oncokb.model.SomaticIndicatorQueryResp;
import org.mskcc.cbio.oncokb.apiModels.TumorType;
import org.mskcc.cbio.oncokb.service.CancerGeneService;
import org.mskcc.cbio.oncokb.service.SomaticAnnotationService;
import org.springframework.http.HttpStatus;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Runs the real tool registry through the MCP endpoint with stub services, so the tool schemas and
 * the MCP-layer shaping of annotation and gene list results are covered without a database.
 */
public class McpToolRegistryTest {
    private static final String[] ANNOTATION_TOOLS = {
        "annotate_mutations_byProteinChange", "annotate_mutations_byGenomicChange", "annotate_mutations_byHGVSg",
        "annotate_mutations_byHGVSc", "annotate_copyNumberAlterations", "annotate_structuralVariants",
        "annotate_germline_mutations_byGenomicChange", "annotate_germline_mutations_byHGVSg", "annotate_germline_mutations_byHGVSc",
    };
    private final ObjectMapper mapper = new ObjectMapper();
    private MockMvc mvc;
    private StubCancerGeneService cancerGenes;

    @Before
    public void setUp() {
        McpToolRegistry tools = new McpToolRegistry() {
            @Override
            String currentDataVersion() {
                return "v-loaded";
            }
        };
        tools.somaticAnnotationService = new StubSomaticService();
        cancerGenes = new StubCancerGeneService();
        tools.cancerGeneService = cancerGenes;
        tools.registerTools();
        McpController controller = new McpController();
        controller.toolRegistry = tools;
        controller.resourceRegistry = new McpResourceRegistry();
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    public void annotationToolSchemasDocumentDetailAndTreatmentLimit() throws Exception {
        JsonNode tools = rpc("tools/list", null).at("/result/tools");
        int annotationTools = 0;
        for (JsonNode tool : tools) {
            String name = tool.get("name").asText();
            JsonNode properties = tool.at("/inputSchema/properties");
            if (name.startsWith("annotate_")) {
                annotationTools++;
                assertEquals(name, "compact", properties.at("/detail/default").asText());
                assertEquals(name, "[\"compact\",\"full\"]", properties.at("/detail/enum").toString());
                assertEquals(name, McpCompaction.DEFAULT_TREATMENT_LIMIT, properties.at("/treatmentLimit/default").asInt());
                assertEquals(name, McpCompaction.MAX_TREATMENT_LIMIT, properties.at("/treatmentLimit/maximum").asInt());
                String description = tool.get("description").asText();
                assertTrue(name, description.contains("compact summary"));
                assertTrue(name, description.contains("detail=\"full\""));
                assertTrue(name, description.contains("provenance"));
            }
        }
        assertEquals(ANNOTATION_TOOLS.length, annotationTools);
    }

    @Test
    public void geneListToolSchemasDocumentFiltersAndPaging() throws Exception {
        JsonNode tools = rpc("tools/list", null).at("/result/tools");
        for (JsonNode tool : tools) {
            String name = tool.get("name").asText();
            if (!name.equals("utils_cancerGeneList") && !name.equals("utils_allCuratedGenes")) {
                continue;
            }
            JsonNode properties = tool.at("/inputSchema/properties");
            assertEquals(name, McpCompaction.DEFAULT_PAGE_LIMIT, properties.at("/limit/default").asInt());
            assertEquals(name, McpCompaction.MAX_PAGE_LIMIT, properties.at("/limit/maximum").asInt());
            assertEquals(name, 0, properties.at("/offset/default").asInt());
            assertEquals(name, "array", properties.at("/hugoSymbols/type").asText());
            assertEquals(name, "ONCOGENE", properties.at("/geneTypes/items/enum/1").asText());
            assertTrue(name, tool.get("description").asText().contains("paged"));
            if (name.equals("utils_allCuratedGenes")) {
                assertFalse("evidence is off by default for MCP", properties.at("/includeEvidence/default").asBoolean());
                assertTrue("curated genes have no aliases", properties.at("/hugoSymbols/description").asText().contains("official HUGO symbol only"));
            } else {
                assertTrue(properties.at("/hugoSymbols/description").asText().contains("geneAliases"));
            }
        }
    }

    @Test
    public void annotationIsCompactByDefault() throws Exception {
        JsonNode result = call("annotate_mutations_byProteinChange", "{\"hugoSymbol\":\"BRAF\",\"alteration\":\"V600E\",\"treatmentLimit\":2}");
        JsonNode structured = result.get("structuredContent");
        assertEquals("compact", structured.get("detail").asText());
        assertEquals("BRAF", structured.at("/query/hugoSymbol").asText());
        assertEquals("V600E", structured.at("/query/alteration").asText());
        assertEquals("Oncogenic", structured.get("oncogenic").asText());
        assertEquals(2, structured.get("treatments").size());
        assertEquals("LEVEL_1", structured.at("/treatments/0/level").asText());
        assertEquals("Dabrafenib + Trametinib", structured.at("/treatments/0/drugs").asText());
        assertEquals("Melanoma", structured.at("/treatments/0/cancerType").asText());
        assertEquals(3, structured.get("treatmentsTotal").asInt());
        assertTrue(structured.get("treatmentsTruncated").asBoolean());
        assertEquals("v9.9", structured.at("/provenance/dataVersion").asText());
        assertTrue(structured.at("/provenance/disclaimer").asText().startsWith("For research use only"));
        String text = result.at("/content/0/text").asText();
        assertTrue(text, text.contains("3 therapeutic evidence rows (3 sensitivity, 0 resistance), 2 returned"));
        assertEquals("sensitivity", structured.at("/treatments/0/evidence").asText());
    }

    @Test
    public void annotationFullDetailIsTheRestBody() throws Exception {
        JsonNode structured = call("annotate_mutations_byProteinChange", "{\"hugoSymbol\":\"BRAF\",\"alteration\":\"V600E\",\"detail\":\"full\"}").get("structuredContent");
        assertEquals("full", structured.get("detail").asText());
        assertEquals(3, structured.get("treatments").size());
        assertEquals("Melanoma", structured.at("/treatments/0/levelAssociatedCancerType/name").asText());
        assertTrue(structured.get("treatmentsTotal") == null);
    }

    @Test
    public void invalidShapingArgumentsAreToolErrorsBeforeTheServiceRuns() throws Exception {
        JsonNode result = call("annotate_mutations_byProteinChange", "{\"hugoSymbol\":\"BRAF\",\"detail\":\"all\"}");
        assertTrue(result.get("isError").asBoolean());
        assertTrue(result.at("/content/0/text").asText().contains("detail"));
        result = call("utils_cancerGeneList", "{\"limit\":1000}");
        assertTrue(result.get("isError").asBoolean());
        result = call("utils_cancerGeneList", "{\"hugoSymbols\":[true,123,null]}");
        assertTrue(result.get("isError").asBoolean());
        assertEquals("Argument 'hugoSymbols' must be an array of strings; element 0 is a boolean.", result.at("/content/0/text").asText());
        assertEquals("v-loaded", result.at("/structuredContent/provenance/dataVersion").asText());
        assertEquals(0, cancerGenes.calls);
    }

    @Test
    public void cancerGeneListIsFilteredAndPaged() throws Exception {
        JsonNode structured = call("utils_cancerGeneList", "{\"geneTypes\":[\"ONCOGENE\"],\"limit\":1}").get("structuredContent");
        assertEquals(2, structured.get("total").asInt());
        assertEquals(3, structured.get("totalUnfiltered").asInt());
        assertEquals(1, structured.get("returned").asInt());
        assertTrue(structured.get("hasMore").asBoolean());
        assertEquals(1, structured.get("nextOffset").asInt());
        assertEquals("BRAF", structured.at("/genes/0/hugoSymbol").asText());
        assertEquals("https://www.oncokb.org/gene/BRAF", structured.at("/genes/0/genePage").asText());
        assertEquals("v-loaded", structured.at("/provenance/dataVersion").asText());
        assertEquals(McpToolRegistry.CANCER_GENES_PAGE, structured.at("/provenance/oncokbLinks/cancerGeneList").asText());

        structured = call("utils_cancerGeneList", "{\"geneTypes\":\"ONCOGENE\",\"offset\":1,\"version\":\"v4.0\"}").get("structuredContent");
        assertEquals("KRAS", structured.at("/genes/0/hugoSymbol").asText());
        assertNull("not OncoKB-annotated, so no gene page", structured.at("/genes/0").get("genePage"));
        assertFalse(structured.get("hasMore").asBoolean());
        assertEquals("the requested data version", "v4.0", structured.at("/provenance/dataVersion").asText());
        assertEquals("v4.0", cancerGenes.lastVersion);
    }

    /**
     * The gene-list tools only pass data release names on to the service (and so to GitHub):
     * path separators, dot segments, percent-encoding and anything else are tool errors that echo
     * only a sanitized, truncated value, and the service is never called.
     */
    @Test
    public void geneListVersionMustBeAReleaseName() throws Exception {
        List<String> invalid = Arrays.asList("../RELEASE", "..", ".", "v4.25/..", "v4.25/../v4.24", "/v4.25", "v4.25/",
            "v4.25%2F..", "%2e%2e", "v4..25", "v4.", ".4", "v4.25 ", " v4.25", "v4.25\n", "V4.25", "vv4.25", "v4.25_patch",
            "v4.25_patch_", "v4.25_PATCH_1", "v4.25-beta", "latest", "v\u0663.1", "v1.2.3.4.5", "v1234.1", "v4.25\u0000",
            "\u202ev4.25", "v4.25;rm", "v4.25?x=1", "v4.25#x", "v4.25\\..");
        for (String tool : Arrays.asList("utils_cancerGeneList", "utils_allCuratedGenes")) {
            for (String version : invalid) {
                cancerGenes.calls = 0;
                JsonNode result = call(tool, versionArgument(version));
                String label = tool + " " + version;
                assertTrue(label, result.get("isError").asBoolean());
                assertEquals(label, 0, cancerGenes.calls);
                String text = result.at("/content/0/text").asText();
                assertTrue(label + " " + text, text.startsWith("Invalid version '"));
                assertFalse(label + " " + text, text.contains("\n") || text.contains("\u0000") || text.contains("\u202e"));
            }
            JsonNode longValue = call(tool, versionArgument(repeat('9', 500)));
            assertTrue(longValue.get("isError").asBoolean());
            assertTrue(longValue.at("/content/0/text").asText().length() < 300);
        }
    }

    @Test
    public void geneListVersionAcceptsReleaseNamesAndOnlyOmissionMeansLatest() throws Exception {
        for (String tool : Arrays.asList("utils_cancerGeneList", "utils_allCuratedGenes")) {
            for (String version : Arrays.asList("v4.25", "4.25", "v1.9_patch_1", "v4.30_patch_1", "v7.8", "v1.10_patch_1", "v3.0")) {
                JsonNode result = call(tool, versionArgument(version));
                assertFalse(tool + " " + version, result.has("isError") && result.get("isError").asBoolean());
                assertEquals(tool + " " + version, version, cancerGenes.lastVersion);
            }
            cancerGenes.lastVersion = "unset";
            JsonNode omitted = call(tool, "{}");
            assertFalse(omitted.has("isError") && omitted.get("isError").asBoolean());
            assertNull(cancerGenes.lastVersion);
        }
    }

    /** A supplied version must be a JSON string that fully matches: empty, blank and non-strings are errors. */
    @Test
    public void geneListVersionRejectsEmptyBlankAndNonStrings() throws Exception {
        for (String tool : Arrays.asList("utils_cancerGeneList", "utils_allCuratedGenes")) {
            for (String blank : Arrays.asList("", " ", "   ", "\t")) {
                cancerGenes.calls = 0;
                JsonNode result = call(tool, versionArgument(blank));
                assertTrue(tool + " '" + blank + "'", result.get("isError").asBoolean());
                assertTrue(result.at("/content/0/text").asText().startsWith("Invalid version '"));
                assertEquals(0, cancerGenes.calls);
            }
            for (String json : Arrays.asList("4.25", "4", "425e-2", "true", "null", "[\"v4.25\"]", "{\"v\":\"v4.25\"}")) {
                cancerGenes.calls = 0;
                JsonNode result = call(tool, "{\"version\":" + json + "}");
                String label = tool + " " + json;
                assertTrue(label, result.get("isError").asBoolean());
                assertTrue(label + " " + result.at("/content/0/text").asText(),
                    result.at("/content/0/text").asText().startsWith("Argument 'version' must be a string, not "));
                assertEquals(label, 0, cancerGenes.calls);
            }
        }
    }

    @Test
    public void curatedGenesLeaveEvidenceOutByDefault() throws Exception {
        JsonNode structured = call("utils_allCuratedGenes", "{\"hugoSymbols\":\"tp53\"}").get("structuredContent");
        assertFalse(cancerGenes.lastIncludeEvidence);
        assertEquals(1, structured.get("total").asInt());
        assertEquals("TP53", structured.at("/genes/0/hugoSymbol").asText());
        assertNull(structured.at("/genes/0").get("summary"));
        assertEquals("https://www.oncokb.org/gene/TP53", structured.at("/genes/0/genePage").asText());

        structured = call("utils_allCuratedGenes", "{\"includeEvidence\":true}").get("structuredContent");
        assertTrue(cancerGenes.lastIncludeEvidence);
        assertEquals("TP53 summary", structured.at("/genes/1/summary").asText());
    }

    private JsonNode call(String tool, String arguments) throws Exception {
        return rpc("tools/call", "{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}").get("result");
    }

    private JsonNode rpc(String method, String params) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\"" + (params == null ? "" : ",\"params\":" + params) + "}";
        byte[] response = mvc.perform(post("/api/v1/mcp").servletPath("/api/v1").contentType(MediaType.APPLICATION_JSON).content(body))
            .andReturn().getResponse().getContentAsByteArray();
        return mapper.readTree(response);
    }

    private static IndicatorQueryTreatment treatment(LevelOfEvidence level, String... drugs) {
        IndicatorQueryTreatment treatment = new IndicatorQueryTreatment();
        treatment.setLevel(level);
        List<Drug> drugList = new ArrayList<>();
        for (String drug : drugs) {
            drugList.add(new Drug(drug));
        }
        treatment.setDrugs(drugList);
        TumorType cancerType = new TumorType();
        cancerType.setName("Melanoma");
        treatment.setLevelAssociatedCancerType(cancerType);
        return treatment;
    }

    private static class StubSomaticService extends SomaticAnnotationService {
        @Override
        public SomaticIndicatorQueryResp annotateMutationByProteinChange(String hugoSymbol, Integer entrezGeneId, String proteinChange, String referenceGenome, String consequence, Integer proteinStart, Integer proteinEnd, String tumorType, String evidenceTypes) {
            // The real constructor reads the data version from the database-backed cache, so skip it.
            SomaticIndicatorQueryResp response = new ObjenesisStd().newInstance(SomaticIndicatorQueryResp.class);
            // Query's setters also reach database-backed utilities; set the fields directly.
            Query query = new Query();
            ReflectionTestUtils.setField(query, "hugoSymbol", hugoSymbol);
            ReflectionTestUtils.setField(query, "alteration", proteinChange);
            response.setQuery(query);
            // geneExist false keeps OncoKBPageLinks from looking the gene up in the database.
            response.setGeneExist(false);
            response.setOncogenic("Oncogenic");
            response.setHighestSensitiveLevel(LevelOfEvidence.LEVEL_1);
            List<IndicatorQueryTreatment> treatments = new ArrayList<>();
            treatments.add(treatment(LevelOfEvidence.LEVEL_3A, "Drug 3A"));
            treatments.add(treatment(LevelOfEvidence.LEVEL_1, "Dabrafenib", "Trametinib"));
            treatments.add(treatment(LevelOfEvidence.LEVEL_2, "Drug 2"));
            response.setTreatments(treatments);
            response.setDataVersion("v9.9");
            return response;
        }
    }

    private static class StubCancerGeneService extends CancerGeneService {
        int calls;
        String lastVersion;
        boolean lastIncludeEvidence;

        @Override
        public ResponseEntity<List<CancerGene>> getCancerGeneList(String version) {
            calls++;
            lastVersion = version;
            List<CancerGene> genes = new ArrayList<>();
            genes.add(cancerGene("BRAF", GeneType.ONCOGENE, true));
            genes.add(cancerGene("TP53", GeneType.TSG, true));
            genes.add(cancerGene("KRAS", GeneType.ONCOGENE, false));
            return new ResponseEntity<>(genes, HttpStatus.OK);
        }

        @Override
        public ResponseEntity<List<CuratedGene>> getAllCuratedGenes(String version, Boolean includeEvidence, String hugoSymbol) {
            calls++;
            lastVersion = version;
            lastIncludeEvidence = includeEvidence;
            List<CuratedGene> genes = new ArrayList<>();
            genes.add(curatedGene("BRAF", includeEvidence));
            genes.add(curatedGene("TP53", includeEvidence));
            return new ResponseEntity<>(genes, HttpStatus.OK);
        }

        private static CancerGene cancerGene(String symbol, GeneType geneType, boolean annotated) {
            CancerGene gene = new CancerGene();
            gene.setHugoSymbol(symbol);
            gene.setGeneType(geneType);
            gene.setOncokbAnnotated(annotated);
            gene.setGeneAliases(Collections.<String>emptySet());
            return gene;
        }

        private static CuratedGene curatedGene(String symbol, boolean includeEvidence) {
            CuratedGene gene = new CuratedGene();
            gene.setHugoSymbol(symbol);
            gene.setGeneType(GeneType.TSG);
            if (includeEvidence) {
                gene.setSummary(symbol + " summary");
            }
            return gene;
        }
    }

    private static String versionArgument(String version) {
        return new ObjectMapper().createObjectNode().put("version", version).toString();
    }

    private static String repeat(char c, int n) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < n; i++) {
            out.append(c);
        }
        return out.toString();
    }
}
