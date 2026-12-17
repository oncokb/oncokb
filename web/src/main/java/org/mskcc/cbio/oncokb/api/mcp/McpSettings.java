package org.mskcc.cbio.oncokb.api.mcp;

import org.apache.commons.lang3.StringUtils;
import org.mskcc.cbio.oncokb.util.PropertiesUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Configuration of the MCP endpoint, read from {@code config.properties} or a JVM system property
 * of the same name (see {@link PropertiesUtils}).
 * <ul>
 *     <li>{@value #ENABLED}: {@code true} registers the {@code /api/v1/mcp} endpoint. Default
 *     {@code false}. Only the gateway-fronted enterprise deployment should turn it on; the
 *     no-token public build ({@code -P public-api}) never scans the MCP package at all.</li>
 *     <li>{@value #ALLOWED_ORIGINS}: comma-separated browser origins (e.g.
 *     {@code https://www.oncokb.org}) allowed to call the endpoint. Each entry must be exactly a
 *     concrete {@code scheme://host[:port]} http(s) origin (no trailing slash, port 1-65535);
 *     {@code *}, other wildcards and malformed entries are rejected at startup. Requests without
 *     an {@code Origin} header (server-to-server MCP clients, the gateway) are always allowed;
 *     requests with any other {@code Origin}, or repeated or comma-joined values, get 403.
 *     Default: none. Has no effect behind the oncokb-public gateway today, which does not forward
 *     {@code Origin}, and a browser preflight cannot carry the gateway token.</li>
 *     <li>{@value #MAX_REQUEST_BYTES}: largest accepted request body. Default
 *     {@value #DEFAULT_MAX_REQUEST_BYTES}.</li>
 *     <li>{@value #MAX_RESULT_BYTES}: largest serialized tool result, error results included.
 *     Larger results are cut down and say so (see {@link McpResultCap}). Default
 *     {@value #DEFAULT_MAX_RESULT_BYTES}; values below {@link #MIN_RESULT_BYTES} (4096) stop
 *     startup.</li>
 *     <li>{@value #GATEWAY_SECRET}: shared secret the oncokb-public gateway sends in the
 *     {@value #GATEWAY_TOKEN_HEADER} header. Every request to the MCP path must carry it (see
 *     {@link McpOriginFilter}). Required when MCP is enabled: unset, blank, shorter than
 *     {@value #MIN_GATEWAY_SECRET_LENGTH} characters, or containing anything but visible ASCII or a
 *     comma stops startup. Never read when MCP is off and never logged.</li>
 * </ul>
 */
public final class McpSettings {
    public static final String ENABLED = "mcp.enabled";
    public static final String ALLOWED_ORIGINS = "mcp.allowed_origins";
    public static final String MAX_REQUEST_BYTES = "mcp.max_request_bytes";
    static final int DEFAULT_MAX_REQUEST_BYTES = 64 * 1024;
    public static final String MAX_RESULT_BYTES = "mcp.max_result_bytes";
    static final int DEFAULT_MAX_RESULT_BYTES = 32 * 1024;
    /** Smallest accepted result cap: room for the capped payload's fallback plus the text content. */
    static final int MIN_RESULT_BYTES = McpResultCap.MIN_PAYLOAD_BYTES + McpToolResult.TEXT_RESERVE_BYTES;

    public static final String GATEWAY_SECRET = "mcp.gateway_secret";
    public static final String GATEWAY_TOKEN_HEADER = "X-OncoKB-Gateway-Token";
    static final int MIN_GATEWAY_SECRET_LENGTH = 32;

    private McpSettings() {
    }

    public static boolean isEnabled() {
        return Boolean.parseBoolean(StringUtils.trimToEmpty(PropertiesUtils.getProperties(ENABLED)));
    }

    public static Set<String> allowedOrigins() {
        return parseOrigins(PropertiesUtils.getProperties(ALLOWED_ORIGINS));
    }

    /**
     * The configured gateway secret, validated. Only call this when MCP is enabled. The error names
     * the property but never includes its value.
     */
    public static String gatewaySecret() {
        return checkGatewaySecret(PropertiesUtils.getProperties(GATEWAY_SECRET));
    }

    static String checkGatewaySecret(String value) {
        if (StringUtils.isBlank(value)) {
            throw new IllegalStateException(GATEWAY_SECRET + " must be set when " + ENABLED + "=true");
        }
        if (value.length() < MIN_GATEWAY_SECRET_LENGTH) {
            throw new IllegalStateException(GATEWAY_SECRET + " must be at least " + MIN_GATEWAY_SECRET_LENGTH + " characters long");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            // Visible ASCII only: it is sent as an HTTP header value, where surrounding whitespace is
            // stripped and non-ASCII bytes are not reliably preserved, so anything else could never match.
            if (c < 0x21 || c > 0x7e) {
                throw new IllegalStateException(GATEWAY_SECRET + " must contain only visible ASCII characters (no whitespace)");
            }
            // An intermediary may join repeated headers with commas; a secret containing one would
            // make a joined pair of headers ambiguous with a single value.
            if (c == ',') {
                throw new IllegalStateException(GATEWAY_SECRET + " must not contain a comma");
            }
        }
        return value;
    }

    public static int maxRequestBytes() {
        return positiveInt(MAX_REQUEST_BYTES, DEFAULT_MAX_REQUEST_BYTES);
    }

    /**
     * The configured result cap. A value below {@link #MIN_RESULT_BYTES}, where the cap could not
     * be honoured, is a configuration error and stops startup.
     */
    public static int maxResultBytes() {
        // Validated as written: unlike the request limit, a zero, negative or non-numeric value is
        // rejected rather than replaced by the default. Only an unset or blank property uses the default.
        String value = StringUtils.trimToNull(PropertiesUtils.getProperties(MAX_RESULT_BYTES));
        if (value == null) {
            return DEFAULT_MAX_RESULT_BYTES;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(MAX_RESULT_BYTES + " must be an integer of at least " + MIN_RESULT_BYTES + " bytes, got '" + value + "'");
        }
        return checkMaxResultBytes(parsed);
    }

    static int checkMaxResultBytes(int value) {
        if (value < MIN_RESULT_BYTES) {
            throw new IllegalArgumentException(MAX_RESULT_BYTES + " must be at least " + MIN_RESULT_BYTES + " bytes, got " + value);
        }
        return value;
    }

    private static int positiveInt(String property, int defaultValue) {
        String value = StringUtils.trimToNull(PropertiesUtils.getProperties(property));
        if (value == null) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * Parses the allowlist. Every trimmed entry must be, exactly as written, a concrete {@code http}
     * or {@code https} origin {@code scheme://host[:port]} with no trailing slash and a port in
     * 1-65535. Wildcards such as {@code *} or
     * {@code https://*.example.org}, paths, queries, fragments and user info are configuration errors
     * and throw, so a bad allowlist stops startup instead of silently widening access.
     */
    static Set<String> parseOrigins(String value) {
        Set<String> origins = new LinkedHashSet<>();
        if (value != null) {
            for (String entry : value.split(",")) {
                String trimmed = entry.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String origin = normalizeOrigin(trimmed);
                if (origin == null) {
                    throw new IllegalArgumentException(ALLOWED_ORIGINS + " entry '" + trimmed
                        + "' is not a concrete http(s) origin of the form scheme://host[:port]");
                }
                origins.add(origin);
            }
        }
        return Collections.unmodifiableSet(origins);
    }

    /**
     * Returns the canonical form of a serialized origin ({@code scheme://host[:port]}, lower case,
     * default port dropped), or null if the value is not exactly one concrete http(s) origin.
     */
    static String normalizeOrigin(String value) {
        if (value == null || value.isEmpty() || !value.equals(value.trim())) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return null;
        }
        // getHost() is null for anything that is not a well-formed server authority, which also
        // rules out wildcard hosts such as "*.example.org".
        String host = uri.getHost();
        if (host == null || host.isEmpty() || uri.getRawUserInfo() != null || uri.getRawQuery() != null
            || uri.getRawFragment() != null || !StringUtils.isEmpty(uri.getRawPath())) {
            return null;
        }
        int port = uri.getPort();
        String authority = uri.getRawAuthority();
        if (port == 0 || port > 65535 || (port == -1 && authority != null && authority.endsWith(":"))) {
            // java.net.URI does not range-check ports, and "host:" parses as no port at all.
            return null;
        }
        StringBuilder origin = new StringBuilder(scheme).append("://").append(host.toLowerCase(Locale.ROOT));
        boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
        if (port != -1 && !defaultPort) {
            origin.append(':').append(port);
        }
        return origin.toString();
    }
}
