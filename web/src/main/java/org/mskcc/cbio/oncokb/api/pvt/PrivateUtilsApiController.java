package org.mskcc.cbio.oncokb.api.pvt;

import com.mysql.jdbc.StringUtils;
import io.swagger.annotations.ApiParam;
import org.genome_nexus.client.GenomicLocation;
import org.genome_nexus.client.TranscriptConsequenceSummary;
import org.mskcc.cbio.oncokb.apiModels.*;
import org.mskcc.cbio.oncokb.apiModels.GenomicIndicator;
import org.mskcc.cbio.oncokb.apiModels.annotation.AnnotateMutationByGenomicChangeQuery;
import org.mskcc.cbio.oncokb.apiModels.annotation.AnnotateMutationByHGVSgQuery;
import org.mskcc.cbio.oncokb.apiModels.download.DownloadAvailability;
import org.mskcc.cbio.oncokb.apiModels.download.FileExtension;
import org.mskcc.cbio.oncokb.apiModels.download.FileName;
import org.mskcc.cbio.oncokb.apiModels.ensembl.EnsemblGene;
import org.mskcc.cbio.oncokb.bo.AlterationBo;
import org.mskcc.cbio.oncokb.bo.PortalAlterationBo;
import org.mskcc.cbio.oncokb.cache.CacheFetcher;
import org.mskcc.cbio.oncokb.controller.advice.ApiHttpErrorException;
import org.mskcc.cbio.oncokb.genomenexus.GNVariantAnnotationType;
import org.mskcc.cbio.oncokb.model.*;
import org.mskcc.cbio.oncokb.model.TumorType;
import org.mskcc.cbio.oncokb.model.genomeNexus.TranscriptSummaryAlterationResult;
import org.mskcc.cbio.oncokb.bo.OncokbTranscriptService;
import org.mskcc.cbio.oncokb.util.*;
import org.oncokb.oncokb_transcript.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.xml.sax.SAXException;

import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.isEmpty;
import static org.mskcc.cbio.oncokb.util.GitHubUtils.getOncoKBSqlDumpFileName;
import static org.mskcc.cbio.oncokb.util.GitHubUtils.getOncoKBTranscriptSqlDumpFileName;
import static org.mskcc.cbio.oncokb.util.HttpUtils.getDataDownloadResponseEntity;

/**
 * Created by Hongxin on 10/28/16.
 */
@Controller
public class PrivateUtilsApiController implements PrivateUtilsApi {
    @Autowired
    CacheFetcher cacheFetcher;

    @Override
    public ResponseEntity<List<String>> utilsSuggestedVariantsGet() {
        HttpStatus status = HttpStatus.OK;

        List<String> variants = new ArrayList<>(AlterationUtils.getGeneralVariants());

        return new ResponseEntity<>(variants, status);
    }

    @Override
    public ResponseEntity<Boolean> utilsHotspotMutationGet(
        @ApiParam(value = "Gene hugo symbol") @RequestParam(value = "hugoSymbol") String hugoSymbol
        , @ApiParam(value = "Variant name") @RequestParam(value = "variant") String variant
    ) {
        HttpStatus status = HttpStatus.OK;

        Boolean isHotspot = false;

        Alteration alteration = AlterationUtils.getAlteration(hugoSymbol, variant, null, null, null, null, null, false);

        if (alteration != null) {
            isHotspot = HotspotUtils.isHotspot(alteration);
        }

        return new ResponseEntity<>(isHotspot, status);
    }

    @Override
    public ResponseEntity<GeneNumber> utilsNumbersGeneGet(
        @ApiParam(value = "The gene symbol used in Human Genome Organisation.", required = true) @PathVariable("hugoSymbol") String hugoSymbol
        ,@ApiParam(value = "false") @RequestParam(value = "germline", required = false) Boolean germline
    ) {
        HttpStatus status = HttpStatus.OK;
        Set<GeneNumber> geneNumbers = NumberUtils.getGeneNumberListWithLevels(Collections.singleton(GeneUtils.getGeneByHugoSymbol(hugoSymbol)), LevelUtils.getPublicLevels(), germline != null && germline);
        GeneNumber geneNumber = null;

        if (geneNumbers.size() == 1) {
            geneNumber = geneNumbers.iterator().next();
            // The gene page needs refgenome_variant_mismatch, which the public Gene leaves out.
            if (geneNumber.getGene() != null) {
                geneNumber.setGene(new PrivateGene(geneNumber.getGene()));
            }
        } else {
            status = HttpStatus.NO_CONTENT;
        }

        return new ResponseEntity<>(geneNumber, status);
    }

