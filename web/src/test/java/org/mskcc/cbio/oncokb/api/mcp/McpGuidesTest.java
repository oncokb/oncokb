package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Before;
import org.junit.Test;
import org.mskcc.cbio.oncokb.model.LevelOfEvidence;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Tests for the guide resources and prompt templates. Uses the real guide registry and no DB.
 */
public class McpGuidesTest {
    private static final String ALLOWED_ORIGIN = "https://www.oncokb.org";
    private static final String INIT = "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
        + "\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}";
    private static final List<String> GUIDES = Arrays.asList(
        "oncokb://guides/index", "oncokb://guides/overview", "oncokb://guides/evidence-levels",
        "oncokb://guides/tumor-types", "oncokb://guides/pitfalls");
    private final ObjectMapper mapper = new ObjectMapper();
    private MockMvc mvc;

    @Before
    public void setUp() {
        McpController controller = new McpController();
        McpResourceRegistry registry = new McpResourceRegistry();
        registry.registerResources();
        controller.resourceRegistry = registry;
        controller.setMaxRequestBytes(16384);
        mvc = MockMvcBuilders.standaloneSetup(controller)
            .addFilters(new McpOriginFilter(true, McpSettings.parseOrigins(ALLOWED_ORIGIN), McpTestSecrets.GATEWAY_SECRET))
            // Every request carries the gateway secret, as the gateway sends it; McpGatewaySecretTest covers its absence.
            .defaultRequest(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/")
                .header(McpSettings.GATEWAY_TOKEN_HEADER, McpTestSecrets.GATEWAY_SECRET))
            .build();
    }

    @Test
    public void guidesAreListedWithMarkdownMimeType() throws Exception {
        JsonNode resources = rpcOk(request(1, "resources/list", null)).at("/result/resources");
        Set<String> listed = new HashSet<>();
        for (JsonNode resource : resources) {
            String uri = resource.get("uri").asText();
            if (uri.startsWith("oncokb://guides/")) {
                listed.add(uri);
                assertEquals("text/markdown", resource.get("mimeType").asText());
                assertFalse(resource.get("description").asText().isEmpty());
            } else {
                assertEquals("application/json", resource.get("mimeType").asText());
            }
        }
        assertEquals(new HashSet<>(GUIDES), listed);
        assertEquals(12, resources.size());
    }

    @Test
    public void guideResourcesReadTheClasspathMarkdown() throws Exception {
        String index = readGuide("index");
        assertTrue(index.contains("oncokb://guides/overview"));
        assertTrue(index.contains("oncokb://guides/evidence-levels"));

        String overview = readGuide("overview");
        assertTrue(overview.startsWith("# Using the OncoKB tools"));
        assertTrue(overview.contains("annotate_mutations_byProteinChange"));
        assertTrue(overview.contains("annotate_copyNumberAlterations"));
        assertTrue(overview.contains("annotate_structuralVariants"));
        assertTrue(overview.contains("annotate_germline_mutations_byHGVSc"));
        assertTrue(overview.contains("tumor type"));
        assertTrue(overview.contains("https://www.oncokb.org/terms"));

        String levels = readGuide("evidence-levels");
        int checked = 0;
        for (LevelOfEvidence level : LevelOfEvidence.values()) {
            if (level == LevelOfEvidence.NO) {
                continue;
            }
            assertTrue(level.name(), levels.contains("| " + level.getLevel() + " | " + level.getDescription() + " |"));
            checked++;
        }
        assertEquals(16, checked);

        String tumorTypes = readGuide("tumor-types");
        assertTrue(tumorTypes.contains("OncoTree code"));
        assertTrue(tumorTypes.contains("MEL"));
        assertTrue(tumorTypes.contains("Melanoma"));
        assertTrue(tumorTypes.contains("resolves the supplied text **upward**"));
        assertTrue(tumorTypes.contains("does **not** automatically expand to its"));
        assertTrue(tumorTypes.contains("diagnostic-evidence"));
        assertTrue(tumorTypes.contains("No tumor type supplied"));

        String pitfalls = readGuide("pitfalls");
        assertTrue(pitfalls.contains("VUS"));
        assertTrue(pitfalls.contains("GRCh37"));
        assertTrue(pitfalls.contains("cached canonical sequence"));
        assertTrue(pitfalls.contains("BCR::ABL1 Fusion"));
        assertTrue(pitfalls.contains("has no combined"));
        assertFalse(pitfalls.contains("single hyphen is normalized"));
        assertFalse(pitfalls.contains("must be sent with"));
        assertTrue(pitfalls.contains("for research use"));
        assertTrue(pitfalls.contains("https://www.oncokb.org/terms"));
        assertTrue(pitfalls.contains("https://faq.oncokb.org/licensing"));
        assertTrue(pitfalls.contains("redistribute"));
        assertTrue(pitfalls.contains("license"));
    }

    @Test
    public void unknownGuideUriReturnsResourceNotFound() throws Exception {
        String uri = "oncokb://guides/does-not-exist";
        JsonNode response = rpcOk(request(1, "resources/read", "{\"uri\":\"" + uri + "\"}"));
        assertEquals(-32002, response.at("/error/code").asInt());
        assertEquals("Resource not found", response.at("/error/message").asText());
        assertEquals(uri, response.at("/error/data/uri").asText());
        assertTrue(response.at("/result").isMissingNode());
    }

