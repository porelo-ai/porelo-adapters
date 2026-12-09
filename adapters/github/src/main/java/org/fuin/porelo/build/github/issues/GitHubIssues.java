package org.fuin.porelo.build.github.issues;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.IssueComment;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.IssuesReader;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.UnlistedList;
import org.fuin.porelo.issues.api.UnlistedPage;
import org.jspecify.annotations.Nullable;

/**
 * The issues service for GitHub: an issue with its project's fields, a project's board read in
 * pages and answered unchanged from a conditional read, and the writes to both. The account and
 * sign-in are the review service's, answered by the adapter beside it.
 */
public final class GitHubIssues implements IssuesReader {

    private final IssueCall.Maker calls;

    private final IssueReads reads;

    private final BoardReads board;

    private final UnlistedReads lists;

    private final BoardIssueReads boardIssues;

    private final IssueWrites writes;

    private final BoardWrites boardWrites;

    private final BoardChanges tokens;

    private final BoardCopies copies;

    private final Consumer<String> log;

    /**
     * Constructor, writing each board read's line to standard error.
     *
     * @param calls Makes one call's clients, bound to its deadline.
     * @param pace The adapter process's pace of GitHub's rate limit, kept between calls.
     * @param changes The board's change tokens, kept between calls.
     */
    public GitHubIssues(final IssueCall.Maker calls, final Pace pace, final BoardChanges changes) {
        this(calls, pace, changes, System.err::println);
    }

    /**
     * Constructor.
     *
     * @param calls Makes one call's clients, bound to its deadline.
     * @param pace The adapter process's pace of GitHub's rate limit, kept between calls.
     * @param changes The board's change tokens, kept between calls.
     * @param log Takes one line for each board read: what it asked of GitHub and how long it took.
     */
    public GitHubIssues(
            final IssueCall.Maker calls,
            final Pace pace,
            final BoardChanges changes,
            final Consumer<String> log) {
        this(calls, pace, changes, log, BoardCopyFiles.fromEnvironment());
    }

    /**
     * Constructor.
     *
     * @param calls Makes one call's clients, bound to its deadline.
     * @param pace The adapter process's pace of GitHub's rate limit, kept between calls.
     * @param changes The board's change tokens, kept between calls.
     * @param log Takes one line for each board read.
     * @param files Where finished board copies are kept between starts.
     */
    GitHubIssues(
            final IssueCall.Maker calls,
            final Pace pace,
            final BoardChanges changes,
            final Consumer<String> log,
            final BoardCopyFiles files) {
        this.log = log;
        this.calls = calls;
        this.reads = new IssueReads(pace);
        this.copies = new BoardCopies(pace, files);
        this.board = new BoardReads(pace, changes, copies);
        this.lists = new UnlistedReads(pace, board, changes);
        this.boardIssues = new BoardIssueReads(pace);
        this.writes = new IssueWrites(pace, reads::issue);
        this.boardWrites = new BoardWrites(pace, reads::issue);
        this.tokens = changes;
    }

    @Override
    public TrackerIssue issue(final ForgeAccess access, final String reference) {
        return reads.issue(calls.start(access), References.issue(reference), null);
    }

    @Override
    public IssuePage board(
            final ForgeAccess access,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        final IssueCall call = calls.start(access);
        final long started = calls.clock().millis();
        String outcome = "failed";
        try {
            final IssuePage page =
                    call.meter()
                            .during(
                                    () ->
                                            this.board.page(
                                                    call, scope, which, board, cursor, since));
            outcome = page.unchanged() ? "unchanged" : page.issues().size() + " issues";
            return page;
        } catch (final ForgeIssuesRefused e) {
            outcome = "refused " + e.reason();
            throw e;
        } finally {
            log.accept(boardLine(call, scope, which, board, cursor, outcome, started) + unkept());
        }
    }

    /**
     * Sends a write, ending every board's fields and copies kept before it and again after it, so
     * no read begun meanwhile keeps what the write changed.
     */
    private <T> T written(final Supplier<T> write) {
        forget();
        try {
            return write.get();
        } finally {
            forget();
        }
    }

    /**
     * Readies the board copies of a write's credential: the field reads shared between calls end,
     * so the board's time is read anew, and the copies kept are those a write is laid on after.
     */
    private List<BoardCopies.Target> before(final IssueCall call) {
        tokens.forget();
        return copies.beforeWrite(call, tokens.holder(call.token()));
    }

    /**
     * Lays the issues a write touched, read back, on the copies kept for it, so a read with a token
     * is told exactly them; never fails the write, whose own answer stands.
     */
    private void after(
            final IssueCall call,
            final List<BoardCopies.Target> targets,
            final List<String> written) {
        tokens.forget();
        copies.afterWrite(call, targets, written);
    }

    private void forget() {
        tokens.forget();
        copies.forget();
    }

