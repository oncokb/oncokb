package org.mskcc.cbio.oncokb.api.mcp;

import io.sentry.Sentry;
import io.sentry.SentryClient;
import io.sentry.connection.Connection;
import io.sentry.connection.EventSendCallback;
import io.sentry.context.SingletonContextManager;
import io.sentry.event.Event;
import io.sentry.event.EventBuilder;
import io.sentry.event.helper.HttpEventBuilderHelper;
import io.sentry.event.interfaces.HttpInterface;
import io.sentry.servlet.SentryServletRequestListener;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mskcc.cbio.oncokb.config.FilteredSentryExceptionResolver;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;

import javax.servlet.ServletInputStream;
import javax.servlet.ServletRequestEvent;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The gateway credential never reaches Sentry: {@link McpSentryRedaction} strips it from any
 * event's HTTP interface, and {@link FilteredSentryExceptionResolver} sends nothing for the MCP path.
 */
public class McpSentryRedactionTest {
    private static final String SECRET = McpTestSecrets.GATEWAY_SECRET;
    private static final MockServletContext CONTEXT = new MockServletContext();

    private final List<Event> sent = Collections.synchronizedList(new ArrayList<Event>());
    private final SentryServletRequestListener listener = new SentryServletRequestListener();
    private SentryClient client;

    @Before
    public void setUp() {
        client = new SentryClient(new Connection() {
            @Override
            public void send(Event event) {
                sent.add(event);
            }

            @Override
            public void addEventSendCallback(EventSendCallback eventSendCallback) {
            }

            @Override
            public void close() {
            }
        }, new SingletonContextManager());
        // What DefaultSentryClientFactory installs in a servlet container, then ours, as in MvcConfigurationEnterprise.
        client.addBuilderHelper(new HttpEventBuilderHelper());
        McpSentryRedaction.install(client);
        McpSentryRedaction.install(client);
        Sentry.setStoredClient(client);
    }

    @After
    public void tearDown() {
        Sentry.setStoredClient(null);
    }

    @Test
    public void installIsIdempotentAndRunsAfterTheHttpHelper() {
        int ours = 0;
        for (Object helper : client.getBuilderHelpers()) {
            if (helper instanceof McpSentryRedaction) {
                ours++;
            }
        }
        assertEquals(1, ours);
        assertTrue(client.getBuilderHelpers().get(client.getBuilderHelpers().size() - 1) instanceof McpSentryRedaction);
    }

    @Test
    public void headerIsRedactedFromEventsInAnyCase() {
        for (String name : new String[]{McpSettings.GATEWAY_TOKEN_HEADER, "x-oncokb-gateway-token", "X-ONCOKB-GATEWAY-TOKEN", "x-OnCoKb-GaTeWaY-tOkEn"}) {
            sent.clear();
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/info");
            request.addHeader(name, SECRET);
            request.addHeader("User-Agent", "bench");
            withRequest(request, () -> client.sendEvent(new EventBuilder().withMessage("boom")));
            assertEquals(1, sent.size());
            HttpInterface http = httpInterface(sent.get(0));
            assertNotNull(http);
            assertNoSecret(name, sent.get(0));
            assertTrue(name, hasHeader(http.getHeaders(), "User-Agent"));
            assertEquals("/api/v1/info", http.getRequestUrl().replaceFirst("^https?://[^/]+", ""));
        }
    }

    /**
     * Sentry.capture(Event) skips builder helpers, so a prebuilt event whose HTTP interface came
     * from the original request must be dropped by the send check; one without the header is sent.
     */
    @Test
    public void prebuiltEventCarryingTheHeaderIsNotSent() {
        for (String name : new String[]{McpSettings.GATEWAY_TOKEN_HEADER, "x-oncokb-gateway-token", "X-ONCOKB-GATEWAY-TOKEN", "x-OnCoKb-GaTeWaY-tOkEn"}) {
            sent.clear();
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/mcp");
            request.addHeader(name, SECRET);
            Event event = new EventBuilder().withMessage("prebuilt")
                .withSentryInterface(new HttpInterface(request)).build();
            withRequest(request, () -> Sentry.capture(event));
            Sentry.capture(event);
            assertEquals(name, Collections.<Event>emptyList(), sent);
        }

        MockHttpServletRequest clean = new MockHttpServletRequest("POST", "/api/v1/info");
        clean.addHeader("User-Agent", "bench");
        Event withoutHeader = new EventBuilder().withMessage("prebuilt").withSentryInterface(new HttpInterface(clean)).build();
        Sentry.capture(withoutHeader);
        Event withoutHttp = new EventBuilder().withMessage("no http").build();
        Sentry.capture(withoutHttp);
        assertEquals(2, sent.size());
        assertTrue(hasHeader(httpInterface(sent.get(0)).getHeaders(), "User-Agent"));
    }

