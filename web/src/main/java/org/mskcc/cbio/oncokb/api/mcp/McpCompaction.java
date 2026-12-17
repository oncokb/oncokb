package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.lang3.StringUtils;
import org.mskcc.cbio.oncokb.model.LevelOfEvidence;
import org.mskcc.cbio.oncokb.util.LevelUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shapes REST response bodies into the MCP tool output. Works on the JSON tree of the REST body, so
 * REST behaviour is untouched and the shaping can be tested without a database.
 * <ul>
 *     <li>Annotations: a compact summary by default ({@link #compactAnnotation}), or the full REST
 *     body on request ({@link #fullAnnotation}).</li>
 *     <li>Gene lists: filtered and paged ({@link #pageGenes}).</li>
 * </ul>
 */
final class McpCompaction {
    static final String DETAIL_COMPACT = "compact";
    static final String DETAIL_FULL = "full";
    static final int DEFAULT_TREATMENT_LIMIT = 5;
    static final int MAX_TREATMENT_LIMIT = 50;
    static final int DEFAULT_PAGE_LIMIT = 50;
    static final int MAX_PAGE_LIMIT = 500;
    /** The REST field that says why a query was invalid: a list of {@code type} and {@code message}. */
    static final String ERRORS_FIELD = "errors";
    static final String EVIDENCE_SENSITIVITY = "sensitivity";
    static final String EVIDENCE_RESISTANCE = "resistance";

    // Query fields kept in the compact summary, in output order.
    private static final String[] QUERY_FIELDS = {
        "hugoSymbol", "entrezGeneId", "alteration", "hgvs", "alterationType", "svType", "consequence",
        "tumorType", "referenceGenome", "hgvsInfo", "canonicalTranscript",
    };
    // Top-level scalar annotation fields kept as they are, in output order.
    private static final String[] SCALAR_FIELDS = {
        // The REST body spells the VUS flag "vus" (Jackson's name for getVUS()); "VUS" is accepted too.
        "geneExist", "variantExist", "alleleExist", "vus", "VUS", "hotspot", "exon",
        "oncogenic", "pathogenic", "penetrance",
    };
    private static final String[] LEVEL_FIELDS = {
        "highestSensitiveLevel", "highestResistanceLevel", "highestDiagnosticImplicationLevel",
        "highestPrognosticImplicationLevel", "highestFdaLevel",
    };
    private static final String[] SUMMARY_FIELDS = {"variantSummary", "tumorTypeSummary"};
    private static final String[] CURATED_GENE_EVIDENCE_FIELDS = {"summary", "background"};

    /**
     * Therapeutic levels from most to least important: LEVEL_1 and LEVEL_R1 first, LEVEL_R2 last.
     * This is the reverse of {@link LevelUtils#getIndexedTherapeuticLevels()}, which OncoKB uses to
     * sort treatments.
     */
    private static final List<LevelOfEvidence> TREATMENT_LEVEL_ORDER;

    static {
        List<LevelOfEvidence> levels = LevelUtils.getIndexedTherapeuticLevels();
        List<LevelOfEvidence> reversed = new ArrayList<>();
        for (int i = levels.size() - 1; i >= 0; i--) {
            reversed.add(levels.get(i));
        }
        TREATMENT_LEVEL_ORDER = reversed;
    }

    private McpCompaction() {
    }

    /**
     * The compact summary of an annotation REST body (somatic or germline): the resolved query, the
     * validation errors if there are any (without them an invalid variant looks like an uncurated one),
     * oncogenicity/pathogenicity, the mutation effect, the highest levels, short summaries, and the
     * {@code treatmentLimit} most important treatments, with explicit counts when some are left
     * out.
     */
    static ObjectNode compactAnnotation(JsonNode full, int treatmentLimit) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.put("detail", DETAIL_COMPACT);

        JsonNode query = full.path("query");
        if (query.isObject()) {
            ObjectNode compactQuery = out.putObject("query");
            for (String field : QUERY_FIELDS) {
                copyIfPresent(query, compactQuery, field);
            }
        }
        JsonNode errors = full.get(ERRORS_FIELD);
        if (arraySize(errors) > 0) {
            out.set(ERRORS_FIELD, errors.deepCopy());
        }
        for (String field : SCALAR_FIELDS) {
            copyIfPresent(full, out, field);
        }
        String knownEffect = text(full.path("mutationEffect").get("knownEffect"));
        if (knownEffect != null) {
            out.put("mutationEffect", knownEffect);
        }
        for (String field : LEVEL_FIELDS) {
            copyIfPresent(full, out, field);
        }
        for (String field : SUMMARY_FIELDS) {
            copyIfPresent(full, out, field);
        }

        JsonNode genomicIndicators = full.get("genomicIndicators");
        if (genomicIndicators != null && genomicIndicators.isArray() && genomicIndicators.size() > 0) {
            ArrayNode names = out.putArray("genomicIndicators");
            for (JsonNode indicator : genomicIndicators) {
                String name = text(indicator.get("name"));
                if (name != null) {
                    names.add(name);
                }
            }
        }

        List<JsonNode> treatments = sortedTreatments(full.get("treatments"));
        int returned = Math.min(treatments.size(), treatmentLimit);
        ArrayNode compactTreatments = out.putArray("treatments");
        for (int i = 0; i < returned; i++) {
            compactTreatments.add(compactTreatment(treatments.get(i)));
        }
        int sensitivity = 0;
        int resistance = 0;
        for (JsonNode treatment : treatments) {
            String direction = evidenceDirection(text(treatment.get("level")));
            if (EVIDENCE_SENSITIVITY.equals(direction)) {
                sensitivity++;
            } else if (EVIDENCE_RESISTANCE.equals(direction)) {
                resistance++;
            }
        }
        out.put("treatmentsTotal", treatments.size());
        out.put("treatmentsReturned", returned);
        out.put("treatmentsTruncated", returned < treatments.size());
        out.put("sensitiveTreatmentsTotal", sensitivity);
        out.put("resistanceTreatmentsTotal", resistance);

        out.put("diagnosticImplicationsTotal", arraySize(full.get("diagnosticImplications")));
        out.put("prognosticImplicationsTotal", arraySize(full.get("prognosticImplications")));
        copyIfPresent(full, out, "dataVersion");
        copyIfPresent(full, out, "lastUpdate");
        return out;
    }

    /**
     * The full annotation REST body, marked as such. Fields are not changed.
     */
    static ObjectNode fullAnnotation(JsonNode full) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.put("detail", DETAIL_FULL);
        out.setAll((ObjectNode) full.deepCopy());
        return out;
    }

    /**
     * Treatments ordered by level importance (see {@link #TREATMENT_LEVEL_ORDER}); treatments of
     * the same level keep their REST order, and unknown levels go last.
     */
    static List<JsonNode> sortedTreatments(JsonNode treatments) {
        List<JsonNode> list = new ArrayList<>();
        if (treatments != null && treatments.isArray()) {
            for (JsonNode treatment : treatments) {
                list.add(treatment);
            }
        }
        // List.sort is stable, so ties keep REST order.
        list.sort(Comparator.comparingInt(t -> levelRank(text(t.get("level")))));
        return list;
    }

    private static int levelRank(String level) {
        if (level != null) {
            try {
                int index = TREATMENT_LEVEL_ORDER.indexOf(LevelOfEvidence.valueOf(level));
                if (index >= 0) {
                    return index;
                }
            } catch (IllegalArgumentException e) {
                // Not a level name; ranked last.
            }
        }
        return TREATMENT_LEVEL_ORDER.size();
    }

    private static ObjectNode compactTreatment(JsonNode treatment) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        List<String> drugs = new ArrayList<>();
        for (JsonNode drug : treatment.path("drugs")) {
            String name = text(drug.get("drugName"));
            if (name != null) {
                drugs.add(name);
            }
        }
        out.put("drugs", String.join(" + ", drugs));
        String direction = evidenceDirection(text(treatment.get("level")));
        if (direction != null) {
            out.put("evidence", direction);
        }
        copyIfPresent(treatment, out, "level");
        copyIfPresent(treatment, out, "fdaLevel");
        String cancerTypeName = cancerTypeName(treatment.path("levelAssociatedCancerType"));
        if (cancerTypeName != null) {
            out.put("cancerType", cancerTypeName);
        }
        JsonNode alterations = treatment.get("alterations");
        if (alterations != null && alterations.isArray() && alterations.size() > 0) {
            out.set("alterations", alterations.deepCopy());
        }
        return out;
    }

    /**
     * Whether a therapeutic level is evidence of {@value #EVIDENCE_SENSITIVITY} or of
     * {@value #EVIDENCE_RESISTANCE} to the drugs (from {@link LevelUtils}), or null for a level
     * that is neither.
     */
    static String evidenceDirection(String level) {
        if (level == null) {
            return null;
        }
        LevelOfEvidence parsed;
        try {
            parsed = LevelOfEvidence.valueOf(level);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (LevelUtils.THERAPEUTIC_RESISTANCE_LEVELS.contains(parsed)) {
            return EVIDENCE_RESISTANCE;
        }
        if (LevelUtils.THERAPEUTIC_SENSITIVE_LEVELS.contains(parsed)) {
            return EVIDENCE_SENSITIVITY;
        }
        return null;
    }

    /**
     * Brings the counts of a shaped payload back in line with its arrays after the size cap cut
     * them (see {@link McpResultCap}). Every count, flag and next-page offset is recomputed from
     * the final arrays:
     * <ul>
     *     <li>compact annotations: {@code treatmentsReturned} and {@code treatmentsTruncated}</li>
     *     <li>gene pages: {@code returned}, {@code hasMore} and {@code nextOffset}. When the cap cut
     *     the page, {@code suggestedLimit} gives a page size that fits. When not even one gene
     *     fits, there is no {@code nextOffset} (so a client cannot loop on the same offset) and
     *     {@code recovery} says how to narrow the request.</li>
     * </ul>
     *
     * @param cuts the cap's record of cut JSON pointers
     */
    static void reconcile(ObjectNode payload, JsonNode cuts) {
        JsonNode treatments = payload.get("treatments");
        if (treatments != null && treatments.isArray() && payload.has("treatmentsTotal")) {
            int returned = treatments.size();
            payload.put("treatmentsReturned", returned);
            payload.put("treatmentsTruncated", returned < payload.get("treatmentsTotal").asInt());
        }
        JsonNode genes = payload.get("genes");
        if (genes != null && genes.isArray() && payload.has("total") && payload.has("offset")) {
            int total = payload.get("total").asInt();
            int offset = payload.get("offset").asInt();
            int returned = genes.size();
            boolean hasMore = offset + returned < total;
            payload.put("returned", returned);
            payload.put("hasMore", hasMore);
            payload.remove("nextOffset");
            payload.remove("suggestedLimit");
            payload.remove("recovery");
            if (hasMore && returned > 0) {
                payload.put("nextOffset", offset + returned);
            }
            if (cuts != null && cuts.has("/genes")) {
                if (returned > 0) {
                    payload.put("suggestedLimit", returned);
                } else if (hasMore) {
                    payload.put("recovery", "Not even one gene at this offset fits the result size limit, so no nextOffset is given. "
                        + (payload.path("evidenceIncluded").asBoolean(false) ? "Retry with includeEvidence=false, or filter" : "Filter") + " to the genes you need with hugoSymbols.");
                }
            }
        }
    }

    /**
     * The cancer type name the website shows: the OncoTree subtype name when there is one, else the
     * main type name. Reads the REST shape (apiModels.TumorType: {@code name} and
     * {@code mainType.name}) and also the model shape ({@code subtype} and a {@code mainType}
     * string).
     */
    static String cancerTypeName(JsonNode cancerType) {
        String name = text(cancerType.get("name"));
        if (name == null) {
            name = text(cancerType.get("subtype"));
        }
        if (name == null) {
            JsonNode mainType = cancerType.path("mainType");
            name = mainType.isObject() ? text(mainType.get("name")) : text(mainType);
        }
        return name;
    }

    /**
     * A filter and page request for a gene list tool.
     */
    static final class GenePage {
        final Set<String> hugoSymbols;
        final Set<String> geneTypes;
        final int limit;
        final int offset;
        final boolean includeEvidence;

        /**
         * @param hugoSymbols case-insensitive symbols to keep (matched against hugoSymbol and
         *                    geneAliases); null or empty keeps every gene
         * @param geneTypes   GeneType names to keep; null or empty keeps every gene
         * @param limit       page size, null for {@link #DEFAULT_PAGE_LIMIT}; 1 to {@link #MAX_PAGE_LIMIT}
         * @param offset      number of matching genes to skip, null for 0; must not be negative
         */
        GenePage(Collection<String> hugoSymbols, Collection<String> geneTypes, Integer limit, Integer offset, boolean includeEvidence) throws McpToolException {
            this.hugoSymbols = upper(hugoSymbols);
            this.geneTypes = upper(geneTypes);
            this.limit = limit == null ? DEFAULT_PAGE_LIMIT : limit;
            this.offset = offset == null ? 0 : offset;
            this.includeEvidence = includeEvidence;
            if (this.limit < 1 || this.limit > MAX_PAGE_LIMIT) {
                throw new McpToolException("Argument 'limit' must be between 1 and " + MAX_PAGE_LIMIT + ".");
            }
            if (this.offset < 0) {
                throw new McpToolException("Argument 'offset' must not be negative.");
            }
        }

        private static Set<String> upper(Collection<String> values) {
            Set<String> set = new HashSet<>();
            if (values != null) {
                for (String value : values) {
                    if (StringUtils.isNotBlank(value)) {
                        set.add(value.trim().toUpperCase(Locale.ROOT));
                    }
                }
            }
            return set;
        }

        boolean matches(JsonNode gene) {
            if (!geneTypes.isEmpty()) {
                String geneType = text(gene.get("geneType"));
                if (geneType == null || !geneTypes.contains(geneType.toUpperCase(Locale.ROOT))) {
                    return false;
                }
            }
            if (!hugoSymbols.isEmpty()) {
                String symbol = text(gene.get("hugoSymbol"));
                if (symbol != null && hugoSymbols.contains(symbol.toUpperCase(Locale.ROOT))) {
                    return true;
                }
                for (JsonNode alias : gene.path("geneAliases")) {
                    String aliasText = text(alias);
                    if (aliasText != null && hugoSymbols.contains(aliasText.toUpperCase(Locale.ROOT))) {
                        return true;
                    }
                }
                return false;
            }
            return true;
        }
    }

    /**
     * Filters and pages a gene list REST body. The result states the totals before and after
     * filtering, the page bounds, how many genes were returned, and whether more pages exist. Each
     * returned gene gets a {@code genePage} link; curated gene summary and background are dropped
     * unless evidence was requested.
     *
     * @param genes       the REST body (a JSON array of genes)
     * @param linkGene    whether a gene gets a page link (for example only OncoKB-annotated genes)
     */
    static ObjectNode pageGenes(JsonNode genes, GenePage page, GeneLinkRule linkGene) {
        List<JsonNode> matching = new ArrayList<>();
        int unfiltered = 0;
        if (genes != null && genes.isArray()) {
            unfiltered = genes.size();
            for (JsonNode gene : genes) {
                if (page.matches(gene)) {
                    matching.add(gene);
                }
            }
        }
        int from = Math.min(page.offset, matching.size());
        int to = Math.min(from + page.limit, matching.size());

        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.put("total", matching.size());
        out.put("totalUnfiltered", unfiltered);
        out.put("offset", page.offset);
        out.put("limit", page.limit);
        out.put("returned", to - from);
        boolean hasMore = to < matching.size();
        out.put("hasMore", hasMore);
        if (hasMore) {
            out.put("nextOffset", to);
        }
        out.put("evidenceIncluded", page.includeEvidence);
        ArrayNode list = out.putArray("genes");
        for (JsonNode gene : matching.subList(from, to)) {
            ObjectNode copy = gene.isObject() ? (ObjectNode) gene.deepCopy() : JsonNodeFactory.instance.objectNode();
            if (!page.includeEvidence) {
                for (String field : CURATED_GENE_EVIDENCE_FIELDS) {
                    copy.remove(field);
                }
            }
            String link = linkGene.test(gene) ? OncoKBPageLinks.genePage(text(gene.get("hugoSymbol"))) : null;
            if (link != null) {
                copy.put("genePage", link);
            }
            list.add(copy);
        }
        return out;
    }

    interface GeneLinkRule {
        boolean test(JsonNode gene);
    }

    static int boundedTreatmentLimit(Integer requested) throws McpToolException {
        int limit = requested == null ? DEFAULT_TREATMENT_LIMIT : requested;
        if (limit < 0 || limit > MAX_TREATMENT_LIMIT) {
            throw new McpToolException("Argument 'treatmentLimit' must be between 0 and " + MAX_TREATMENT_LIMIT + ".");
        }
        return limit;
    }

    static String detail(String requested) throws McpToolException {
        if (requested == null || requested.trim().isEmpty()) {
            return DETAIL_COMPACT;
        }
        String value = requested.trim().toLowerCase(Locale.ROOT);
        if (!DETAIL_COMPACT.equals(value) && !DETAIL_FULL.equals(value)) {
            throw new McpToolException("Invalid value '" + McpText.echo(requested) + "' for argument 'detail'. Allowed values: " + DETAIL_COMPACT + ", " + DETAIL_FULL + ".");
        }
        return value;
    }

    private static void copyIfPresent(JsonNode from, ObjectNode to, String field) {
        JsonNode value = from.get(field);
        if (value == null || value.isNull() || (value.isTextual() && value.asText().trim().isEmpty())) {
            return;
        }
        to.set(field, value.deepCopy());
    }

    private static int arraySize(JsonNode node) {
        return node != null && node.isArray() ? node.size() : 0;
    }

    static String text(JsonNode node) {
        return node == null || !node.isValueNode() || node.isNull() ? null : StringUtils.trimToNull(node.asText());
    }
}
