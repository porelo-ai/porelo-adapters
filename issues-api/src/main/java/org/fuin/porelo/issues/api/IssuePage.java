package org.fuin.porelo.issues.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of the issues on a scope's board.
 *
 * <p>Asked with a change token, a read answers unchanged, a delta or the whole board. A delta laid
 * on the board as the token's read answered it equals what a whole read answers now: each issue
 * replaces the held one of its reference or is added, each reference in {@code gone} is dropped.
 *
 * @param issues The page's issues, at most 100.
 * @param cursor Where the next page of this read starts; {@code null} after the last.
 * @param unchanged Whether the board is unchanged since the change token asked with; then {@code
 *     issues} is empty and {@code cursor} {@code null}.
 * @param delta Whether this read answers only what changed since the change token asked with.
 * @param gone In a delta, the references that left the board or the list since the token.
 * @param changes The board's change token, on a read's last page; {@code null} on any other.
 * @param fields The board's field definitions, on a board read's first page; {@code null} on any
 *     other and where the tracker keeps no board apart.
 */
public record IssuePage(
        List<TrackerIssue> issues,
        @Nullable String cursor,
        boolean unchanged,
        boolean delta,
        List<String> gone,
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
     * @param delta Whether only what changed is answered.
     * @param gone The references gone since the token, in a delta.
     * @param changes The change token, or {@code null}.
     * @param fields The field definitions, or {@code null}.
     */
    public IssuePage {
        issues = Answers.list(issues, "issues");
        gone = Answers.list(gone, "gone");
        for (final String each : gone) {
            IssuesProtocol.reference(each);
        }
        if (!delta && !gone.isEmpty()) {
            throw new IllegalArgumentException("only a delta answers gone references");
        }
        if (delta && unchanged) {
            throw new IllegalArgumentException("a board is unchanged or answers a delta, not both");
        }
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

    /**
     * A page of a whole read, or of an unchanged board.
     *
     * @param issues The issues.
     * @param cursor The next page's cursor, or {@code null}.
     * @param unchanged Whether the board is unchanged.
     * @param changes The change token, or {@code null}.
     * @param fields The field definitions, or {@code null}.
     */
    public IssuePage(
            final List<TrackerIssue> issues,
            final @Nullable String cursor,
            final boolean unchanged,
            final @Nullable String changes,
            final @Nullable List<BoardField> fields) {
        this(issues, cursor, unchanged, false, List.of(), changes, fields);
    }
}
