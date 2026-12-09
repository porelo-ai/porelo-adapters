package org.fuin.porelo.issues.api.model;

/**
 * A batch's own name, unique within one call: results name batches by it.
 *
 * @param value the text, never blank
 */
public record BatchId(String value) {

    /** Refuses a blank value. */
    public BatchId {
        if (value.isBlank()) {
            throw new IllegalArgumentException("BatchId is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
