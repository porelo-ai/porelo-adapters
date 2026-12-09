package org.fuin.porelo.issues.api.model;

/**
 * An opaque token of a board as it was read, for asking what changed since.
 *
 * @param value the text, never blank
 */
public record ChangeToken(String value) {

    /** Refuses a blank value. */
    public ChangeToken {
        if (value.isBlank()) {
            throw new IllegalArgumentException("ChangeToken is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
