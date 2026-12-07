package org.fuin.porelo.issues.api;

import java.util.Map;

/**
 * One change to a scope's board.
 *
 * @param reference The issue it concerns.
 * @param place Whether it is added to the board, kept where it is, or removed from the board.
 * @param fields The board's fields to set, or to clear with {@code ""}.
 */
public record BoardChange(String reference, Place place, Map<String, String> fields) {

    /** Where the issue goes on the board. */
    public enum Place {
        /** Onto the board, or kept where it is when it is on it. */
        ADD,
        /** Kept where it is. */
        KEEP,
        /** Off the board, never out of the tracker. */
        REMOVE
    }

    /**
     * Refuses a missing reference or place and copies the fields.
     *
     * @param reference The reference.
     * @param place The place.
     * @param fields The fields.
     */
    public BoardChange {
        Answers.required(reference, "reference");
        if (place == null) {
            throw new IllegalArgumentException("place is missing");
        }
        fields = Map.copyOf(fields);
    }
}
