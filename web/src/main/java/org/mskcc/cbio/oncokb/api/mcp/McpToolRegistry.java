package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.mskcc.cbio.oncokb.apiModels.GeneticType;
import org.mskcc.cbio.oncokb.apiModels.download.FileExtension;
import org.mskcc.cbio.oncokb.apiModels.download.FileName;
import org.mskcc.cbio.oncokb.cache.CacheFetcher;
import org.mskcc.cbio.oncokb.model.CopyNumberAlterationType;
import org.mskcc.cbio.oncokb.model.GeneType;
import org.mskcc.cbio.oncokb.model.InheritanceMechanism;
import org.mskcc.cbio.oncokb.model.GermlineIndicatorQueryResp;
import org.mskcc.cbio.oncokb.model.LevelOfEvidence;
import org.mskcc.cbio.oncokb.model.SomaticIndicatorQueryResp;
import org.mskcc.cbio.oncokb.model.StructuralVariantType;
import org.mskcc.cbio.oncokb.service.CancerGeneService;
import org.mskcc.cbio.oncokb.service.GermlineAnnotationService;
import org.mskcc.cbio.oncokb.service.SomaticAnnotationService;
import org.mskcc.cbio.oncokb.util.LevelUtils;
import org.mskcc.cbio.oncokb.util.MainUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The MCP tools. There is one tool for each {@code @PublicApi} GET endpoint of the REST API
 * (plain-text .txt variants excluded), and each tool calls the same service the REST controller
 * uses, so results match REST. The MCP layer then shapes the REST body (see {@link McpCompaction}):
 * annotations are compact unless {@code detail=full} is passed, and gene lists are filtered and
 * paged. REST responses are not changed. {@code get_guide} is the one tool with no REST endpoint: it
 * serves the guide resources.
 * <p>
 * When a {@code @PublicApi} endpoint is added or changed, update the matching tool here.
 */
