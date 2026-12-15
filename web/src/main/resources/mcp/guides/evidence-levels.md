# OncoKB levels of evidence

The descriptions below are OncoKB's own level definitions (as curated in the OncoKB level
enumeration). The `levels*` tools and the `oncokb://levels*` resources return the current
wording; use them when exact text matters.

Levels are assigned to a biomarker **in a tumor type**. Never present a level as if it applied
to all cancers: re-annotate with the indication you care about. `NO` ("No level") means OncoKB
has assigned no level to the queried combination.

## Therapeutic implications — sensitivity

| Level | OncoKB definition |
| --- | --- |
| 1 | FDA-recognized biomarker predictive of response to an FDA-approved drug in this indication |
| 2 | Standard care biomarker recommended by the NCCN or other expert panels predictive of response to an FDA-approved drug in this indication |
| 3A | Compelling clinical evidence supports the biomarker as being predictive of response to a drug in this indication |
| 3B | Standard care or investigational biomarker predictive of response to an FDA-approved or investigational drug in another indication |
| 4 | Compelling biological evidence supports the biomarker as being predictive of response to a drug |

Levels 1 and 2 are standard-of-care; 3A is compelling clinical evidence in this indication;
3B is evidence in **another** indication; 4 is compelling biological evidence. The
`levels_sensitive` tool and `oncokb://levels/sensitive` resource list these levels.

## Therapeutic implications — resistance

| Level | OncoKB definition |
| --- | --- |
| R1 | Standard care biomarker predictive of resistance to an FDA-approved drug in this indication |
| R2 | Compelling clinical evidence supports the biomarker as being predictive of resistance to a drug |

The `levels_resistance` tool and `oncokb://levels/resistance` resource list these levels.
Resistance and sensitivity are separate: a variant can carry a sensitivity level in one
indication and a resistance level in another.

## Diagnostic implications

| Level | OncoKB definition |
| --- | --- |
| Dx1 | FDA and/or professional guideline-recognized biomarker required for diagnosis in this indication |
| Dx2 | FDA and/or professional guideline-recognized biomarker that supports diagnosis in this indication |
| Dx3 | Biomarker that may assist disease diagnosis in this indication based on clinical evidence |

The `levels_diagnostic` tool and `oncokb://levels/diagnostic` resource list these levels.

## Prognostic implications

| Level | OncoKB definition |
| --- | --- |
| Px1 | FDA and/or professional guideline-recognized biomarker prognostic in this indication based on well-powered studie(s) |
| Px2 | FDA and/or professional guideline-recognized biomarker prognostic in this indication based on a single or multiple small studies |
| Px3 | Biomarker is prognostic in this indication based on clinical evidence in well-powered studies |

The `levels_prognostic` tool and `oncokb://levels/prognostic` resource list these levels.

## FDA levels for tumor profiling NGS tests

These describe the FDA category of a test biomarker; they are not the same scale as the
therapeutic levels above.

| Level | OncoKB definition |
| --- | --- |
| Fda1 | Companion Diagnostics |
| Fda2 | Cancer Mutations with Evidence of Clinical Significance |
| Fda3 | Cancer Mutations with Potential of Clinical Significance |

The `levels` tool and `oncokb://levels` resource list all public levels, including these.
