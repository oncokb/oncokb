package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Typed access to the {@code arguments} object of a tools/call request.
 * <p>
 * The same rules apply to every tool:
 * <ul>
 *     <li>An omitted argument and an explicit JSON {@code null} mean the same thing: not given. An
 *     optional argument then takes its default; a required one is a "missing" tool error. Many
 *     clients send {@code null} for every optional argument they leave out.</li>
 *     <li>An argument declared {@code string} (enums included) must be a JSON string. A number,
 *     boolean, array or object is a tool error, never coerced to text.</li>
 *     <li>A list argument is a JSON array of strings, or one comma-separated string, as the REST
 *     query parameter takes it. A {@code null} or non-string element is a tool error.</li>
 *     <li>Integer and boolean arguments take the JSON type, or the text Spring MVC accepts for the
 *     matching REST query parameter ({@code "673"}, {@code "true"}).</li>
 * </ul>
 */
final class McpArguments {
    private final JsonNode arguments;

    /**
     * @param arguments the tools/call {@code arguments} value; null or JSON null means no arguments
     * @param allowed   argument names declared in the tool's input schema; any other name is rejected
     */
    McpArguments(JsonNode arguments, Set<String> allowed) throws McpToolException {
        if (arguments != null && !arguments.isNull() && !arguments.isObject()) {
            throw new McpToolException("Tool arguments must be a JSON object.");
        }
        this.arguments = arguments == null || arguments.isNull() ? null : arguments;
        if (this.arguments != null) {
            Iterator<String> names = this.arguments.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!allowed.contains(name)) {
                    throw new McpToolException("Unknown argument '" + McpText.echo(name) + "'. Valid arguments: " + (allowed.isEmpty() ? "none" : StringUtils.join(allowed, ", ")) + ".");
                }
            }
        }
    }

    String string(String name) throws McpToolException {
        return string(name, null);
    }

    String string(String name, String defaultValue) throws McpToolException {
        JsonNode value = value(name);
        if (value == null) {
            return defaultValue;
        }
        if (!value.isTextual()) {
            throw new McpToolException("Argument '" + name + "' must be a string, not " + jsonType(value) + ".");
        }
        return value.textValue();
    }

    String requiredString(String name) throws McpToolException {
        String value = string(name);
        if (value == null) {
            throw missing(name);
        }
        return value;
    }

    Integer integer(String name) throws McpToolException {
        JsonNode value = value(name);
        if (value == null) {
            return null;
        }
        if (value.isIntegralNumber() && value.canConvertToInt()) {
            return value.intValue();
        }
        String text = scalarText(name, value).trim();
        // Spring MVC binds an empty query parameter to null for Integer.
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(text);
        } catch (NumberFormatException e) {
            throw invalid(name, text);
        }
    }

    Boolean bool(String name, boolean defaultValue) throws McpToolException {
        JsonNode value = value(name);
        if (value == null) {
            return defaultValue;
        }
        if (value.isBoolean()) {
            return value.booleanValue();
        }
        // Same spellings Spring MVC accepts for a Boolean query parameter.
        String text = scalarText(name, value).trim().toLowerCase(Locale.ROOT);
        if (Arrays.asList("true", "on", "yes", "1").contains(text)) {
            return true;
        }
        if (Arrays.asList("false", "off", "no", "0").contains(text)) {
            return false;
        }
        throw invalid(name, text);
    }

    <E extends Enum<E>> E requiredEnum(String name, Class<E> type) throws McpToolException {
        String text = string(name);
        if (text == null || text.trim().isEmpty()) {
            throw missing(name);
        }
        return toEnum(name, text.trim(), type);
    }

    /**
     * Reads a list of enum values given as a JSON array or as a comma-separated string, matching
     * how the REST endpoint takes a multi-valued query parameter.
     */
    <E extends Enum<E>> List<E> enumList(String name, Class<E> type) throws McpToolException {
        List<String> items = stringList(name);
        if (items == null) {
            return null;
        }
        List<E> result = new ArrayList<>();
        for (String item : items) {
            result.add(toEnum(name, item, type));
        }
        return result;
    }

    /**
     * Reads a list of strings given as a JSON array of strings or as a comma-separated string.
     * Anything else (a number, boolean, null, object or array element, or a non-string scalar) is
     * rejected rather than coerced. Blank items are dropped; a missing argument reads as null.
     */
    List<String> stringList(String name) throws McpToolException {
        JsonNode value = value(name);
        if (value == null) {
            return null;
        }
        List<String> items = new ArrayList<>();
        if (value.isArray()) {
            for (int i = 0; i < value.size(); i++) {
                JsonNode item = value.get(i);
                if (!item.isTextual()) {
                    throw new McpToolException("Argument '" + name + "' must be an array of strings; element " + i + " is " + jsonType(item) + ".");
                }
                items.add(item.asText());
            }
        } else if (value.isTextual()) {
            items.addAll(Arrays.asList(value.asText().split(",")));
        } else {
            throw new McpToolException("Argument '" + name + "' must be an array of strings or a comma-separated string, not " + jsonType(value) + ".");
        }
        List<String> result = new ArrayList<>();
        for (String item : items) {
            if (!item.trim().isEmpty()) {
                result.add(item.trim());
            }
        }
        return result;
    }

    private <E extends Enum<E>> E toEnum(String name, String text, Class<E> type) throws McpToolException {
        try {
            return Enum.valueOf(type, text);
        } catch (IllegalArgumentException e) {
            throw new McpToolException("Invalid value '" + McpText.echo(text) + "' for argument '" + name + "'. Allowed values: " + StringUtils.join(type.getEnumConstants(), ", ") + ".");
        }
    }

    /** The text of an integer or boolean argument given in some other scalar form. */
    private static String scalarText(String name, JsonNode value) throws McpToolException {
        if (!value.isValueNode()) {
            throw new McpToolException("Argument '" + name + "' must be a single value, not " + jsonType(value) + ".");
        }
        return value.asText();
    }

    private JsonNode value(String name) {
        JsonNode value = arguments == null ? null : arguments.get(name);
        return value == null || value.isNull() ? null : value;
    }

    private static String jsonType(JsonNode node) {
        if (node.isNull()) {
            return "null";
        }
        if (node.isNumber()) {
            return "a number";
        }
        if (node.isBoolean()) {
            return "a boolean";
        }
        if (node.isArray()) {
            return "an array";
        }
        if (node.isObject()) {
            return "an object";
        }
        return "not a string";
    }

    private static McpToolException missing(String name) {
        return new McpToolException("Missing required argument '" + name + "'.");
    }

    private static McpToolException invalid(String name, String text) {
        return new McpToolException("Invalid value '" + McpText.echo(text) + "' for argument '" + name + "'.");
    }
}
