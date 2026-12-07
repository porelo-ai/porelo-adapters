package org.fuin.porelo.build.github.issues;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Reads a project's board, or a repository's open issues not on it, one page at a time. A read's
 * change token is taken before its first request and carried in its cursor to its last page; a
 * board unchanged since a token is answered from it without reading the board.
 */
final class BoardReads {

    /**
     * The page sizes a list of a repository's issues steps down through, each dividing the last.
     */
    private static final int[] LIST_SIZES = {100, 50, 25, 5, 1};

    private static final ForgeIssuesRefused.Reason MISSING =
            ForgeIssuesRefused.Reason.NO_SUCH_SCOPE;

    private final Pace pace;

    private final BoardChanges changes;

    BoardReads(final Pace pace, final BoardChanges changes) {
        this.pace = pace;
        this.changes = changes;
    }

    /**
     * Reads one page.
     *
     * @param call The call.
     * @param scope The project's address for a board read, the repository's for an unlisted one.
     * @param which The board, or the repository's open issues not on it.
     * @param board The project an unlisted read's issues are not on; ignored for a board read.
     * @param cursor Where the page starts, or null for a read's first.
     * @param since The change token of an earlier read, asked on a first page.
     * @return The page.
     * @throws ForgeIssuesRefused NoSuchScope for a scope GitHub does not show, or the error a
     *     failure of GitHub's names.
     */
    IssuePage page(
            final IssueCall call,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        return which == BoardSide.BOARD
                ? board(call, scope, cursor, since)
                : unlisted(call, scope, board, cursor, since);
    }

    private IssuePage board(
            final IssueCall call,
            final String scope,
            final @Nullable String cursor,
            final @Nullable String since) {
        final References.Project project = References.project(scope);
        final BoardChanges.Key key = key(call, scope, BoardSide.BOARD, "");
        final Cursor at;
        if (cursor == null) {
            if (since != null && changes.unchanged(call, key, since)) {
                return new IssuePage(List.of(), null, true, since, null);
            }
            at = new Cursor(Cursor.BOARD, IssuePage.MAX_ISSUES, 0, null, changes.mark(call, key));
        } else {
            at = Cursor.parse(cursor, Cursor.BOARD);
        }
        final ProjectFieldsRead read = ProjectFieldsRead.read(call, project, pace);
        final IssueAnswers.Board fields = IssueAnswers.Board.of(read);
        final List<BoardField> definitions = cursor == null ? IssueAnswers.fields(read) : null;
        @Nullable String after = at.after();
        // The cursors read on from within this call, so a run of empty pages turning in a circle
        // ends at once, not at the call's deadline.
        final Set<String> skipped = new HashSet<>();
        int size = at.size();
        // Only a page GitHub found too costly is asked smaller on later pages; one cut for an
        // issue too large to share a page goes back to this size after it.
        int carried = size;
        while (true) {
            final int first = size;
            final @Nullable String from = after;
            final GitHubGraphQl.ProjectItems answer;
            try {
                answer =
                        pace.read(
                                call,
                                () ->
                                        call.projects()
                                                .projectItems(
                                                        call.token(),
                                                        project.owner(),
                                                        project.number(),
                                                        from,
                                                        first,
                                                        IssueLists.ITEM_LIMITS));
            } catch (final GitHubException e) {
                if (first > 1 && IssueLists.tooCostly(e)) {
                    // A smaller page of the same items costs GitHub less, read from the same
                    // cursor.
                    size = first / 2;
                    carried = size;
                    continue;
                }
                throw IssueFailures.of(e, MISSING, false);
            }
            if (answer.items().size() > first) {
                throw IssueCall.unreachable();
            }
            final List<TrackerIssue> issues = items(call, answer.items(), fields);
            final String next = next(answer.pageInfo(), from, answer.items().size());
            if (issues.isEmpty() && next != null) {
                // Drafts and pull requests alone: an empty page naming a next one would leave a
                // reader no place to go on from, so the read goes on here.
                if (!skipped.add(next)) {
                    throw IssueCall.unreachable();
                }
                after = next;
                continue;
            }
            final IssuePage page =
                    new IssuePage(
                            issues,
                            next == null
                                    ? null
                                    : new Cursor(Cursor.BOARD, carried, 0, next, at.mark()).text(),
                            false,
                            next == null ? at.mark() : null,
                            definitions);
            if (IssueAnswers.bytes(page) > IssueAnswers.MOST_PAGE_BYTES) {
                if (first == 1) {
                    throw tooLarge();
                }
                size = first / 2;
                continue;
            }
            return page;
        }
    }

