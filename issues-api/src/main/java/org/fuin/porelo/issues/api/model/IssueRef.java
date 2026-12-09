package org.fuin.porelo.issues.api.model;

/**
 * An issue that stands at the tracker, named as the tracker's people name it, such as {@code
 * porelo-ai/porelo#968} or {@code PORELO-968}.
 *
 * @param value the text, never blank
 */
public record IssueRef(String value) implements IssueId {

    /** Refuses a blank value. */
    public IssueRef {
        if (value.isBlank()) {
            throw new IllegalArgumentException("IssueRef is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
