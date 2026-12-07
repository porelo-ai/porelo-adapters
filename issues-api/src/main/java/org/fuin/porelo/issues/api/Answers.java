package org.fuin.porelo.issues.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** The checks an issues record makes on its parts before it crosses the socket. */
final class Answers {

    private Answers() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses a missing or blank text.
     *
     * @param value The text.
     * @param name What it is, for the message.
     * @return The text.
     * @throws IllegalArgumentException When it is missing or blank.
     */
    static String required(final @Nullable String value, final String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("an answer without its " + name);
        }
        return value;
    }

    /**
     * Refuses a blank cursor: absent means the last page, so an empty one would read again.
     *
     * @param cursor The cursor, or {@code null}.
     * @return It.
     * @throws IllegalArgumentException When it is blank.
     */
    static @Nullable String cursor(final @Nullable String cursor) {
        if (cursor != null && cursor.isBlank()) {
            throw new IllegalArgumentException("a blank cursor; the last page has none");
        }
        return cursor;
    }

    /**
     * Copies a list, refusing a missing one.
     *
     * @param <T> Its elements.
     * @param values The list.
     * @param name What it is, for the message.
     * @return An unmodifiable copy.
     * @throws IllegalArgumentException When it is missing.
     */
    static <T> List<T> list(final @Nullable List<T> values, final String name) {
        if (values == null) {
            throw new IllegalArgumentException("an answer without its " + name);
        }
        return List.copyOf(values);
    }
}