    private List<TrackerIssue> items(
            final IssueCall call,
            final List<GitHubGraphQl.ProjectItem> items,
            final IssueAnswers.Board fields) {
        final Map<String, IssueLists.Read> reads = new LinkedHashMap<>();
        for (final GitHubGraphQl.ProjectItem item : items) {
            final GitHubGraphQl.BoardIssue issue = item.issue();
            if (issue != null) {
                // A draft or a pull request has no issue; an issue listed twice counts once.
                reads.putIfAbsent(
                        issue.id(),
                        new IssueLists.Read(
                                issue,
                                item.id(),
                                item.values(),
                                item.valuesPage(),
                                item.archived()));
            }
        }
        final List<IssueLists.Read> refreshed =
                IssueLists.refresh(
                        call, pace, List.copyOf(reads.values()), fields.projectId(), MISSING);
        final List<TrackerIssue> issues = new ArrayList<>();
        for (final IssueAnswers.Whole whole :
                IssueLists.whole(call, pace, refreshed, fields.projectId(), MISSING)) {
            issues.add(IssueAnswers.answer(call.web(), whole, fields, null));
        }
        return issues;
    }

    private IssuePage unlisted(
            final IssueCall call,
            final String scope,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        final References.Repository repository = References.repository(scope);
        if (board == null) {
            throw new ForgeIssuesRefused(MISSING);
        }
        final References.Project project = References.project(board);
        final BoardChanges.Key key = key(call, scope, BoardSide.UNLISTED, board);
        final Cursor at;
        if (cursor == null) {
            if (since != null && changes.unchanged(call, key, since)) {
                return new IssuePage(List.of(), null, true, since, null);
            }
            at = new Cursor(Cursor.UNLISTED, LIST_SIZES[0], 1, null, changes.mark(call, key));
        } else {
            at = Cursor.parse(cursor, Cursor.UNLISTED);
        }
        final String projectId = ProjectFieldsRead.read(call, project, pace).projectId();
        int perPage = at.size();
        int number = at.page();
        while (true) {
            final int size = perPage;
            final int page = number;
            final Page<Issue> listed =
                    IssueLists.read(
                            call,
                            pace,
                            () ->
                                    call.rest()
                                            .issues(
                                                    call.token(),
                                                    repository.owner(),
                                                    repository.name(),
                                                    "open",
                                                    null,
                                                    null,
                                                    page,
                                                    size),
                            MISSING);
            if (listed.items().isEmpty() && listed.more()) {
                // An empty page with more to follow would read on without end.
                throw IssueCall.unreachable();
            }
            if (listed.items().size() > size) {
                // More than asked is no page GitHub sends, and no answer could hold it.
                throw IssueCall.unreachable();
            }
            final List<TrackerIssue> issues = unlisted(call, listed.items(), projectId);
            final String next = listed.more() ? following(size, page, at.mark()) : null;
            if (issues.isEmpty() && next != null) {
                // Every issue of the list's page is on the board or a pull request: an empty page
                // naming a next one would leave a reader no place to go on from.
                final Cursor following = Cursor.parse(next, Cursor.UNLISTED);
                perPage = following.size();
                number = following.page();
                continue;
            }
            final IssuePage answer =
                    new IssuePage(issues, next, false, next == null ? at.mark() : null, null);
            if (IssueAnswers.bytes(answer) > IssueAnswers.MOST_PAGE_BYTES) {
                final int smaller = smaller(size);
                if (smaller == size) {
                    throw tooLarge();
                }
                // The same issues from the same place in the list, in smaller pages.
                number = (page - 1) * (size / smaller) + 1;
                perPage = smaller;
                continue;
            }
            return answer;
        }
    }

    private List<TrackerIssue> unlisted(
            final IssueCall call, final List<Issue> listed, final String projectId) {
        final Map<String, Issue> open = new LinkedHashMap<>();
        for (final Issue issue : listed) {
            if (issue.pullRequest() == null) {
                // GitHub lists pull requests among a repository's issues.
                open.putIfAbsent(issue.nodeId(), issue);
            }
        }
        final Map<String, GitHubGraphQl.@Nullable IssueOnBoard> read =
                IssueLists.byId(call, pace, List.copyOf(open.keySet()), projectId, MISSING);
        final List<IssueLists.Read> reads = new ArrayList<>();
        final List<Issue> rests = new ArrayList<>();
        for (final Map.Entry<String, Issue> entry : open.entrySet()) {
            final GitHubGraphQl.IssueOnBoard on = read.get(entry.getKey());
            if (on != null && on.itemId() == null) {
                reads.add(IssueLists.Read.of(on, null));
                rests.add(entry.getValue());
            }
        }
        final List<IssueAnswers.Whole> wholes =
                IssueLists.whole(call, pace, reads, projectId, MISSING);
        final List<TrackerIssue> issues = new ArrayList<>();
        for (int at = 0; at < wholes.size(); at++) {
            issues.add(
                    IssueAnswers.answer(
                            call.web(), wholes.get(at), null, IssueAnswers.Rest.of(rests.get(at))));
        }
        return issues;
    }

