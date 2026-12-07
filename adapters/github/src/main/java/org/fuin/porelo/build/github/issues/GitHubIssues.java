package org.fuin.porelo.build.github.issues;

import java.util.List;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.IssueComment;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.IssuesReader;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerIssue;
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

    private final BoardIssueReads boardIssues;

    private final IssueWrites writes;

    private final BoardWrites boardWrites;

    /**
     * Constructor.
     *
     * @param calls Makes one call's clients, bound to its deadline.
     * @param pace The adapter process's pace of GitHub's rate limit, kept between calls.
     * @param changes The board's change tokens, kept between calls.
     */
    public GitHubIssues(final IssueCall.Maker calls, final Pace pace, final BoardChanges changes) {
        this.calls = calls;
        this.reads = new IssueReads(pace);
        this.board = new BoardReads(pace, changes);
        this.boardIssues = new BoardIssueReads(pace);
        this.writes = new IssueWrites(pace, reads::issue);
        this.boardWrites = new BoardWrites(pace, reads::issue);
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
        return this.board.page(calls.start(access), scope, which, board, cursor, since);
    }

    @Override
    public List<@Nullable TrackerIssue> boardIssues(
            final ForgeAccess access, final String scope, final List<String> references) {
        return boardIssues.read(calls.start(access), scope, references);
    }

    @Override
    public TrackerIssue create(final ForgeAccess access, final String scope, final NewIssue issue) {
        return writes.create(calls.start(access), References.repository(scope), issue);
    }

    @Override
    public TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        return boardWrites.edit(calls.start(access), References.issue(reference), changes, version);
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
        return boardWrites.write(calls.start(access), References.project(scope), changes);
    }

    @Override
    public List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        return writes.labels(calls.start(access), References.repository(scope));
    }

    @Override
    public boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        return writes.addLabel(calls.start(access), References.repository(scope), label);
    }

    @Override
    public boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        return writes.deleteLabel(calls.start(access), References.repository(scope), name);
    }

    @Override
    public @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        return writes.updateLabel(calls.start(access), References.repository(scope), name, changes);
    }
}
