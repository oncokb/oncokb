package org.mskcc.cbio.oncokb.api.mcp;

import io.sentry.SentryClient;
import io.sentry.event.Event;
import io.sentry.event.EventBuilder;
import io.sentry.event.helper.BasicRemoteAddressResolver;
import io.sentry.event.helper.EventBuilderHelper;
import io.sentry.event.helper.ShouldSendEventCallback;
import io.sentry.event.interfaces.HttpInterface;
import io.sentry.servlet.SentryServletRequestListener;

import javax.servlet.http.HttpServletRequest;
import java.util.Collection;
import java.util.Enumeration;
import java.util.Map;

/**
 * Keeps the gateway credential ({@value McpSettings#GATEWAY_TOKEN_HEADER}) out of Sentry events.
 * <p>
 * Sentry 1.7's {@code HttpEventBuilderHelper} builds an event's HTTP interface, every request
 * header included, from the <em>original</em> servlet request held by
 * {@link SentryServletRequestListener}, so {@link McpOriginFilter} hiding the header from the
 * filter chain does not reach it. Installed after the client's default helpers, this helper
 * rebuilds the HTTP interface from a view of the same request with the header hidden
 * (case-insensitively) whenever the request carries it, on any path and for every capture route
 * (exception resolver, direct capture, log appenders). Other events are left untouched.
 * <p>
 * Builder helpers do not run for an already built event ({@code Sentry.capture(Event)} goes
 * straight to {@code SentryClient.sendEvent(Event)}), so the same object is also registered as a
 * {@link ShouldSendEventCallback} that drops any event whose HTTP interface still has the header,
 * in any case. Events built normally reach that check already redacted and are sent.
 */
public final class McpSentryRedaction implements EventBuilderHelper, ShouldSendEventCallback {

    /**
     * Registers the helper (after the helpers {@code client} already has) and the send check,
     * once per client.
     */
    public static void install(SentryClient client) {
        if (client == null) {
            return;
        }
        for (EventBuilderHelper helper : client.getBuilderHelpers()) {
            if (helper instanceof McpSentryRedaction) {
                return;
            }
        }
        McpSentryRedaction redaction = new McpSentryRedaction();
        client.addBuilderHelper(redaction);
        client.addShouldSendEventCallback(redaction);
    }

    /** False for an event whose HTTP interface carries the gateway token header, in any case. */
    @Override
    public boolean shouldSend(Event event) {
        Object http = event.getSentryInterfaces() == null ? null : event.getSentryInterfaces().get(HttpInterface.HTTP_INTERFACE);
        if (!(http instanceof HttpInterface)) {
            return true;
        }
        Map<String, Collection<String>> headers = ((HttpInterface) http).getHeaders();
        if (headers != null) {
            for (String name : headers.keySet()) {
                if (McpSettings.GATEWAY_TOKEN_HEADER.equalsIgnoreCase(name)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public void helpBuildingEvent(EventBuilder eventBuilder) {
        HttpServletRequest request = SentryServletRequestListener.getServletRequest();
        if (request == null || !hasGatewayToken(request)) {
            return;
        }
        eventBuilder.withSentryInterface(new HttpInterface(
            new McpOriginFilter.WithoutHeaders(request, McpSettings.GATEWAY_TOKEN_HEADER),
            new BasicRemoteAddressResolver()), true);
    }

    private static boolean hasGatewayToken(HttpServletRequest request) {
        Enumeration names = request.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            if (McpSettings.GATEWAY_TOKEN_HEADER.equalsIgnoreCase(String.valueOf(names.nextElement()))) {
                return true;
            }
        }
        return false;
    }
}
