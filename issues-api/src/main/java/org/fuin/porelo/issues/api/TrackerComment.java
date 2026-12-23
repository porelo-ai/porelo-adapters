package org.fuin.porelo.issues.api;

import org.fuin.porelo.issues.api.TrackerIssue.Standing;
import org.jspecify.annotations.Nullable;

/**
 * One comment on an issue, as the tracker holds it.
 *
 * @param id Its id at the tracker.
 * @param body Its Markdown text.
 * @param author The login that wrote it; {@code null} where the tracker does not say.
 * @param authorStanding How that account stands to the scope; {@code null} where the tracker does
 *     not say.
 * @param created When it was written, an RFC 3339 time in UTC ending in {@code Z}.
 * @param url Its address for a person; {@code null} where the tracker gives none.
 */
public record TrackerComment(
        String id,
        String body,
        @Nullable String author,
        @Nullable Standing authorStanding,
        String created,
        @Nullable String url) {

    /**
     * Refuses a missing id, body or time.
     *
     * @param id The id.
     * @param body The body.
     * @param author The author, or {@code null}.
     * @param authorStanding The author's standing, or {@code null}.
     * @param created When it was written.
     * @param url The address, or {@code null}.
     */
    public TrackerComment {
        Answers.required(id, "id");
        Answers.required(created, "created");
        if (body == null) {
            throw new IllegalArgumentException("body is missing");
        }
    }
}
