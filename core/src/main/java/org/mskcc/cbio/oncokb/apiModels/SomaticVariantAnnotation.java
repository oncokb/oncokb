package org.mskcc.cbio.oncokb.apiModels;

import org.mskcc.cbio.oncokb.model.Alteration;
import org.mskcc.cbio.oncokb.model.CancerHotspot;
import org.mskcc.cbio.oncokb.model.SomaticIndicatorQueryResp;

import java.util.ArrayList;
import java.util.List;

/**
 * Created by Hongxin Zhang on 2019-07-18.
 */
public class SomaticVariantAnnotation extends SomaticIndicatorQueryResp {
    private String background;
    private AlternativeOncoKbVariant alternativeOncoKbVariant;

    private Alteration alteration;
    private String otherRefgenomeAlteration;

    private Boolean VUE = false;
    private VariantValidation variantValidation;
    private List<VariantAnnotationTumorType> tumorTypes = new ArrayList<>();
    private CancerHotspot cancerHotspot;

    public SomaticVariantAnnotation() {
    }

    public SomaticVariantAnnotation(SomaticIndicatorQueryResp indicatorQueryResp) {
        this.setQuery(indicatorQueryResp.getQuery());
        this.setGeneExist(indicatorQueryResp.getGeneExist());
        this.setVariantExist(indicatorQueryResp.getVariantExist());
        this.setAlleleExist(indicatorQueryResp.getAlleleExist());
        this.setOncogenic(indicatorQueryResp.getOncogenic());
        this.setMutationEffect(indicatorQueryResp.getMutationEffect());
        this.setHighestSensitiveLevel(indicatorQueryResp.getHighestSensitiveLevel());
        this.setHighestResistanceLevel(indicatorQueryResp.getHighestResistanceLevel());
        this.setHighestDiagnosticImplicationLevel(indicatorQueryResp.getHighestDiagnosticImplicationLevel());
        this.setHighestPrognosticImplicationLevel(indicatorQueryResp.getHighestPrognosticImplicationLevel());
        this.setHighestFdaLevel(indicatorQueryResp.getHighestFdaLevel());
        this.setOtherSignificantSensitiveLevels(indicatorQueryResp.getOtherSignificantSensitiveLevels());
        this.setOtherSignificantResistanceLevels(indicatorQueryResp.getOtherSignificantResistanceLevels());
        this.setVUS(indicatorQueryResp.getVUS());
        this.setExon(indicatorQueryResp.getExon());
        this.setHotspot(indicatorQueryResp.getHotspot());
        this.setGeneSummary(indicatorQueryResp.getGeneSummary());
        this.setVariantSummary(indicatorQueryResp.getVariantSummary());
        this.setTumorTypeSummary(indicatorQueryResp.getTumorTypeSummary());
        this.setDiagnosticSummary(indicatorQueryResp.getDiagnosticSummary());
        this.setPrognosticSummary(indicatorQueryResp.getPrognosticSummary());
        this.setDiagnosticImplications(indicatorQueryResp.getDiagnosticImplications());
        this.setPrognosticImplications(indicatorQueryResp.getPrognosticImplications());
        this.setTreatments(indicatorQueryResp.getTreatments());
        this.setDataVersion(indicatorQueryResp.getDataVersion());
        this.setLastUpdate(indicatorQueryResp.getLastUpdate());
    }

    public String getBackground() {
        return background;
    }

    public void setBackground(String background) {
        this.background = background;
    }

    public AlternativeOncoKbVariant getAlternativeOncoKbVariant() {
        return alternativeOncoKbVariant;
    }

    public void setAlternativeOncoKbVariant(AlternativeOncoKbVariant alternativeOncoKbVariant) {
        this.alternativeOncoKbVariant = alternativeOncoKbVariant;
    }

    public Boolean getVUE() {
        return VUE;
    }

    public void setVUE(Boolean VUE) {
        this.VUE = VUE;
    }

    public VariantValidation getVariantValidation() {
        return variantValidation;
    }

    public void setVariantValidation(VariantValidation variantValidation) {
        this.variantValidation = variantValidation;
    }

    public List<VariantAnnotationTumorType> getTumorTypes() {
        return tumorTypes;
    }

    public void setTumorTypes(List<VariantAnnotationTumorType> tumorTypes) {
        this.tumorTypes = tumorTypes;
    }


    public Alteration getAlteration() {
        return this.alteration;
    }

    public void setAlteration(Alteration alteration) {
        this.alteration = alteration;
    }

    /**
     * The name of the same variant on the other reference genome, when it is curated under a different
     * name there (e.g. MYD88 L265P on GRCh37 is L252P on GRCh38). Null otherwise.
     */
    public String getOtherRefgenomeAlteration() {
        return otherRefgenomeAlteration;
    }

    public void setOtherRefgenomeAlteration(String otherRefgenomeAlteration) {
        this.otherRefgenomeAlteration = otherRefgenomeAlteration;
    }

    public CancerHotspot getCancerHotspot() {
        return cancerHotspot;
    }

    public void setCancerHotspot(CancerHotspot cancerHotspot) {
        this.cancerHotspot = cancerHotspot;
    }
}