    /**
     * The cursor of the page after one of a repository's list, as wide as the issues read so far
     * allow, so a page cut for one large issue widens again.
     */
    private static String following(final int size, final int page, final String mark) {
        final int read = size * page;
        int widest = 1;
        for (final int candidate : LIST_SIZES) {
            if (read % candidate == 0) {
                widest = candidate;
                break;
            }
        }
        return new Cursor(Cursor.UNLISTED, widest, read / widest + 1, null, mark).text();
    }

    private static int smaller(final int size) {
        for (final int candidate : LIST_SIZES) {
            if (candidate < size && size % candidate == 0) {
                return candidate;
            }
        }
        return size;
    }

    private static @Nullable String next(
            final GitHubGraphQl.PageInfo page, final @Nullable String after, final int read) {
        if (!Boolean.TRUE.equals(page.hasNextPage())) {
            return null;
        }
        final String next = page.endCursor();
        if (next == null || next.isBlank() || read == 0 || next.equals(after)) {
            // A page without a way on, an empty one with more to follow, or one leading back to
            // itself would read forever.
            throw IssueCall.unreachable();
        }
        return next;
    }

    private BoardChanges.Key key(
            final IssueCall call, final String scope, final BoardSide which, final String board) {
        return changes.key(call, scope, which.name().toLowerCase(Locale.ROOT), board);
    }

    private static IllegalStateException tooLarge() {
        return new IllegalStateException("one issue alone is more than a page may answer");
    }

    /**
     * Where a read goes on: its kind, its page size, a list's page number or GitHub's cursor, and
     * the change token its first page took.
     *
     * @param kind {@link #BOARD} or {@link #UNLISTED}.
     * @param size How many entries a page asks for.
     * @param page The page of a repository's list, from 1; 0 for a board.
     * @param after GitHub's cursor of a board's items; null for the first page and for a list.
     * @param mark The change token the read's first page took.
     */
    record Cursor(String kind, int size, int page, @Nullable String after, String mark) {

        /** A board read's cursor. */
        static final String BOARD = "b";

        /** An unlisted read's cursor. */
        static final String UNLISTED = "u";

        /** The longest cursor the contract lets a page answer. */
        static final int MOST_LENGTH = 256;

        /**
         * Writes the cursor.
         *
         * @return Its text, at most 256 characters.
         * @throws ForgeIssuesRefused Unreachable for a cursor of GitHub's that holds the separator
         *     or is too long to carry within 256 characters.
         */
        String text() {
            if (after != null && after.indexOf('|') >= 0) {
                // The cursor would be read back cut at it.
                throw IssueCall.unreachable();
            }
            final String text =
                    kind
                            + "|"
                            + size
                            + "|"
                            + (BOARD.equals(kind) ? after : Integer.toString(page))
                            + "|"
                            + mark;
            if (text.length() > MOST_LENGTH) {
                throw IssueCall.unreachable();
            }
            return text;
        }

        /**
         * Reads a cursor this adapter answered.
         *
         * @param text The cursor.
         * @param kind The kind of read it must continue.
         * @return It.
         * @throws IllegalArgumentException When it is no cursor of this kind of read.
         */
        static Cursor parse(final String text, final String kind) {
            final String[] parts = text.split("\\|", 4);
            if (parts.length != 4
                    || !kind.equals(parts[0])
                    || parts[2].isEmpty()
                    || parts[3].isEmpty()) {
                throw noCursor();
            }
            final int size;
            try {
                size = Integer.parseInt(parts[1]);
            } catch (final NumberFormatException e) {
                throw noCursor();
            }
            if (size < 1 || size > IssuePage.MAX_ISSUES) {
                throw noCursor();
            }
            if (BOARD.equals(kind)) {
                return new Cursor(kind, size, 0, parts[2], parts[3]);
            }
            final int page;
            try {
                page = Integer.parseInt(parts[2]);
            } catch (final NumberFormatException e) {
                throw noCursor();
            }
            if (page < 1) {
                throw noCursor();
            }
            return new Cursor(kind, size, page, null, parts[3]);
        }

        private static IllegalArgumentException noCursor() {
            return new IllegalArgumentException("cursor is no cursor of this read");
        }
    }
}
