package org.fuin.porelo.issues.api.model;

/**
 * An issue that stands at the tracker, named by the id people see, such as {@code app#12} or {@code
 * APP-12}. It is the issue's only name in every call and answer; what its tracker needs beyond it
 * the adapter works out, and nobody else reads its form.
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
