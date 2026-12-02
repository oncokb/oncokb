package org.mskcc.cbio.oncokb.api.mcp;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.servlet.Filter;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * CORS through the real servlet filter chain: every filter declared in {@code web-enterprise.xml} /
 * {@code web-public-api.xml}, in mapping order and with its init-params, including Tomcat's wildcard
 * {@code org.apache.catalina.filters.CorsFilter}. Guards the interaction between that filter and
 * {@link McpOriginFilter}: MCP responses carry at most one, origin-specific
 * {@code Access-Control-Allow-Origin} and never {@code *}, while REST paths keep exactly the CORS
 * headers {@code CorsFilter} gave them before MCP existed.
 */
public class McpCorsFilterChainTest {
    private static final String ENTERPRISE_XML = "web-enterprise.xml";
    private static final String PUBLIC_XML = "web-public-api.xml";
    private static final String ALLOWED_ORIGIN = "https://www.oncokb.org";
    private static final String OTHER_ORIGIN = "https://evil.example";
    private static final String ACAO = "Access-Control-Allow-Origin";
    private static final String INIT = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
        + "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}";
    private static final List<String> ALIASES = Arrays.asList(
        "/api/v1/mcp/", "/api/v1/mcp;jsessionid=x", "/api/v1/mcp.json", "/api/v1/%6Dcp", "/api/v1/mcp/;jsessionid=x");
    private static final List<String> PROPERTIES = Arrays.asList(McpSettings.ENABLED, McpSettings.ALLOWED_ORIGINS, McpSettings.GATEWAY_SECRET);
    private static final String TOKEN = McpSettings.GATEWAY_TOKEN_HEADER;

    private final Map<String, String> savedProperties = new LinkedHashMap<>();

