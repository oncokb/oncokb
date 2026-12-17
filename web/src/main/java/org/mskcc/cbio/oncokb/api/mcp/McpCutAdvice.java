package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.lang3.StringUtils;
import org.mskcc.cbio.oncokb.model.EvidenceType;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Says how to get what the size cap cut, from the arrays it actually cut and the arguments the call
 * can still use. The truncation object and the text content both take it from here, so they agree.
 * Where no argument would help, it says nothing.
 */
final class McpCutAdvice implements McpResultCap.Reconciler {
    private static final String EVIDENCE_TYPE = "evidenceType";
    private final boolean canFilterByEvidenceType;

    McpCutAdvice(boolean canFilterByEvidenceType) {
        this.canFilterByEvidenceType = canFilterByEvidenceType;
    }

    /** For one call: the HGVSc and germline tools have no evidenceType, and it can be set already. */
    static McpCutAdvice forCall(McpTool tool, McpArguments arguments) throws McpToolException {
        return new McpCutAdvice(tool.inputSchema.path("properties").has(EVIDENCE_TYPE)
            && StringUtils.isBlank(arguments.string(EVIDENCE_TYPE)));
    }

    @Override
    public void reconcile(ObjectNode payload, JsonNode cuts) {
        McpCompaction.reconcile(payload, cuts);
    }

    @Override
    public String advice(JsonNode payload, JsonNode cuts) {
        if (payload.path("genes").isArray()) {
            return payload.has("nextOffset") && payload.has("suggestedLimit") ? "Page with nextOffset and suggestedLimit, or filter the genes." : "";
        }
        boolean full = McpCompaction.DETAIL_FULL.equals(payload.path("detail").asText());
        List<String> sentences = new ArrayList<>();
        if (wasCut(cuts, "treatments")) {
            List<String> ways = new ArrayList<>();
            // Compact rows are much smaller, but there are at most this many of them.
            if (full && payload.path("treatments").size() < McpCompaction.MAX_TREATMENT_LIMIT) {
                ways.add("use detail=compact with treatmentLimit=" + McpCompaction.MAX_TREATMENT_LIMIT);
            }
            String narrower = narrowTreatments(payload);
            if (!narrower.isEmpty()) {
                ways.add(narrower);
            }
            if (!ways.isEmpty()) {
                sentences.add("For more therapeutic rows, " + String.join(" or ", ways) + ".");
            }
        }
        // Compact results only count these rows, so the way to more of them is a narrower full result.
        List<String> kinds = new ArrayList<>();
        List<String> types = new ArrayList<>();
        if (wasCut(cuts, "diagnosticImplications")) {
            kinds.add("diagnostic");
            types.add(EvidenceType.DIAGNOSTIC_IMPLICATION.name());
        }
        if (wasCut(cuts, "prognosticImplications")) {
            kinds.add("prognostic");
            types.add(EvidenceType.PROGNOSTIC_IMPLICATION.name());
        }
        String narrower = narrow(payload, "set evidenceType=" + String.join(" or ", types));
        if (!kinds.isEmpty() && !narrower.isEmpty()) {
            sentences.add("For more " + String.join(" and ", kinds) + " rows, keep detail=full and " + narrower + ".");
        }
        return String.join(" ", sentences);
    }

    /** What narrows the therapeutic rows; empty when the call has nothing left to narrow them with. */
    String narrowTreatments(JsonNode payload) {
        return narrow(payload, "filter by evidenceType");
    }

    private String narrow(JsonNode payload, String byEvidenceType) {
        // The tumor type comes first: evidenceType is deprecated and also drops the other fields.
        if (StringUtils.isBlank(payload.path("query").path("tumorType").asText("")) || payload.path("query").path("tumorType").isNull()) {
            return "pass a tumor type";
        }
        return canFilterByEvidenceType ? byEvidenceType : "";
    }

    private static boolean wasCut(JsonNode cuts, String field) {
        Iterator<String> paths = cuts.fieldNames();
        while (paths.hasNext()) {
            String path = paths.next();
            if (path.equals("/" + field) || path.startsWith("/" + field + "/")) {
                return true;
            }
        }
        return false;
    }
}
