package org.mskcc.cbio.oncokb.api.mcp;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Prompt templates for the MCP endpoint. They point at the guide resources rather than repeating
 * tool argument or output details, so the prompts stay valid when tools change.
 */
final class McpPromptRegistry {
    private static final String GUIDES = "Read the OncoKB guides with resources/read: "
        + "oncokb://guides/overview (tool selection), oncokb://guides/evidence-levels, "
        + "oncokb://guides/tumor-types and oncokb://guides/pitfalls.";
    private static final String LICENSE = "OncoKB content available through this MCP endpoint is "
        + "for research use; clinical use of the data requires an applicable OncoKB license. "
        + "Do not redistribute OncoKB content. Governing terms: https://www.oncokb.org/terms; "
        + "licensing FAQ: https://faq.oncokb.org/licensing.";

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

    private static final List<Prompt> PROMPTS = Collections.unmodifiableList(Arrays.asList(
        new Prompt("oncokb_overview", "OncoKB overview",
            "Orient a client to the OncoKB tools and guides before annotating a variant.",
            Collections.<Argument>emptyList(),
            GUIDES + "\nCall tools/list for the current tools, then use only tools whose purpose "
                + "matches the question. Answer only from OncoKB results, name the data version, "
                + "and observe these limits: " + LICENSE),
        new Prompt("annotate_alteration", "Annotate an alteration",
            "Ask OncoKB about a somatic or germline alteration in a tumor type.",
            Collections.singletonList(new Argument("question", "The variant question to answer with OncoKB.", true)),
            GUIDES + "\nQuestion: {question}\nCall tools/list and choose the tool whose purpose matches: "
                + "somatic or germline, protein change, genomic change, HGVS, copy number or structural variant. "
                + "Pass a tumor type when the question names an indication; therapeutic levels depend on it. "
                + "Answer only from OncoKB results, name the data version, and observe these limits: " + LICENSE)
    ));

    private McpPromptRegistry() {
    }

    static Collection<Prompt> getPrompts() {
        return PROMPTS;
    }

    static Prompt getPrompt(String name) {
        if (name == null) {
            return null;
        }
        for (Prompt prompt : PROMPTS) {
            if (prompt.name.equals(name)) {
                return prompt;
            }
        }
        return null;
    }
}