@Component
@Conditional(McpEnabledCondition.class)
public class McpToolRegistry {
    // Parameter descriptions, copied from the @ApiParam text of the REST endpoints.
    private static final String HUGO_SYMBOL = "The gene symbol used in Human Genome Organisation. Example: BRAF";
    private static final String ENTREZ_GENE_ID = "The entrez gene ID. (Higher priority than hugoSymbol). Example: 673";
    private static final String REFERENCE_GENOME = "Reference genome, either GRCh37 or GRCh38. The default is GRCh37";
    private static final String TUMOR_TYPE = "OncoTree(http://oncotree.info) tumor type name. The field supports OncoTree Code, OncoTree Name and OncoTree Main type. Example: Melanoma";
    private static final String EVIDENCE_TYPE = "DEPRECATED. We do not recommend using this parameter and it will eventually be removed.";
    private static final String GENOMIC_LOCATION = "Genomic location following TCGA MAF format. Example: 7,140453136,140453136,A,T";
    private static final String HGVSG = "HGVS genomic format following HGVS nomenclature. Example: 7:g.140453136A>T";
    private static final String HGVSC = "HGVS cDNA format following HGVS nomenclature. Example: EGFR:c.2369C>T";
    private static final String VERSION = "An existing data release, as a string with the leading v, for example v4.25 or v4.30_patch_1. Omit it for the currently loaded data.";
    /**
     * Accepted {@code version} values: OncoKB data release names as listed on the data download
     * page and used as directory names under RELEASE/ in the data repository ({@code v1.8} ...
     * {@code v7.8}, patch releases such as {@code v1.9_patch_1} and {@code v4.30_patch_1}), with
     * the leading {@code v} optional. Anything else (path separators, dot segments, percent-encoding,
     * whitespace) is refused before it can reach GitHub.
     */
    static final Pattern DATA_RELEASE_VERSION = Pattern.compile("v?\\d{1,3}(?:\\.\\d{1,3}){0,3}(?:_patch_\\d{1,3})?");
    private static final String DEFAULT_REFERENCE_GENOME = "GRCh37";
    // Name of the links object inside the provenance object. It is not a REST response field.
    static final String LINKS_FIELD = McpProvenance.LINKS_FIELD;
    private static final String LINKS_NOTE = " By default the result is a compact summary: the resolved query, oncogenic/pathogenic call, mutation effect, hotspot and VUS flags, highest sensitive/resistance/diagnostic/prognostic/FDA levels, short summaries, and the highest-level therapeutic evidence rows (treatmentLimit, default "
        + McpCompaction.DEFAULT_TREATMENT_LIMIT + "). The rows mix sensitivity and resistance evidence, ordered by level (LEVEL_R1 and LEVEL_1 first, LEVEL_R2 last); each row's evidence field says sensitivity or resistance, so a resistance row is not a recommended treatment. "
        + "Diagnostic and prognostic evidence is NOT listed in the compact result: it has only the counts diagnosticImplicationsTotal and prognosticImplicationsTotal and the highest level of each; pass detail=\"full\" to get those rows. "
        + "If the result has a non-empty errors list, the input was invalid (for example the reference amino acid does not match) and the variant was not annotated: report the error, not a missing OncoKB entry. "
        + "Counts: treatmentsTotal, treatmentsReturned, treatmentsTruncated, sensitiveTreatmentsTotal, resistanceTreatmentsTotal. Pass detail=\"full\" for the complete OncoKB annotation (still subject to the result size cap; a cut result has a truncation object). "
        + "The provenance object has the data version, " + LINKS_FIELD + " links to the oncokb.org gene, alteration, and cancer type pages (share them with the user so they can read the full curation), the citation, and the research-use disclaimer.";
    private static final String DETAIL = "compact (default): summary with the highest-level therapeutic evidence rows, and only counts and highest levels for diagnostic and prognostic evidence. full: the complete OncoKB annotation, as the REST API returns it.";
    private static final String TREATMENT_LIMIT = "With detail=compact, the maximum number of therapeutic evidence rows (sensitivity and resistance, each labelled) to return, highest level first (LEVEL_R1/LEVEL_1 down to LEVEL_R2). Default "
        + McpCompaction.DEFAULT_TREATMENT_LIMIT + ".";
    private static final String PAGE_LIMIT = "Maximum number of genes to return. Default " + McpCompaction.DEFAULT_PAGE_LIMIT + ", maximum " + McpCompaction.MAX_PAGE_LIMIT + ".";
    private static final String PAGE_OFFSET = "Number of matching genes to skip, for paging. Use nextOffset from the previous page. Default 0.";
    private static final String HUGO_SYMBOLS = "Only return these genes (case-insensitive; gene aliases listed in geneAliases match too). A JSON array of strings or a comma-separated string. Example: [\"BRAF\", \"KRAS\"]";
    // Curated gene entries carry no aliases, so this filter matches the official symbol only.
    private static final String CURATED_HUGO_SYMBOLS = "Only return these genes, matched case-insensitively against the official HUGO symbol only (curated gene entries carry no aliases; use hugoSymbol for alias lookup of a single gene). A JSON array of strings or a comma-separated string. Example: [\"BRAF\", \"KRAS\"]";
    private static final String GENE_TYPES = "Only return genes of these types. ONCOGENE_AND_TSG is its own type, so ask for [\"ONCOGENE\", \"ONCOGENE_AND_TSG\"] to get every gene that acts as an oncogene.";
    private static final String GENE_LIST_NOTE = " Filtered and paged on the server: the result states total (after filters), totalUnfiltered, offset, limit, returned, hasMore and nextOffset (all computed after any size-cap cut; a cut page also has suggestedLimit, and a page where nothing fits has recovery instead of nextOffset), and each gene has a genePage link where OncoKB has a gene page. A provenance object gives the data version, citation and research-use disclaimer.";
    static final String CANCER_GENES_PAGE = OncoKBPageLinks.BASE_URL + "/cancer-genes";

    // Built the same way as Spring MVC's Jackson converter, so results match REST responses.
    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();

    @Autowired
    CacheFetcher cacheFetcher;

    @Autowired
    SomaticAnnotationService somaticAnnotationService;

    @Autowired
    GermlineAnnotationService germlineAnnotationService;

    @Autowired
    CancerGeneService cancerGeneService;

    McpDataReleases dataReleases = new McpDataReleases();

    // Keyed by tool name, in the order tools/list returns them.
    private Map<String, McpTool> tools;

