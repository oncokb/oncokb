package org.mskcc.cbio.oncokb.util;

import org.apache.commons.lang3.StringUtils;
import org.mskcc.cbio.oncokb.apiModels.ValidationError;
import org.mskcc.cbio.oncokb.apiModels.VariantValidation;
import org.mskcc.cbio.oncokb.cache.CacheFetcher;
import org.mskcc.cbio.oncokb.model.Alteration;
import org.mskcc.cbio.oncokb.model.Gene;
import org.mskcc.cbio.oncokb.model.VariantValidationStatus;
import org.mskcc.cbio.oncokb.model.ReferenceGenome;
import org.mskcc.cbio.oncokb.model.VariantAnnotationMessageType;
import org.oncokb.oncokb_transcript.ApiException;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.mskcc.cbio.oncokb.Constants.DEFAULT_REFERENCE_GENOME;

/**
 * Obtains the OncoKB canonical protein sequence for a gene and reports what {@link ProteinChangeValidator}
 * makes of a queried protein change against it. {@link ProteinChangeValidator} itself is pure, so this is
 * where the sequence lookup and its failure modes live, shared by every endpoint that reports validation.
 *
 * <p>An alteration OncoKB itself curates is never checked, whatever it looks like. See
 * {@link #isCurated(ReferenceGenome, Gene, String)}.
 */
public final class ProteinChangeValidationUtils {

    private ProteinChangeValidationUtils() {}

    /**
     * The annotation-path entry point: the reasons the queried protein change cannot exist on the OncoKB
     * canonical sequence, empty when there is nothing to report. Returned as a list so it composes with the
     * other checks an annotated query collects; the protein-change check itself reports at most one.
     *
     * <p>Unlike {@link #validate}, this only consults the protein-sequence cache warmed at startup and never
     * reaches for the transcript service, so it is safe to call on every annotated query. A gene with no
     * cached sequence — including the case where the cache never loaded — is simply left unchecked, which
     * annotates as usual rather than failing the query. So is an alteration OncoKB curates.
     */
    public static List<ValidationError> getProteinChangeValidationErrors(ReferenceGenome referenceGenome, Gene gene, String proteinChange) {
        if (gene == null || gene.getEntrezGeneId() == null || !CacheUtils.isProteinSequenceCached()) {
            return Collections.emptyList();
        }
        if (isCurated(referenceGenome, gene, proteinChange)) {
            return Collections.emptyList();
        }
        ReferenceGenome rg = referenceGenome == null ? DEFAULT_REFERENCE_GENOME : referenceGenome;
        String canonicalSequence = CacheUtils.getProteinSequence(rg, gene.getEntrezGeneId());
        if (StringUtils.isEmpty(canonicalSequence)) {
            return Collections.emptyList();
        }
        return ProteinChangeValidator.validate(rg, gene.getHugoSymbol(), proteinChange, canonicalSequence)
            .map(Collections::singletonList)
            .orElse(Collections.emptyList());
    }

    /**
     * Returns an INVALID validation when the query disagrees with the canonical sequence, an UNCHECKED one
     * when the sequence could not be obtained, and null when the query agrees, is curated, or is not a
     * reference-bearing protein change. Callers that rewrite the query before annotating layer their own
     * NORMALIZED status on top of this result.
     */
    public static VariantValidation validate(CacheFetcher cacheFetcher, ReferenceGenome referenceGenome, Gene gene, String proteinChange) {
        if (gene == null) {
            return null;
        }
        if (isCurated(referenceGenome, gene, proteinChange)) {
            return null;
        }
        if (!cacheFetcher.isTranscriptServiceEnabled()) {
            return unchecked(VariantAnnotationMessageType.TRANSCRIPT_SERVICE_DISABLED);
        }
        ReferenceGenome rg = referenceGenome == null ? DEFAULT_REFERENCE_GENOME : referenceGenome;
        String canonicalSequence;
        try {
            canonicalSequence = cacheFetcher.getCanonicalProteinSequence(referenceGenome, gene);
        } catch (ApiException e) {
            return unchecked(VariantAnnotationMessageType.TRANSCRIPT_SERVICE_UNAVAILABLE);
        }
        if (StringUtils.isEmpty(canonicalSequence)) {
            return unchecked(VariantAnnotationMessageType.NO_PROTEIN_SEQUENCE);
        }

        Optional<ValidationError> invalid =
            ProteinChangeValidator.validate(rg, gene.getHugoSymbol(), proteinChange, canonicalSequence);
        return invalid
            .map(error -> new VariantValidation(VariantValidationStatus.INVALID,
                VariantAnnotationMessageType.INVALID_PROTEIN_CHANGE,
                error.getMessage() + curatedOnOtherReferenceGenomeNote(rg, gene, proteinChange)))
            .orElse(null);
    }

    /**
     * When the query is invalid on this genome's canonical transcript but the same alteration is curated
     * for the gene on the other reference genome, the caller likely used the wrong genome, so point them
     * at it. Empty otherwise.
     */
    private static String curatedOnOtherReferenceGenomeNote(ReferenceGenome rg, Gene gene, String proteinChange) {
        ReferenceGenome other = rg == ReferenceGenome.GRCh37 ? ReferenceGenome.GRCh38 : ReferenceGenome.GRCh37;
        Alteration curated = findCurated(other, gene, proteinChange);
        if (curated == null) {
            return "";
        }
        return " However, " + gene.getHugoSymbol() + " " + curated.getAlteration()
            + " is curated on the OncoKB " + other + " canonical transcript";
    }

    private static boolean isCurated(ReferenceGenome referenceGenome, Gene gene, String proteinChange) {
        return findCurated(referenceGenome, gene, proteinChange) != null;
    }

    private static Alteration findCurated(ReferenceGenome referenceGenome, Gene gene, String proteinChange) {
        if (StringUtils.isEmpty(proteinChange)) {
            return null;
        }
        return AlterationUtils.findAlterationWithGeneticType(
            referenceGenome, gene, proteinChange, AlterationUtils.getAllAlterations(referenceGenome, gene), null);
    }

    private static VariantValidation unchecked(VariantAnnotationMessageType messageType) {
        return new VariantValidation(VariantValidationStatus.UNCHECKED, messageType, null);
    }
}
