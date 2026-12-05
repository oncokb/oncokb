package org.mskcc.cbio.oncokb.api.pub.v1;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.mskcc.cbio.oncokb.apiModels.annotation.*;
import org.mskcc.cbio.oncokb.controller.advice.ApiHttpErrorException;
import org.mskcc.cbio.oncokb.controller.advice.ExceptionTranslator;
import org.mskcc.cbio.oncokb.model.TumorType;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

public class TumorTypeValidatorTest {
    private TumorTypeValidator validator;
    private MockMvc mvc;
    private static final String[] PATHS = {
        "/annotate/mutations/byProteinChange", "/annotate/mutations/byGenomicChange",
        "/annotate/mutations/byHGVSg", "/annotate/mutations/byHGVSc",
        "/annotate/copyNumberAlterations", "/annotate/structuralVariants",
        "/annotate/germline/mutations/byGenomicChange", "/annotate/germline/mutations/byHGVSg",
        "/annotate/germline/mutations/byHGVSc"
    };

    @Before
    public void setup() {
        Set<String> known = new HashSet<>(Arrays.asList(
            "sem", "nsgct", "seminoma", "germ cell tumor", "mds/mpn", "all_solid_tumors"));
        validator = new TumorTypeValidator(name -> known.contains(name.toLowerCase(Locale.ROOT)) ? new TumorType() : null);
        AnnotationsApiController somatic = new AnnotationsApiController();
        somatic.tumorTypeValidator = validator;
        GermlineAnnotationsApiController germline = new GermlineAnnotationsApiController();
        germline.tumorTypeValidator = validator;
        mvc = MockMvcBuilders.standaloneSetup(somatic, germline)
            .setControllerAdvice(new ExceptionTranslator()).build();
    }

    @Test
    public void acceptsResolvedTypesAndTrimsLookup() throws Exception {
        for (String type : Arrays.asList("SEM", "nsgct", " Seminoma ", "Germ Cell Tumor", "MDS/MPN", "ALL_SOLID_TUMORS")) {
            validator.validate(type);
        }
    }

    @Test
    public void missingTypesDoNotNeedVocabularyLookup() throws Exception {
        TumorTypeValidator noLookup = new TumorTypeValidator(name -> { throw new AssertionError("Unexpected lookup"); });
        noLookup.validate(null);
        noLookup.validate("");
        noLookup.validate("  \t");
    }

    @Test
    public void unknownTypesReturnStructured400FromEveryGetRoute() throws Exception {
        for (String path : PATHS) {
            MockHttpServletRequestBuilder request = get(path).param("tumorType", "BLAH")
                .param("genomicLocation", "7,140453136,140453136,A,T")
                .param("hgvsg", "7:g.140453136A>T").param("hgvsc", "NM_004333.4:c.1799T>A")
                .param("copyNameAlterationType", "AMPLIFICATION").param("structuralVariantType", "FUSION").param("isFunctionalFusion", "true");
            assertInvalid(mvc.perform(request).andReturn(), path);
        }
    }

    @Test
    public void batchesRejectInvalidLaterItemBeforeDoingAnyAnnotation() throws Exception {
        for (String path : PATHS) {
            assertInvalid(mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content("[{\"tumorType\":\"SEM\"},{\"tumorType\":\"BLAH\"}]")).andReturn(), path);
        }
    }

    @Test
    public void emptyLocalBatchesRetainTheirSuccessfulResponse() throws Exception {
        // Genomic/HGVS batch handlers initialize database-backed annotation
        // services even for an empty input; those integration tests need data.
        for (String path : Arrays.asList("/annotate/mutations/byProteinChange", "/annotate/copyNumberAlterations", "/annotate/structuralVariants")) {
            assertEquals(path, 200, mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content("[]")).andReturn().getResponse().getStatus());
        }
    }

    @Test
    public void sampleEndpointRejectsInvalidParentOrNestedType() throws Exception {
        String[] bodies = {
            "[{\"tumorType\":\"BLAH\"}]",
            "[{\"mutations\":{\"proteinChange\":[{\"tumorType\":\"BLAH\"}]}}]",
            "[{\"mutations\":{\"genomicChange\":[{\"tumorType\":\"BLAH\"}]}}]",
            "[{\"mutations\":{\"hgvsg\":[{\"tumorType\":\"BLAH\"}]}}]",
            "[{\"mutations\":{\"cDnaChange\":[{\"tumorType\":\"BLAH\"}]}}]",
            "[{\"copyNumberAlterations\":[{\"tumorType\":\"BLAH\"}]}]",
            "[{\"structuralVariants\":[{\"tumorType\":\"BLAH\"}]}]"
        };
        for (String body : bodies) {
            assertInvalid(mvc.perform(post("/annotate/sample").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn(), body);
        }
    }

    @Test
    public void sampleParentOverridesChildTypeAsBefore() throws Exception {
        AnnotateSampleQuery sample = new AnnotateSampleQuery();
        sample.setTumorType("SEM");
        AnnotateMutationByProteinChangeQuery mutation = new AnnotateMutationByProteinChangeQuery();
        mutation.setTumorType("BLAH");
        sample.getMutations().setProteinChange(Collections.singletonList(mutation));
        validator.validateSamples(Collections.singletonList(sample));
        sample.setTumorType("");
        try {
            validator.validateSamples(Collections.singletonList(sample));
            fail("The child type must be validated when no parent overrides it");
        } catch (ApiHttpErrorException expected) {
            assertEquals(400, expected.getHttpStatus().value());
        }
    }

    @Test
    public void nullOptionalCollectionsAndMissingTypesAreAllowed() throws Exception {
        AnnotateSampleQuery sample = new AnnotateSampleQuery();
        sample.setMutations(null);
        sample.setCopyNumberAlterations(null);
        sample.setStructuralVariants(null);
        validator.validateSamples(Collections.singletonList(sample));
        validator.validateQueries(null);
    }

    private void assertInvalid(MvcResult result, String context) throws Exception {
        assertEquals(context, 400, result.getResponse().getStatus());
        assertTrue(context, result.getResponse().getContentAsString().contains("Unknown tumor type"));
        assertTrue(context, result.getResponse().getContentAsString().contains("BLAH"));
    }
}
