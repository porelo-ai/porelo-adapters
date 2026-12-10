package org.fuin.porelo.issues.api.model;

/**
 * An opaque token of a board as it was answered, for asking what changed since. It holds the cache
 * time of the answer it came with, a time of the implementation's own cache of the board, never a
 * time of the tracker: the implementation alone owns that cache and keeps it across its restarts.
 *
 * <p>The caller keeps the token beside the board it describes, replaces both together, and passes
 * it back in its next question; it never compares or judges it, and storing it is harmless. A
 * caller that holds none reads the whole board, which is a hard refresh. A token from before the
 * implementation's last hard refresh, or one it never gave, is answered whole from the cache, never
 * as an error.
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