    @Before
    public void enableMcp() {
        for (String name : PROPERTIES) {
            savedProperties.put(name, System.getProperty(name));
        }
        System.setProperty(McpSettings.ENABLED, "true");
        System.setProperty(McpSettings.ALLOWED_ORIGINS, ALLOWED_ORIGIN);
        System.setProperty(McpSettings.GATEWAY_SECRET, McpTestSecrets.GATEWAY_SECRET);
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

    // ---- the chain itself ----

    @Test
    public void enterpriseMapsMcpOriginFilterBeforeTheWildcardCorsFilter() throws Exception {
        List<String> classes = new ArrayList<>();
        for (FilterDef def : filterDefs(ENTERPRISE_XML)) {
            classes.add(def.className);
        }
        int mcp = classes.indexOf(McpOriginFilter.class.getName());
        int cors = classes.indexOf("org.apache.catalina.filters.CorsFilter");
        assertTrue(classes.toString(), mcp >= 0 && cors > mcp);
        assertEquals("*", corsDef(ENTERPRISE_XML).initParams.get("cors.allowed.origins"));
    }

    @Test
    public void publicApiBuildHasNoMcpFilterAndTheSameCorsFilter() throws Exception {
        for (FilterDef def : filterDefs(PUBLIC_XML)) {
            assertFalse(McpOriginFilter.class.getName().equals(def.className));
        }
        assertEquals(corsDef(ENTERPRISE_XML).initParams, corsDef(PUBLIC_XML).initParams);
    }

    // ---- MCP responses ----

    @Test
    public void allowedOriginGetsExactlyOneOriginSpecificAllowOrigin() throws Exception {
        MockHttpServletResponse response = perform(chain(ENTERPRISE_XML), mcpPost().header("Origin", ALLOWED_ORIGIN));
        assertEquals(200, response.getStatus());
        assertEquals(Collections.singletonList(ALLOWED_ORIGIN), response.getHeaders(ACAO));
        assertNoWildcardOrDuplicateCors(response);
    }

    @Test
    public void disallowedOriginOrNoOriginGetsNoCorsHeaders() throws Exception {
        MockMvc mvc = chain(ENTERPRISE_XML);
        MockHttpServletResponse denied = perform(mvc, mcpPost().header("Origin", OTHER_ORIGIN));
        assertEquals(403, denied.getStatus());
        assertEquals(Collections.<String>emptyList(), corsHeaderNames(denied));

        MockHttpServletResponse serverToServer = perform(mvc, mcpPost());
        assertEquals(200, serverToServer.getStatus());
        assertEquals(Collections.<String>emptyList(), corsHeaderNames(serverToServer));
    }

    @Test
    public void preflightNeverEmitsDuplicateOrWildcardCors() throws Exception {
        MockMvc mvc = chain(ENTERPRISE_XML);
        MockHttpServletResponse allowed = perform(mvc, preflight(ALLOWED_ORIGIN));
        assertEquals(204, allowed.getStatus());
        assertEquals(Collections.singletonList(ALLOWED_ORIGIN), allowed.getHeaders(ACAO));
        assertEquals(Collections.singletonList("POST"), allowed.getHeaders("Access-Control-Allow-Methods"));
        assertNoWildcardOrDuplicateCors(allowed);

        MockHttpServletResponse denied = perform(mvc, preflight(OTHER_ORIGIN));
        assertEquals(403, denied.getStatus());
        assertEquals(Collections.<String>emptyList(), corsHeaderNames(denied));

        MockHttpServletResponse noOrigin = perform(mvc, options("/api/v1/mcp").servletPath("/api/v1")
            .header(TOKEN, McpTestSecrets.GATEWAY_SECRET).header("Access-Control-Request-Method", "POST"));
        assertEquals(Collections.<String>emptyList(), corsHeaderNames(noOrigin));
    }

    @Test
    public void disabledMcpPathStillNeverGetsTheWildcard() throws Exception {
        System.setProperty(McpSettings.ENABLED, "false");
        MockMvc mvc = chain(ENTERPRISE_XML);
        for (String origin : Arrays.asList(null, ALLOWED_ORIGIN, OTHER_ORIGIN)) {
            MockHttpServletRequestBuilder request = mcpPost();
            if (origin != null) {
                request.header("Origin", origin);
            }
            assertEquals(String.valueOf(origin), Collections.<String>emptyList(), corsHeaderNames(perform(mvc, request)));
        }
    }

    // ---- gateway secret through the real chain ----

    /**
     * Without the right gateway token, every method on the canonical path (preflights included)
     * gets the same 403 JSON-RPC body from McpOriginFilter, before Tomcat's CorsFilter or any MCP
     * code runs, so it carries no CORS header at all.
     */
    @Test
    public void missingOrWrongGatewayTokenIs403WithoutCorsOnEveryMethod() throws Exception {
        MockMvc mvc = chain(ENTERPRISE_XML);
        for (String method : Arrays.asList("POST", "GET", "DELETE", "PUT", "OPTIONS", "HEAD", "PROPFIND")) {
            for (String origin : Arrays.asList(null, ALLOWED_ORIGIN, OTHER_ORIGIN)) {
                for (String token : Arrays.asList(null, "wrong-token-value-that-is-long-enough-xx", "")) {
                    String label = method + " Origin=" + origin + " token=" + (token == null ? "missing" : "wrong");
                    MockHttpServletRequestBuilder builder = request(method, URI.create("/api/v1/mcp")).servletPath("/api/v1")
                        .contentType(MediaType.APPLICATION_JSON).content(INIT);
                    if (origin != null) {
                        builder.header("Origin", origin).header("Access-Control-Request-Method", "POST");
                    }
                    if (token != null) {
                        builder.header(TOKEN, token);
                    }
                    MockHttpServletResponse response = perform(mvc, builder);
                    assertEquals(label, 403, response.getStatus());
                    assertEquals(label, McpOriginFilter.GATEWAY_FORBIDDEN_BODY, response.getContentAsString());
                    assertEquals(label, Collections.<String>emptyList(), corsHeaderNames(response));
                }
            }
        }
    }

    // ---- non-canonical aliases ----

    /**
     * Spring routes these to the MCP controller's {@code /mcp} mappings (trailing-slash, suffix,
     * path-parameter and percent-encoding matching), but {@link McpOriginFilter} only guards the exact
     * path. Neither MCP handler may answer them: every alias response (status, every header, body)
     * must be identical to the response for an unknown path with the same method and Origin, so it is
     * an ordinary non-MCP response, never the MCP 405's {@code Allow: POST} and no JSON-RPC body. Without an Origin
     * that is an empty 404 from the controller's path guard. Because the path is not MCP, the global
     * {@code CorsFilter} handles it as it does any unknown path: it adds its usual
     * {@code Access-Control-Allow-Origin: *}, and refuses cross-origin methods outside its defaults
     * (DELETE, PUT) with its own 403 before Spring runs. That exposes nothing MCP-specific.
     */
    @Test
    public void nonCanonicalAliasesNeverReachAnMcpHandler() throws Exception {
        MockMvc mvc = chain(ENTERPRISE_XML);
        for (String alias : ALIASES) {
            for (HttpMethod method : Arrays.asList(HttpMethod.POST, HttpMethod.GET, HttpMethod.DELETE, HttpMethod.PUT, HttpMethod.HEAD, HttpMethod.OPTIONS)) {
                for (String origin : Arrays.asList(null, OTHER_ORIGIN, ALLOWED_ORIGIN)) {
                    String label = method + " " + alias + " Origin=" + origin;
                    MockHttpServletResponse response = perform(mvc, aliasRequest(method, alias, origin));
                    Snapshot unknownPath = snapshot(perform(mvc, aliasRequest(method, "/api/v1/no-such-endpoint", origin)));
                    assertEquals(label, unknownPath, snapshot(response));
                    assertEquals(label, "", response.getContentAsString());
                    // Spring answers OPTIONS on any path with its generic Allow list; never the MCP 405's "POST".
                    assertFalse(label, "POST".equals(response.getHeader("Allow")));
                    if (origin == null) {
                        assertEquals(label, 404, response.getStatus());
                    }
                    if (method == HttpMethod.GET || method == HttpMethod.POST) {
                        assertEquals(label, Collections.singletonList("*"), response.getHeaders(ACAO));
                    }
                }
            }
        }
    }

    /**
     * Methods no MCP mapping lists. Spring's FrameworkServlet dispatches methods it cannot resolve
     * (PROPFIND, made-up ones) straight to the DispatcherServlet, skipping HttpServlet's 501, so they
     * reach handler matching. On an alias they must not produce Spring's own 405 with an Allow list
     * built from the MCP mappings: the response must equal the unknown-path response. On the
     * canonical path they get the MCP 405 ({@code Allow: POST}) and never the wildcard. TRACE is
     * included even though FrameworkServlet answers it itself (dispatchTraceRequest is off) and
     * Tomcat's connector rejects it first in deployment (allowTrace=false).
     */
    @Test
    public void unmappedMethodsNeverExposeTheMcpMappings() throws Exception {
        MockMvc mvc = chain(ENTERPRISE_XML);
        for (String method : Arrays.asList("PROPFIND", "MKCOL", "FOO", "TRACE")) {
            Snapshot unknownPath = snapshot(perform(mvc, request(method, URI.create("/api/v1/no-such-endpoint")).servletPath("/api/v1")));
            for (String alias : ALIASES) {
                MockHttpServletResponse response = perform(mvc, request(method, URI.create(alias)).servletPath("/api/v1"));
                Snapshot expected = unknownPath;
                if ("TRACE".equals(method)) {
                    // HttpServlet.doTrace echoes the request line, so only the path (and length) differ.
                    String body = unknownPath.body.replace("/api/v1/no-such-endpoint", alias);
                    Map<String, List<String>> headers = new LinkedHashMap<>(unknownPath.headers);
                    headers.put("content-length", Collections.singletonList(String.valueOf(body.length())));
                    expected = new Snapshot(unknownPath.status, headers, body);
                }
                assertEquals(method + " " + alias, expected, snapshot(response));
            }
            MockHttpServletResponse canonical = perform(mvc, request(method, URI.create("/api/v1/mcp")).servletPath("/api/v1")
                .header(TOKEN, McpTestSecrets.GATEWAY_SECRET));
            assertEquals(method, Collections.<String>emptyList(), corsHeaderNames(canonical));
            if (!"TRACE".equals(method)) {
                assertEquals(method, 405, canonical.getStatus());
                assertEquals(method, "POST", canonical.getHeader("Allow"));
                assertEquals(method, "", canonical.getContentAsString());
            }
        }
    }

    /**
     * The alias 404 must be the container's own (sendError, as DispatcherServlet does for an unknown
     * path), so in deployment it carries the same error page as any unknown path. MockMvc cannot tell
     * sendError from a bodiless 404 entity, so this records the call directly.
     */
    @Test
    public void aliasGuardUsesTheContainersNotFound() throws Exception {
        McpController controller = new McpController();
        for (String method : Arrays.asList("POST", "GET", "PROPFIND")) {
            final int[] sentError = {0};
            MockHttpServletResponse response = new MockHttpServletResponse() {
                @Override
                public void sendError(int status) throws java.io.IOException {
                    sentError[0] = status;
                    super.sendError(status);
                }
            };
            org.springframework.mock.web.MockHttpServletRequest alias =
                new org.springframework.mock.web.MockHttpServletRequest(method, "/api/v1/mcp/");
            Object entity = "POST".equals(method) ? controller.handle(alias, response) : controller.unsupportedOtherMethod(alias, response);
            assertEquals(method, 404, sentError[0]);
            assertNull(method, entity);
        }
    }

    private static MockHttpServletRequestBuilder aliasRequest(HttpMethod method, String path, String origin) {
        MockHttpServletRequestBuilder builder = request(method, URI.create(path)).servletPath("/api/v1")
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
            .content(INIT);
        if (origin != null) {
            builder.header("Origin", origin);
        }
        return builder;
    }

    // ---- REST paths are unchanged ----

    @Test
    public void restPathKeepsItsOriginalWildcardCors() throws Exception {
        MockMvc mvc = chain(ENTERPRISE_XML);
        for (String origin : Arrays.asList(OTHER_ORIGIN, ALLOWED_ORIGIN)) {
            MockHttpServletResponse response = perform(mvc, restGet().header("Origin", origin));
            assertEquals(200, response.getStatus());
            assertEquals(origin, Collections.singletonList("*"), response.getHeaders(ACAO));
        }
        // Tomcat 8.5 adds the wildcard even without an Origin header; REST keeps that too.
        assertEquals(Collections.singletonList("*"), perform(mvc, restGet()).getHeaders(ACAO));
    }

    @Test
    public void restResponsesAreIdenticalWithAndWithoutMcpOriginFilter() throws Exception {
        for (String enabled : Arrays.asList("true", "false")) {
            System.setProperty(McpSettings.ENABLED, enabled);
            MockMvc enterprise = chain(ENTERPRISE_XML);
            MockMvc enterpriseWithoutMcp = chain(ENTERPRISE_XML, McpOriginFilter.class.getName());
            MockMvc publicApi = chain(PUBLIC_XML);
            for (RestCase restCase : restCases()) {
                Snapshot expected = snapshot(perform(enterpriseWithoutMcp, restCase.build()));
                assertEquals(enabled + " " + restCase.name, expected, snapshot(perform(enterprise, restCase.build())));
                assertEquals(enabled + " public " + restCase.name, expected, snapshot(perform(publicApi, restCase.build())));
            }
        }
    }

    // ---- helpers ----

    private interface RequestFactory {
        MockHttpServletRequestBuilder build();
    }

    private static final class RestCase {
        final String name;
        final RequestFactory factory;

        RestCase(String name, RequestFactory factory) {
            this.name = name;
            this.factory = factory;
        }

        MockHttpServletRequestBuilder build() {
            return factory.build();
        }
    }

    private static List<RestCase> restCases() {
        return Arrays.asList(
            new RestCase("GET no Origin", McpCorsFilterChainTest::restGet),
            new RestCase("GET other Origin", () -> restGet().header("Origin", OTHER_ORIGIN)),
            new RestCase("GET MCP-allowed Origin", () -> restGet().header("Origin", ALLOWED_ORIGIN)),
            new RestCase("preflight", () -> options("/api/v1/info").servletPath("/api/v1")
                .header("Origin", OTHER_ORIGIN).header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "Content-Type")),
            new RestCase("OPTIONS no Origin", () -> options("/api/v1/info").servletPath("/api/v1")));
    }

