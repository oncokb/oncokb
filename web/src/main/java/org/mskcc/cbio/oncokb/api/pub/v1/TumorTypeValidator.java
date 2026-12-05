package org.mskcc.cbio.oncokb.api.pub.v1;

import java.util.List;
import java.util.function.Function;
import org.apache.commons.lang3.StringUtils;
import org.mskcc.cbio.oncokb.apiModels.annotation.AnnotationQuery;
import org.mskcc.cbio.oncokb.apiModels.annotation.AnnotateSampleQuery;
import org.mskcc.cbio.oncokb.controller.advice.ApiHttpErrorException;
import org.mskcc.cbio.oncokb.model.TumorType;
import org.mskcc.cbio.oncokb.util.ApplicationContextSingleton;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Validate against the same server-side vocabulary used for annotation. */
@Component
public class TumorTypeValidator {
    private final Function<String, TumorType> lookup;

    public TumorTypeValidator() {
        this(name -> ApplicationContextSingleton.getTumorTypeBo().getByName(name));
    }

    TumorTypeValidator(Function<String, TumorType> lookup) {
        this.lookup = lookup;
    }

    void validate(String tumorType) throws ApiHttpErrorException {
        // An omitted type intentionally requests cancer-independent annotation.
        if (StringUtils.isBlank(tumorType)) {
            return;
        }
        if (lookup.apply(tumorType.trim()) == null) {
            throw new ApiHttpErrorException(
                "Unknown tumor type \"" + tumorType + "\". Use an OncoTree code, name, main type or special tumor type recognized by this OncoKB server.",
                HttpStatus.BAD_REQUEST);
        }
    }

    void validateQueries(List<? extends AnnotationQuery> queries) throws ApiHttpErrorException {
        validateQueries(queries, null);
    }

    private void validateQueries(List<? extends AnnotationQuery> queries, String inheritedType) throws ApiHttpErrorException {
        if (queries == null) {
            return;
        }
        for (AnnotationQuery query : queries) {
            if (query != null) {
                // The existing sample endpoint overrides child types when its
                // parent type is nonempty. Validate the effective input only.
                validate(StringUtils.isEmpty(inheritedType) ? query.getTumorType() : inheritedType);
            }
        }
    }

    void validateSamples(List<AnnotateSampleQuery> samples) throws ApiHttpErrorException {
        for (AnnotateSampleQuery sample : samples) {
            if (sample == null) {
                continue;
            }
            String type = sample.getTumorType();
            validate(type);
            validateQueries(sample.getStructuralVariants(), type);
            validateQueries(sample.getCopyNumberAlterations(), type);
            AnnotateSampleQuery.MutationsQuery mutations = sample.getMutations();
            if (mutations != null) {
                validateQueries(mutations.getGenomicChange(), type);
                validateQueries(mutations.getProteinChange(), type);
                validateQueries(mutations.getHgvsg(), type);
                validateQueries(mutations.getcDnaChange(), type);
            }
        }
    }
}
