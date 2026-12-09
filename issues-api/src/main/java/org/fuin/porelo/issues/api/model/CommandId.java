package org.fuin.porelo.issues.api.model;

/**
 * A command's own name, unique within its batch: results name commands by it.
 *
 * @param value the text, never blank
 */
public record CommandId(String value) {

    /** Refuses a blank value. */
    public CommandId {
        if (value.isBlank()) {
            throw new IllegalArgumentException("CommandId is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
