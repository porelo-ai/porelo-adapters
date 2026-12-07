package org.fuin.porelo.issues.api;

import org.jspecify.annotations.Nullable;

/**
 * One comment on an issue, as the tracker holds it.
 *
 * @param id Its id at the tracker.
 * @param body Its Markdown text.
 * @param author The login that wrote it; {@code null} where the tracker does not say.
 * @param created When it was written, an RFC 3339 time in UTC ending in {@code Z}.
 */
public record TrackerComment(String id, String body, @Nullable String author, String created) {

    /**
     * Refuses a missing id, body or time.
     *
     * @param id The id.
     * @param body The body.
     * @param author The author, or {@code null}.
     * @param created When it was written.
     */
    public TrackerComment {
        Answers.required(id, "id");
        Answers.required(created, "created");
        if (body == null) {
            throw new IllegalArgumentException("body is missing");
        }
    }
}
