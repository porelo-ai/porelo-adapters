package org.fuin.porelo.issues.api.model;

/**
 * A board field's name, as the board shows it.
 *
 * @param value the text, never blank
 */
public record FieldName(String value) {

    /** Refuses a blank value. */
    public FieldName {
        if (value.isBlank()) {
            throw new IllegalArgumentException("FieldName is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