    private static MockHttpServletRequestBuilder restGet() {
        return get("/api/v1/info").servletPath("/api/v1");
    }

    private static MockHttpServletRequestBuilder mcpPost() {
        return post("/api/v1/mcp").servletPath("/api/v1")
            .header(TOKEN, McpTestSecrets.GATEWAY_SECRET)
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
            .content(INIT);
    }

    private static MockHttpServletRequestBuilder preflight(String origin) {
        return options("/api/v1/mcp").servletPath("/api/v1")
            .header(TOKEN, McpTestSecrets.GATEWAY_SECRET)
            .header("Origin", origin)
            .header("Access-Control-Request-Method", "POST")
            .header("Access-Control-Request-Headers", "Content-Type, MCP-Protocol-Version");
    }

    private static MockHttpServletResponse perform(MockMvc mvc, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private static void assertNoWildcardOrDuplicateCors(MockHttpServletResponse response) {
        for (String name : corsHeaderNames(response)) {
            List<String> values = response.getHeaders(name);
            assertEquals(name + " " + values, 1, values.size());
            assertFalse(name + " " + values, values.get(0).trim().equals("*"));
        }
    }

    private static List<String> corsHeaderNames(MockHttpServletResponse response) {
        List<String> names = new ArrayList<>();
        for (String name : response.getHeaderNames()) {
            if (McpOriginFilter.isCorsHeader(name)) {
                names.add(name);
            }
        }
        return names;
    }

    /** Status, every header (name and values, in order) and the body. */
    private static Snapshot snapshot(MockHttpServletResponse response) throws Exception {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (String name : response.getHeaderNames()) {
            headers.put(name.toLowerCase(Locale.ROOT), response.getHeaders(name));
        }
        return new Snapshot(response.getStatus(), headers, response.getContentAsString());
    }

    private static final class Snapshot {
        final int status;
        final Map<String, List<String>> headers;
        final String body;

        Snapshot(int status, Map<String, List<String>> headers, String body) {
            this.status = status;
            this.headers = headers;
            this.body = body;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Snapshot)) {
                return false;
            }
            Snapshot other = (Snapshot) o;
            return status == other.status && headers.equals(other.headers) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return status;
        }

