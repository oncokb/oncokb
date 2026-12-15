package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.mskcc.cbio.oncokb.cache.CacheFetcher;
import org.mskcc.cbio.oncokb.service.CancerGeneService;
import org.mskcc.cbio.oncokb.util.LevelUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
    private static final String GUIDE_PATH = "mcp/guides/";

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
        registered.add(guide("index", "MCP guides index",
            "Index of the OncoKB MCP guides and their resource URIs."));
        registered.add(guide("overview", "Using the OncoKB tools",
            "How to choose tools, somatic vs germline annotation, copy number and structural variants, and why tumor type matters."));
        registered.add(guide("evidence-levels", "OncoKB evidence levels",
            "OncoKB's own definitions of therapeutic, diagnostic, prognostic and FDA levels of evidence."));
        registered.add(guide("tumor-types", "Tumor types and OncoTree",
            "OncoTree codes, names and main types, and what an annotation without a tumor type can and cannot answer."));
        registered.add(guide("pitfalls", "Common pitfalls",
            "Gene aliases, alteration notation, VUS vs unknown, data version, and research-use and licensing limits."));
        resources = Collections.unmodifiableList(registered);
    }

    private static Resource guide(String file, String name, String description) {
        return new Resource("oncokb://guides/" + file, name, description, MARKDOWN_MIME_TYPE,
            () -> readGuide(file + ".md"));
    }

    static String readGuide(String fileName) throws IOException {
        try (InputStream in = new ClassPathResource(GUIDE_PATH + fileName).getInputStream()) {
            return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
        }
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
