package org.mskcc.cbio.oncokb.api.mcp;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.FilterChain;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The gateway shared secret on the MCP path ({@link McpOriginFilter}) and its startup checks
 * ({@link McpSettings#gatewaySecret()}, {@link McpController#requireGatewaySecret()}).
 */
public class McpGatewaySecretTest {
    private static final String SECRET = McpTestSecrets.GATEWAY_SECRET;
    private static final String HEADER = McpSettings.GATEWAY_TOKEN_HEADER;
    private static final String WRONG = "fake-but-wrong-gateway-secret-abcdefghijk";
    private static final List<String> PROPERTIES = Arrays.asList(McpSettings.ENABLED, McpSettings.ALLOWED_ORIGINS, McpSettings.GATEWAY_SECRET);

    private final Map<String, String> savedProperties = new LinkedHashMap<>();

    @Before
    public void saveProperties() {
        for (String name : PROPERTIES) {
            savedProperties.put(name, System.getProperty(name));
        }
    }

    @After
    public void restoreProperties() {
        for (Map.Entry<String, String> saved : savedProperties.entrySet()) {
            if (saved.getValue() == null) {
                System.clearProperty(saved.getKey());
            } else {
                System.setProperty(saved.getKey(), saved.getValue());
            }
        }
    }

    // ---- request checks ----

    @Test
    public void correctTokenReachesTheChainWithTheHeaderHidden() throws Exception {
        Recorded recorded = run(filter(), mcpRequest("POST", SECRET));
        assertTrue(recorded.chainCalled);
        assertEquals(200, recorded.response.getStatus());
        assertNull(recorded.seenHeader);
        assertFalse(recorded.seenHeaderNames.toString(), containsIgnoreCase(recorded.seenHeaderNames, HEADER));
        assertFalse(recorded.seenHeaderValues);
    }

    /**
     * The int and date accessors must not reach the original header either: the servlet API's
     * "absent" (-1), never a parse of the value (whose failure could quote it in an exception).
     */
    @Test
    public void hiddenHeaderIsAbsentFromIntAndDateAccessorsInAnyCase() throws Exception {
        for (String name : Arrays.asList(HEADER, "x-oncokb-gateway-token", "X-ONCOKB-GATEWAY-TOKEN", "x-OnCoKb-GaTeWaY-tOkEn")) {
            MockHttpServletRequest request = mcpRequest("POST", null);
            request.addHeader(name, SECRET);
            request.addHeader("X-Number", "42");
            final Object[] seen = new Object[4];
            filter().doFilter(request, new MockHttpServletResponse(), (req, res) -> {
                HttpServletRequest http = (HttpServletRequest) req;
                for (int i = 0; i < 2; i++) {
                    String lookup = i == 0 ? name : name.toUpperCase();
                    seen[i] = http.getIntHeader(lookup);
                    seen[i + 2] = http.getDateHeader(lookup.toLowerCase());
                }
                assertEquals(42, http.getIntHeader("x-number"));
            });
            assertEquals(name, Arrays.<Object>asList(-1, -1, -1L, -1L), Arrays.asList(seen));
        }
        // Directly, with a value that would parse: still hidden.
        MockHttpServletRequest numeric = new MockHttpServletRequest("POST", "/api/v1/mcp");
        numeric.addHeader("x-oncokb-gateway-token", "12345");
        McpOriginFilter.WithoutHeaders view = new McpOriginFilter.WithoutHeaders(numeric, HEADER);
        assertEquals(-1, view.getIntHeader("X-OncoKB-Gateway-Token"));
        assertEquals(-1L, view.getDateHeader("X-ONCOKB-GATEWAY-TOKEN"));
        assertNull(view.getHeader("x-oncokb-gateway-token"));
    }

    @Test
    public void correctTokenWithAllowedOriginAlsoHidesTheHeader() throws Exception {
        MockHttpServletRequest request = mcpRequest("POST", SECRET);
        request.addHeader("Origin", "https://www.oncokb.org");
        Recorded recorded = run(filter(), request);
        assertTrue(recorded.chainCalled);
        assertNull(recorded.seenHeader);
        assertFalse(containsIgnoreCase(recorded.seenHeaderNames, HEADER));
    }

    @Test
    public void missingWrongDuplicateOrNearMissTokensGetTheSame403() throws Exception {
        List<MockHttpServletRequest> requests = new ArrayList<>();
        requests.add(mcpRequest("POST", null));
        requests.add(mcpRequest("POST", ""));
        requests.add(mcpRequest("POST", WRONG));
        requests.add(mcpRequest("POST", SECRET + "x"));
        requests.add(mcpRequest("POST", SECRET.substring(0, SECRET.length() - 1)));
        requests.add(mcpRequest("POST", SECRET.toUpperCase()));
        requests.add(mcpRequest("POST", SECRET + "," + SECRET));
        MockHttpServletRequest duplicate = mcpRequest("POST", SECRET);
        duplicate.addHeader(HEADER, SECRET);
        requests.add(duplicate);
        MockHttpServletRequest duplicateWithWrong = mcpRequest("POST", SECRET);
        duplicateWithWrong.addHeader(HEADER, WRONG);
        requests.add(duplicateWithWrong);
        for (String method : Arrays.asList("GET", "DELETE", "PUT", "OPTIONS", "HEAD")) {
            requests.add(mcpRequest(method, null));
            requests.add(mcpRequest(method, WRONG));
        }
        MockHttpServletRequest preflight = mcpRequest("OPTIONS", null);
        preflight.addHeader("Origin", "https://www.oncokb.org");
        preflight.addHeader("Access-Control-Request-Method", "POST");
        requests.add(preflight);

        for (MockHttpServletRequest request : requests) {
            String label = request.getMethod() + " " + Collections.list(request.getHeaders(HEADER)).size() + " header(s)";
            Recorded recorded = run(filter(), request);
            assertFalse(label, recorded.chainCalled);
            assertEquals(label, 403, recorded.response.getStatus());
            String body = recorded.response.getContentAsString();
            assertEquals(label, McpOriginFilter.GATEWAY_FORBIDDEN_BODY, body);
            assertFalse(label, body.contains(SECRET) || body.contains(WRONG));
            for (String name : recorded.response.getHeaderNames()) {
                assertFalse(label + " " + name, McpOriginFilter.isCorsHeader(name));
                for (String value : recorded.response.getHeaders(name)) {
                    assertFalse(label, value.contains(SECRET) || value.contains(WRONG));
                }
            }
        }
    }

    @Test
    public void rejectionBodyIsAJsonRpcErrorWithNullId() throws Exception {
        com.fasterxml.jackson.databind.JsonNode body = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(McpOriginFilter.GATEWAY_FORBIDDEN_BODY);
        assertEquals("2.0", body.get("jsonrpc").asText());
        assertTrue(body.has("id") && body.get("id").isNull());
        assertEquals(JsonRpc.INVALID_REQUEST, body.at("/error/code").asInt());
    }

    @Test
    public void otherPathsNeedNoToken() throws Exception {
        MockHttpServletRequest rest = new MockHttpServletRequest("GET", "/api/v1/info");
        rest.addHeader(HEADER, WRONG);
        Recorded recorded = run(filter(), rest);
        assertTrue(recorded.chainCalled);
        // Non-MCP paths are untouched, the header included.
        assertEquals(WRONG, recorded.seenHeader);
        assertTrue(run(filter(), new MockHttpServletRequest("POST", "/api/v1/mcp/")).chainCalled);
    }

    @Test
    public void disabledMcpNeedsNoTokenAndNeverReadsTheSecret() throws Exception {
        System.setProperty(McpSettings.ENABLED, "false");
        System.setProperty(McpSettings.GATEWAY_SECRET, "short");
        McpOriginFilter disabled = new McpOriginFilter();
        disabled.init(new MockFilterConfig());
        assertTrue(run(disabled, mcpRequest("POST", null)).chainCalled);
        System.clearProperty(McpSettings.GATEWAY_SECRET);
        new McpOriginFilter().init(new MockFilterConfig());
        new McpOriginFilter(false, Collections.<String>emptySet(), null);
    }

    /**
     * The comparison must be constant-time: digests of both values compared with
     * MessageDigest.isEqual, never String.equals on the token.
     */
    @Test
    public void tokenIsComparedInConstantTime() throws Exception {
        String source = new String(Files.readAllBytes(sourceFile("McpOriginFilter.java").toPath()), StandardCharsets.UTF_8);
        int start = source.indexOf("boolean hasGatewayToken(");
        int end = source.indexOf("static byte[] sha256(", start);
        assertTrue(start > 0 && end > start);
        String method = source.substring(start, end);
        assertTrue(method, method.contains("MessageDigest.isEqual(gatewaySecretDigest, sha256(supplied))"));
        assertFalse(method, method.contains(".equals("));
        assertEquals(32, McpOriginFilter.sha256(SECRET).length);
        assertEquals(32, McpOriginFilter.sha256("").length);
    }

    // ---- startup ----

    @Test
    public void enabledStartupRefusesUnsetBlankShortOrMalformedSecrets() {
        System.setProperty(McpSettings.ENABLED, "true");
        System.clearProperty(McpSettings.ALLOWED_ORIGINS);
        List<String> bad = Arrays.asList(null, "", "   ", "\t\n", "x", "0123456789012345678901234567890",
            " " + SECRET, SECRET + "\n", SECRET.substring(0, 16) + " " + SECRET.substring(16), SECRET + "é",
            SECRET.substring(0, 16) + "," + SECRET.substring(16), SECRET + ",");
        for (String value : bad) {
            if (value == null) {
                System.clearProperty(McpSettings.GATEWAY_SECRET);
            } else {
                System.setProperty(McpSettings.GATEWAY_SECRET, value);
            }
            expectRefusal(value, () -> new McpOriginFilter().init(new MockFilterConfig()));
            expectRefusal(value, () -> new McpController().requireGatewaySecret());
            expectRefusal(value, () -> new McpOriginFilter(true, Collections.<String>emptySet(), value));
        }
    }

    @Test
    public void enabledStartupAcceptsA32CharacterSecret() throws Exception {
        System.setProperty(McpSettings.ENABLED, "true");
        System.clearProperty(McpSettings.ALLOWED_ORIGINS);
        String exactly32 = "abcdefghijklmnopqrstuvwxyz012345";
        assertEquals(32, exactly32.length());
        System.setProperty(McpSettings.GATEWAY_SECRET, exactly32);
        McpOriginFilter filter = new McpOriginFilter();
        filter.init(new MockFilterConfig());
        new McpController().requireGatewaySecret();
        assertTrue(run(filter, mcpRequest("POST", exactly32)).chainCalled);
        assertFalse(run(filter, mcpRequest("POST", SECRET)).chainCalled);
    }

    // ---- helpers ----

    private interface Action {
        void run() throws Exception;
    }

    private static void expectRefusal(String value, Action action) {
        try {
            action.run();
            fail("expected startup refusal for " + (value == null ? "unset" : "'" + value + "'"));
        } catch (IllegalStateException e) {
            String message = e.getMessage();
            assertNotNull(message);
            assertTrue(message, message.contains(McpSettings.GATEWAY_SECRET));
            if (value != null && !value.trim().isEmpty()) {
                assertFalse("message must not print the value: " + message, message.contains(value.trim()));
            }
        } catch (Exception e) {
            throw new AssertionError("unexpected " + e, e);
        }
    }

    private static McpOriginFilter filter() {
        return new McpOriginFilter(true, McpSettings.parseOrigins("https://www.oncokb.org"), SECRET);
    }

    private static MockHttpServletRequest mcpRequest(String method, String token) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/v1/mcp");
        request.setContentType("application/json");
        if (token != null) {
            request.addHeader(HEADER, token);
        }
        return request;
    }

    private static boolean containsIgnoreCase(List<String> names, String name) {
        for (String n : names) {
            if (n.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static File sourceFile(String name) {
        String relative = "src/main/java/org/mskcc/cbio/oncokb/api/mcp/" + name;
        File file = new File(relative);
        return file.exists() ? file : new File("web", relative);
    }

    private static final class Recorded {
        boolean chainCalled;
        String seenHeader;
        List<String> seenHeaderNames = new ArrayList<>();
        boolean seenHeaderValues;
        MockHttpServletResponse response = new MockHttpServletResponse();
    }

    private static Recorded run(McpOriginFilter filter, MockHttpServletRequest request) throws Exception {
        final Recorded recorded = new Recorded();
        FilterChain chain = new FilterChain() {
            @Override
            public void doFilter(ServletRequest req, ServletResponse res) {
                HttpServletRequest http = (HttpServletRequest) req;
                recorded.chainCalled = true;
                recorded.seenHeader = http.getHeader(HEADER);
                recorded.seenHeaderNames = Collections.list(http.getHeaderNames()).stream().map(String::valueOf)
                    .collect(java.util.stream.Collectors.toList());
                recorded.seenHeaderValues = http.getHeaders(HEADER).hasMoreElements();
            }
        };
        filter.doFilter(request, recorded.response, chain);
        return recorded;
    }
}
