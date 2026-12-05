package org.fuin.porelo.build.http;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import org.fuin.porelo.build.api.Build;
import org.jspecify.annotations.Nullable;

/** Validates optional forge metadata before it reaches a build answer or request path. */
public final class BuildFields {
    private BuildFields() {}

    /**
     * Returns a positive integral id without floating-point conversion.
     *
     * @param value A field parsed with exact JSON numbers.
     * @return Its decimal digits, or {@code null} for anything else.
     */
    public static @Nullable String id(final @Nullable Object value) {
        return value instanceof Long number && number > 0 ? Long.toString(number) : null;
    }

    /**
     * Returns a trigger only when the forge supplies a bounded printable string.
     *
     * @param value The forge's event field.
     * @return The trigger in lower case, or {@code null}.
     */
    public static @Nullable String event(final @Nullable Object value) {
        if (!(value instanceof String text)
                || text.isBlank()
                || text.codePointCount(0, text.length()) > Build.MOST_ID
                || text.codePoints().anyMatch(point -> !printable(point))) return null;
        final String event = text.strip().toLowerCase(Locale.ROOT);
        return event.codePointCount(0, event.length()) <= Build.MOST_ID ? event : null;
    }

    static boolean printable(final int point) {
        return !Character.isISOControl(point)
                && Character.getType(point) != Character.FORMAT
                && Character.getType(point) != Character.LINE_SEPARATOR
                && Character.getType(point) != Character.PARAGRAPH_SEPARATOR
                && Character.getType(point) != Character.SURROGATE;
    }

    /**
     * Keeps a job page only on the forge's own web host.
     *
     * @param value The forge's job page, or a page derived from its run.
     * @param upstream The repository's configured web or SSH address.
     * @return A bounded HTTPS page without credentials, or {@code null}.
     */
    public static @Nullable String page(final @Nullable Object value, final String upstream) {
        if (!(value instanceof String text)
                || text.isEmpty()
                || text.length() > Build.MOST_URL
                || text.chars().anyMatch(point -> point <= ' ' || point >= 0x7f)) return null;
        try {
            final URI page = new URI(text);
            final String host = webHost(upstream);
            return "https".equals(page.getScheme())
                            && page.getRawUserInfo() == null
                            && page.getHost() != null
                            && page.getHost().equalsIgnoreCase(host)
                    ? text
                    : null;
        } catch (final URISyntaxException ex) {
            return null;
        }
    }

    private static String webHost(final String upstream) throws URISyntaxException {
        final String address = upstream.strip();
        if (address.contains("://")) {
            final String host = new URI(address).getHost();
            return host == null ? "" : host;
        }
        final int at = address.indexOf('@');
        final int colon = address.indexOf(':', at + 1);
        final int slash = address.indexOf('/', at + 1);
        final int end = colon < 0 ? slash : slash < 0 ? colon : Math.min(colon, slash);
        return end < 0 ? "" : address.substring(at + 1, end);
    }
}
