# OncoKB MCP guides

Read these guides before using the tools. Call the `get_guide` tool with a guide's name, or, in a
client that supports MCP resources, open the `oncokb://guides/...` URI. Both return the same text.

| Guide (`get_guide` name) | URI | Use it for |
| --- | --- | --- |
| Overview (`overview`) | `oncokb://guides/overview` | Which tool to use for which question; somatic vs germline; workflow |
| Evidence levels (`evidence-levels`) | `oncokb://guides/evidence-levels` | What therapeutic, diagnostic, prognostic and FDA levels mean |
| Tumor types (`tumor-types`) | `oncokb://guides/tumor-types` | OncoTree codes/names/main types and what happens without a tumor type |
| Common pitfalls (`pitfalls`) | `oncokb://guides/pitfalls` | Gene aliases, notation, VUS vs unknown, data version, limits on use |

Live reference data is also available as resources `oncokb://info`, `oncokb://levels`,
`oncokb://levels/sensitive`, `oncokb://levels/resistance`, `oncokb://levels/prognostic`,
`oncokb://levels/diagnostic` and `oncokb://cancer-gene-list`. Call `tools/list` for the current
set of tools; do not hard-code arguments that have not been checked against it.
