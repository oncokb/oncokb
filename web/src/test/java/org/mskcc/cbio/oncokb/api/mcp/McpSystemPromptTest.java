package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Before;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The system prompt ({@code initialize} instructions) and prompt texts are classpath Markdown files
 * under {@code mcp/}. Checks that they are served as written, that the licensing wording matches
 * across them, and that a missing or blank file stops an MCP-enabled startup and nothing else.
 */
public class McpSystemPromptTest {
    private static final String INIT = "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
        + "\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}";

    /** The licensing sentence #4284 used in the instructions and both prompts; every copy must match it exactly. */
    static final String LICENSING = "OncoKB content available through this MCP endpoint is "
        + "for research use; clinical use of the data requires an applicable OncoKB license. "
        + "Do not redistribute OncoKB content. Governing terms: https://www.oncokb.org/terms; "
        + "licensing FAQ: https://faq.oncokb.org/licensing.";

    /**
     * The prompt texts in full. Apart from the first line, which now leads with get_guide, they are
     * exactly what McpPromptRegistry built in Java before they moved to files.
     */
    private static final String FORMER_GUIDES = "Read the OncoKB guides with the get_guide tool: "
        + "overview (tool selection), evidence-levels, tumor-types and pitfalls. With resources/read they are "
        + "oncokb://guides/overview, oncokb://guides/evidence-levels, "
        + "oncokb://guides/tumor-types and oncokb://guides/pitfalls.";
    private static final String FORMER_OVERVIEW = FORMER_GUIDES + "\nCall tools/list for the current tools, then use only tools whose purpose "
        + "matches the question. Answer only from OncoKB results, name the data version, "
        + "and observe these limits: " + LICENSING;
    private static final String FORMER_ANNOTATE = FORMER_GUIDES + "\nQuestion: {question}\nCall tools/list and choose the tool whose purpose matches: "
        + "somatic or germline, protein change, genomic change, HGVS, copy number or structural variant. "
        + "Pass a tumor type when the question names an indication; therapeutic levels depend on it. "
        + "Answer only from OncoKB results, name the data version, and observe these limits: " + LICENSING;

    private final ObjectMapper mapper = new ObjectMapper();
    private MockMvc mvc;

