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
 *     {@code https://www.oncokb.org}) allowed to call the endpoint. Requests without an
 *     {@code Origin} header (server-to-server MCP clients, the gateway) are always allowed;
 *     requests with any other {@code Origin} get 403. Default: none.</li>
 *     <li>{@value #MAX_REQUEST_BYTES}: largest accepted request body. Default
 *     {@value #DEFAULT_MAX_REQUEST_BYTES}.</li>
 * </ul>
 */
public final class McpSettings {
    public static final String ENABLED = "mcp.enabled";
    public static final String ALLOWED_ORIGINS = "mcp.allowed_origins";
    public static final String MAX_REQUEST_BYTES = "mcp.max_request_bytes";
    static final int DEFAULT_MAX_REQUEST_BYTES = 64 * 1024;

    private McpSettings() {
    }

    public static boolean isEnabled() {
        return Boolean.parseBoolean(StringUtils.trimToEmpty(PropertiesUtils.getProperties(ENABLED)));
    }

    public static Set<String> allowedOrigins() {
        return parseOrigins(PropertiesUtils.getProperties(ALLOWED_ORIGINS));
    }

    public static int maxRequestBytes() {
        String value = StringUtils.trimToNull(PropertiesUtils.getProperties(MAX_REQUEST_BYTES));
        if (value == null) {
            return DEFAULT_MAX_REQUEST_BYTES;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : DEFAULT_MAX_REQUEST_BYTES;
        } catch (NumberFormatException e) {
            return DEFAULT_MAX_REQUEST_BYTES;
        }
    }

    /**
     * Parses the allowlist. Every entry must be a concrete {@code http} or {@code https} origin,
     * {@code scheme://host[:port]} (one trailing slash is tolerated). Wildcards such as {@code *} or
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
                String origin = normalizeOrigin(StringUtils.removeEnd(trimmed, "/"));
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
        StringBuilder origin = new StringBuilder(scheme).append("://").append(host.toLowerCase(Locale.ROOT));
        boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
        if (port != -1 && !defaultPort) {
            origin.append(':').append(port);
        }
        return origin.toString();
    }
}
