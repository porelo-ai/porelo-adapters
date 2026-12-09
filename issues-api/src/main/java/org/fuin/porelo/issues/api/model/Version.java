package org.fuin.porelo.issues.api.model;

/**
 * An opaque token of an issue as it was read. It changes with every change to the issue, and an
 * implementation can tell from it which of the issue's {@link Part parts} changed since, the rank
 * excepted. It is the same for the same issue whichever view read it.
 *
 * @param value the text, never blank
 */
public record Version(String value) {

    /** Refuses a blank value. */
    public Version {
        if (value.isBlank()) {
            throw new IllegalArgumentException("Version is blank.");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
