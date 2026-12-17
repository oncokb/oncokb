# Using the OncoKB tools

OncoKB is a precision oncology knowledge base. The MCP endpoint exposes the same read-only
annotation and reference data as the public REST API. Call `tools/list` to see the current tools
and their arguments, then call a tool by name. Where a guide is named below by its
`oncokb://guides/<name>` URI, read it with `resources/read` or call `get_guide` with that name.

## Which tool for which question

| Question | Tool |
| --- | --- |
| What is known about a protein change in a cancer type, e.g. BRAF V600E in melanoma? | `annotate_mutations_byProteinChange` (somatic) |
| The alteration is given as a genomic coordinate, e.g. `7,140453136,140453136,A,T` | `annotate_mutations_byGenomicChange` (somatic) |
| The alteration is given in HGVS genomic notation, e.g. `7:g.140453136A>T` | `annotate_mutations_byHGVSg` (somatic) |
| The alteration is given in HGVS cDNA notation, e.g. `EGFR:c.2369C>T` | `annotate_mutations_byHGVSc` (somatic) |
| Is an amplification or deletion actionable in this tumor type? | `annotate_copyNumberAlterations` (somatic) |
| Is a fusion or other structural variant actionable? | `annotate_structuralVariants` (somatic) |
| The same question, but the variant is germline | `annotate_germline_mutations_byGenomicChange`, `annotate_germline_mutations_byHGVSg` or `annotate_germline_mutations_byHGVSc` |
| What does a level mean? | `levels`, `levels_sensitive`, `levels_resistance`, `levels_diagnostic`, `levels_prognostic`, or read `oncokb://guides/evidence-levels` |
| Which data, app or OncoTree version is in use? | `info`, or read `oncokb://info` |
| Is this gene curated by OncoKB? | `utils_allCuratedGenes`, `utils_cancerGeneList` |
| Where are the guides? | `get_guide`, or read `oncokb://guides/index` |

Somatic and germline annotation are different services with different curation. Use the
`annotate_germline_*` tools for inherited variants; the somatic `annotate_mutations_*` tools do
not answer germline questions. Copy number changes (amplification/deletion) and structural
variants (fusions, inversions, translocations) are not protein changes: use
`annotate_copyNumberAlterations` or `annotate_structuralVariants` with the appropriate alteration
type, not a protein-change tool.

Tumor type is central to the answer. Therapeutic levels are assigned **in an indication**: the
same alteration can have a different level in different tumor types, and an alteration that is
actionable in one cancer type may have no level in another. Read `oncokb://guides/tumor-types`
before annotating without one.

## Recommended workflow

1. Read `oncokb://guides/overview` (this guide) and the guide for the question at hand.
2. Call `tools/list`, choose the tool whose purpose matches the question, and supply a tumor type
   whenever the question is about a specific cancer type.
3. Call `info` so you can state which data version the answer comes from.
4. Answer only from what OncoKB returns; say when a concept is not annotated rather than filling
   the gap from background knowledge, and name the data version in the answer.

OncoKB content available through this MCP endpoint is for research use. Clinical use of the data
requires an applicable OncoKB license. Do not redistribute OncoKB content. Governing terms:
https://www.oncokb.org/terms; licensing FAQ: https://faq.oncokb.org/licensing. See
`oncokb://guides/pitfalls`.
