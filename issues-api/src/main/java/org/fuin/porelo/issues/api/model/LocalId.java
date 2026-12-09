package org.fuin.porelo.issues.api.model;

/**
 * An issue a batch creates, named by the caller for the commands of the same batch; the batch's
 * result says which {@link IssueRef} it became.
 *
 * @param value the text, never blank
 */
public record LocalId(String value) implements IssueId {

    /** Refuses a blank value. */
    public LocalId {
        if (value.isBlank()) {
            throw new IllegalArgumentException("LocalId is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
