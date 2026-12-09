package org.fuin.porelo.issues.api.model;

/**
 * A comment, by its id at the tracker.
 *
 * @param value the text, never blank
 */
public record CommentRef(String value) {

    /** Refuses a blank value. */
    public CommentRef {
        if (value.isBlank()) {
            throw new IllegalArgumentException("CommentRef is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