    @PostConstruct
    void registerTools() {
        Map<String, McpTool> registered = new LinkedHashMap<>();

        // GET /annotate/mutations/byProteinChange
        add(registered, "annotate_mutations_byProteinChange", "Annotate mutation by protein change." + LINKS_NOTE,
            McpSchema.object()
                .string("hugoSymbol", HUGO_SYMBOL)
                .integer("entrezGeneId", ENTREZ_GENE_ID)
                .string("alteration", "Protein Change. Example: V600E")
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .stringEnum("consequence", "Consequence. Example: missense_variant",
                    "feature_truncation", "frameshift_variant", "inframe_deletion", "inframe_insertion", "start_lost",
                    "missense_variant", "splice_region_variant", "stop_gained", "synonymous_variant", "intron_variant")
                .integer("proteinStart", "Protein Start. Example: 600")
                .integer("proteinEnd", "Protein End. Example: 600")
                .string("tumorType", TUMOR_TYPE)
                .string("evidenceType", EVIDENCE_TYPE)
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> somatic(args, () -> somaticAnnotationService.annotateMutationByProteinChange(
                args.string("hugoSymbol"),
                args.integer("entrezGeneId"),
                args.string("alteration"),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("consequence"),
                args.integer("proteinStart"),
                args.integer("proteinEnd"),
                args.string("tumorType"),
                args.string("evidenceType"))));

        // GET /annotate/mutations/byGenomicChange
        add(registered, "annotate_mutations_byGenomicChange", "Annotate mutation by genomic change." + LINKS_NOTE,
            McpSchema.object()
                .string("genomicLocation", GENOMIC_LOCATION)
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .string("tumorType", TUMOR_TYPE)
                .string("evidenceType", EVIDENCE_TYPE)
                .required("genomicLocation")
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> somatic(args, () -> somaticAnnotationService.annotateMutationByGenomicChange(
                args.requiredString("genomicLocation"),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("tumorType"),
                args.string("evidenceType"))));

        // GET /annotate/mutations/byHGVSg
        add(registered, "annotate_mutations_byHGVSg", "Annotate mutation by HGVSg." + LINKS_NOTE,
            McpSchema.object()
                .string("hgvsg", HGVSG)
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .string("tumorType", TUMOR_TYPE)
                .string("evidenceType", EVIDENCE_TYPE)
                .required("hgvsg")
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> somatic(args, () -> somaticAnnotationService.annotateMutationByHGVSg(
                args.requiredString("hgvsg"),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("tumorType"),
                args.string("evidenceType"))));

        // GET /annotate/mutations/byHGVSc
        add(registered, "annotate_mutations_byHGVSc", "Annotate mutation by HGVSc." + LINKS_NOTE,
            McpSchema.object()
                .string("hgvsc", HGVSC)
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .string("tumorType", TUMOR_TYPE)
                .required("hgvsc")
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> somatic(args, () -> somaticAnnotationService.annotateMutationByHGVSc(
                args.requiredString("hgvsc"),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("tumorType"))));

        // GET /annotate/copyNumberAlterations
        add(registered, "annotate_copyNumberAlterations", "Annotate copy number alteration." + LINKS_NOTE,
            McpSchema.object()
                .string("hugoSymbol", HUGO_SYMBOL)
                .integer("entrezGeneId", ENTREZ_GENE_ID)
                // The misspelled name matches the REST query parameter.
                .stringEnum("copyNameAlterationType", "Copy number alteration type", CopyNumberAlterationType.class)
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .string("tumorType", TUMOR_TYPE)
                .string("evidenceType", EVIDENCE_TYPE)
                .required("copyNameAlterationType")
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> somatic(args, () -> somaticAnnotationService.annotateCopyNumberAlteration(
                args.string("hugoSymbol"),
                args.integer("entrezGeneId"),
                args.requiredEnum("copyNameAlterationType", CopyNumberAlterationType.class),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("tumorType"),
                args.string("evidenceType"))));

        // GET /annotate/structuralVariants
        add(registered, "annotate_structuralVariants", "Annotate structural variant." + LINKS_NOTE,
            McpSchema.object()
                .string("hugoSymbolA", "The gene symbol A used in Human Genome Organisation. Example: ABL1")
                .integer("entrezGeneIdA", "The entrez gene ID A. (Higher priority than hugoSymbolA) Example: 25")
                .string("hugoSymbolB", "The gene symbol B used in Human Genome Organisation.Example: BCR ")
                .integer("entrezGeneIdB", "The entrez gene ID B. (Higher priority than hugoSymbolB) Example: 613")
                .stringEnum("structuralVariantType", "Structural variant type", StructuralVariantType.class)
                .bool("isFunctionalFusion", "Whether is functional fusion", false)
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .string("tumorType", TUMOR_TYPE)
                .string("evidenceType", EVIDENCE_TYPE)
                .required("structuralVariantType")
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> somatic(args, () -> somaticAnnotationService.annotateStructuralVariant(
                args.string("hugoSymbolA"),
                args.integer("entrezGeneIdA"),
                args.string("hugoSymbolB"),
                args.integer("entrezGeneIdB"),
                args.requiredEnum("structuralVariantType", StructuralVariantType.class),
                args.bool("isFunctionalFusion", false),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("tumorType"),
                args.string("evidenceType"))));

        // GET /annotate/germline/mutations/byGenomicChange
        add(registered, "annotate_germline_mutations_byGenomicChange", "Annotate germline mutation by genomic change." + LINKS_NOTE,
            McpSchema.object()
                .string("genomicLocation", GENOMIC_LOCATION)
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .string("tumorType", TUMOR_TYPE)
                .required("genomicLocation")
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> germline(args, () -> germlineAnnotationService.annotateMutationByGenomicChange(
                args.requiredString("genomicLocation"),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("tumorType"))));

        // GET /annotate/germline/mutations/byHGVSg
        add(registered, "annotate_germline_mutations_byHGVSg", "Annotate germline mutation by HGVSg." + LINKS_NOTE,
            McpSchema.object()
                .string("hgvsg", HGVSG)
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .string("tumorType", TUMOR_TYPE)
                .required("hgvsg")
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> germline(args, () -> germlineAnnotationService.annotateMutationByHGVSg(
                args.requiredString("hgvsg"),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("tumorType"))));

        // GET /annotate/germline/mutations/byHGVSc
        add(registered, "annotate_germline_mutations_byHGVSc", "Annotate germline mutation by HGVSc." + LINKS_NOTE,
            McpSchema.object()
                .string("hgvsc", HGVSC)
                .string("referenceGenome", REFERENCE_GENOME, DEFAULT_REFERENCE_GENOME)
                .string("tumorType", TUMOR_TYPE)
                .stringEnumArray("inheritanceMechanisms", "List of inheritance mechanisms used to filter the returned genomic indicators. The special value CARRIER is matched against the genomic indicator name rather than the inheritance mechanism. Example: [\"AUTOSOMAL_DOMINANT\", \"CARRIER\"]", InheritanceMechanism.class)
                .required("hgvsc")
                .stringEnumWithDefault("detail", DETAIL, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_COMPACT, McpCompaction.DETAIL_FULL)
                .integer("treatmentLimit", TREATMENT_LIMIT, McpCompaction.DEFAULT_TREATMENT_LIMIT, 0, McpCompaction.MAX_TREATMENT_LIMIT),
            args -> germline(args, () -> germlineAnnotationService.annotateMutationByHGVSc(
                args.requiredString("hgvsc"),
                args.string("referenceGenome", DEFAULT_REFERENCE_GENOME),
                args.string("tumorType"),
                args.enumList("inheritanceMechanisms", InheritanceMechanism.class))));

        // The guide resources, for clients that do not let the model read resources.
        add(registered, "get_guide", "Read an OncoKB guide (Markdown). Read \"overview\" before using the other tools. Guides: "
                + McpResourceRegistry.guideDescriptions() + " The same text is available as the resources " + McpResourceRegistry.GUIDE_URI + "<name>.",
            McpSchema.object()
                .stringEnum("name", "The guide to read.", McpResourceRegistry.guideNames())
                .required("name"),
            args -> {
                McpResourceRegistry.Guide guide = McpResourceRegistry.findGuide(args.requiredString("name"));
                return new McpToolResult.Markdown(guide.read(), guide.uri);
            });

        // GET /info
        add(registered, "info", "Get OncoKB information: data version, app version, OncoTree version, and levels.",
            McpSchema.object(),
            args -> cacheFetcher.getOncoKBInfo());

        // GET /levels, /levels/sensitive, /levels/resistance, /levels/prognostic, /levels/diagnostic
        add(registered, "levels", "Get all levels.", McpSchema.object(),
            args -> levelDescriptions(LevelUtils.getPublicLevels()));
        add(registered, "levels_sensitive", "Get all sensitive levels.", McpSchema.object(),
            args -> levelDescriptions(LevelUtils.getSensitiveLevels()));
        add(registered, "levels_resistance", "Get all resistance levels.", McpSchema.object(),
            args -> levelDescriptions(LevelUtils.getResistanceLevels()));
        add(registered, "levels_prognostic", "Get all prognostic levels.", McpSchema.object(),
            args -> levelDescriptions(LevelUtils.getPrognosticLevels()));
        add(registered, "levels_diagnostic", "Get all diagnostic levels.", McpSchema.object(),
            args -> levelDescriptions(LevelUtils.getDiagnosticLevels()));

        // GET /utils/cancerGeneList
        add(registered, "utils_cancerGeneList", "Get cancer gene list." + GENE_LIST_NOTE,
            McpSchema.object()
                .string("version", VERSION)
                .stringArray("hugoSymbols", HUGO_SYMBOLS)
                .stringEnumArray("geneTypes", GENE_TYPES, GeneType.class)
                .integer("limit", PAGE_LIMIT, McpCompaction.DEFAULT_PAGE_LIMIT, 1, McpCompaction.MAX_PAGE_LIMIT)
                .integer("offset", PAGE_OFFSET, 0, 0, Integer.MAX_VALUE),
            args -> {
                McpCompaction.GenePage page = genePage(args, false);
                String version = existingDataReleaseVersion(args.string("version"), FileName.CANCER_GENE_LIST);
                ObjectNode result = McpCompaction.pageGenes(mapper.valueToTree(body(cancerGeneService.getCancerGeneList(version))), page,
                    gene -> gene.path("oncokbAnnotated").asBoolean(false));
                return geneListProvenance(result, version, Collections.singletonMap("cancerGeneList", CANCER_GENES_PAGE));
            });

        // GET /utils/allCuratedGenes
        add(registered, "utils_allCuratedGenes", "Get list of genes OncoKB curated. Gene summary and background are left out unless includeEvidence is true." + GENE_LIST_NOTE,
            McpSchema.object()
                .string("version", VERSION)
                .bool("includeEvidence", "Include gene summary and background. Default false for MCP (the REST endpoint defaults to true), to keep results small.", false)
                .string("hugoSymbol", "The gene symbol used in Human Genome Organisation. Gene aliases are accepted. The symbol is case-sensitive. When specified, only the curated gene matching this symbol is returned. Only supported for the latest data version, so it may be combined with version only when that version is the latest. Example: BRAF")
                .stringArray("hugoSymbols", CURATED_HUGO_SYMBOLS)
                .stringEnumArray("geneTypes", GENE_TYPES, GeneType.class)
                .integer("limit", PAGE_LIMIT, McpCompaction.DEFAULT_PAGE_LIMIT, 1, McpCompaction.MAX_PAGE_LIMIT)
                .integer("offset", PAGE_OFFSET, 0, 0, Integer.MAX_VALUE),
            args -> {
                boolean includeEvidence = args.bool("includeEvidence", false);
                McpCompaction.GenePage page = genePage(args, includeEvidence);
                String version = existingDataReleaseVersion(args.string("version"), FileName.ALL_CURATED_GENES);
                ObjectNode result = McpCompaction.pageGenes(mapper.valueToTree(body(cancerGeneService.getAllCuratedGenes(
                    version,
                    includeEvidence,
                    args.string("hugoSymbol")))), page, gene -> true);
                return geneListProvenance(result, version, Collections.<String, String>emptyMap());
            });

        tools = Collections.unmodifiableMap(registered);
    }

