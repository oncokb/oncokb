package org.mskcc.cbio.oncokb.config;

import io.sentry.spring.SentryExceptionResolver;
import org.mskcc.cbio.oncokb.api.mcp.McpOriginFilter;
import org.springframework.web.servlet.ModelAndView;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * Reports unhandled exceptions to Sentry, except known client-side noise and anything on the MCP
 * endpoint. MCP requests carry the gateway credential, and Sentry builds its HTTP data from the
 * original request; {@code McpSentryRedaction} removes the header from any event, and this resolver
 * additionally sends none for the MCP path. It always returns null, so the other Spring exception
 * resolvers still handle the exception.
 */
public class FilteredSentryExceptionResolver extends SentryExceptionResolver {
    // Exclude specific events https://stackoverflow.com/questions/48914391/avoid-reporting-broken-pipe-errors-to-sentry-in-a-spring-boot-application
    @Override
    public ModelAndView resolveException(HttpServletRequest request,
                                         HttpServletResponse response,
                                         Object handler,
                                         Exception ex) {
        if (McpOriginFilter.isMcpPath(request)) {
            return null;
        }
        Throwable rootCause = ex;

        while (rootCause.getCause() != null && rootCause.getCause() != rootCause) {
            rootCause = rootCause.getCause();
        }

        if (rootCause.getMessage() == null || (!rootCause.getMessage().contains("Broken pipe")
            && !rootCause.getMessage().contains("ClientAbortException")
            && !rootCause.getMessage().contains("Connection reset by peer")
            && !rootCause.getMessage().contains("Cannot deserialize value")
            && !rootCause.getMessage().contains("Required request body content is missing")
            && !rootCause.getMessage().contains("Required request body is missing")
            && !rootCause.getMessage().contains("Failed to convert value of type 'java.lang.String' to required type 'java.lang.Integer'")
            && !rootCause.getMessage().contains("Required String parameter "))
        ) {
            super.resolveException(request, response, handler, ex);
        }
        return null;
    }
}
