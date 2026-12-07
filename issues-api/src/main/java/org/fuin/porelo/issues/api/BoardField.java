package org.fuin.porelo.issues.api;

import java.util.List;

/**
 * One field of a board, as the tracker keeps it.
 *
 * @param name Its name.
 * @param kind Its kind.
 * @param options A select's options in its order; empty for any other kind.
 */
public record BoardField(String name, Kind kind, List<String> options) {

    /** A field's kind. */
    public enum Kind {
        /** Free text. */
        TEXT,
        /** A number. */
        NUMBER,
        /** One of its options. */
        SELECT,
        /** A date. */
        DATE,
        /** An iteration. */
        ITERATION
    }

    /**
     * Refuses a missing name or kind and copies the options.
     *
     * @param name The name.
     * @param kind The kind.
     * @param options The options.
     */
    public BoardField {
        Answers.required(name, "name");
        if (kind == null) {
            throw new IllegalArgumentException("kind is missing");
        }
        options = Answers.list(options, "options");
    }
}