    Collection<McpTool> getTools() {
        return tools.values();
    }

    McpTool getTool(String name) {
        return name == null ? null : tools.get(name);
    }

    /**
     * The tool's data version when nothing in the result says otherwise: the loaded OncoKB data
     * version, or null if it cannot be read.
     */
    String currentDataVersion() {
        try {
            return MainUtils.getDataVersion();
        } catch (RuntimeException | LinkageError e) {
            // No loaded data (e.g. the cache failed to initialize); provenance says "unknown".
            return null;
        }
    }

    /**
     * Runs a service call that returns a REST response body. Lets handlers validate the MCP-only
     * arguments before calling the service.
     */
    interface ServiceCall<T> {
        T get() throws Exception;
    }

    private ObjectNode somatic(McpArguments args, ServiceCall<SomaticIndicatorQueryResp> call) throws Exception {
        AnnotationShape shape = new AnnotationShape(args);
        SomaticIndicatorQueryResp response = call.get();
        return shape.apply(mapper.valueToTree(response),
            OncoKBPageLinks.forAnnotation(response.getQuery(), response.getGeneExist(), GeneticType.SOMATIC));
    }

    private ObjectNode germline(McpArguments args, ServiceCall<GermlineIndicatorQueryResp> call) throws Exception {
        AnnotationShape shape = new AnnotationShape(args);
        GermlineIndicatorQueryResp response = call.get();
        return shape.apply(mapper.valueToTree(response),
            OncoKBPageLinks.forAnnotation(response.getQuery(), response.getGeneExist(), GeneticType.GERMLINE));
    }

