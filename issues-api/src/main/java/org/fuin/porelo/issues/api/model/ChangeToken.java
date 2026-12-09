package org.fuin.porelo.issues.api.model;

/**
 * An opaque token of a board as it was read, for asking what changed since. It is a position in the
 * implementation's own copy of the board, never a mark of the tracker's state: the implementation
 * alone owns that copy, keeps it across its restarts, and alone can place a token in it.
 *
 * <p>The caller keeps the token in memory only, beside the board it describes, replaces both
 * together, and passes it back in its next question; it never stores, compares or judges it. A
 * caller that starts anew holds none and reads the whole board, which the implementation answers
 * from its copy. A token the implementation cannot place is answered whole from that copy, never as
 * an error.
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
