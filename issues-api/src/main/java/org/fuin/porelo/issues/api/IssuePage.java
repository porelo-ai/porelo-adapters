package org.fuin.porelo.issues.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of the issues on a scope's board.
 *
 * @param issues The page's issues, at most 100.
 * @param cursor Where the next page of this read starts; {@code null} after the last.
 * @param unchanged Whether the board is unchanged since the change token asked with; then {@code
 *     issues} is empty and {@code cursor} {@code null}.
 * @param changes The board's change token, on a read's last page; {@code null} on any other.
 * @param fields The board's field definitions, on a board read's first page; {@code null} on any
 *     other and where the tracker keeps no board apart.
 */
public record IssuePage(
        List<TrackerIssue> issues,
        @Nullable String cursor,
        boolean unchanged,
        @Nullable String changes,
        @Nullable List<BoardField> fields) {

    /** The most issues one page holds. */
    public static final int MAX_ISSUES = 100;

    /**
     * Copies the list, refuses a blank cursor and a page that is both unchanged and holds issues.
     *
     * @param issues The issues.
     * @param cursor The next page's cursor, or {@code null}.
     * @param unchanged Whether the board is unchanged.
     * @param changes The change token, or {@code null}.
     * @param fields The field definitions, or {@code null}.
     */
    public IssuePage {
        issues = Answers.list(issues, "issues");
        cursor = Answers.cursor(cursor);
        changes = Answers.cursor(changes);
        fields = fields == null ? null : List.copyOf(fields);
        if (issues.size() > MAX_ISSUES) {
            throw new IllegalArgumentException("a page holds more than " + MAX_ISSUES + " issues");
        }
        if (unchanged && (!issues.isEmpty() || cursor != null)) {
            throw new IllegalArgumentException(
                    "an unchanged board answers no issues and no cursor");
        }
    }
}
