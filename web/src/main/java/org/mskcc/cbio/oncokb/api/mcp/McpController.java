package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.mskcc.cbio.oncokb.Constants;
import org.mskcc.cbio.oncokb.controller.advice.ApiHttpErrorException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Model Context Protocol (MCP) endpoint exposing the OncoKB public API to LLM clients.
 * <p>
 * Implements MCP protocol version {@value #PROTOCOL_VERSION} over the stateless form of the
 * Streamable HTTP transport: each POST carries exactly one JSON value holding one JSON-RPC message,
 * and a request gets a single {@code application/json} response. The JSON-RPC envelope is validated
 * before anything is dispatched or acknowledged with 202. There are no sessions, no SSE streams and no JSON-RPC
 * batches, so only POST is served. It is hand-written because the official MCP Java SDK needs
 * Java 17+, while this app targets Java 8.
 * <p>
 * The endpoint is only registered when {@value McpSettings#ENABLED} is {@code true}. Origin
 * validation and CORS are handled by {@link McpOriginFilter}. Authentication, rate limiting and usage
 * counting are the gateway's job (oncokb-public), not this server's.
 * <p>
 * Tools come from {@link McpToolRegistry} and resources from {@link McpResourceRegistry}. Both call
 * the same services as the REST controllers, so results match the REST API.
 */
@Controller
@Conditional(McpEnabledCondition.class)
public class McpController {
    /**
     * The only protocol version this server implements. initialize always answers with it, and any
     * message (initialize included) whose MCP-Protocol-Version header names another value gets 400.
     */
    static final String PROTOCOL_VERSION = "2025-11-25";
    static final String PROTOCOL_VERSION_HEADER = "MCP-Protocol-Version";
    // MCP protocol versions are dates; anything else is not a version we could negotiate down from.
    private static final Pattern VERSION_FORMAT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private static final Logger LOG = LoggerFactory.getLogger(McpController.class);
    private static final String INSTRUCTIONS = "OncoKB is a precision oncology knowledge base. "
        + "Read the guide resource oncokb://guides/overview before using the tools; it explains which tool to use for a question, "
        + "somatic vs germline annotation, copy number and structural variants, and why tumor type matters. "
        + "Call tools/list for the current tools; use the levels* tools and oncokb://guides/evidence-levels to interpret levels, "
        + "and pass a tumor type when the question is about a specific indication. "
        + "Annotation tools return a compact summary with the highest-level therapeutic evidence rows by default (each row is labelled sensitivity or resistance); pass detail=full only when the complete annotation is needed. "
        + "Gene list tools are filtered and paged; use hugoSymbols/geneTypes filters and nextOffset instead of fetching everything. "
        + "Answer only from what OncoKB returns. Every result has a provenance object: cite its dataVersion and citation, include its oncokbLinks (oncokb.org gene, alteration, and cancer type pages) in your answer, and keep its research-use disclaimer. "
        + "If a result has a truncation object, say that the result was cut and how. "
        + "OncoKB content available through this MCP endpoint is for research use; clinical use of the data requires "
        + "an applicable OncoKB license. Do not redistribute OncoKB content. Governing terms: https://www.oncokb.org/terms; "
        + "licensing FAQ: https://faq.oncokb.org/licensing.";

    // Built the same way as Spring MVC's Jackson converter, so tool output matches REST responses.
    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();

    private int maxRequestBytes = McpSettings.maxRequestBytes();

    private int maxResultBytes = McpSettings.maxResultBytes();

    @Autowired
    McpToolRegistry toolRegistry;

    @Autowired
    McpResourceRegistry resourceRegistry;

    void setMaxRequestBytes(int maxRequestBytes) {
        this.maxRequestBytes = maxRequestBytes;
    }

    void setMaxResultBytes(int maxResultBytes) {
        this.maxResultBytes = McpSettings.checkMaxResultBytes(maxResultBytes);
    }

    /** Direct calls (tests) without a servlet response: an alias then gets a plain 404 entity. */
    ResponseEntity<byte[]> handle(HttpServletRequest httpRequest) throws IOException {
        return handle(httpRequest, null);
    }

    @RequestMapping(value = "/mcp", method = RequestMethod.POST)
    public ResponseEntity<byte[]> handle(HttpServletRequest httpRequest, HttpServletResponse httpResponse) throws IOException {
        if (!McpOriginFilter.isMcpPath(httpRequest)) {
            return notFound(httpResponse);
        }

        int contentLength = httpRequest.getContentLength();
        if (contentLength > maxRequestBytes) {
            return tooLarge();
        }
        byte[] body = readBody(httpRequest.getInputStream());
        if (body == null) {
            return tooLarge();
        }

        JsonNode message;
        try {
            message = parseSingleValue(body);
        } catch (IOException e) {
            message = null;
        }
        if (message == null) {
            return json(HttpStatus.BAD_REQUEST, JsonRpc.error(mapper, null, JsonRpc.PARSE_ERROR,
                "Parse error: request body must be exactly one valid JSON value."));
        }
        if (message.isArray()) {
            return json(HttpStatus.BAD_REQUEST, JsonRpc.error(mapper, null, JsonRpc.INVALID_REQUEST,
                "Invalid Request: JSON-RPC batches are not supported in MCP " + PROTOCOL_VERSION + "; send one message per request."));
        }
        if (!message.isObject()) {
            return invalidRequest(null, "expected a single JSON-RPC message object.");
        }

        JsonNode id = message.get("id");
        boolean hasId = id != null;
        if (hasId && !(id.isTextual() || id.isIntegralNumber())) {
            return invalidRequest(null, "id must be a string or an integer.");
        }
        JsonNode jsonrpc = message.get("jsonrpc");
        if (jsonrpc == null || !jsonrpc.isTextual() || !"2.0".equals(jsonrpc.textValue())) {
            return invalidRequest(id, "jsonrpc must be the string \"2.0\".");
        }

        // A message with a method is a request (with id) or a notification (without); any other
        // members are ignored. A method-less message with error or result is a response (the
        // schema's JSONRPCErrorResponse / JSONRPCResultResponse).
        JsonNode methodNode = message.get("method");
        boolean responseShaped = methodNode == null && (message.has("result") || message.has("error"));
        // Only a request's id can be echoed; for responses and notifications the error has no id.
        JsonNode errorId = responseShaped || !hasId ? null : id;

        ResponseEntity<byte[]> versionRejection = checkProtocolVersionHeader(httpRequest, errorId);
        if (versionRejection != null) {
            return versionRejection;
        }

        if (methodNode == null) {
            if (!responseShaped) {
                return invalidRequest(id, "method is required.");
            }
            String problem = responseProblem(message);
            if (problem != null) {
                return invalidRequest(null, problem);
            }
            // A response to a server-to-client request. This server never sends any, so there is
            // nothing to correlate; acknowledge it as the transport requires.
            return accepted();
        }
        if (!methodNode.isTextual()) {
            return invalidRequest(errorId, "method must be a string.");
        }
        String method = methodNode.asText();

        if (!hasId) {
            // Notification (notifications/initialized, notifications/cancelled, ...). None need any
            // action from a stateless server, and a valid notification never gets a response body.
            JsonNode notificationParams = message.get("params");
            if (notificationParams != null && !notificationParams.isObject()) {
                return invalidRequest(null, "params must be an object.");
            }
            return accepted();
        }

        JsonNode params = message.get("params");
        if (params != null && !params.isObject()) {
            return json(HttpStatus.OK, JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Invalid params: params must be an object."));
        }
        if (params == null) {
            params = mapper.createObjectNode();
        }

        ObjectNode response;
        try {
            response = dispatch(id, method, params);
        } catch (RuntimeException e) {
            LOG.error("MCP {} failed", method, e);
            response = JsonRpc.error(mapper, id, JsonRpc.INTERNAL_ERROR, "Internal error");
        }
        return json(HttpStatus.OK, response);
    }

    @RequestMapping(value = "/mcp", method = {RequestMethod.GET, RequestMethod.DELETE, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.OPTIONS, RequestMethod.HEAD, RequestMethod.TRACE})
    public ResponseEntity<Void> unsupported(HttpServletRequest httpRequest, HttpServletResponse httpResponse) throws IOException {
        if (!McpOriginFilter.isMcpPath(httpRequest)) {
            return notFound(httpResponse);
        }
        // GET would open a server-to-client SSE stream and DELETE would end a session; this server
        // offers neither, so the transport requires 405.
        HttpHeaders headers = new HttpHeaders();
        headers.setAllow(Collections.singleton(HttpMethod.POST));
        return new ResponseEntity<>(headers, HttpStatus.METHOD_NOT_ALLOWED);
    }

    /**
     * Every other method (PROPFIND, MKCOL, made-up extension methods), which FrameworkServlet
     * dispatches straight to handler matching. Without a mapping that has no method restriction,
     * Spring would answer them itself with a 405 whose {@code Allow} lists the methods above, before
     * the path guard runs, including on aliases that bypass McpOriginFilter. This sends them through
     * the same guarded handler: 404 on an alias, 405 {@code Allow: POST} on the canonical path.
     * The explicit mappings above still win for their methods (Spring ranks any explicit method set
     * above none), and stay explicit because Spring 4.3 never matches OPTIONS to an unrestricted
     * mapping.
     */
    @RequestMapping(value = "/mcp")
    public ResponseEntity<Void> unsupportedOtherMethod(HttpServletRequest httpRequest, HttpServletResponse httpResponse) throws IOException {
        return unsupported(httpRequest, httpResponse);
    }

    /**
     * Every MCP handler answers only the exact path McpOriginFilter guards. Spring also routes aliases
     * here (trailing slash {@code /mcp/}, suffix {@code /mcp.json}, path parameters
     * {@code /mcp;jsessionid=x}, percent-encoded {@code /%6Dcp}); those get a 404 before anything
     * MCP-specific is produced, so the Origin check and MCP CORS handling cannot be side-stepped
     * through them. It is sent with {@code sendError}, as DispatcherServlet does when no handler
     * matches, so the container renders the same error page as for any unknown path. Spring's suffix
     * and trailing-slash matching stay on because they are global MVC settings that the REST API
     * relies on.
     */
    private static <T> ResponseEntity<T> notFound(HttpServletResponse httpResponse) throws IOException {
        if (httpResponse == null) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }
        httpResponse.sendError(HttpServletResponse.SC_NOT_FOUND);
        // Response already handled; Spring writes nothing for a null ResponseEntity.
        return null;
    }

    private ObjectNode dispatch(JsonNode id, String method, JsonNode params) {
        switch (method) {
            case "initialize":
                return initialize(id, params);
            case "ping":
                return JsonRpc.result(mapper, id, mapper.createObjectNode());
            case "tools/list":
                return JsonRpc.result(mapper, id, listTools());
            case "tools/call":
                return callTool(id, params);
            case "resources/list":
                return JsonRpc.result(mapper, id, listResources());
            case "resources/templates/list":
                ObjectNode templates = mapper.createObjectNode();
                templates.putArray("resourceTemplates");
                return JsonRpc.result(mapper, id, templates);
            case "resources/read":
                return readResource(id, params);
            case "prompts/list":
                return JsonRpc.result(mapper, id, listPrompts());
            case "prompts/get":
                return getPrompt(id, params);
            default:
                return JsonRpc.error(mapper, id, JsonRpc.METHOD_NOT_FOUND, "Method not found: " + method);
        }
    }

    private ObjectNode initialize(JsonNode id, JsonNode params) {
        JsonNode requestedNode = params.get("protocolVersion");
        String requested = requestedNode != null && requestedNode.isTextual() ? requestedNode.asText() : null;
        if (requested == null || !VERSION_FORMAT.matcher(requested).matches()) {
            // A missing or malformed version cannot be negotiated; this mirrors the lifecycle spec's
            // "Unsupported protocol version" error. A well-formed but different version is answered
            // with ours below, as version negotiation requires, and the client decides whether to
            // continue. Later requests must then carry our version in MCP-Protocol-Version.
            ObjectNode error = JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Unsupported protocol version");
            ObjectNode data = ((ObjectNode) error.get("error")).putObject("data");
            data.putArray("supported").add(PROTOCOL_VERSION);
            data.set("requested", requestedNode == null ? mapper.nullNode() : requestedNode);
            return error;
        }

        JsonNode capabilities = params.get("capabilities");
        if (capabilities == null || !capabilities.isObject()) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Invalid params: capabilities must be an object.");
        }
        JsonNode clientInfo = params.get("clientInfo");
        if (clientInfo == null || !clientInfo.isObject()
            || !clientInfo.path("name").isTextual() || !clientInfo.path("version").isTextual()) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS,
                "Invalid params: clientInfo must be an object with string name and version.");
        }

        ObjectNode result = mapper.createObjectNode();
        result.put("protocolVersion", PROTOCOL_VERSION);

        ObjectNode serverCapabilities = result.putObject("capabilities");
        serverCapabilities.putObject("tools").put("listChanged", false);
        ObjectNode resources = serverCapabilities.putObject("resources");
        resources.put("subscribe", false);
        resources.put("listChanged", false);
        serverCapabilities.putObject("prompts").put("listChanged", false);

        ObjectNode serverInfo = result.putObject("serverInfo");
        serverInfo.put("name", "oncokb");
        serverInfo.put("title", "OncoKB");
        serverInfo.put("version", Constants.PUBLIC_API_VERSION);

        result.put("instructions", INSTRUCTIONS);
        return JsonRpc.result(mapper, id, result);
    }

    private ObjectNode listTools() {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode tools = result.putArray("tools");
        for (McpTool tool : toolRegistry.getTools()) {
            ObjectNode node = tools.addObject();
            node.put("name", tool.name);
            node.put("description", tool.description);
            node.set("inputSchema", tool.inputSchema);
            ObjectNode annotations = node.putObject("annotations");
            annotations.put("readOnlyHint", true);
            annotations.put("openWorldHint", false);
        }
        return result;
    }

    private ObjectNode callTool(JsonNode id, JsonNode params) {
        JsonNode nameNode = params.get("name");
        if (nameNode == null || !nameNode.isTextual()) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Invalid params: name must be a string.");
        }
        String name = nameNode.asText();
        McpTool tool = toolRegistry.getTool(name);
        if (tool == null) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Unknown tool: " + McpText.echo(name));
        }
        JsonNode argumentsNode = params.get("arguments");
        if (argumentsNode != null && !argumentsNode.isNull() && !argumentsNode.isObject()) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Invalid params: arguments must be an object.");
        }

        long start = System.currentTimeMillis();
        ObjectNode result;
        try {
            McpArguments arguments = new McpArguments(argumentsNode, McpSchema.propertyNames(tool.inputSchema));
            result = McpToolResult.success(mapper, shapeResult(tool.handler.call(arguments)), maxResultBytes);
            LOG.info("MCP tools/call {} succeeded in {} ms", tool.name, System.currentTimeMillis() - start);
        } catch (McpToolException | ApiHttpErrorException e) {
            // Bad arguments, or a 4xx-style validation error from the shared REST service code. MCP
            // reports input validation failures as tool execution errors so the model can correct
            // itself, not as JSON-RPC protocol errors.
            result = errorResult(McpToolResult.ERROR_INVALID_REQUEST, e.getMessage());
            LOG.warn("MCP tools/call {} returned a tool error in {} ms: {}", tool.name, System.currentTimeMillis() - start, e.getMessage());
        } catch (Exception e) {
            result = errorResult(McpToolResult.ERROR_INTERNAL, "OncoKB failed to process this request. Please try again later.");
            LOG.error("MCP tools/call {} failed in {} ms", tool.name, System.currentTimeMillis() - start, e);
        }
        return JsonRpc.result(mapper, id, result);
    }

    /**
     * Turns a handler's return value into the payload sent to the client: always a JSON object
     * (any other value is wrapped as {@code {"result": value}}), with provenance (see
     * {@link McpProvenance}), cut to the result size cap (see {@link McpResultCap}).
     */
    private ObjectNode shapeResult(Object value) throws Exception {
        JsonNode tree = mapper.valueToTree(value);
        ObjectNode payload;
        if (tree != null && tree.isObject()) {
            payload = (ObjectNode) tree;
        } else {
            payload = mapper.createObjectNode();
            payload.set("result", tree == null ? mapper.nullNode() : tree);
        }
        McpProvenance.apply(payload, toolRegistry.currentDataVersion());
        return McpResultCap.apply(mapper, payload, maxResultBytes - McpToolResult.TEXT_RESERVE_BYTES, McpCompaction::reconcile);
    }

    private ObjectNode errorProvenance() {
        return (ObjectNode) McpProvenance.apply(mapper.createObjectNode(), toolRegistry.currentDataVersion()).get(McpProvenance.FIELD);
    }

    /**
     * An internal-error tool result. Building it must not fail the request, so if even the
     * provenance cannot be built the result goes out without it.
     */
    private ObjectNode errorResult(String kind, String message) {
        try {
            return McpToolResult.error(mapper, kind, message, errorProvenance(), maxResultBytes);
        } catch (Exception | LinkageError e) {
            ObjectNode result = mapper.createObjectNode();
            result.putArray("content").addObject().put("type", "text")
                .put("text", McpText.truncateUtf8(message == null ? "" : message, McpToolResult.MAX_TEXT_BYTES, McpText.ELLIPSIS));
            result.put("isError", true);
            return result;
        }
    }

    private ObjectNode listResources() {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode resources = result.putArray("resources");
        for (McpResourceRegistry.Resource resource : resourceRegistry.getResources()) {
            ObjectNode node = resources.addObject();
            node.put("uri", resource.uri);
            node.put("name", resource.name);
            node.put("description", resource.description);
            node.put("mimeType", resource.mimeType);
        }
        return result;
    }

    private ObjectNode readResource(JsonNode id, JsonNode params) {
        JsonNode uriNode = params.get("uri");
        if (uriNode == null || !uriNode.isTextual()) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Invalid params: uri must be a string.");
        }
        String uri = uriNode.asText();
        McpResourceRegistry.Resource resource = resourceRegistry.getResource(uri);
        if (resource == null) {
            ObjectNode error = JsonRpc.error(mapper, id, JsonRpc.RESOURCE_NOT_FOUND, "Resource not found");
            ((ObjectNode) error.get("error")).putObject("data").put("uri", uri);
            return error;
        }
        try {
            String text = resource.readText(mapper);
            ObjectNode result = mapper.createObjectNode();
            ObjectNode contents = result.putArray("contents").addObject();
            contents.put("uri", resource.uri);
            contents.put("mimeType", resource.mimeType);
            contents.put("text", text);
            return JsonRpc.result(mapper, id, result);
        } catch (Exception e) {
            LOG.error("MCP resources/read {} failed", uri, e);
            return JsonRpc.error(mapper, id, JsonRpc.INTERNAL_ERROR, "Failed to read resource " + uri);
        }
    }

    private ObjectNode listPrompts() {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode prompts = result.putArray("prompts");
        for (McpPromptRegistry.Prompt prompt : McpPromptRegistry.getPrompts()) {
            ObjectNode node = prompts.addObject();
            node.put("name", prompt.name);
            node.put("title", prompt.title);
            node.put("description", prompt.description);
            ArrayNode arguments = node.putArray("arguments");
            for (McpPromptRegistry.Argument argument : prompt.arguments) {
                ObjectNode argumentNode = arguments.addObject();
                argumentNode.put("name", argument.name);
                argumentNode.put("description", argument.description);
                argumentNode.put("required", argument.required);
            }
        }
        return result;
    }

    private ObjectNode getPrompt(JsonNode id, JsonNode params) {
        JsonNode nameNode = params.get("name");
        if (nameNode == null || !nameNode.isTextual()) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Invalid params: name must be a string.");
        }
        String name = nameNode.asText();
        McpPromptRegistry.Prompt prompt = McpPromptRegistry.getPrompt(name);
        if (prompt == null) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Unknown prompt: " + name);
        }

        JsonNode argumentsNode = params.get("arguments");
        if (argumentsNode != null && !argumentsNode.isObject()) {
            return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS, "Invalid params: arguments must be an object.");
        }
        Map<String, String> values = new LinkedHashMap<>();
        if (argumentsNode != null) {
            Iterator<Map.Entry<String, JsonNode>> fields = argumentsNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                if (!prompt.hasArgument(field.getKey())) {
                    return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS,
                        "Unknown argument '" + field.getKey() + "' for prompt '" + name + "'.");
                }
                if (!field.getValue().isTextual()) {
                    return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS,
                        "Argument '" + field.getKey() + "' must be a string.");
                }
                values.put(field.getKey(), field.getValue().asText());
            }
        }
        for (McpPromptRegistry.Argument argument : prompt.arguments) {
            String value = values.get(argument.name);
            if (argument.required && (value == null || value.trim().isEmpty())) {
                return JsonRpc.error(mapper, id, JsonRpc.INVALID_PARAMS,
                    "Missing required argument '" + argument.name + "'.");
            }
        }

        ObjectNode result = mapper.createObjectNode();
        result.put("description", prompt.description);
        ObjectNode message = result.putArray("messages").addObject();
        message.put("role", "user");
        ObjectNode content = message.putObject("content");
        content.put("type", "text");
        content.put("text", prompt.message(values));
        return JsonRpc.result(mapper, id, result);
    }

    /**
     * Parses exactly one complete JSON value. Returns null for an empty or whitespace-only body and
     * for trailing data after the value (concatenated values, garbage); throws on invalid JSON.
     */
    private JsonNode parseSingleValue(byte[] body) throws IOException {
        try (JsonParser parser = mapper.getFactory().createParser(body)) {
            if (parser.nextToken() == null) {
                return null;
            }
            JsonNode value = mapper.readTree(parser);
            if (parser.nextToken() != null) {
                return null;
            }
            return value;
        }
    }

    /**
     * Validates a response-shaped message against the 2025-11-25 schema: exactly one of result and
     * error. An error response may omit id; its error must have an integer code (any size) and a
     * string message, and may carry data or other members. A result response needs an id and an
     * object result. Any id supplied was already checked to be a string or integer. Returns the
     * problem, or null.
     */
    private static String responseProblem(JsonNode message) {
        boolean hasResult = message.has("result");
        boolean hasError = message.has("error");
        if (hasResult && hasError) {
            return "a response must not have both result and error.";
        }
        if (hasError) {
            JsonNode error = message.get("error");
            if (!error.isObject()) {
                return "error must be an object.";
            }
            JsonNode code = error.get("code");
            if (code == null || !code.isIntegralNumber()) {
                return "error.code must be an integer.";
            }
            JsonNode errorMessage = error.get("message");
            if (errorMessage == null || !errorMessage.isTextual()) {
                return "error.message must be a string.";
            }
            return null;
        }
        if (!message.has("id")) {
            return "a result response must have an id.";
        }
        if (!message.get("result").isObject()) {
            return "result must be an object.";
        }
        return null;
    }

    /**
     * When an MCP-Protocol-Version header is sent it must be exactly one header carrying exactly
     * one supported version. Checked on every message, initialize included: the transport requires
     * 400 for any invalid or unsupported value. Negotiation itself uses params.protocolVersion.
     * Returns the 400 response, or null when the header is absent or valid.
     */
    private ResponseEntity<byte[]> checkProtocolVersionHeader(HttpServletRequest httpRequest, JsonNode errorId) throws IOException {
        List<String> values = new ArrayList<>();
        Enumeration headers = httpRequest.getHeaders(PROTOCOL_VERSION_HEADER);
        while (headers != null && headers.hasMoreElements()) {
            values.add(String.valueOf(headers.nextElement()));
        }
        if (values.isEmpty()) {
            String single = httpRequest.getHeader(PROTOCOL_VERSION_HEADER);
            if (single == null) {
                return null;
            }
            values.add(single);
        }
        String requested = String.join(", ", values);
        if (values.size() == 1 && values.get(0).indexOf(',') < 0 && PROTOCOL_VERSION.equals(values.get(0).trim())) {
            return null;
        }
        String reason = values.size() > 1 || requested.indexOf(',') >= 0 ? "Multiple " + PROTOCOL_VERSION_HEADER + " values" : "Unsupported " + PROTOCOL_VERSION_HEADER;
        ObjectNode error = JsonRpc.error(mapper, errorId, JsonRpc.INVALID_REQUEST, reason + ": " + requested);
        ObjectNode data = ((ObjectNode) error.get("error")).putObject("data");
        data.putArray("supported").add(PROTOCOL_VERSION);
        data.put("requested", requested);
        return json(HttpStatus.BAD_REQUEST, error);
    }

    private ResponseEntity<byte[]> invalidRequest(JsonNode id, String problem) throws IOException {
        return json(HttpStatus.BAD_REQUEST, JsonRpc.error(mapper, id, JsonRpc.INVALID_REQUEST, "Invalid Request: " + problem));
    }

    /**
     * Reads at most {@link #maxRequestBytes}; returns null when the body is larger, which also
     * covers chunked requests that declare no Content-Length.
     */
    private byte[] readBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxRequestBytes) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private ResponseEntity<byte[]> tooLarge() throws IOException {
        return json(HttpStatus.PAYLOAD_TOO_LARGE, JsonRpc.error(mapper, null, JsonRpc.INVALID_REQUEST,
            "Request body exceeds the " + maxRequestBytes + " byte limit."));
    }

    private static ResponseEntity<byte[]> accepted() {
        return new ResponseEntity<>(HttpStatus.ACCEPTED);
    }

    private ResponseEntity<byte[]> json(HttpStatus status, JsonNode node) throws IOException {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8));
        // writeValueAsBytes always encodes UTF-8, so non-ASCII text in descriptions survives.
        return new ResponseEntity<>(mapper.writeValueAsBytes(node), headers, status);
    }
}