    /**
     * The detail and treatmentLimit arguments of an annotation tool.
     */
    static final class AnnotationShape {
        final String detail;
        final int treatmentLimit;

        AnnotationShape(McpArguments args) throws McpToolException {
            detail = McpCompaction.detail(args.string("detail"));
            treatmentLimit = McpCompaction.boundedTreatmentLimit(args.integer("treatmentLimit"));
        }

        /**
         * Shapes an annotation REST body and starts its provenance with the oncokb.org links (see
         * {@link OncoKBPageLinks}).
         */
        ObjectNode apply(JsonNode body, Map<String, String> links) {
            ObjectNode shaped = McpCompaction.DETAIL_FULL.equals(detail)
                ? McpCompaction.fullAnnotation(body)
                : McpCompaction.compactAnnotation(body, treatmentLimit);
            return McpProvenance.withLinks(shaped, links);
        }
    }

    private static McpCompaction.GenePage genePage(McpArguments args, boolean includeEvidence) throws McpToolException {
        List<GeneType> geneTypes = args.enumList("geneTypes", GeneType.class);
        List<String> geneTypeNames = new ArrayList<>();
        if (geneTypes != null) {
            for (GeneType geneType : geneTypes) {
                geneTypeNames.add(geneType.name());
            }
        }
        return new McpCompaction.GenePage(args.stringList("hugoSymbols"), geneTypeNames, args.integer("limit"), args.integer("offset"), includeEvidence);
    }

