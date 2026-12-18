package org.mskcc.cbio.oncokb.apiModels;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.annotations.ApiModelProperty;
import org.mskcc.cbio.oncokb.model.Gene;

import java.util.HashSet;

/**
 * A Gene as the private API returns it: every field the public Gene has, plus fields that only the
 * OncoKB website should see. Gene itself is returned by the public APIs, so private fields are
 * added here and not on Gene.
 */
public class PrivateGene extends Gene {

    private Boolean refgenomeVariantMismatch = false;

    public PrivateGene() {
    }

    /**
     * Copies the gene's public fields. Keep this in step with Gene when a field is added there.
     */
    public PrivateGene(Gene gene) {
        this.setEntrezGeneId(gene.getEntrezGeneId());
        this.setHugoSymbol(gene.getHugoSymbol());
        this.setGeneType(gene.getGeneType());
        this.setGrch37Isoform(gene.getGrch37Isoform());
        this.setGrch37RefSeq(gene.getGrch37RefSeq());
        this.setGrch38Isoform(gene.getGrch38Isoform());
        this.setGrch38RefSeq(gene.getGrch38RefSeq());
        this.setGeneAliases(gene.getGeneAliases() == null ? null : new HashSet<>(gene.getGeneAliases()));
        this.setGenesets(gene.getGenesets() == null ? null : new HashSet<>(gene.getGenesets()));
        this.setHasRefgenomeVariantMismatch(gene.getHasRefgenomeVariantMismatch());
        this.refgenomeVariantMismatch = Boolean.TRUE.equals(gene.getHasRefgenomeVariantMismatch());
    }

    @ApiModelProperty(value = "True when at least one of the gene's variants is named differently on GRCh37 and GRCh38")
    @JsonProperty("refgenomeVariantMismatch")
    public Boolean getRefgenomeVariantMismatch() {
        return refgenomeVariantMismatch;
    }

    public void setRefgenomeVariantMismatch(Boolean refgenomeVariantMismatch) {
        this.refgenomeVariantMismatch = refgenomeVariantMismatch;
    }
}
