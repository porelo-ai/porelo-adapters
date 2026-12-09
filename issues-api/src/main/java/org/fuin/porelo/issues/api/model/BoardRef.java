package org.fuin.porelo.issues.api.model;

/**
 * A board, by its address at the tracker.
 *
 * @param value the text, never blank
 */
public record BoardRef(String value) {

    /** Refuses a blank value. */
    public BoardRef {
        if (value.isBlank()) {
            throw new IllegalArgumentException("BoardRef is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