    @Before
    public void setUp() {
        McpController controller = new McpController();
        controller.toolRegistry = new McpControllerTest.StubToolRegistry();
        controller.resourceRegistry = new McpControllerTest.StubResourceRegistry();
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    public void initializeInstructionsAreTheSystemPromptFile() throws Exception {
        // Read from the source tree, independently of the loader under test.
        String file = new String(Files.readAllBytes(Paths.get("src/main/resources/mcp/system-prompt.md")), StandardCharsets.UTF_8);
        String instructions = rpc("initialize", INIT).at("/result/instructions").asText();
        // Trailing whitespace (the file's final newline) is the only thing removed.
        assertEquals(file.replaceAll("\\s+$", ""), instructions);
        assertTrue(file.endsWith("\n"));
        assertTrue(instructions.startsWith("# OncoKB MCP\n"));
        assertTrue(instructions.contains("`oncokb://guides/overview`"));
        assertTrue(instructions.contains("`detail=full`"));
        assertTrue(instructions.contains("`truncation`"));
    }

    /** The rules that must hold even when the model reads no guide. */
    @Test
    public void systemPromptCarriesTheSafetyRulesAndEveryGuide() {
        String prompt = McpMarkdown.require(McpMarkdown.SYSTEM_PROMPT, "system prompt");
        for (String rule : new String[]{
            "pathogenicity classification, which is not the same as somatic oncogenicity",
            "Pass a tumor type",
            "`vus: true` means OncoKB lists the variant as a variant of unknown significance",
            "`variantExist: false` means OncoKB has no entry for that exact variant",
            "Neither means benign",
            "a resistance row is not a recommended treatment",
            "Do not give clinical advice",
            "say that the result was cut"}) {
            assertEquals(rule, prompt.indexOf(rule), prompt.lastIndexOf(rule));
            assertTrue(rule, prompt.contains(rule));
        }
        assertTrue("get_guide comes before the resource URIs", prompt.indexOf("`get_guide`") < prompt.indexOf("oncokb://"));
        for (McpResourceRegistry.Guide guide : McpResourceRegistry.GUIDES) {
            assertTrue(guide.name, prompt.contains("| `" + guide.name + "` | `" + guide.uri + "` |"));
        }
    }

    @Test
    public void promptsGetTextIsUnchangedByTheMoveToFiles() throws Exception {
        assertEquals(FORMER_OVERVIEW, rpc("prompts/get", "{\"name\":\"oncokb_overview\"}")
            .at("/result/messages/0/content/text").asText());
        assertEquals(FORMER_ANNOTATE.replace("{question}", "BRAF V600E in melanoma?"),
            rpc("prompts/get", "{\"name\":\"annotate_alteration\",\"arguments\":{\"question\":\"BRAF V600E in melanoma?\"}}")
                .at("/result/messages/0/content/text").asText());
    }

    @Test
    public void licensingWordingMatchesAcrossSystemPromptAndPrompts() {
        String systemPrompt = McpMarkdown.require(McpMarkdown.SYSTEM_PROMPT, "system prompt");
        String heading = "## Use and licensing\n\n";
        int section = systemPrompt.indexOf(heading);
        assertTrue("system prompt has a licensing section", section >= 0);
        assertEquals(LICENSING, systemPrompt.substring(section + heading.length()));
        for (String name : new String[]{"oncokb_overview", "annotate_alteration"}) {
            assertTrue(name, McpPromptRegistry.template(name).endsWith("observe these limits: " + LICENSING));
        }
    }

    @Test
    public void missingOrBlankFileStopsAnEnabledStartupWithAClearMessage() {
        expectStartupFailure(McpMarkdown.SYSTEM_PROMPT, null, "MCP system prompt classpath:mcp/system-prompt.md is missing or unreadable; it is required when mcp.enabled=true");
        expectStartupFailure(McpMarkdown.SYSTEM_PROMPT, " \n\t\n", "MCP system prompt classpath:mcp/system-prompt.md is blank; it is required when mcp.enabled=true");
        expectStartupFailure("mcp/prompts/annotate_alteration.md", null, "MCP prompt annotate_alteration classpath:mcp/prompts/annotate_alteration.md is missing or unreadable");
        expectStartupFailure("mcp/prompts/oncokb_overview.md", "", "MCP prompt oncokb_overview classpath:mcp/prompts/oncokb_overview.md is blank");
    }

    @Test
    public void missingFileDoesNotAffectADisabledDeployment() {
        String previous = System.getProperty(McpSettings.ENABLED);
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(new ReplacingClassLoader(original, McpMarkdown.SYSTEM_PROMPT, null));
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        try {
            System.clearProperty(McpSettings.ENABLED);
            context.scan(McpController.class.getPackage().getName());
            context.refresh();
            assertEquals(0, context.getBeanNamesForType(McpController.class).length);
        } finally {
            context.close();
            Thread.currentThread().setContextClassLoader(original);
            if (previous != null) {
                System.setProperty(McpSettings.ENABLED, previous);
            }
        }
    }

    /** Creating the controller is what Spring does at startup when mcp.enabled=true. */
    private static void expectStartupFailure(String path, String replacement, String message) {
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(new ReplacingClassLoader(original, path, replacement));
        try {
            new McpController();
            fail("expected startup to stop when " + path + " is " + (replacement == null ? "missing" : "blank"));
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith(message));
        } finally {
            Thread.currentThread().setContextClassLoader(original);
        }
    }

    /** Hides one classpath resource ({@code replacement == null}) or serves other text in its place. */
    private static final class ReplacingClassLoader extends ClassLoader {
        private final String path;
        private final String replacement;

        ReplacingClassLoader(ClassLoader parent, String path, String replacement) {
            super(parent);
            this.path = path;
            this.replacement = replacement;
        }

        @Override
        public URL getResource(String name) {
            return path.equals(name) && replacement == null ? null : super.getResource(name);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            if (path.equals(name)) {
                return replacement == null ? null : new ByteArrayInputStream(replacement.getBytes(StandardCharsets.UTF_8));
            }
            return super.getResourceAsStream(name);
        }
    }

    private JsonNode rpc(String method, String params) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}";
        MockHttpServletResponse response = mvc.perform(post("/api/v1/mcp").servletPath("/api/v1")
            .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).content(body))
            .andReturn().getResponse();
        assertEquals(response.getContentAsString(), 200, response.getStatus());
        JsonNode json = mapper.readTree(response.getContentAsByteArray());
        assertFalse(json.toString(), json.has("error"));
        return json;
    }
}
