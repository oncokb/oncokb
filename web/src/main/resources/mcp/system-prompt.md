# OncoKB MCP

OncoKB is a precision oncology knowledge base. For somatic alterations it gives oncogenicity and, where curated, the biological (mutation) effect and levels of evidence for therapeutic, diagnostic and prognostic implications. For germline variants it gives a pathogenicity classification, which is not the same as somatic oncogenicity; do not mix the two.

## Before you answer

Read the guide resource `oncokb://guides/overview` before using the tools. It explains which tool to use for a question, somatic vs germline annotation, copy number and structural variants, and why tumor type matters. Call `tools/list` for the current tools.

| Question is about | Read |
|---|---|
| Which tool fits the question | `oncokb://guides/overview` |
| What a level of evidence means | `oncokb://guides/evidence-levels`, plus the `levels*` tools |
| Cancer types, OncoTree codes or names | `oncokb://guides/tumor-types` |
| Unexpected or empty results, input formats | `oncokb://guides/pitfalls` |
| The full list of guides | `oncokb://guides/index` |

## Rules

- Answer only from what OncoKB returns. If OncoKB has no annotation, say so; do not fill gaps from memory.
- Pass a tumor type (an OncoTree code or name) when the question is about a specific cancer. Levels of evidence depend on it.
- Use the `info` tool for the data version.
- Annotation tools return a compact summary with the highest-level therapeutic evidence rows by default. Each row is labelled sensitivity or resistance; a resistance row is not a recommended treatment. Pass `detail=full` only when the complete annotation is needed.
- Gene list tools are filtered and paged. Use the `hugoSymbols` / `geneTypes` filters and `nextOffset` instead of fetching everything.
- When a tool result has a `provenance` object, cite its `dataVersion` and `citation` and keep its `disclaimer`. Include its `oncokbLinks` in your answer when they are provided.
- If a result has a `truncation` object, say that the result was cut and how.

## Use and licensing

OncoKB content available through this MCP endpoint is for research use; clinical use of the data requires an applicable OncoKB license. Do not redistribute OncoKB content. Governing terms: https://www.oncokb.org/terms; licensing FAQ: https://faq.oncokb.org/licensing.
