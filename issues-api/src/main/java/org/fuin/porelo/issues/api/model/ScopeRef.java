package org.fuin.porelo.issues.api.model;

/**
 * Where issues are made and labels are kept: a repository on GitHub, a project on Jira.
 *
 * @param value the text, never blank
 */
public record ScopeRef(String value) {

    /** Refuses a blank value. */
    public ScopeRef {
        if (value.isBlank()) {
            throw new IllegalArgumentException("ScopeRef is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
