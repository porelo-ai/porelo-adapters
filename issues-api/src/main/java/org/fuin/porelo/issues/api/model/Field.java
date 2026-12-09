package org.fuin.porelo.issues.api.model;

import java.util.List;

/**
 * One field of a board.
 *
 * @param name its name
 * @param kind its kind
 * @param options a select's options in the board's order; empty for any other kind
 */
public record Field(FieldName name, Kind kind, List<String> options) {

    /** A field's kind, and with it the {@link FieldValue} it takes. */
    public enum Kind {
        /** {@link FieldValue.Text}. */
        TEXT,
        /** {@link FieldValue.Number}. */
        NUMBER,
        /** {@link FieldValue.Option}. */
        SELECT,
        /** {@link FieldValue.Date}. */
        DATE,
        /** {@link FieldValue.Iteration}. */
        ITERATION
    }

    /** Copies the options. */
    public Field {
        options = List.copyOf(options);
    }
}