    @Test
    public void eventsWithoutTheHeaderKeepTheirHttpInterface() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/info");
        request.addHeader("User-Agent", "bench");
        withRequest(request, () -> client.sendEvent(new EventBuilder().withMessage("boom")));
        assertEquals(1, sent.size());
        assertTrue(hasHeader(httpInterface(sent.get(0)).getHeaders(), "User-Agent"));
    }

    /**
     * An authenticated MCP request whose body read fails, outside tool dispatch, so the exception
     * leaves McpController and reaches the enterprise Sentry resolver: no event is sent, and the
     * resolver still returns null so the other Spring resolvers run.
     */
    @Test
    public void mcpExceptionOutsideToolDispatchSendsNoEvent() throws Exception {
        McpController controller = new McpController();
        controller.toolRegistry = new McpControllerTest.StubToolRegistry();
        controller.resourceRegistry = new McpControllerTest.StubResourceRegistry();
        McpOriginFilter filter = new McpOriginFilter(true, McpSettings.parseOrigins("https://www.oncokb.org"), SECRET);
        FilteredSentryExceptionResolver resolver = new FilteredSentryExceptionResolver();

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/mcp") {
            @Override
            public ServletInputStream getInputStream() {
                throw new IllegalStateException("simulated body read failure");
            }
        };
        request.setContentType("application/json");
        request.addHeader("Accept", "application/json, text/event-stream");
        request.addHeader("x-oncokb-GATEWAY-token", SECRET);
        MockHttpServletResponse response = new MockHttpServletResponse();
        final Exception[] thrown = {null};
        final Object[] resolved = {"unset"};
        withRequest(request, () -> filter.doFilter(request, response, (req, res) -> {
            try {
                controller.handle((HttpServletRequest) req, (HttpServletResponse) res);
            } catch (Exception e) {
                thrown[0] = e;
                resolved[0] = resolver.resolveException((HttpServletRequest) req, (HttpServletResponse) res, null, e);
            }
        }));
        assertNotNull("the request must get past the gateway check and fail in the controller", thrown[0]);
        assertEquals(null, resolved[0]);
        assertEquals(Collections.<Event>emptyList(), sent);

        // Even if some other route captured it (here a direct capture), the header is redacted.
        withRequest(request, () -> Sentry.capture(thrown[0]));
        assertEquals(1, sent.size());
        assertNoSecret("direct capture", sent.get(0));
    }

    @Test
    public void nonMcpExceptionsAreStillReportedWithoutTheHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/mcp/");
        request.addHeader(McpSettings.GATEWAY_TOKEN_HEADER, SECRET);
        FilteredSentryExceptionResolver resolver = new FilteredSentryExceptionResolver();
        withRequest(request, () -> resolver.resolveException(request, new MockHttpServletResponse(), null, new RuntimeException("boom")));
        assertEquals(1, sent.size());
        assertNoSecret("alias", sent.get(0));
    }

    // ---- helpers ----

    private interface Body {
        void run() throws Exception;
    }

    private void withRequest(HttpServletRequest request, Body body) {
        listener.requestInitialized(new ServletRequestEvent(CONTEXT, request));
        try {
            body.run();
        } catch (Exception e) {
            throw new AssertionError(e);
        } finally {
            listener.requestDestroyed(new ServletRequestEvent(CONTEXT, request));
        }
    }

    private static HttpInterface httpInterface(Event event) {
        return (HttpInterface) event.getSentryInterfaces().get(HttpInterface.HTTP_INTERFACE);
    }

    private static boolean hasHeader(Map<String, Collection<String>> headers, String name) {
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static void assertNoSecret(String label, Event event) {
        HttpInterface http = httpInterface(event);
        if (http != null) {
            assertFalse(label, hasHeader(http.getHeaders(), McpSettings.GATEWAY_TOKEN_HEADER));
            assertFalse(label, String.valueOf(http.getHeaders()).contains(SECRET));
            assertFalse(label, String.valueOf(http).contains(SECRET));
        }
        assertFalse(label, String.valueOf(event.getSentryInterfaces()).contains(SECRET));
        assertFalse(label, String.valueOf(event.getExtra()).contains(SECRET));
        assertFalse(label, String.valueOf(event.getTags()).contains(SECRET));
    }
}
