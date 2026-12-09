package org.fuin.porelo.issues.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of the open issues not on a board, of several repositories in one read.
 *
 * @param issues The page's issues, at most 100, each naming its repository in its scope.
 * @param cursor Where the next page of this read starts; {@code null} after the last.
 * @param lists How each repository's list came out, in the order asked, on the last page only;
 *     empty on any other.
 */
public record UnlistedPage(
        List<TrackerIssue> issues, @Nullable String cursor, List<UnlistedList> lists) {

    /**
     * Copies the lists and refuses a page holding too many issues, or lists beside a cursor.
     *
     * @param issues The issues.
     * @param cursor The next page's cursor, or {@code null}.
     * @param lists The lists' outcomes.
     */
    public UnlistedPage {
        issues = Answers.list(issues, "issues");
        cursor = Answers.cursor(cursor);
        lists = Answers.list(lists, "lists");
        if (issues.size() > IssuePage.MAX_ISSUES) {
            throw new IllegalArgumentException(
                    "a page holds more than " + IssuePage.MAX_ISSUES + " issues");
        }
        if (cursor != null && !lists.isEmpty()) {
            throw new IllegalArgumentException("only a read's last page answers its lists");
        }
        if (cursor == null && lists.isEmpty()) {
            throw new IllegalArgumentException("a read's last page answers its lists");
        }
    }
}