    @Test
    public void initializePointsAtOverviewAndAdvertisesPrompts() throws Exception {
        JsonNode result = rpcOk(request(1, "initialize", INIT)).get("result");
        assertTrue(result.get("instructions").asText().contains("oncokb://guides/overview"));
        assertTrue(result.get("instructions").asText().contains("https://www.oncokb.org/terms"));
        assertTrue(result.get("instructions").asText().contains("https://faq.oncokb.org/licensing"));
        assertTrue(result.at("/capabilities/prompts").isObject());
        assertFalse(result.at("/capabilities/prompts/listChanged").asBoolean());
        assertTrue(result.at("/capabilities/resources").isObject());
    }

    @Test
    public void promptsListAndGetReturnSpecShapedMessages() throws Exception {
        JsonNode prompts = rpcOk(request(1, "prompts/list", null)).at("/result/prompts");
        assertEquals(2, prompts.size());
        assertEquals("oncokb_overview", prompts.get(0).get("name").asText());
        assertEquals("annotate_alteration", prompts.get(1).get("name").asText());
        assertEquals("question", prompts.get(1).at("/arguments/0/name").asText());
        assertTrue(prompts.get(1).at("/arguments/0/required").asBoolean());

        JsonNode overview = rpcOk(request(2, "prompts/get", "{\"name\":\"oncokb_overview\"}")).get("result");
        assertFalse(overview.get("description").asText().isEmpty());
        assertEquals(1, overview.at("/messages").size());
        assertEquals("user", overview.at("/messages/0/role").asText());
        assertEquals("text", overview.at("/messages/0/content/type").asText());
        assertTrue(overview.at("/messages/0/content/text").asText().contains("oncokb://guides/overview"));
        assertTrue(overview.at("/messages/0/content/text").asText().contains("https://www.oncokb.org/terms"));

        JsonNode annotated = rpcOk(request(3, "prompts/get",
            "{\"name\":\"annotate_alteration\",\"arguments\":{\"question\":\"BRAF V600E in melanoma?\"}}"))
            .at("/result/messages/0/content/text");
        assertTrue(annotated.asText().contains("BRAF V600E in melanoma?"));
        assertTrue(annotated.asText().contains("tools/list"));
        assertTrue(annotated.asText().contains("https://faq.oncokb.org/licensing"));
    }

    @Test
    public void promptsGetRejectsBadRequests() throws Exception {
        String[] invalid = {
            "{}",
            "{\"name\":5}",
            "{\"name\":\"missing\"}",
            "{\"name\":\"annotate_alteration\"}",
            "{\"name\":\"annotate_alteration\",\"arguments\":{\"question\":\"\"}}",
            "{\"name\":\"annotate_alteration\",\"arguments\":{\"question\":5}}",
            "{\"name\":\"annotate_alteration\",\"arguments\":{\"extra\":\"x\"}}",
            "{\"name\":\"oncokb_overview\",\"arguments\":[]}",
            "{\"name\":\"oncokb_overview\",\"arguments\":null}",
            "{\"name\":\"annotate_alteration\",\"arguments\":null}"
        };
        for (String params : invalid) {
            JsonNode response = rpcOk(request(1, "prompts/get", params));
            assertEquals(params, -32602, response.at("/error/code").asInt());
            assertTrue(params, response.at("/result").isMissingNode());
        }
    }

    @Test
    public void guideAndPromptRequestsHonorOriginAllowlist() throws Exception {
        JsonNode guide = rpcOk(mcpPost(request(1, "resources/read",
            "{\"uri\":\"oncokb://guides/overview\"}")).header("Origin", ALLOWED_ORIGIN));
        assertTrue(guide.at("/result/contents/0/text").asText().startsWith("# Using the OncoKB tools"));

        JsonNode prompt = rpcOk(mcpPost(request(2, "prompts/get", "{\"name\":\"oncokb_overview\"}"))
            .header("Origin", ALLOWED_ORIGIN));
        assertTrue(prompt.at("/result/messages/0/content/text").asText().contains("oncokb://guides/overview"));

        MockHttpServletResponse denied = mvc.perform(mcpPost(request(3, "prompts/get",
            "{\"name\":\"oncokb_overview\"}")).header("Origin", "https://evil.example"))
            .andReturn().getResponse();
        assertEquals(403, denied.getStatus());
        assertEquals(-32600, mapper.readTree(denied.getContentAsByteArray()).at("/error/code").asInt());
    }

    private String readGuide(String file) throws Exception {
        String uri = "oncokb://guides/" + file;
        JsonNode content = rpcOk(request(1, "resources/read", "{\"uri\":\"" + uri + "\"}")).at("/result/contents/0");
        assertEquals(uri, content.get("uri").asText());
        assertEquals("text/markdown", content.get("mimeType").asText());
        return content.get("text").asText();
    }

    private String request(Object id, String method, String params) throws Exception {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + mapper.writeValueAsString(id) + ",\"method\":\"" + method + "\""
            + (params == null ? "" : ",\"params\":" + params) + "}";
    }

    private MockHttpServletRequestBuilder mcpPost(String body) {
        return post("/api/v1/mcp").servletPath("/api/v1")
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .content(body);
    }

    private JsonNode rpcOk(String body) throws Exception {
        return rpcOk(mcpPost(body));
    }

    private JsonNode rpcOk(MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        assertEquals(response.getContentAsString(), 200, response.getStatus());
        return mapper.readTree(response.getContentAsByteArray());
    }
}
