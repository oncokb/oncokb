package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;

/**
 * The {@value #FIELD} object every data result carries (guides have none): the OncoKB data version the
 * answer came from, oncokb.org links where they apply, how to cite OncoKB, and the research-use
 * disclaimer.
 */
final class McpProvenance {
    static final String FIELD = "provenance";
    static final String LINKS_FIELD = "oncokbLinks";
    static final String CITATION = "Chakravarty D, et al. OncoKB: A Precision Oncology Knowledge Base. JCO Precis Oncol. 2017;2017:PO.17.00011. https://doi.org/10.1200/PO.17.00011 ; "
        + "Suehnholz SP, et al. Quantifying the Expanding Landscape of Clinical Actionability for Patients with Cancer. Cancer Discov. 2024;14(1):49-65. https://doi.org/10.1158/2159-8290.CD-23-0467";
    static final String DISCLAIMER = "For research use only, not for clinical decision-making.";
    static final String UNKNOWN_DATA_VERSION = "unknown";

    private McpProvenance() {
    }

    /**
     * Creates the provenance object on {@code payload}, or completes one a tool already started
     * (for example with links), and moves it to the end of the payload. The data version is the
     * first non-blank of: the one already set, the payload's own {@code dataVersion}, and
     * {@code fallbackDataVersion}.
     */
    static ObjectNode apply(ObjectNode payload, String fallbackDataVersion) {
        JsonNode existing = payload.remove(FIELD);
        ObjectNode provenance = existing != null && existing.isObject() ? (ObjectNode) existing : payload.objectNode();

        String dataVersion = text(provenance.get("dataVersion"));
        if (dataVersion == null) {
            dataVersion = text(payload.get("dataVersion"));
        }
        if (dataVersion == null) {
            dataVersion = StringUtils.defaultIfBlank(fallbackDataVersion, UNKNOWN_DATA_VERSION);
        }

        ObjectNode ordered = payload.objectNode();
        ordered.put("dataVersion", dataVersion);
        JsonNode links = provenance.get(LINKS_FIELD);
        if (links != null && links.isObject() && links.size() > 0) {
            ordered.set(LINKS_FIELD, links);
        }
        ordered.put("citation", CITATION);
        ordered.put("disclaimer", DISCLAIMER);
        payload.set(FIELD, ordered);
        return payload;
    }

    /**
     * Starts a provenance object with the given links (none when empty). {@link #apply} fills in
     * the rest.
     */
    static ObjectNode withLinks(ObjectNode payload, Map<String, String> links) {
        ObjectNode provenance = payload.putObject(FIELD);
        if (links != null && !links.isEmpty()) {
            ObjectNode node = provenance.putObject(LINKS_FIELD);
            for (Map.Entry<String, String> link : links.entrySet()) {
                node.put(link.getKey(), link.getValue());
            }
        }
        return payload;
    }

    private static String text(JsonNode node) {
        return node == null || !node.isValueNode() ? null : StringUtils.trimToNull(node.asText());
    }
}
