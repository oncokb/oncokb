package org.mskcc.cbio.oncokb.api.mcp;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;

/**
 * Origin validation and CORS for the MCP endpoint ({@value #MCP_PATH}).
 * <p>
 * Must be mapped in web.xml <em>before</em> Tomcat's {@code CorsFilter}, which allows every origin
 * for the REST API. For the MCP path this filter:
 * <ul>
 *     <li>passes requests without an {@code Origin} header (server-to-server clients) unchanged;</li>
 *     <li>rejects any {@code Origin} not listed in {@value McpSettings#ALLOWED_ORIGINS} with 403, as
 *     the MCP Streamable HTTP transport requires (DNS-rebinding protection), and also repeated
 *     {@code Origin} headers and comma-joined values;</li>
 *     <li>for an allowlisted origin, answers the CORS preflight itself and echoes only that origin,
 *     never {@code *};</li>
 *     <li>owns every {@code Access-Control-*} response header on the MCP path: headers that later
 *     filters try to set are dropped. Tomcat 8.5's {@code CorsFilter} adds
 *     {@code Access-Control-Allow-Origin: *} to every response, even one with no {@code Origin}
 *     header, which would otherwise give an allowed origin two values (browsers reject that) and
 *     every other MCP response a wildcard. This also applies when MCP is disabled, so the path never
 *     carries a wildcard;</li>
 *     <li>hides the {@code Origin} header from the rest of the chain, so {@code CorsFilter} does not
 *     treat an MCP call as a CORS request (or answer its preflight).</li>
 * </ul>
 * Other paths pass through untouched, so their CORS headers come only from {@code CorsFilter}.
 */
public class McpOriginFilter implements Filter {
    static final String MCP_PATH = "/api/v1/mcp";
    private static final String ORIGIN = "Origin";
    private static final String CORS_HEADER_PREFIX = "Access-Control-";
    static final String FORBIDDEN_BODY = "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":" + JsonRpc.INVALID_REQUEST
        + ",\"message\":\"Forbidden: Origin is not allowed.\"}}";

    private boolean enabled;
    private Set<String> allowedOrigins;

    public McpOriginFilter() {
    }

    McpOriginFilter(boolean enabled, Set<String> allowedOrigins) {
        this.enabled = enabled;
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void init(FilterConfig filterConfig) {
        if (allowedOrigins == null) {
            enabled = McpSettings.isEnabled();
            // Parsed (and so validated) only when MCP is on; an invalid allowlist throws and fails startup.
            allowedOrigins = enabled ? McpSettings.allowedOrigins() : Collections.<String>emptySet();
        }
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {
        if (!(req instanceof HttpServletRequest) || !(res instanceof HttpServletResponse)
            || !isMcpPath((HttpServletRequest) req)) {
            chain.doFilter(req, res);
            return;
        }
        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) res;
        // CORS headers on this path come only from this filter; the rest of the chain cannot add any.
        HttpServletResponse downstream = new WithoutDownstreamCors(response);
        if (!enabled) {
            chain.doFilter(request, downstream);
            return;
        }
        List<String> originHeaders = headerValues(request, ORIGIN);
        if (originHeaders.isEmpty()) {
            chain.doFilter(request, downstream);
            return;
        }
        // A present Origin must be exactly one header carrying one origin; repeated headers or a
        // comma-joined list are refused rather than matched piecemeal.
        String origin = originHeaders.size() == 1 ? originHeaders.get(0) : null;
        if (origin == null || !isAllowed(origin)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getOutputStream().write(FORBIDDEN_BODY.getBytes(StandardCharsets.UTF_8));
            return;
        }

        response.setHeader("Access-Control-Allow-Origin", origin);
        response.addHeader("Vary", ORIGIN);
        if ("OPTIONS".equals(request.getMethod()) && request.getHeader("Access-Control-Request-Method") != null) {
            response.setHeader("Access-Control-Allow-Methods", "POST");
            response.setHeader("Access-Control-Allow-Headers", "Content-Type, Accept, Authorization, MCP-Protocol-Version");
            response.setHeader("Access-Control-Max-Age", "600");
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }
        chain.doFilter(new WithoutOrigin(request), downstream);
    }

    @Override
    public void destroy() {
    }

    boolean isAllowed(String origin) {
        // "null" (sandboxed or file:// pages), "*", comma-joined lists and anything else that is not
        // one concrete http(s) origin normalize to null and are never allowed.
        String normalized = origin.indexOf(',') >= 0 ? null : McpSettings.normalizeOrigin(origin.trim());
        return normalized != null && allowedOrigins.contains(normalized);
    }

    private static List<String> headerValues(HttpServletRequest request, String name) {
        List<String> values = new ArrayList<>();
        Enumeration headers = request.getHeaders(name);
        while (headers != null && headers.hasMoreElements()) {
            values.add(String.valueOf(headers.nextElement()));
        }
        if (values.isEmpty() && request.getHeader(name) != null) {
            values.add(request.getHeader(name));
        }
        return values;
    }

    static boolean isMcpPath(HttpServletRequest request) {
        return MCP_PATH.equals(pathWithinApplication(request));
    }

    static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (uri == null) {
            return "";
        }
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        return uri;
    }

    static boolean isCorsHeader(String name) {
        return name != null && name.regionMatches(true, 0, CORS_HEADER_PREFIX, 0, CORS_HEADER_PREFIX.length());
    }

    /** Drops {@code Access-Control-*} headers set downstream; every other header passes through. */
    private static final class WithoutDownstreamCors extends HttpServletResponseWrapper {
        WithoutDownstreamCors(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void setHeader(String name, String value) {
            if (!isCorsHeader(name)) {
                super.setHeader(name, value);
            }
        }

        @Override
        public void addHeader(String name, String value) {
            if (!isCorsHeader(name)) {
                super.addHeader(name, value);
            }
        }

        @Override
        public void setIntHeader(String name, int value) {
            if (!isCorsHeader(name)) {
                super.setIntHeader(name, value);
            }
        }

        @Override
        public void addIntHeader(String name, int value) {
            if (!isCorsHeader(name)) {
                super.addIntHeader(name, value);
            }
        }

        @Override
        public void setDateHeader(String name, long value) {
            if (!isCorsHeader(name)) {
                super.setDateHeader(name, value);
            }
        }

        @Override
        public void addDateHeader(String name, long value) {
            if (!isCorsHeader(name)) {
                super.addDateHeader(name, value);
            }
        }
    }

    private static final class WithoutOrigin extends HttpServletRequestWrapper {
        WithoutOrigin(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getHeader(String name) {
            return ORIGIN.equalsIgnoreCase(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration getHeaders(String name) {
            return ORIGIN.equalsIgnoreCase(name) ? Collections.enumeration(Collections.emptyList()) : super.getHeaders(name);
        }

        @Override
        public Enumeration getHeaderNames() {
            List<String> names = new ArrayList<>();
            Enumeration all = super.getHeaderNames();
            while (all != null && all.hasMoreElements()) {
                String name = String.valueOf(all.nextElement());
                if (!ORIGIN.equalsIgnoreCase(name)) {
                    names.add(name);
                }
            }
            return Collections.enumeration(names);
        }
    }
}
