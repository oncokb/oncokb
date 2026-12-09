# Return HTTP 400 for unknown annotation tumor types

## What's New

Annotation requests now return HTTP 400 when a supplied tumor type cannot be
resolved by the selected OncoKB server. Previously, an unknown type could receive
a successful response with cancer-independent annotations. Validation happens
before processing, including for batch and nested sample requests.

## Impact

API clients, Annotator users and self-hosted deployments that submit unknown
tumor types will receive an error after upgrading. Recognized codes, names, main
types and special tumor types remain supported. Valid or omitted types retain
their existing behavior, including parent-overrides-child rules for samples.

## API Changes

The change is potentially breaking for clients that rely on HTTP 200 responses
for unknown tumor types. Parameter names are unchanged; rejections use the
existing JSON error response instead of an annotation response. Paths below are
relative to the configured API base.

| Parameter/Field Path | Change (Added/Edit/Removed) | Endpoints |
| --- | --- | --- |
| Query parameter `tumorType` | Edit: reject unresolved types with HTTP 400 | GET annotation routes listed below |
| Body `[].tumorType` | Edit: validate every item before processing the batch | POST annotation routes listed below |
| Body `[].tumorType` | Edit: validate the parent sample type | POST `/annotate/sample` |
| Body `[].mutations.proteinChange[].tumorType`, `[].mutations.genomicChange[].tumorType`, `[].mutations.hgvsg[].tumorType`, `[].mutations.cDnaChange[].tumorType`, `[].copyNumberAlterations[].tumorType`, `[].structuralVariants[].tumorType` | Edit: validate the effective type, preserving parent overrides | POST `/annotate/sample` |

Affected GET and batch POST routes:

- `/annotate/mutations/byProteinChange`
- `/annotate/mutations/byGenomicChange`
- `/annotate/mutations/byHGVSg`
- `/annotate/mutations/byHGVSc`
- `/annotate/copyNumberAlterations`
- `/annotate/structuralVariants`
- `/annotate/germline/mutations/byGenomicChange`
- `/annotate/germline/mutations/byHGVSg`
- `/annotate/germline/mutations/byHGVSc`

## Migration / Action Required

Update clients that assume these requests always succeed to handle HTTP 400.
Correct unknown tumor types using the vocabulary recognized by the selected
server, or omit the type when cancer-independent annotation is intended.
Self-hosted operators must deploy the updated server to enable validation.
No new configuration, external service or database migration is required.

## Related Links

- Server PR: https://github.com/oncokb/oncokb/pull/4291
- Companion Annotator PR: https://github.com/oncokb/oncokb-annotator/pull/248
- Original issue: https://github.com/oncokb/oncokb-annotator/issues/214
