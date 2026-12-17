package org.mskcc.cbio.oncokb.api.mcp;

import java.nio.charset.StandardCharsets;

/**
 * Text helpers for tool output: bounding caller-controlled values echoed in messages, and
 * shortening text without splitting a Unicode code point.
 */
final class McpText {
    /** Longest caller-supplied value echoed back in a message, in code points. */
    static final int MAX_ECHO_CODE_POINTS = 64;
    static final String ELLIPSIS = "...";

    private McpText() {
    }

    /**
     * A caller-supplied value made safe to echo in a message: control and format characters
     * (including line breaks and bidi controls) become {@code ?}, and anything past
     * {@value #MAX_ECHO_CODE_POINTS} code points is replaced by {@value #ELLIPSIS}.
     */
    static String echo(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);
            if (count == MAX_ECHO_CODE_POINTS) {
                out.append(ELLIPSIS);
                break;
            }
            out.appendCodePoint(isUnsafe(codePoint) ? '?' : codePoint);
            count++;
        }
        return out.toString();
    }

    /**
     * Text that repeats caller-supplied values, with the same characters replaced as {@link #echo} but
     * no length limit (the caller of this method bounds it). It never gets longer.
     */
    static String clean(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            i += Character.charCount(codePoint);
            out.appendCodePoint(isUnsafe(codePoint) ? '?' : codePoint);
        }
        return out.toString();
    }

    private static boolean isUnsafe(int codePoint) {
        // Invisible and bidi characters Java 8's Unicode data does not know or does not call FORMAT,
        // such as the isolates U+2066-2069 (Unicode 6.3).
        if ((codePoint >= 0x2060 && codePoint <= 0x206F) || codePoint == 0x061C || codePoint == 0x180E
            || (codePoint >= 0xE0000 && codePoint <= 0xE007F)) {
            return true;
        }
        int type = Character.getType(codePoint);
        return Character.isISOControl(codePoint) || type == Character.FORMAT || type == Character.SURROGATE
            || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }

    /**
     * The longest prefix of {@code value} with at most {@code keepChars} UTF-16 chars that does not
     * end inside a surrogate pair.
     */
    static String prefix(String value, int keepChars) {
        int keep = Math.max(0, Math.min(keepChars, value.length()));
        if (keep > 0 && keep < value.length() && Character.isHighSurrogate(value.charAt(keep - 1))
            && Character.isLowSurrogate(value.charAt(keep))) {
            keep--;
        }
        return value.substring(0, keep);
    }

    /** Like {@link #prefix}, from the end: at most {@code keepChars} chars, never half a surrogate pair. */
    static String suffix(String value, int keepChars) {
        int from = Math.max(0, value.length() - Math.max(0, keepChars));
        if (from > 0 && from < value.length() && Character.isLowSurrogate(value.charAt(from))
            && Character.isHighSurrogate(value.charAt(from - 1))) {
            from++;
        }
        return value.substring(from);
    }

    /**
     * {@code value} shortened, on a code point boundary, so its UTF-8 encoding with
     * {@code marker} appended is at most {@code maxBytes}; unchanged when it already fits.
     */
    static String truncateUtf8(String value, int maxBytes, String marker) {
        if (utf8Length(value) <= maxBytes) {
            return value;
        }
        int budget = maxBytes - utf8Length(marker);
        StringBuilder out = new StringBuilder();
        int used = 0;
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            int bytes = utf8Length(new String(Character.toChars(codePoint)));
            if (used + bytes > budget) {
                break;
            }
            out.appendCodePoint(codePoint);
            used += bytes;
            i += Character.charCount(codePoint);
        }
        return out.append(marker).toString();
    }

    static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