        @Override
        public String toString() {
            return status + " " + headers + " " + body;
        }
    }

    /**
     * MockMvc with the MCP controller, a stand-in REST controller, and every filter the given
     * web.xml maps, instantiated and initialised from its declaration (minus {@code skip}).
     */
    private static MockMvc chain(String webXml, String... skip) throws Exception {
        List<Filter> filters = new ArrayList<>();
        MockServletContext servletContext = new MockServletContext();
        for (FilterDef def : filterDefs(webXml)) {
            if (Arrays.asList(skip).contains(def.className)) {
                continue;
            }
            Filter filter = (Filter) Class.forName(def.className).newInstance();
            MockFilterConfig config = new MockFilterConfig(servletContext, def.name);
            for (Map.Entry<String, String> param : def.initParams.entrySet()) {
                config.addInitParameter(param.getKey(), param.getValue());
            }
            filter.init(config);
            filters.add(filter);
        }
        McpController mcp = new McpController();
        mcp.toolRegistry = new McpControllerTest.StubToolRegistry();
        mcp.resourceRegistry = new McpControllerTest.StubResourceRegistry();
        mcp.setMaxRequestBytes(McpSettings.DEFAULT_MAX_REQUEST_BYTES);
        return MockMvcBuilders.standaloneSetup(mcp, new StubRestController())
            .addFilters(filters.toArray(new Filter[0]))
            .build();
    }

    private static final class FilterDef {
        final String name;
        final String className;
        final Map<String, String> initParams;

        FilterDef(String name, String className, Map<String, String> initParams) {
            this.name = name;
            this.className = className;
            this.initParams = initParams;
        }
    }

    private static FilterDef corsDef(String webXml) throws Exception {
        for (FilterDef def : filterDefs(webXml)) {
            if ("org.apache.catalina.filters.CorsFilter".equals(def.className)) {
                return def;
            }
        }
        throw new AssertionError(webXml + " maps no CorsFilter");
    }

    /** Filters in {@code <filter-mapping>} order (the servlet container's order for /* mappings). */
    private static List<FilterDef> filterDefs(String webXml) throws Exception {
        Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(webXmlFile(webXml));
        Map<String, FilterDef> declared = new LinkedHashMap<>();
        NodeList filterNodes = document.getElementsByTagName("filter");
        for (int i = 0; i < filterNodes.getLength(); i++) {
            Element filter = (Element) filterNodes.item(i);
            Map<String, String> params = new LinkedHashMap<>();
            NodeList paramNodes = filter.getElementsByTagName("init-param");
            for (int j = 0; j < paramNodes.getLength(); j++) {
                Element param = (Element) paramNodes.item(j);
                params.put(text(param, "param-name"), text(param, "param-value"));
            }
            String name = text(filter, "filter-name");
            declared.put(name, new FilterDef(name, text(filter, "filter-class"), params));
        }
        List<FilterDef> ordered = new ArrayList<>();
        NodeList mappings = document.getElementsByTagName("filter-mapping");
        for (int i = 0; i < mappings.getLength(); i++) {
            Element mapping = (Element) mappings.item(i);
            assertEquals("only /* filter mappings are modelled", "/*", text(mapping, "url-pattern"));
            FilterDef def = declared.get(text(mapping, "filter-name"));
            assertTrue(text(mapping, "filter-name"), def != null);
            ordered.add(def);
        }
        return ordered;
    }

    private static String text(Element parent, String tag) {
        return parent.getElementsByTagName(tag).item(0).getTextContent().trim();
    }

    private static File webXmlFile(String name) {
        for (String dir : Arrays.asList("src/main/webapp/WEB-INF", "web/src/main/webapp/WEB-INF")) {
            File file = new File(dir, name);
            if (file.isFile()) {
                return file;
            }
        }
        throw new AssertionError("cannot find " + name + " from " + new File(".").getAbsolutePath());
    }

    /** Stands in for any REST endpoint behind the same DispatcherServlet mapping. */
    @Controller
    static class StubRestController {
        @RequestMapping(value = "/info", method = RequestMethod.GET, produces = "application/json")
        @ResponseBody
        public String info() {
            return "{\"dataVersion\":\"stub\"}";
        }
    }
}
