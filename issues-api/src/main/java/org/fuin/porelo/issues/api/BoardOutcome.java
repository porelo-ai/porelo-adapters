package org.fuin.porelo.issues.api;

import org.jspecify.annotations.Nullable;

/**
 * What became of one {@link BoardChange}.
 *
 * @param reference The issue it concerned.
 * @param outcome What became of it.
 * @param field What the tracker would not hold, for {@link Outcome#REFUSED}; {@code null}
 *     otherwise.
 */
public record BoardOutcome(String reference, Outcome outcome, @Nullable String field) {

    /** What became of a change. */
    public enum Outcome {
        /** It was made. */
        DONE,
        /** The tracker would not hold it. */
        REFUSED,
        /** The tracker knows no such issue. */
        NO_SUCH_ISSUE,
        /** It was sent and no answer says whether it was made. */
        UNKNOWN
    }

    /**
     * Refuses a missing reference or outcome.
     *
     * @param reference The reference.
     * @param outcome The outcome.
     * @param field The field refused, or {@code null}.
     */
    public BoardOutcome {
        Answers.required(reference, "reference");
        if (outcome == null) {
            throw new IllegalArgumentException("outcome is missing");
        }
    }
}
