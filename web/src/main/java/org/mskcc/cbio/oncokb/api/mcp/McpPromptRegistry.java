package org.mskcc.cbio.oncokb.api.mcp;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Prompt templates for the MCP endpoint. They point at the guide resources rather than repeating
 * tool argument or output details, so the prompts stay valid when tools change. Each prompt's text is
 * the Markdown file {@code mcp/prompts/<name>.md} (trailing whitespace removed), loaded once by
 * {@link #load()} when the controller is created; {@code {question}} in it is replaced by the
 * argument of that name.
 */
final class McpPromptRegistry {
    static final class Argument {
        final String name;
        final String description;
        final boolean required;

        Argument(String name, String description, boolean required) {
            this.name = name;
            this.description = description;
            this.required = required;
        }
    }

    static final class Prompt {
        final String name;
        final String title;
        final String description;
        final List<Argument> arguments;
        private final String template;

        Prompt(String name, String title, String description, List<Argument> arguments, String template) {
            this.name = name;
            this.title = title;
            this.description = description;
            this.arguments = arguments;
            this.template = template;
        }

        boolean hasArgument(String name) {
            for (Argument argument : arguments) {
                if (argument.name.equals(name)) {
                    return true;
                }
            }
            return false;
        }

        String message(Map<String, String> values) {
            return template.replace("{question}", values.get("question") == null ? "" : values.get("question"));
        }
    }

    private final List<Prompt> prompts;

    private McpPromptRegistry(List<Prompt> prompts) {
        this.prompts = prompts;
    }

    /**
     * Builds the prompts, reading each one's text from the classpath.
     *
     * @throws IllegalStateException if a prompt file is missing, unreadable or blank
     */
    static McpPromptRegistry load() {
        return new McpPromptRegistry(Collections.unmodifiableList(Arrays.asList(
            new Prompt("oncokb_overview", "OncoKB overview",
                "Orient a client to the OncoKB tools and guides before annotating a variant.",
                Collections.<Argument>emptyList(),
                template("oncokb_overview")),
            new Prompt("annotate_alteration", "Annotate an alteration",
                "Ask OncoKB about a somatic or germline alteration in a tumor type.",
                Collections.singletonList(new Argument("question", "The variant question to answer with OncoKB.", true)),
                template("annotate_alteration"))
        )));
    }

    static String template(String name) {
        return McpMarkdown.require(McpMarkdown.PROMPT_PATH + name + ".md", "prompt " + name);
    }

    Collection<Prompt> getPrompts() {
        return prompts;
    }

    Prompt getPrompt(String name) {
        if (name == null) {
            return null;
        }
        for (Prompt prompt : prompts) {
            if (prompt.name.equals(name)) {
                return prompt;
            }
        }
        return null;
    }
}
