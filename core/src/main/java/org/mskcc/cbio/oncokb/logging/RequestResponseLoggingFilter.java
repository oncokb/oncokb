package org.mskcc.cbio.oncokb.logging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Logs every request's method and path and its response status at INFO, and at DEBUG also the
 * request and response bodies. Bodies are never logged for the MCP endpoint ({@value #MCP_PATH}):
 * its JSON-RPC messages carry caller queries and results, so at any level only the INFO lines are
 * written for it. That covers the exact path and any variant of it (trailing slash, suffix, path
 * parameters, percent-encoding), since such requests may still carry MCP payloads.
 */
@Order(1)
public class RequestResponseLoggingFilter extends OncePerRequestFilter {
    private static final Logger LOGGER = LoggerFactory.getLogger(RequestResponseLoggingFilter.class);
    private static final String REQUEST_ID_HEADER = "X-Request-ID";
    private static final String USER_AGENT_HEADER = "User-Agent";
    private static final String MDC_REQUEST_ID_KEY = "requestId";
    private static final String MDC_USER_AGENT_KEY = "userAgent";
    static final String MCP_PATH = "/api/v1/mcp";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String requestId = request.getHeader(REQUEST_ID_HEADER);
        if (requestId == null || requestId.isEmpty()) {
            requestId = UUID.randomUUID().toString();
        }
        String userAgent = request.getHeader(USER_AGENT_HEADER);

        MDC.put(MDC_REQUEST_ID_KEY, requestId);
        if (userAgent != null && !userAgent.isEmpty()) {
            MDC.put(MDC_USER_AGENT_KEY, userAgent);
        }

        try {
            ContentCachingRequestWrapper wrappedRequest = new ContentCachingRequestWrapper(request);
            ContentCachingResponseWrapper wrappedResponse = new ContentCachingResponseWrapper(response);
            String url = wrappedRequest.getRequestURI();
            String method = wrappedRequest.getMethod();
            LOGGER.info("Incoming Request: {} {}", method, url);
            if (LOGGER.isDebugEnabled()) {

                filterChain.doFilter(wrappedRequest, wrappedResponse);

                // MCP requests take the same (wrapped) path, so their responses are unchanged, but
                // their bodies are never written to the log.
                boolean logBodies = !isMcpRequest(request);
                logRequest(wrappedRequest, logBodies);
                logResponse(wrappedResponse, logBodies);
            } else {
                filterChain.doFilter(request, response);
            }
            int status = wrappedResponse.getStatusCode();
            LOGGER.info("Response status: {}", status);
        } catch (Exception e) {
            LOGGER.error("Unhandled exception", e);
            throw e;
        } finally {
            MDC.remove(MDC_REQUEST_ID_KEY);
            MDC.remove(MDC_USER_AGENT_KEY);
        }
    }

    /**
     * True for the MCP path or anything that may be routed to it: the raw request URI (minus the
     * context path) or the container-decoded servlet path plus path info starting with
     * {@value #MCP_PATH}.
     */
    static boolean isMcpRequest(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (uri != null && contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        String decoded = (request.getServletPath() == null ? "" : request.getServletPath())
            + (request.getPathInfo() == null ? "" : request.getPathInfo());
        return startsWithMcp(uri) || startsWithMcp(decoded);
    }

    private static boolean startsWithMcp(String path) {
        return path != null && path.toLowerCase(java.util.Locale.ROOT).startsWith(MCP_PATH);
    }

    private void logRequest(ContentCachingRequestWrapper request, boolean logBody) throws IOException {
        StringBuilder requestLog = new StringBuilder();
        requestLog.append("Request: ")
                .append(request.getMethod())
                .append(" ")
                .append(request.getRequestURI());

        if (logBody) {
            byte[] requestBody = request.getContentAsByteArray();
            if (requestBody.length > 0) {
                requestLog.append("\nBody: ").append(new String(requestBody, StandardCharsets.UTF_8));
            }
        }

        LOGGER.debug(requestLog.toString());
    }

    private void logResponse(ContentCachingResponseWrapper response, boolean logBody) throws IOException {
        StringBuilder responseLog = new StringBuilder();
        responseLog.append("Response: ")
                .append(response.getStatusCode());

        if (logBody) {
            byte[] responseBody = response.getContentAsByteArray();
            if (responseBody.length > 0) {
                responseLog.append("\nBody: ").append(new String(responseBody, StandardCharsets.UTF_8));
            }
        }

        LOGGER.debug(responseLog.toString());
        response.copyBodyToResponse();
    }
}