    /**
     * The gene-list tools' {@code version} argument, checked first against
     * {@link #DATA_RELEASE_VERSION} and then against the releases that exist (see
     * {@link McpDataReleases}).
     */
    private String existingDataReleaseVersion(String version, FileName file) throws McpToolException {
        String wellFormed = dataReleaseVersion(version);
        if (wellFormed != null) {
            dataReleases.check(wellFormed, file.getName() + FileExtension.JSON.getExtension());
        }
        return wellFormed;
    }

    /**
     * Checks the form of a {@code version} argument. Only an argument that was not given (null here)
     * means the loaded data; any other value, including an empty or blank string, must fully match
     * {@link #DATA_RELEASE_VERSION}, or it is a tool error that echoes only a sanitized, truncated
     * value.
     */
    static String dataReleaseVersion(String version) throws McpToolException {
        if (version == null) {
            return null;
        }
        if (!DATA_RELEASE_VERSION.matcher(version).matches()) {
            throw new McpToolException("Invalid version '" + McpText.echo(version)
                + "'. Use a data release version such as v4.25 or v4.30_patch_1, or omit version for the currently loaded data.");
        }
        return version;
    }

    /**
     * Starts a gene list result's provenance: the requested data version, if one was given, and
     * the list's oncokb.org page links.
     */
    private static ObjectNode geneListProvenance(ObjectNode result, String version, Map<String, String> links) {
        McpProvenance.withLinks(result, links);
        if (version != null && !version.trim().isEmpty()) {
            ((ObjectNode) result.get(McpProvenance.FIELD)).put("dataVersion", version.trim());
        }
        return result;
    }

    /**
     * Same map the /levels REST endpoints return: each level mapped to its description.
     */
    static Map<LevelOfEvidence, String> levelDescriptions(Set<LevelOfEvidence> levels) {
        Map<LevelOfEvidence, String> map = new HashMap<>();
        for (LevelOfEvidence levelOfEvidence : levels) {
            map.put(levelOfEvidence, levelOfEvidence.getDescription());
        }
        return map;
    }

    /**
     * Unwraps a service response, reporting a non-2xx status (for example an unknown data version)
     * as a tool error.
     */
    static <T> T body(ResponseEntity<T> response) throws McpToolException {
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new McpToolException("Request failed with HTTP status " + response.getStatusCode().value() + " " + response.getStatusCode().getReasonPhrase() + ".");
        }
        return response.getBody();
    }

    private static void add(Map<String, McpTool> registered, String name, String description, McpSchema schema, McpTool.Handler handler) {
        ObjectNode inputSchema = schema.build();
        if (registered.put(name, new McpTool(name, description, inputSchema, handler)) != null) {
            throw new IllegalStateException("Duplicate MCP tool name '" + name + "'");
        }
    }
}
