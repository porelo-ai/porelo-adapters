package org.fuin.porelo.issues.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of an issue's comments, oldest first.
 *
 * @param comments The page's comments, at most 100.
 * @param cursor Where the next page starts; {@code null} after the last.
 */
public record CommentPage(List<TrackerComment> comments, @Nullable String cursor) {

    /** The most comments one page holds. */
    public static final int MAX_COMMENTS = 100;

    /**
     * Copies the list, refuses a blank cursor and a page too long.
     *
     * @param comments The comments.
     * @param cursor The next page's cursor, or {@code null}.
     */
    public CommentPage {
        comments = Answers.list(comments, "comments");
        cursor = Answers.cursor(cursor);
        if (comments.size() > MAX_COMMENTS) {
            throw new IllegalArgumentException(
                    "a page holds more than " + MAX_COMMENTS + " comments");
        }
    }
}
