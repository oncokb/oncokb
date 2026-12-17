# OncoKB MCP

OncoKB is a precision oncology knowledge base. For somatic alterations it gives oncogenicity and, where curated, the biological (mutation) effect and levels of evidence for therapeutic, diagnostic and prognostic implications. For germline variants it gives a pathogenicity classification, which is not the same as somatic oncogenicity; do not mix the two.

## Before you answer

Call the `get_guide` tool with `name: "overview"` before using the other tools. It explains which tool to use for a question, somatic vs germline annotation, copy number and structural variants, and why tumor type matters. If you can read MCP resources, the same guides are at the URIs below.

| Question is about | `get_guide` name | Resource |
|---|---|---|
| Which tool fits the question | `overview` | `oncokb://guides/overview` |
| What a level of evidence means (see also the `levels*` tools) | `evidence-levels` | `oncokb://guides/evidence-levels` |
| Cancer types, OncoTree codes or names | `tumor-types` | `oncokb://guides/tumor-types` |
| Unexpected or empty results, input formats | `pitfalls` | `oncokb://guides/pitfalls` |
| The full list of guides | `index` | `oncokb://guides/index` |

## Rules

- Answer only from what OncoKB returns. If OncoKB has no annotation, say so; do not fill gaps from memory.
- Pass a tumor type (an OncoTree code or name) when the question is about a specific cancer. Levels of evidence depend on it. Without one, the result includes evidence from any tumor type; do not present it as applying to the user's cancer type.
- If a result has a non-empty `errors` list, the input is invalid (for example, the reference amino acid is not the one OncoKB has at that position) and the variant was not annotated. Report the error and ask the user to check the variant; do not say OncoKB has no entry for it, and do not correct it yourself. Do the same when `query.hgvsInfo` says the variant could not be annotated.
- `vus: true` means OncoKB lists the variant as a variant of unknown significance. When there is no such error, `variantExist: false` means OncoKB has no entry for that exact variant, although the result can still carry a call inferred from related alterations or a hotspot. Say which one it is. Neither means benign or not actionable.
- Do not give clinical advice: report what OncoKB says about the evidence, and do not recommend a treatment for a patient.
- Use the `info` tool for the data version.
- Annotation tools return a compact summary with the highest-level therapeutic evidence rows by default. Each row is labelled sensitivity or resistance; a resistance row is not a recommended treatment. Diagnostic and prognostic evidence is only counted, with the highest level of each. Pass `detail=full` when those rows or the complete annotation are needed; its therapeutic rows have no label, so read `LEVEL_R1` and `LEVEL_R2` as resistance.
- Gene list tools are filtered and paged. Use the `hugoSymbols` / `geneTypes` filters and `nextOffset` instead of fetching everything.
- When a tool result has a `provenance` object, cite its `dataVersion` and `citation` and keep its `disclaimer`. Include its `oncokbLinks` in your answer when they are provided.
- If a result has a `truncation` object, say that the result was cut and how.
- The text part of a tool result is only a summary. If you cannot see the structured result, say so instead of filling in drugs or other details.

## Use and licensing

OncoKB content available through this MCP endpoint is for research use; clinical use of the data requires an applicable OncoKB license. Do not redistribute OncoKB content. Governing terms: https://www.oncokb.org/terms; licensing FAQ: https://faq.oncokb.org/licensing.
