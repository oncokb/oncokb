package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.mskcc.cbio.oncokb.cache.CacheFetcher;
import org.mskcc.cbio.oncokb.service.CancerGeneService;
import org.mskcc.cbio.oncokb.util.LevelUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static org.mskcc.cbio.oncokb.api.mcp.McpToolRegistry.body;
import static org.mskcc.cbio.oncokb.api.mcp.McpToolRegistry.levelDescriptions;

/**
 * Static reference data exposed as MCP resources. The same data is also available as tools,
 * because client support for resources varies.
 */
@Component
@Conditional(McpEnabledCondition.class)
public class McpResourceRegistry {
    static final String MIME_TYPE = "application/json";
    static final String MARKDOWN_MIME_TYPE = "text/markdown";
    static final String GUIDE_URI = "oncokb://guides/";
    private static final String GUIDE_PATH = "mcp/guides/";

    /** A Markdown guide, served as a resource and by the {@code get_guide} tool. */
    static final class Guide {
        final String name;
        final String uri;
        final String title;
        final String description;

        Guide(String name, String title, String description) {
            this.name = name;
            this.uri = GUIDE_URI + name;
            this.title = title;
            this.description = description;
        }

        /** The guide's text. The resource and the tool both use this, so they cannot differ. */
        String read() throws IOException {
            return McpMarkdown.read(GUIDE_PATH + name + ".md");
        }
    }

    static final List<Guide> GUIDES = Collections.unmodifiableList(Arrays.asList(
        new Guide("index", "MCP guides index",
            "Index of the OncoKB MCP guides and their resource URIs."),
        new Guide("overview", "Using the OncoKB tools",
            "How to choose tools, somatic vs germline annotation, copy number and structural variants, and why tumor type matters."),
        new Guide("evidence-levels", "OncoKB evidence levels",
            "OncoKB's own definitions of therapeutic, diagnostic, prognostic and FDA levels of evidence."),
        new Guide("tumor-types", "Tumor types and OncoTree",
            "OncoTree codes, names and main types, and what an annotation without a tumor type can and cannot answer."),
        new Guide("pitfalls", "Common pitfalls",
            "Gene aliases, alteration notation, VUS vs unknown, data version, and research-use and licensing limits.")));

    /**
     * Produces the resource's content, serialized to JSON by the caller.
     */
    interface Reader {
        Object read() throws Exception;
    }

    static final class Resource {
        final String uri;
        final String name;
        final String description;
        final String mimeType;
        final Reader reader;

        Resource(String uri, String name, String description, Reader reader) {
            this(uri, name, description, MIME_TYPE, reader);
        }

        Resource(String uri, String name, String description, String mimeType, Reader reader) {
            this.uri = uri;
            this.name = name;
            this.description = description;
            this.mimeType = mimeType;
            this.reader = reader;
        }

        String readText(ObjectMapper mapper) throws Exception {
            Object value = reader.read();
            return MIME_TYPE.equals(mimeType) ? mapper.writeValueAsString(value) : String.valueOf(value);
        }
    }

    @Autowired
    CacheFetcher cacheFetcher;

    @Autowired
    CancerGeneService cancerGeneService;

    private List<Resource> resources;

    @PostConstruct
    void registerResources() {
        List<Resource> registered = new ArrayList<>();
        registered.add(new Resource("oncokb://info", "OncoKB info",
            "OncoKB data version, app version, OncoTree version, and other release information.",
            () -> cacheFetcher.getOncoKBInfo()));
        registered.add(new Resource("oncokb://levels", "OncoKB levels of evidence",
            "All public OncoKB levels of evidence with their descriptions.",
            () -> levelDescriptions(LevelUtils.getPublicLevels())));
        registered.add(new Resource("oncokb://levels/sensitive", "OncoKB sensitive levels",
            "OncoKB therapeutic levels of evidence for sensitivity.",
            () -> levelDescriptions(LevelUtils.getSensitiveLevels())));
        registered.add(new Resource("oncokb://levels/resistance", "OncoKB resistance levels",
            "OncoKB therapeutic levels of evidence for resistance.",
            () -> levelDescriptions(LevelUtils.getResistanceLevels())));
        registered.add(new Resource("oncokb://levels/prognostic", "OncoKB prognostic levels",
            "OncoKB prognostic levels of evidence.",
            () -> levelDescriptions(LevelUtils.getPrognosticLevels())));
        registered.add(new Resource("oncokb://levels/diagnostic", "OncoKB diagnostic levels",
            "OncoKB diagnostic levels of evidence.",
            () -> levelDescriptions(LevelUtils.getDiagnosticLevels())));
        registered.add(new Resource("oncokb://cancer-gene-list", "OncoKB cancer gene list",
            "The OncoKB cancer gene list for the latest data version.",
            () -> body(cancerGeneService.getCancerGeneList(null))));
        for (Guide guide : GUIDES) {
            registered.add(new Resource(guide.uri, guide.title, guide.description, MARKDOWN_MIME_TYPE, guide::read));
        }
        resources = Collections.unmodifiableList(registered);
    }

    static String[] guideNames() {
        return GUIDES.stream().map(guide -> guide.name).toArray(String[]::new);
    }

    /** Each guide's name and description, for the tool description. */
    static String guideDescriptions() {
        return GUIDES.stream().map(guide -> guide.name + ": " + guide.description).collect(Collectors.joining(" "));
    }

    /**
     * @throws McpToolException naming the valid guides, if there is no guide of exactly this name
     */
    static Guide findGuide(String name) throws McpToolException {
        for (Guide guide : GUIDES) {
            if (guide.name.equals(name)) {
                return guide;
            }
        }
        throw new McpToolException("Unknown guide '" + McpText.echo(name) + "'. Available guides: " + String.join(", ", guideNames()) + ".");
    }

    List<Resource> getResources() {
        return resources;
    }

    Resource getResource(String uri) {
        for (Resource resource : resources) {
            if (resource.uri.equals(uri)) {
                return resource;
            }
        }
        return null;
    }
}
