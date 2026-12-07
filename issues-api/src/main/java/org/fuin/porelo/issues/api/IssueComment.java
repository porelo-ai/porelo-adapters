package org.fuin.porelo.issues.api;

import org.jspecify.annotations.Nullable;

/**
 * A comment posted to an issue.
 *
 * @param id Its id at the tracker.
 * @param url Its https address; {@code null} where the tracker gives none.
 */
public record IssueComment(String id, @Nullable String url) {

    /**
     * Refuses a missing id.
     *
     * @param id The id.
     * @param url The address, or {@code null}.
     */
    public IssueComment {
        Answers.required(id, "id");
    }
}
