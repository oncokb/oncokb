# Common pitfalls

## Gene names and aliases

OncoKB curates HUGO symbols and also knows gene aliases; an alias may resolve, but it is not
always unambiguous. Prefer the current HUGO symbol or an Entrez gene ID, and check
`utils_allCuratedGenes` when a symbol is unfamiliar. A symbol may be case-sensitive in tools
that look up curated genes, so copy it as OncoKB spells it rather than normalizing it yourself.

## Protein change and other alteration notation

- Protein change: gene plus a change such as `BRAF V600E`; use
  `annotate_mutations_byProteinChange`. `V600E` alone is not a gene-qualified alteration.
- Genomic change: TCGA MAF-style location such as `7,140453136,140453136,A,T`; use
  `annotate_mutations_byGenomicChange`.
- HGVS genomic: `7:g.140453136A>T`; use `annotate_mutations_byHGVSg` (somatic) or
  `annotate_germline_mutations_byHGVSg` (germline).
- HGVS cDNA: `EGFR:c.2369C>T`; use `annotate_mutations_byHGVSc` (somatic) or
  `annotate_germline_mutations_byHGVSc` (germline).

Somatic protein changes are checked against OncoKB's cached canonical sequence for the chosen
reference genome when that sequence is available; `GRCh37` is the default, so specify `GRCh38`
when the coordinates come from a GRCh38 assembly. This check is skipped for alterations OncoKB
curates verbatim and when no cached sequence is available, so the absence of a validation message
does not prove the change was checked. When the check does run and a reference residue is not on
the canonical sequence, a position is past the end of the protein, or the change is malformed,
OncoKB reports the reason instead of annotating a made-up variant; do not silently correct the
change.

Copy number changes are not protein changes: use `annotate_copyNumberAlterations` with an
amplification/deletion type. Fusions and other structural variants belong in
`annotate_structuralVariants`, where the two gene partners and the structural variant type are
separate inputs; `BCR::ABL1 Fusion` is an example of a curated alteration name, not a replacement
for those inputs. OncoKB curates fusions with the HGVS `::` separator. A fusion name written with
a single hyphen is normalized; an ambiguous multi-hyphen name must be sent with `::`.

## VUS is not "unknown", and neither is a negative finding

A variant of unknown significance (VUS) is an OncoKB curation category for a variant whose
significance has not been established; OncoKB also exposes a dedicated list of these variants.
"Unknown" means no value has been assigned. Neither is the same as benign, non-actionable, or
"no evidence exists anywhere". Report the distinction as OncoKB gives it and do not upgrade an
unknown or VUS into a treatment recommendation.

## Data version and tool output

Call `info` (or read `oncokb://info`) and state the data version when you report an answer.
Levels, treatments and curated genes change between releases; an answer from a different
version should not be mixed into the same claim. Tool availability, arguments and response
shapes can also change: call `tools/list` rather than assuming a tool or an argument exists, and
base the answer on what the tool actually returned.

## Scope and licensing

OncoKB content available through this MCP endpoint is for research use. Clinical use of the data
requires an applicable OncoKB license. Do not redistribute OncoKB content. Governing terms:
https://www.oncokb.org/terms; licensing FAQ: https://faq.oncokb.org/licensing. When in doubt,
point the user to those terms and to the primary literature rather than making a clinical
recommendation.
