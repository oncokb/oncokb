# Tumor types and OncoTree

OncoKB uses OncoTree tumor types. The `tumorType` argument accepted by the annotation tools
supports an **OncoTree code**, an **OncoTree name**, or an **OncoTree main type**; for example,
`MEL`, `Melanoma` and a main type can be used where applicable. The REST API documents the same
rule for these arguments. OncoTree main types are broader than subtypes: a main-type query can
match evidence curated at that level and at relevant child tumor types.

The exact OncoTree version used by the data is reported by `info` and by the `oncokb://info`
resource. Codes and names can change between OncoTree versions, so check the version before
interpreting a result or comparing it with another data release.

## Why the tumor type matters

Levels of evidence are assigned in an indication. For a question about therapy, diagnosis or
prognosis, supply the tumor type of the case; the same variant can have a different level in
different indications, or no level at all. OncoKB resolves the supplied text against OncoTree
and matches evidence using the tumor type and its relevant relatives. A more specific subtype
is usually the better choice when one is known.

## No tumor type supplied

The `tumorType` argument is optional. When it is omitted, OncoKB can still annotate the gene
and the alteration and return evidence that is not restricted to an indication, but it cannot
match the query to a specific cancer type. Tumor-type-specific summaries and indication-specific
level assignment are therefore absent or broader; do not read an unqualified answer as
"approved in this cancer type". If the question names a cancer type, pass it to the tool rather
than annotating without one.

Unresolvable tumor-type text is not a reason to invent an indication: ask the user for the
OncoTree code or name when the match is unclear. See `oncokb://guides/pitfalls` for other
query mistakes.
