package org.mskcc.cbio.oncokb.api.mcp;

import org.apache.commons.lang3.StringUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Markdown text the MCP endpoint ships on the classpath under {@code mcp/}: the guide resources,
 * the system prompt returned as the {@code initialize} result's {@code instructions}, and the
 * prompt templates. Editing these files changes what clients see without a Java change.
 */
final class McpMarkdown {
    /** The system prompt, returned verbatim (minus trailing whitespace) as {@code instructions}. */
    static final String SYSTEM_PROMPT = "mcp/system-prompt.md";
    static final String PROMPT_PATH = "mcp/prompts/";

    private McpMarkdown() {
    }

    /** Reads a classpath file as UTF-8, unchanged. */
    static String read(String path) throws IOException {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
        }
    }

    /**
     * Reads a classpath file that the endpoint cannot work without, with trailing whitespace
     * (such as the file's final newline) removed. Called while the MCP beans are created, which
     * only happens when {@value McpSettings#ENABLED} is {@code true}, so a missing, unreadable or
     * blank file stops startup of an MCP-enabled deployment and nothing else.
     *
     * @param what what the file is, for the error message (e.g. "system prompt")
     * @throws IllegalStateException if the file is missing, unreadable or blank
     */
    static String require(String path, String what) {
        String text;
        try {
            text = read(path);
        } catch (IOException e) {
            throw new IllegalStateException("MCP " + what + " classpath:" + path + " is missing or unreadable; it is required when "
                + McpSettings.ENABLED + "=true", e);
        }
        if (StringUtils.isBlank(text)) {
            throw new IllegalStateException("MCP " + what + " classpath:" + path + " is blank; it is required when "
                + McpSettings.ENABLED + "=true");
        }
        return StringUtils.stripEnd(text, null);
    }
}