    @Override
    public ResponseEntity<Set<GeneNumber>> utilsNumbersGenesGet() {

        Set<GeneNumber> genes = new HashSet<>();

        if (CacheUtils.getNumbers("genes") == null) {
            genes = NumberUtils.getAllGeneNumberListByLevels(LevelUtils.getPublicLevels(), false);
            CacheUtils.setNumbers("genes", genes);
        } else {
            genes = (Set<GeneNumber>) CacheUtils.getNumbers("genes");
        }
        return new ResponseEntity<>(genes, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<MainNumber> utilsNumbersMainGet() {
        MainNumber mainNumber = new MainNumber();


        if (CacheUtils.getNumbers("main") == null) {
            Set<Gene> allGenes = CacheUtils.getAllGenes();
            Integer numRealGenes = 0;
            for (Gene gene : allGenes) {
                if (gene.getEntrezGeneId() > 0)
                    numRealGenes++;
            }
            mainNumber.setGene(numRealGenes);

            List<Alteration> alterations = new ArrayList<>(AlterationUtils.getAllAlterations());
            alterations = AlterationUtils.excludeVUS(alterations);
            alterations = AlterationUtils.excludeInferredAlterations(alterations);

            mainNumber.setAlteration(alterations.size());
            Set<Evidence> evidences = CacheUtils.getAllEvidences();
            Set<TumorType> treatmentTumorTypes = new HashSet<>();
            for (Evidence evidence : evidences) {
                if (evidence.getLevelOfEvidence() != null && !evidence.getCancerTypes().isEmpty()
                    && !evidence.getForGermline()) {
                    treatmentTumorTypes.addAll(evidence.getCancerTypes());
                }
            }
            mainNumber.setTumorType(treatmentTumorTypes.size());
            mainNumber.setDrug(NumberUtils.getDrugsCountByLevels(LevelUtils.getPublicLevels()));
            CacheUtils.setNumbers("main", mainNumber);
        } else {
            mainNumber = (MainNumber) CacheUtils.getNumbers("main");
        }

        return new ResponseEntity<>(mainNumber, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<Set<LevelNumber>> utilsNumbersLevelsGet() {
        Set<LevelNumber> genes = new HashSet<>();


        if (CacheUtils.getNumbers("levels") == null) {
            genes = NumberUtils.getLevelNumberListByLevels(LevelUtils.getPublicLevels());
            CacheUtils.setNumbers("levels", genes);
        } else {
            genes = (Set<LevelNumber>) CacheUtils.getNumbers("levels");
        }

        return new ResponseEntity<>(genes, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<Map<String, Boolean>> validateTrials(@ApiParam(value = "NCTID list") @RequestParam(value = "nctIds") List<String> nctIds) throws ParserConfigurationException, SAXException, IOException {
        return new ResponseEntity<>(MainUtils.validateTrials(nctIds), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<MatchVariantResult>> validateVariantExamplePost(@ApiParam(value = "List of queries. Please see swagger.json for request body format.", required = true) @RequestBody(required = true) MatchVariantRequest body) {
        List<MatchVariantResult> results = new ArrayList<>();

        for (Query query : body.getQueries()) {
            MatchVariantResult matchVariantResult = new MatchVariantResult();
            matchVariantResult.setQuery(query);
            Set<MatchVariant> match = new HashSet<>();

            for (MatchVariant matchVariantRequestVariant : body.getOncokbVariants()) {
                if (query.getHugoSymbol().equals(matchVariantRequestVariant.getHugoSymbol())) {
                    boolean isMatch = matchVariant(query.getHugoSymbol(), query.getReferenceGenome(), matchVariantRequestVariant.getAlteration(), query.getAlteration());
                    if (isMatch) {
                        match.add(matchVariantRequestVariant);
                    }
                }
            }
            matchVariantResult.setResult(match);
            results.add(matchVariantResult);
        }
        return new ResponseEntity<>(results, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<TumorType>> utilsTumorTypesGet() {
        return new ResponseEntity<>(ApplicationContextSingleton.getTumorTypeBo().getAllTumorTypes(), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<Map<String, Boolean>> validateVariantExampleGet(String hugoSymbol, String referenceGenome, String variant, String examples) throws ParserConfigurationException, SAXException, IOException {
        Map<String, Boolean> validation = new HashMap<>();
        ReferenceGenome matchedRG = null;
        if (!isEmpty(referenceGenome)) {
            matchedRG = MainUtils.searchEnum(ReferenceGenome.class, referenceGenome);
            if (matchedRG == null) {
                return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
            }
        }
        for (String example : examples.split(",")) {
            validation.put(example, matchVariant(hugoSymbol, matchedRG, variant, example));
        }
        return new ResponseEntity<>(validation, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<GenomicIndicatorQueryResp>> utilsGenomicIndicatorsPost(@RequestBody(required = true) List<GenomicIndicatorQuery> body) throws ApiHttpErrorException {
        if (body == null) {
            throw new ApiHttpErrorException("The request body is missing.", HttpStatus.BAD_REQUEST);
        }

        List<GenomicIndicatorQueryResp> resps = new ArrayList<>();
        for (GenomicIndicatorQuery query : body) {
            if (query == null || isEmpty(query.getHugoSymbol())) {
                throw new ApiHttpErrorException("hugoSymbol is missing.", HttpStatus.BAD_REQUEST);
            }
            if (isEmpty(query.getVariant())) {
                throw new ApiHttpErrorException("variant is missing.", HttpStatus.BAD_REQUEST);
            }

            GenomicIndicatorQueryResp resp = new GenomicIndicatorQueryResp();
            resp.setQuery(query);
            resp.setGenomicIndicators(getGenomicIndicators(query.getHugoSymbol(), query.getVariant(), query.getInheritanceMechanisms()));
            resps.add(resp);
        }

        return new ResponseEntity<>(resps, HttpStatus.OK);
    }

    private List<GenomicIndicator> getGenomicIndicators(String hugoSymbol, String variant, List<InheritanceMechanism> inheritanceMechanisms) {
        Gene gene = GeneUtils.getGeneByHugoSymbol(hugoSymbol);

        List<Evidence> genomicIndicatorEvidences = EvidenceUtils.getGenomicIndicatorsByGeneAndAlteration(gene, variant);
        List<GenomicIndicator> genomicIndicators = IndicatorUtils.toGenomicIndicatorsFromEvidence(genomicIndicatorEvidences);
        return IndicatorUtils.filterGenomicIndicatorsByInheritanceMechanisms(genomicIndicators, inheritanceMechanisms);
    }

    private boolean matchVariant(String hugoSymbol, ReferenceGenome referenceGenome, String variant, String example) {
        Gene gene = GeneUtils.getGeneByHugoSymbol(hugoSymbol);
        boolean isMatched = false;
        if (gene != null) {
            AlterationBo alterationBo = ApplicationContextSingleton.getAlterationBo();
            boolean isGeneralAlteration = AlterationUtils.isGeneralAlterations(variant);

            Alteration oncokbVariant = new Alteration();
            oncokbVariant.setGene(gene);
            oncokbVariant.setAlteration(variant);
            oncokbVariant.setName(variant);
            // Annotate OncoKB variant
            AlterationUtils.annotateAlteration(oncokbVariant, variant);

            example = example.trim();
            Alteration exampleVariant = new Alteration();
            exampleVariant.setGene(gene);
            exampleVariant.setAlteration(example);
            exampleVariant.setName(example);
            AlterationUtils.annotateAlteration(exampleVariant, example);

            LinkedHashSet<Alteration> relevantAlterations = new LinkedHashSet<>();
            if (isGeneralAlteration) {
                List<Alteration> allAlterations = AlterationUtils.getAllAlterations(referenceGenome, gene);

                // If the general alteration is not annotated system, at least we need to add
                // it into the list for mapping.
                Alteration exactMatch = AlterationUtils.findAlteration(gene, referenceGenome, variant, false);
                if (exactMatch == null) {
                    allAlterations.add(oncokbVariant);
                }
                relevantAlterations = alterationBo.findRelevantAlterations(referenceGenome, exampleVariant, allAlterations, true);
                for (Alteration alteration : relevantAlterations) {
                    if (alteration.getAlteration().toLowerCase().equals(variant.toLowerCase())) {
                        isMatched = true;
                        break;
                    }
                }
            } else {
                relevantAlterations = alterationBo.findRelevantAlterations(referenceGenome, exampleVariant, Collections.singletonList(oncokbVariant), false);


                // We should not do alternative allele rule in here
                List<Alteration> alternativeAlleles = AlterationUtils.getAlleleAlterations(referenceGenome, exampleVariant, Collections.singletonList(oncokbVariant));
                relevantAlterations.removeAll(alternativeAlleles);

                isMatched = relevantAlterations.size() > 0;
            }
        }
        return isMatched;
    }

    @Override
    public ResponseEntity<Map<LevelOfEvidence, Set<Evidence>>> utilsEvidencesByLevelsGet(
        @ApiParam(value = "false") @RequestParam(value = "germline", required = false) Boolean germline
    ) {
        return new ResponseEntity<>(getEvidencesByLevels(germline), HttpStatus.OK);
    }

    private Map<LevelOfEvidence, Set<Evidence>> getEvidencesByLevels(Boolean germline) {
        Map<Gene, Set<Evidence>> evidences = EvidenceUtils.getAllGeneBasedEvidences();

        Map<LevelOfEvidence, Set<Evidence>> result = new HashMap<>();

        for (Map.Entry<Gene, Set<Evidence>> entry : evidences.entrySet()) {
            for (Evidence evidence : entry.getValue()) {
                if (germline != null && !germline.equals(evidence.getForGermline())) {
                    continue;
                }
                LevelOfEvidence level = evidence.getLevelOfEvidence();
                if (level != null && LevelUtils.getPublicLevels().contains(level)) {
                    if (!result.containsKey(level)) {
                        result.put(level, new HashSet<Evidence>());
                    }
                    if (evidence.getGene().getHugoSymbol().equals("ESR1")) {
                        evidence = MainUtils.convertSpecialESR1Evidence(evidence);
                    }
                    Evidence updatedEvidence = new Evidence(evidence, null);
                    if (updatedEvidence.getRelevantCancerTypes() == null || updatedEvidence.getRelevantCancerTypes().size() == 0) {
                        updatedEvidence.setRelevantCancerTypes(TumorTypeUtils.findEvidenceRelevantCancerTypes(updatedEvidence));
                    }
                    result.get(level).add(updatedEvidence);
                }
            }
        }
        return result;
    }

    @Override
    public ResponseEntity<List<TumorType>> utilRelevantTumorTypesGet(
        @ApiParam(value = "OncoTree tumor type name/main type/code") @RequestParam(value = "tumorType") String tumorType
    ) {
        return new ResponseEntity<>(TumorTypeUtils.findRelevantTumorTypes(tumorType), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<TumorType>> utilRelevantCancerTypesPost(
        @ApiParam(value = "Level of Evidence") @RequestParam(value = "levelOfEvidence", required = false) LevelOfEvidence levelOfEvidence,
        @ApiParam(value = "List of queries.", required = true) @RequestBody List<RelevantCancerTypeQuery> body
    ) {
        boolean isLevelBased = levelOfEvidence != null;
        RelevantTumorTypeDirection direction = levelOfEvidence != null && levelOfEvidence.equals(LevelOfEvidence.LEVEL_Dx1) ? RelevantTumorTypeDirection.UPWARD : RelevantTumorTypeDirection.DOWNWARD;
        Set<TumorType> tumorTypes = body.stream()
            .map(relevantCancerTypeQuery -> {
                if (StringUtils.isNullOrEmpty(relevantCancerTypeQuery.getCode())) {
                    if (isLevelBased) {
                        List<TumorType> queries = ApplicationContextSingleton.getTumorTypeBo().getAllTumorTypes();
                        if (direction.equals(RelevantTumorTypeDirection.UPWARD)) {
                            queries = TumorTypeUtils.findRelevantTumorTypes(relevantCancerTypeQuery.getMainType(), true, direction);
                        } else {
                            queries = queries.stream().filter(tumorType -> !StringUtils.isNullOrEmpty(tumorType.getMainType()) && tumorType.getMainType().equals(relevantCancerTypeQuery.getMainType())).collect(Collectors.toList());
                        }
                        return queries.stream().filter(tumorType -> tumorType.getLevel() >= 0).collect(Collectors.toSet());
                    } else {
                        return TumorTypeUtils.findRelevantTumorTypes(relevantCancerTypeQuery.getMainType(), true, direction);
                    }
                } else {
                    Set<TumorType> relevantTumorTypes = TumorTypeUtils.findRelevantTumorTypes(relevantCancerTypeQuery.getCode(), false, direction).stream().filter(tumorType -> tumorType.getLevel() > 0).collect(Collectors.toSet());
                    if (isLevelBased) {
                        return relevantTumorTypes.stream().filter(tumorType -> tumorType.getLevel() > 0).collect(Collectors.toSet());
                    } else {
                        return relevantTumorTypes;
                    }
                }
            })
            .flatMap(Collection::stream)
            .collect(Collectors.toSet());

        return new ResponseEntity<>(
            new ArrayList<>(tumorTypes)
            , HttpStatus.OK
        );
    }

    @Override
    public ResponseEntity<List<Alteration>> utilRelevantAlterationsGet(
        @ApiParam(value = "Reference genome, either GRCh37 or GRCh38. The default is GRCh37", defaultValue = "GRCh37") @RequestParam(value = "referenceGenome", required = false, defaultValue = "GRCh37") String referenceGenome
        , @ApiParam(value = "alteration") @RequestParam(value = "entrezGeneId") Integer entrezGeneId
        , @ApiParam(value = "alteration") @RequestParam(value = "alteration") String alteration
    ) {
        ReferenceGenome matchedRG = null;
        if (!isEmpty(referenceGenome)) {
            matchedRG = MainUtils.searchEnum(ReferenceGenome.class, referenceGenome);
            if (matchedRG == null) {
                return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
            }
        }
        Gene gene = GeneUtils.getGeneByEntrezId(entrezGeneId);
        if (gene == null) {
            return ResponseEntity.ok(new ArrayList<>());
        }
        Alteration alt = AlterationUtils.getAlteration(gene.getHugoSymbol(), alteration, null, null, null, null, matchedRG, false);
        Set<Alteration> relevantAlts = new LinkedHashSet<>();
        if (AlterationUtils.isCategoricalAlteration(alt.getAlteration())) {
            relevantAlts = ApplicationContextSingleton.getAlterationBo().findRelevantAlterationsForCategoricalAlt(matchedRG, alt, AlterationUtils.getAllAlterations(matchedRG, alt.getGene()));
        } else {
            relevantAlts = ApplicationContextSingleton.getAlterationBo().findRelevantAlterations(matchedRG, alt, false);
        }
        return ResponseEntity.ok(new ArrayList<>(relevantAlts));
    }

    @Override
    public ResponseEntity<SomaticVariantAnnotation> utilHotspotAnnotationGet(
        @ApiParam(value = "hugoSymbol") @RequestParam(value = "hugoSymbol", required = false) String hugoSymbol
        , @ApiParam(value = "entrezGeneId") @RequestParam(value = "entrezGeneId", required = false) Integer entrezGeneId
        , @ApiParam(value = "Hotspot residue. Example: V600, X307 or 27-42") @RequestParam(value = "residue", required = false) String residue
        , @ApiParam(value = "An alteration on the hotspot, used when residue is not given. Example: V600E, K459del or X307_splice") @RequestParam(value = "alteration", required = false) String alteration
        , @ApiParam(value = "Reference genome, either GRCh37 or GRCh38. The default is GRCh37", defaultValue = "GRCh37") @RequestParam(value = "referenceGenome", required = false, defaultValue = "GRCh37") String referenceGenome
    ) {
        if (isEmpty(residue) && isEmpty(alteration)) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
        ReferenceGenome matchedRG = MainUtils.searchEnum(ReferenceGenome.class, referenceGenome);
        if (matchedRG == null) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
        Gene gene = GeneUtils.getGene(entrezGeneId, hugoSymbol);
        if (gene == null) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }
        CancerHotspot hotspot;
        if (!isEmpty(residue)) {
            hotspot = HotspotUtils.getHotspot(gene, residue);
        } else {
            Alteration alterationModel = AlterationUtils.getAlteration(gene.getHugoSymbol(), AlterationUtils.resolveProteinAlterationShort(alteration), null, null, null, null, matchedRG, false);
            hotspot = HotspotUtils.getMatchedHotspot(alterationModel);
        }
        if (hotspot == null) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }

        // Keep the curated alterations' protein position order; the client sorts by oncogenicity
        List<Alteration> curatedAlterations = HotspotUtils.getCuratedAlterations(gene, hotspot);
        Map<Alteration, BiologicalVariant> variantByAlteration = new HashMap<>();
        for (BiologicalVariant variant : MainUtils.getBiologicalVariants(gene, curatedAlterations, false)) {
            variantByAlteration.put(variant.getVariant(), variant);
        }
        List<BiologicalVariant> curatedVariants = new ArrayList<>();
        for (Alteration curatedAlteration : curatedAlterations) {
            if (variantByAlteration.containsKey(curatedAlteration)) {
                curatedVariants.add(variantByAlteration.get(curatedAlteration));
            }
        }
        hotspot.setCuratedVariants(curatedVariants);

        Query query = new Query();
        query.setHugoSymbol(gene.getHugoSymbol());
        query.setEntrezGeneId(gene.getEntrezGeneId());
        query.setAlteration(hotspot.getName());
        query.setGermline(false);

        MutationEffectResp mutationEffect = HotspotUtils.getMutationEffect(hotspot);

        SomaticVariantAnnotation annotation = new SomaticVariantAnnotation();
        annotation.setQuery(query);
        annotation.setGeneExist(true);
        annotation.setHotspot(true);
        annotation.setOncogenic(Oncogenicity.LIKELY.getOncogenic());
        annotation.setMutationEffect(mutationEffect);
        annotation.setGeneSummary(SummaryUtils.getGeneSummaryByGeneticType(gene, gene.getHugoSymbol(), false));
        annotation.setVariantSummary(SummaryUtils.cancerHotspotSummary(hotspot));
        annotation.setCancerHotspot(hotspot);
        annotation.setDataVersion(MainUtils.getDataVersion());
        annotation.setLastUpdate(MainUtils.getDataVersionDate());

        Set<Evidence> background = EvidenceUtils.getEvidenceByGeneAndEvidenceTypes(gene, Collections.singleton(EvidenceType.GENE_BACKGROUND));
        if (background.size() > 0) {
            annotation.setBackground(CplUtils.annotateGene(background.iterator().next().getDescription(), gene.getHugoSymbol()));
        }

        return new ResponseEntity<>(annotation, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<SomaticVariantAnnotation> utilVariantAnnotationGet(
        @ApiParam(value = "hugoSymbol") @RequestParam(value = "hugoSymbol", required = false) String hugoSymbol
        , @ApiParam(value = "entrezGeneId") @RequestParam(value = "entrezGeneId", required = false) Integer entrezGeneId
        , @ApiParam(value = "Reference genome, either GRCh37 or GRCh38. The default is GRCh37", defaultValue = "GRCh37") @RequestParam(value = "referenceGenome", required = false, defaultValue = "GRCh37") String referenceGenome
        , @ApiParam(value = "Alteration") @RequestParam(value = "alteration", required = false) String alteration
        , @ApiParam(value = "HGVS genomic format. Example: 7:g.140453136A>T") @RequestParam(value = "hgvsg", required = false) String hgvsg
        , @ApiParam(value = "Genomic change format. Example: 7,140453136,140453136,A,T") @RequestParam(value = "genomicChange", required = false) String genomicChange
        , @ApiParam(value = "OncoTree tumor type name/main type/code") @RequestParam(value = "tumorType", required = false) String tumorType) throws ApiException, org.genome_nexus.ApiException {
        List<TumorType> relevantTumorTypes = TumorTypeUtils.findRelevantTumorTypes(tumorType);
        TumorType matchedTumorType = ApplicationContextSingleton.getTumorTypeBo().getByName(tumorType);

        String originalAlteration = alteration;
        List<ProteinChangeNormalization> appliedNormalizations = Collections.emptyList();
        FusionUtils.FusionNameNormalization fusionNormalization = FusionUtils.normalizeSeparator(null);
        Query query;
        Gene gene;
        ReferenceGenome matchedRG = null;
        if (!isEmpty(referenceGenome)) {
            matchedRG = MainUtils.searchEnum(ReferenceGenome.class, referenceGenome);
            if (matchedRG == null) {
                return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
            }
        }
        Alteration alterationModel = null;
        if (!StringUtils.isNullOrEmpty(hgvsg) || !StringUtils.isNullOrEmpty(genomicChange)) {
            TranscriptSummaryAlterationResult transcriptSummaryAlterationResult = null;
            if (!StringUtils.isNullOrEmpty(hgvsg) && this.cacheFetcher.hgvsgShouldBeAnnotated(hgvsg, matchedRG)) {
                transcriptSummaryAlterationResult = AlterationUtils.getAlterationFromGenomeNexus(GNVariantAnnotationType.HGVS_G, matchedRG, hgvsg, false);
            } else if (this.cacheFetcher.genomicLocationShouldBeAnnotated(GenomeNexusUtils.convertGenomicLocation(genomicChange), matchedRG)) {
                transcriptSummaryAlterationResult = AlterationUtils.getAlterationFromGenomeNexus(GNVariantAnnotationType.GENOMIC_LOCATION, matchedRG, genomicChange, false);
            }
            query = QueryUtils.getQueryFromAlteration(matchedRG, tumorType, transcriptSummaryAlterationResult, hgvsg, false);
            gene = GeneUtils.getGeneByEntrezId(query.getEntrezGeneId());
        } else if (org.apache.commons.lang3.StringUtils.isBlank(hugoSymbol) || GeneUtils.getGeneByHugoSymbol(hugoSymbol) == null) {
            return new ResponseEntity<>(new SomaticVariantAnnotation(), HttpStatus.OK);
        } else {
            // Rewrite a fusion queried with the legacy hyphen separator onto the HGVS one, which is
            // what the alteration table is curated under, so the lookups below find it. Query.enrich()
            // does the same for the annotation itself; this is needed here because the alteration is
            // resolved before the query is built. A multi-hyphen name is left alone and reported.
            fusionNormalization = FusionUtils.normalizeSeparator(alteration);
            if (fusionNormalization.isNormalized()) {
                alteration = fusionNormalization.getName();
            }

            // Normalize the queried protein change (e.g. drop a spelled-out deleted sequence,
            // A237_G238delAG -> A237_G238del) before annotating, and keep the applied rules so the
            // response can report exactly what was rewritten and why.
            if (!StringUtils.isNullOrEmpty(alteration)) {
                ProteinChangeValidator.NormalizationResult normalization =
                    ProteinChangeValidator.normalize(AlterationUtils.resolveProteinAlterationShort(alteration));
                if (normalization.isNormalized()) {
                    alteration = normalization.getProteinChange();
                    appliedNormalizations = normalization.getApplied();
                }
            }
            gene = GeneUtils.getGene(entrezGeneId, hugoSymbol);
            alterationModel = AlterationUtils.findAlteration(gene, matchedRG, alteration, false);
            if (alterationModel == null) {
                alteration = AlterationUtils.resolveProteinAlterationShort(alteration);
                if (gene == null) {
                    alterationModel = new Alteration();
                    gene = new Gene();
                    gene.setHugoSymbol(hugoSymbol);
                    gene.setEntrezGeneId(entrezGeneId);
                    alterationModel.setGene(gene);
                    alterationModel.setAlteration(alteration);
                } else {
                    alterationModel = AlterationUtils.getAlteration(gene.getHugoSymbol(), alteration, null, null, null, null, matchedRG, false);
                }
            }
            query = new Query(alterationModel, matchedRG);
        }
        query.setTumorType(tumorType);

        query.setGermline(false);
        SomaticIndicatorQueryResp indicatorQueryResp = IndicatorUtils.processQuerySomatic(query, null, false, null, false);
        Oncogenicity oncogenicity = Oncogenicity.getByEffect(indicatorQueryResp.getOncogenic());

        Set<EvidenceType> evidenceTypes = new HashSet<>(EvidenceTypeUtils.getAllEvidenceTypes(query.isGermline()));
        List<EvidenceQueryRes> responses = EvidenceUtils.processRequest(Collections.singletonList(query), evidenceTypes, LevelUtils.getPublicLevels(), false, false, Optional.of(oncogenicity));
        EvidenceQueryRes response = responses.iterator().next();

        SomaticVariantAnnotation annotation = new SomaticVariantAnnotation(indicatorQueryResp);
        annotation.setAlteration(alterationModel);
        annotation.setOtherRefgenomeAlteration(getOtherRefgenomeAlterationName(gene, matchedRG, alterationModel, query, false));
        AlternativeOncoKbVariant alternativeOncoKbVariant = AlterationUtils.getAlternativeVariantForQuery(indicatorQueryResp);
        annotation.setAlternativeOncoKbVariant(alternativeOncoKbVariant);

        // Both checks report through the same validation object, and a fusion name is never a protein
        // change, so what OncoKB made of the fusion nomenclature wins when there is anything to say.
        VariantValidation fusionValidation = validateFusionNomenclature(fusionNormalization, originalAlteration);
        if (fusionValidation != null) {
            annotation.setVariantValidation(fusionValidation);
        } else if (alternativeOncoKbVariant == null) {
            // Only validate against the canonical sequence when Genome Nexus did not resolve the query to an
            // alternative variant. Legacy names and commonly used protein changes map to a valid alternative
            // transcript, so they must not be marked invalid before that check runs.
            validateProteinChangeAgainstCanonical(matchedRG, alterationModel, annotation, appliedNormalizations, originalAlteration);
        }

        // for any hgvsg variant, we need to check whether it is VUE
        if(!StringUtils.isNullOrEmpty(hgvsg)) {
            TranscriptSummaryAlterationResult annotationResult = GenomeNexusUtils.getTranscriptConsequence(GNVariantAnnotationType.HGVS_G, hgvsg, matchedRG);
            TranscriptConsequenceSummary transcriptConsequenceSummary = annotationResult.getTranscriptConsequenceSummary();
            if (transcriptConsequenceSummary != null && transcriptConsequenceSummary.isIsVue() != null && transcriptConsequenceSummary.isIsVue()) {
                annotation.setVUE(true);
            }
        }

        Set<Evidence> background = EvidenceUtils.getEvidenceByGeneAndEvidenceTypes(gene, Collections.singleton(EvidenceType.GENE_BACKGROUND));
        if (background.size() > 0) {
            annotation.setBackground(CplUtils.annotateGene(background.iterator().next().getDescription(), gene.getHugoSymbol()));
        }

        for (TumorType uniqueTumorType : response.getEvidences().stream().filter(evidence -> !evidence.getCancerTypes().isEmpty()).map(evidence -> evidence.getCancerTypes()).flatMap(Collection::stream).collect(Collectors.toSet())) {
            VariantAnnotationTumorType variantAnnotationTumorType = new VariantAnnotationTumorType();
            variantAnnotationTumorType.setRelevantTumorType(relevantTumorTypes.contains(uniqueTumorType));
            variantAnnotationTumorType.setTumorType(uniqueTumorType);

            List<Evidence> updatedEvidences = new ArrayList<>();
            Map<String, LevelOfEvidence> treatmentToHighestLevel = new HashMap<>();
            response
                .getEvidences()
                .stream()
                .filter(evidence -> !evidence.getCancerTypes().isEmpty() && evidence.getCancerTypes().contains(uniqueTumorType))
                .forEach(evidence -> {
                    String treatment = TreatmentUtils.getTreatmentName(evidence.getTreatments());       
                    if (treatmentToHighestLevel.get(treatment) == null 
                        || LevelUtils.compareLevel(evidence.getLevelOfEvidence(), treatmentToHighestLevel.get(treatment), LevelUtils.THERAPEUTIC_SENSITIVE_LEVELS) < 0
                    ) {
                        treatmentToHighestLevel.put(treatment, evidence.getLevelOfEvidence());
                    }
                    
                    Evidence updatedEvidence = new Evidence(evidence, evidence.getId());
                    if (updatedEvidence.getGene().getHugoSymbol().equals("ESR1")) {
                        updatedEvidence = MainUtils.convertSpecialESR1Evidence(updatedEvidence);
                    }
                    if (updatedEvidence.getRelevantCancerTypes() == null || updatedEvidence.getRelevantCancerTypes().size() == 0) {
                        updatedEvidence.setRelevantCancerTypes(TumorTypeUtils.findEvidenceRelevantCancerTypes(evidence));
                    }

                    // Update tumorTypes[].evidences[] with addendum. Before it was just raw Evidence from SQL
                    if (EvidenceTypeUtils.getTreatmentEvidenceTypes().contains(updatedEvidence.getEvidenceType())
                        && updatedEvidence.getTreatments() != null
                        && !updatedEvidence.getTreatments().isEmpty()
                    ) {
                        TumorType addendumTumorType = matchedTumorType == null ? uniqueTumorType : matchedTumorType;
                        List<Treatment> treatmentList = new ArrayList<>(updatedEvidence.getTreatments());
                        for (Treatment treatmentEntity : treatmentList) {
                            String updatedDescription = IndicatorUtils.getTherapeuticDescriptionWithAddendum(
                                updatedEvidence,
                                treatmentEntity,
                                addendumTumorType,
                                updatedEvidence.getDescription()
                            );
                            updatedEvidence.setDescription(updatedDescription);
                        }
                    }
                    updatedEvidences.add(updatedEvidence);
                }
            );

            // If oncogenic mutations exists when there is also a mutation with a higher level for same cancer type and treament, remove oncogenic mutations
            List<Evidence> filteredEvidences = new ArrayList<>();
            for (Evidence evidence: updatedEvidences) {
                if (evidence.getAlterations().size() > 1) {
                    filteredEvidences.add(evidence);
                    continue;
                }

                try {
                    Alteration alt = (Alteration) evidence.getAlterations().iterator().next();
                    if (!alt.getAlteration().equals(InferredMutation.ONCOGENIC_MUTATIONS.getVariant())) {
                        filteredEvidences.add(evidence);
                        continue;
                    }
                } catch (NoSuchElementException e) {
                    if (evidence.getTags().isEmpty()) {
                        throw e;
                    }
                }

                if (LevelUtils.compareLevel(evidence.getLevelOfEvidence(), treatmentToHighestLevel.get(TreatmentUtils.getTreatmentName(evidence.getTreatments())), LevelUtils.THERAPEUTIC_SENSITIVE_LEVELS) <= 0) {
                    filteredEvidences.add(evidence);
                }
            }
            variantAnnotationTumorType.setEvidences(filteredEvidences);

            annotation.getTumorTypes().add(variantAnnotationTumorType);
        }
        return new ResponseEntity<>(annotation, HttpStatus.OK);
    }

    // The name of the queried variant's partner on the other reference genome (e.g. L252P for MYD88 L265P
    // on GRCh37), when the curated alteration has one. An HGVSg or genomic change query resolves no
    // alteration model up front, so the curated alteration is looked up from the resolved query.
    // Somatic and germline alterations are separate rows, and either can have a partner.
    private String getOtherRefgenomeAlterationName(Gene gene, ReferenceGenome referenceGenome, Alteration alterationModel, Query query, boolean isGermline) {
        Alteration curated = alterationModel;
        if ((curated == null || curated.getId() == null) && gene != null && query != null && !StringUtils.isNullOrEmpty(query.getAlteration())) {
            curated = AlterationUtils.findAlteration(gene, referenceGenome, query.getAlteration(), isGermline);
        }
        Alteration partner = AlterationUtils.findOtherRefgenomeAlteration(curated);
        return partner == null ? null : partner.getAlteration();
    }

    // What OncoKB made of the queried fusion name: INVALID when the name has more than one hyphen and
    // no single split turns it into two known genes, in which case nothing was annotated for the
    // variant and the caller is told to use "::".
    // Null otherwise - a name rewritten from the legacy hyphen onto the HGVS separator is annotated in
    // full and is not worth reporting, as is a query that named no fusion or already used "::".
    private VariantValidation validateFusionNomenclature(FusionUtils.FusionNameNormalization normalization, String originalAlteration) {
        if (normalization.isAmbiguous()) {
            return new VariantValidation(
                VariantValidationStatus.INVALID,
                VariantAnnotationMessageType.AMBIGUOUS_FUSION_SEPARATOR,
                FusionValidationUtils.describeAmbiguous(originalAlteration));
        }
        return null;
    }

    // Attaches a VariantValidation describing the outcome of checking the queried protein change
    // against the OncoKB canonical protein sequence: INVALID for a genuine disagreement, NORMALIZED when
    // the query was rewritten (e.g. a spelled-out deleted sequence dropped) before annotation, or
    // UNCHECKED when the check could not run. A query that agrees leaves the validation null.
    private void validateProteinChangeAgainstCanonical(ReferenceGenome referenceGenome, Alteration alterationModel,
            SomaticVariantAnnotation annotation, List<ProteinChangeNormalization> appliedNormalizations, String originalAlteration) {
        if (alterationModel == null || alterationModel.getGene() == null) {
            return;
        }
        Gene gene = alterationModel.getGene();
        VariantValidation validation = ProteinChangeValidationUtils.validate(
            this.cacheFetcher, referenceGenome, gene, alterationModel.getAlteration());
        if (validation == null && !appliedNormalizations.isEmpty()) {
            // Each normalization carries its own reason and message; a single object surfaces the first
            // as the headline messageType and joins every rationale into the message.
            String message = appliedNormalizations.stream()
                .map(n -> n.describe(gene.getHugoSymbol(), originalAlteration, alterationModel.getAlteration()))
                .collect(Collectors.joining(" "));
            validation = new VariantValidation(VariantValidationStatus.NORMALIZED,
                appliedNormalizations.get(0).getMessageType(), message);
        }
        if (validation != null) {
            if (!appliedNormalizations.isEmpty()) {
                validation.setNormalizedProteinChange(alterationModel.getAlteration());
            }
            annotation.setVariantValidation(validation);
        }
    }

    @Override
    public ResponseEntity<GermlineVariantAnnotation> utilVariantAnnotationGermlineGet(
        @ApiParam(value = "hugoSymbol") @RequestParam(value = "hugoSymbol", required = false) String hugoSymbol
        , @ApiParam(value = "entrezGeneId") @RequestParam(value = "entrezGeneId", required = false) Integer entrezGeneId
        , @ApiParam(value = "Reference genome, either GRCh37 or GRCh38. The default is GRCh37", defaultValue = "GRCh37") @RequestParam(value = "referenceGenome", required = false, defaultValue = "GRCh37") String referenceGenome
        , @ApiParam(value = "Alteration") @RequestParam(value = "alteration", required = false) String alteration
        , @ApiParam(value = "HGVS genomic format. Example: 7:g.140453136A>T") @RequestParam(value = "hgvsg", required = false) String hgvsg
        , @ApiParam(value = "Genomic change format. Example: 7,140453136,140453136,A,T") @RequestParam(value = "genomicChange", required = false) String genomicChange
        , @ApiParam(value = "OncoTree tumor type name/main type/code") @RequestParam(value = "tumorType", required = false) String tumorType
    ) throws ApiException, org.genome_nexus.ApiException {
        List<TumorType> relevantTumorTypes = TumorTypeUtils.findRelevantTumorTypes(tumorType);

        Query query;
        Gene gene;
        ReferenceGenome matchedRG = null;
        if (!isEmpty(referenceGenome)) {
            matchedRG = MainUtils.searchEnum(ReferenceGenome.class, referenceGenome);
            if (matchedRG == null) {
                return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
            }
        }
        Alteration alterationModel = null;
        if (!StringUtils.isNullOrEmpty(hgvsg) || !StringUtils.isNullOrEmpty(genomicChange)) {
            TranscriptSummaryAlterationResult transcriptSummaryAlterationResult = null;
            if (!StringUtils.isNullOrEmpty(hgvsg) && this.cacheFetcher.hgvsgShouldBeAnnotated(hgvsg, matchedRG)) {
                transcriptSummaryAlterationResult = AlterationUtils.getAlterationFromGenomeNexus(GNVariantAnnotationType.HGVS_G, matchedRG, hgvsg, true);
            } else if (this.cacheFetcher.genomicLocationShouldBeAnnotated(GenomeNexusUtils.convertGenomicLocation(genomicChange), matchedRG)) {
                transcriptSummaryAlterationResult = AlterationUtils.getAlterationFromGenomeNexus(GNVariantAnnotationType.GENOMIC_LOCATION, matchedRG, genomicChange, true);
            }
            query = QueryUtils.getQueryFromAlteration(matchedRG, tumorType, transcriptSummaryAlterationResult, hgvsg, true);
            gene = GeneUtils.getGeneByEntrezId(query.getEntrezGeneId());
        } else if (org.apache.commons.lang3.StringUtils.isBlank(hugoSymbol) || GeneUtils.getGeneByHugoSymbol(hugoSymbol) == null) {
            return new ResponseEntity<>(new GermlineVariantAnnotation(), HttpStatus.OK);
        } else {
            gene = GeneUtils.getGene(entrezGeneId, hugoSymbol);
            alterationModel = AlterationUtils.findAlteration(gene, matchedRG, alteration, true);
            if (alterationModel == null) {
                alteration = AlterationUtils.resolveProteinAlterationShort(alteration);
                if (gene == null) {
                    alterationModel = new Alteration();
                    gene = new Gene();
                    gene.setHugoSymbol(hugoSymbol);
                    gene.setEntrezGeneId(entrezGeneId);
                    alterationModel.setGene(gene);
                    alterationModel.setAlteration(alteration);
                } else {
                    alterationModel = AlterationUtils.getAlteration(gene.getHugoSymbol(), alteration, null, null, null, null, matchedRG, true);
                }
            }
            query = new Query(alterationModel, matchedRG);
        }
        query.setTumorType(tumorType);
        query.setGermline(true);

        List<EvidenceQueryRes> responses = EvidenceUtils.processRequest(Collections.singletonList(query), new HashSet<>(EvidenceTypeUtils.getAllEvidenceTypes(query.isGermline())), LevelUtils.getPublicLevels(), false, false, Optional.empty());
        GermlineIndicatorQueryResp indicatorQueryResp = IndicatorUtils.processQueryGermline(query, null, false, null, false);
        if (indicatorQueryResp.getVariantExist()) {
            Alteration matchedAlt = AlterationUtils.findAlteration(gene, matchedRG, query.getAlteration(), true);
            // Team wants to have MSK-credited variant summary only on public website.
            indicatorQueryResp.setVariantSummary(SummaryUtils.websiteGermlineVariantSummary(gene, matchedAlt));
        }
        GermlineVariantAnnotation annotation = new GermlineVariantAnnotation(indicatorQueryResp);
        annotation.setOtherRefgenomeAlteration(getOtherRefgenomeAlterationName(gene, matchedRG, alterationModel, query, true));
        EvidenceQueryRes response = responses.iterator().next();

        for (TumorType uniqueTumorType : response.getEvidences().stream().filter(evidence -> !evidence.getCancerTypes().isEmpty()).map(evidence -> evidence.getCancerTypes()).flatMap(Collection::stream).collect(Collectors.toSet())) {
            VariantAnnotationTumorType variantAnnotationTumorType = new VariantAnnotationTumorType();
            variantAnnotationTumorType.setRelevantTumorType(relevantTumorTypes.contains(uniqueTumorType));
            variantAnnotationTumorType.setTumorType(uniqueTumorType);

            List<Evidence> updatedEvidences = new ArrayList<>();
            Map<String, LevelOfEvidence> treatmentToHighestLevel = new HashMap<>();
            response
                .getEvidences()
                .stream()
                .filter(evidence -> !evidence.getCancerTypes().isEmpty() && evidence.getCancerTypes().contains(uniqueTumorType))
                .forEach(evidence -> {
                    String treatment = TreatmentUtils.getTreatmentName(evidence.getTreatments());       
                    if (treatmentToHighestLevel.get(treatment) == null 
                        || LevelUtils.compareLevel(evidence.getLevelOfEvidence(), treatmentToHighestLevel.get(treatment), LevelUtils.THERAPEUTIC_SENSITIVE_LEVELS) < 0
                    ) {
                        treatmentToHighestLevel.put(treatment, evidence.getLevelOfEvidence());
                    }
                    
                    Evidence updatedEvidence = new Evidence(evidence, evidence.getId());
                    if (updatedEvidence.getRelevantCancerTypes() == null || updatedEvidence.getRelevantCancerTypes().size() == 0) {
                        updatedEvidence.setRelevantCancerTypes(TumorTypeUtils.findEvidenceRelevantCancerTypes(evidence));
                    }
                    updatedEvidences.add(updatedEvidence);
                }
            );
            variantAnnotationTumorType.setEvidences(updatedEvidences);

            annotation.getTumorTypes().add(variantAnnotationTumorType);
        }
        return new ResponseEntity<>(annotation, HttpStatus.OK);
    }


    @Override
    public ResponseEntity<List<CancerTypeCount>> utilPortalAlterationSampleCountGet(
        @ApiParam(value = "hugoSymbol") @RequestParam(value = "hugoSymbol", required = false) String hugoSymbol
    ) {
        PortalAlterationBo portalAlterationBo = ApplicationContextSingleton.getPortalAlterationBo();
        List<CancerTypeCount> counts = new ArrayList<>();
        if (hugoSymbol == null) {
            counts.addAll(portalAlterationBo.findPortalAlterationCount());
        } else {
            Gene gene = GeneUtils.getGeneByHugoSymbol(hugoSymbol);
            counts.addAll(portalAlterationBo.findPortalAlterationCountByGene(gene));

        }
        return new ResponseEntity<>(counts, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<PortalAlteration>> utilMutationMapperDataGet(
        @ApiParam(value = "hugoSymbol") @RequestParam(value = "hugoSymbol", required = false) String hugoSymbol
    ) {
        PortalAlterationBo portalAlterationBo = ApplicationContextSingleton.getPortalAlterationBo();
        List<PortalAlteration> portalAlterations = new ArrayList<>();
        Gene gene = GeneUtils.getGeneByHugoSymbol(hugoSymbol);
        portalAlterations.addAll(portalAlterationBo.findMutationMapperData(gene));
        return new ResponseEntity<>(portalAlterations, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<EnsemblGene>> utilsEnsemblGenesGet(
        @ApiParam(value = "Gene entrez id", required = true) @RequestParam(value = "entrezGeneId") Integer entrezGeneId
    ) {
        List<EnsemblGene> genes = new ArrayList<>();
        if (entrezGeneId != null && entrezGeneId > 0) {
            try {
                Optional<org.oncokb.oncokb_transcript.client.Gene> geneOptional = cacheFetcher.getAllTranscriptGenes().stream().filter(gene -> gene.getEntrezGeneId().equals(entrezGeneId)).findFirst();
                if (geneOptional.isPresent()) {
                    genes = geneOptional.get().getEnsemblGenes().stream().map(org.mskcc.cbio.oncokb.apiModels.ensembl.EnsemblGene::new).collect(Collectors.toList());
                }
            } catch (ApiException e) {
                e.printStackTrace();
            }
        }
        return new ResponseEntity<>(genes, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<Void> utilUpdateTranscriptGet(
        @ApiParam(value = "hugoSymbol") @RequestParam(required = false) String hugoSymbol
        , @ApiParam(value = "entrezGeneId") @RequestParam(required = false) Integer entrezGeneId
        , @ApiParam(value = "grch37Isoform") @RequestParam(required = false) String grch37Isoform
        , @ApiParam(value = "grch37RefSeq") @RequestParam(required = false) String grch37RefSeq
        , @ApiParam(value = "grch38Isoform") @RequestParam(required = false) String grch38Isoform
        , @ApiParam(value = "grch38RefSeq") @RequestParam(required = false) String grch38RefSeq
    ) throws ApiException, IOException {
        // this is an util to upgrade oncokb transcript which operates on the grch37
        Gene gene = GeneUtils.getGene(entrezGeneId, hugoSymbol);

        if (gene == null) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
        OncokbTranscriptService oncokbTranscriptService = new OncokbTranscriptService();
        oncokbTranscriptService.updateTranscriptUsage(
            gene,
            grch37Isoform,
            grch38Isoform
        );

        gene.setGrch37Isoform(grch37Isoform);
        gene.setGrch37RefSeq(grch37RefSeq);
        gene.setGrch38Isoform(grch38Isoform);
        gene.setGrch38RefSeq(grch38RefSeq);

        ApplicationContextSingleton.getGeneBo().update(gene);
        CacheUtils.updateGene(Collections.singleton(gene.getEntrezGeneId()), true);

        return new ResponseEntity<>(HttpStatus.OK);
    }

    @Override
    public ResponseEntity<String> utilValidateTranscriptUpdateGet(
        @ApiParam(value = "hugoSymbol") @RequestParam(value = "hugoSymbol", required = false) String hugoSymbol
        , @ApiParam(value = "entrezGeneId") @RequestParam(required = false) Integer entrezGeneId
        , @ApiParam(value = "grch37Isoform") @RequestParam(required = false) String grch37Isoform
        , @ApiParam(value = "grch38Isoform") @RequestParam(required = false) String grch38Isoform
    ) throws ApiException {
        // this is an util to upgrade oncokb transcript which operates on the grch37
        Gene gene = GeneUtils.getGene(entrezGeneId, hugoSymbol);

        if (gene == null) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
        OncokbTranscriptService oncokbTranscriptService = new OncokbTranscriptService();

        StringBuilder sb = new StringBuilder();
        TranscriptUpdateValidationVM vm = oncokbTranscriptService.validateTranscriptUpdate(gene, grch37Isoform, grch38Isoform);
        if (vm.getGrch37() != null) {
            if (vm.getGrch37().getMatch()) {
                sb.append("GRCh37 sequences are the same.\n");
            } else {
                sb.append("GRCh37 sequences do not match.\n");
                sb.append("GRCh37 old: " + vm.getGrch37().getSequenceA() + "\n");
                sb.append("GRCh37 new: " + vm.getGrch37().getSequenceB() + "\n");
            }
        }
        if (vm.getGrch38() != null) {
            sb.append("\n");
            if (vm.getGrch38().getMatch()) {
                sb.append("GRCh38 sequences are the same.\n");
            } else {
                sb.append("GRCh38 sequences do not match.\n");
                sb.append("GRCh38 old: " + vm.getGrch38().getSequenceA() + "\n");
                sb.append("GRCh38 new: " + vm.getGrch38().getSequenceB() + "\n");
            }
        }
        return new ResponseEntity<>(sb.toString(), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<DownloadAvailability>> utilDataAvailabilityGet() {
        return new ResponseEntity<>(CacheUtils.getDownloadAvailabilities(), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<String> utilDataReadmeGet(
        @ApiParam(value = "version") @RequestParam(value = "version", required = false) String version
    ) {
        return getDataDownloadResponseEntity(version, FileName.README, FileExtension.MARK_DOWN);
    }

    @Override
    public ResponseEntity<byte[]> utilDataSqlDumpGet(
        @ApiParam(value = "version") @RequestParam(value = "version", required = false) String version
    ) {
        return getDataDownloadResponseEntity(version, getOncoKBSqlDumpFileName(version), FileExtension.GZ);
    }

    @Override
    public ResponseEntity<byte[]> utilDataTranscriptSqlDump(
        @ApiParam(value = "version") @RequestParam(value = "version", required = false) String version
    ) {
        return getDataDownloadResponseEntity(version, getOncoKBTranscriptSqlDumpFileName(version), FileExtension.GZ);
    }

    @Override
    public ResponseEntity<List<TranscriptCoverageFilterResult>> utilFilterHgvsgBasedOnCoveragePost(
        @ApiParam(value = "List of queries.", required = true) @RequestBody List<AnnotateMutationByHGVSgQuery> body
    ) throws ApiException, ApiHttpErrorException {
        List<TranscriptCoverageFilterResult> result = new ArrayList<>();

        if (body == null) {
            throw new ApiHttpErrorException("The request body is missing.", HttpStatus.BAD_REQUEST);
        } else {
            for (AnnotateMutationByHGVSgQuery query : body) {
                boolean shouldAnnotate = this.cacheFetcher.hgvsgShouldBeAnnotated(query.getHgvsg(), query.getReferenceGenome());
                result.add(new TranscriptCoverageFilterResult(query.getHgvsg(), shouldAnnotate));
            }
        }
        return new ResponseEntity<>(result, HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<TranscriptCoverageFilterResult>> utilFilterGenomicChangeBasedOnCoveragePost(
        @ApiParam(value = "List of queries.", required = true) @RequestBody List<AnnotateMutationByGenomicChangeQuery> body
    ) throws ApiException, ApiHttpErrorException {
        List<TranscriptCoverageFilterResult> result = new ArrayList<>();

        if (body == null) {
            throw new ApiHttpErrorException("The request body is missing.", HttpStatus.BAD_REQUEST);
        } else {
            for (AnnotateMutationByGenomicChangeQuery query : body) {
                boolean shouldAnnotate = this.cacheFetcher.genomicLocationShouldBeAnnotated(GenomeNexusUtils.convertGenomicLocation(query.getGenomicLocation()), query.getReferenceGenome());
                result.add(new TranscriptCoverageFilterResult(query.getGenomicLocation(), shouldAnnotate));
            }
        }
        return new ResponseEntity<>(result, HttpStatus.OK);
    }

}