    /** One board read's line: what it read, what it answered, and what it asked of GitHub. */
    /**
     * {@return why a finished copy of a board was not kept in its file, for the log; or nothing}
     */
    private String unkept() {
        final @Nullable String why = copies.takeUnkept();
        return why == null ? "" : "; board copy not kept in its file: " + why;
    }

    private String boardLine(
            final IssueCall call,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final String outcome,
            final long started) {
        return "github board read: "
                + which.name().toLowerCase(Locale.ROOT)
                + " "
                + scope
                + (which == BoardSide.UNLISTED && board != null ? " off " + board : "")
                + (cursor == null ? ", first page" : ", next page")
                + ": "
                + outcome
                + "; "
                + totals(call, started);
    }

    /** What the call asked of GitHub and how long it took. */
    private String totals(final IssueCall call, final long started) {
        final CallMeter meter = call.meter();
        return meter.requests()
                + " requests, "
                + meter.notModified()
                + " not modified, "
                + meter.points()
                + " GraphQL points, "
                + meter.bytes()
                + " bytes, "
                + (calls.clock().millis() - started)
                + " ms";
    }

    @Override
    public UnlistedPage unlisted(
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final Map<String, String> since,
            final @Nullable String cursor) {
        final IssueCall call = calls.start(access);
        final long started = calls.clock().millis();
        String outcome = "failed";
        try {
            final UnlistedPage page = lists.page(call, board, scopes, since, cursor);
            outcome = page.issues().size() + " issues" + summary(page.lists());
            return page;
        } catch (final ForgeIssuesRefused e) {
            outcome = "refused " + e.reason();
            throw e;
        } finally {
            log.accept(
                    unlistedLine(call, board, scopes.size(), cursor, outcome, started) + unkept());
        }
    }

    /** How the lists of a last page came out, counted; nothing for a page that has none. */
    private static String summary(final List<UnlistedList> lists) {
        int unchanged = 0;
        int refused = 0;
        for (final UnlistedList list : lists) {
            if (list.unchanged()) {
                unchanged++;
            } else if (list.refused() != null) {
                refused++;
            }
        }
        return lists.isEmpty()
                ? ""
                : " (" + unchanged + " unchanged, " + refused + " refused of " + lists.size() + ")";
    }

    /** One unlisted read's line: what it read, what it answered, and what it asked of GitHub. */
    private String unlistedLine(
            final IssueCall call,
            final String board,
            final int repositories,
            final @Nullable String cursor,
            final String outcome,
            final long started) {
        return "github unlisted read: "
                + repositories
                + " repositories off "
                + board
                + (cursor == null ? ", first page" : ", next page")
                + ": "
                + outcome
                + "; "
                + totals(call, started);
    }

    @Override
    public List<@Nullable TrackerIssue> boardIssues(
            final ForgeAccess access, final String scope, final List<String> references) {
        return boardIssues.read(calls.start(access), scope, references);
    }

    @Override
    public TrackerIssue create(final ForgeAccess access, final String scope, final NewIssue issue) {
        final IssueCall call = calls.start(access);
        final List<BoardCopies.Target> targets = before(call);
        final TrackerIssue created;
        try {
            created = writes.create(call, References.repository(scope), issue);
        } catch (final RuntimeException e) {
            // An issue that may stand now without its reference known: no copy is laid on.
            forget();
            throw e;
        }
        after(call, targets, List.of(created.reference()));
        return created;
    }

    @Override
    public TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        final IssueCall call = calls.start(access);
        final List<BoardCopies.Target> targets = before(call);
        try {
            return boardWrites.edit(call, References.issue(reference), changes, version);
        } finally {
            after(call, targets, List.of(reference));
        }
    }

    @Override
    public IssueComment comment(
            final ForgeAccess access, final String reference, final String text) {
        return writes.comment(calls.start(access), References.issue(reference), text);
    }

    @Override
    public CommentPage issueComments(
            final ForgeAccess access, final String reference, final @Nullable String cursor) {
        return writes.comments(calls.start(access), References.issue(reference), cursor);
    }

    @Override
    public List<BoardOutcome> boardWrite(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        final IssueCall call = calls.start(access);
        final List<BoardCopies.Target> targets = before(call);
        try {
            return boardWrites.write(call, References.project(scope), changes);
        } finally {
            after(call, targets, changes.stream().map(BoardChange::reference).distinct().toList());
        }
    }

    @Override
    public List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        return writes.labels(calls.start(access), References.repository(scope));
    }

    @Override
    public boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        return written(
                () -> writes.addLabel(calls.start(access), References.repository(scope), label));
    }

    @Override
    public boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        return written(
                () -> writes.deleteLabel(calls.start(access), References.repository(scope), name));
    }

    @Override
    public @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        return written(
                () ->
                        writes.updateLabel(
                                calls.start(access), References.repository(scope), name, changes));
    }
}
