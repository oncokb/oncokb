package org.mskcc.cbio.oncokb.api.mcp;

import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mskcc.cbio.oncokb.logging.RequestResponseLoggingFilter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.FilterChain;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * {@link RequestResponseLoggingFilter} never logs MCP request or response bodies, at any level,
 * while other paths keep their DEBUG body logging and every path keeps the INFO lines.
 */
public class McpRequestLoggingTest {
    private static final String REQUEST_BODY = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"x\",\"arguments\":{\"hugoSymbol\":\"SECRET_QUERY_BRAF\"}}}";
    private static final String RESPONSE_BODY = "{\"result\":\"SECRET_RESULT_V600E\"}";

    private final Logger logger = Logger.getLogger(RequestResponseLoggingFilter.class);
    private final List<String> messages = new ArrayList<>();
    private Level previousLevel;
    private AppenderSkeleton appender;

    @Before
    public void capture() {
        previousLevel = logger.getLevel();
        appender = new AppenderSkeleton() {
            @Override
            protected void append(LoggingEvent event) {
                messages.add(event.getLevel() + " " + event.getRenderedMessage());
            }

            @Override
            public void close() {
            }

            @Override
            public boolean requiresLayout() {
                return false;
            }
        };
        logger.addAppender(appender);
    }

    @After
    public void release() {
        logger.removeAppender(appender);
        logger.setLevel(previousLevel);
    }

    @Test
    public void mcpBodiesAreNeverLoggedAtAnyLevel() throws Exception {
        for (Level level : Arrays.asList(Level.ALL, Level.TRACE, Level.DEBUG, Level.INFO)) {
            for (String uri : Arrays.asList("/api/v1/mcp", "/api/v1/mcp/", "/api/v1/mcp;jsessionid=x", "/api/v1/mcp.json", "/api/v1/MCP")) {
                logger.setLevel(level);
                messages.clear();
                MockHttpServletResponse response = run(new MockHttpServletRequest("POST", uri));
                String label = level + " " + uri + " " + messages;
                assertEquals(label, RESPONSE_BODY, response.getContentAsString());
                for (String message : messages) {
                    assertFalse(label, message.contains("SECRET_QUERY") || message.contains("SECRET_RESULT") || message.contains("Body:"));
                }
                assertTrue(label, messages.contains("INFO Incoming Request: POST " + uri));
                assertTrue(label, messages.stream().anyMatch(m -> m.startsWith("INFO Response status: ")));
            }
        }
    }

    @Test
    public void percentEncodedMcpPathIsAlsoSkipped() throws Exception {
        logger.setLevel(Level.DEBUG);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/%6Dcp");
        request.setServletPath("/api/v1");
        request.setPathInfo("/mcp");
        run(request);
        for (String message : messages) {
            assertFalse(messages.toString(), message.contains("SECRET_QUERY") || message.contains("SECRET_RESULT"));
        }
    }

    @Test
    public void otherPathsStillLogBodiesAtDebug() throws Exception {
        logger.setLevel(Level.DEBUG);
        MockHttpServletResponse response = run(new MockHttpServletRequest("POST", "/api/v1/annotate/mutations/byProteinChange"));
        assertEquals(RESPONSE_BODY, response.getContentAsString());
        assertTrue(messages.toString(), messages.stream().anyMatch(m -> m.startsWith("DEBUG Request: POST") && m.contains("SECRET_QUERY")));
        assertTrue(messages.toString(), messages.stream().anyMatch(m -> m.startsWith("DEBUG Response: 200") && m.contains("SECRET_RESULT")));
    }

    @Test
    public void otherPathsLogNoBodiesAtInfo() throws Exception {
        logger.setLevel(Level.INFO);
        run(new MockHttpServletRequest("POST", "/api/v1/annotate/mutations/byProteinChange"));
        for (String message : messages) {
            assertFalse(messages.toString(), message.contains("SECRET_QUERY") || message.contains("SECRET_RESULT"));
        }
        assertTrue(messages.contains("INFO Incoming Request: POST /api/v1/annotate/mutations/byProteinChange"));
    }

    /** Runs the filter with a chain that reads the whole request body and writes a response body. */
    private MockHttpServletResponse run(MockHttpServletRequest request) throws Exception {
        request.setContentType("application/json");
        request.setCharacterEncoding("UTF-8");
        request.setContent(REQUEST_BODY.getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = new FilterChain() {
            @Override
            public void doFilter(ServletRequest req, ServletResponse res) throws java.io.IOException {
                ByteArrayOutputStream read = new ByteArrayOutputStream();
                byte[] buffer = new byte[256];
                int n;
                java.io.InputStream in = req.getInputStream();
                while ((n = in.read(buffer)) != -1) {
                    read.write(buffer, 0, n);
                }
                assertArrayEquals(REQUEST_BODY.getBytes(StandardCharsets.UTF_8), read.toByteArray());
                res.setContentType("application/json");
                res.getOutputStream().write(RESPONSE_BODY.getBytes(StandardCharsets.UTF_8));
            }
        };
        new RequestResponseLoggingFilter().doFilter(request, response, chain);
        return response;
    }
}
