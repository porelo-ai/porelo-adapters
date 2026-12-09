package org.fuin.porelo.build.github.issues2;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.IssuesProtocol;
import org.fuin.porelo.issues.api.IssuesReader;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.Changes;
import org.jspecify.annotations.Nullable;

/**
 * Answers what changed on a board since a token, laid on the board copies and their deltas that the
 * issues reader keeps: a changed value comes at the next question, a link made outside Porelo
 * within the copies' own check interval. A token of no use answers the whole board, never an error.
 * Every issue answered, of a delta and of the whole board, is read by name first, so none is older
 * than that read would show it; one that read shows off the board, or not at all, is not answered
 * as on it.
 */
public final class ChangedSinceReads {

    /** How long a caller is told to wait when GitHub did not say. */
    private static final Duration RATE_LIMIT_WAIT = Duration.ofMinutes(1);

    /** The most pages of a board's list one answer takes; a reader past it is not believed. */
    private static final int MOST_PAGES = 1_000;

    private ChangedSinceReads() {}

    /**
     * Answers every change on a board since a token.
     *
     * @param issues Reads the board, its deltas and named issues; its copies make the answer cheap.
     * @param access The tracker's API and the token lent for this call.
     * @param scope The board's address.
     * @param since The token of an earlier whole board or answer.
     * @param model Turns an issue as GitHub's reader answers it into the interface's issue.
     * @return What changed; whole when it cannot tell which issues did.
     * @throws TrackerException When GitHub would not answer; the token given then still stands.
     */
    public static Changes read(
            final IssuesReader issues,
            final ForgeAccess access,
            final String scope,
            final ChangeToken since,
            final Function<TrackerIssue, Issue> model) {
        try {
            return answer(issues, access, scope, since, model);
        } catch (final ForgeIssuesRefused e) {
            // No cause: GitHub's own failure may carry the token; its words are in the message.
            throw new TrackerException(failure(e, access.token()));
        }
    }

    /**
     * Answers every change on a board since a token, its issues made by {@link IssueModel}.
     *
     * @param issues Reads the board, its deltas and named issues.
     * @param access The tracker's API and the token lent for this call.
     * @param scope The board's address.
     * @param since The token of an earlier whole board or answer.
     * @param board The board's fields, from the schema.
     * @return What changed; whole when it cannot tell which issues did.
     * @throws TrackerException When GitHub would not answer; the token given then still stands.
     */
    static Changes read(
            final IssuesReader issues,
            final ForgeAccess access,
            final String scope,
            final ChangeToken since,
            final IssueModel.Board board) {
        // Only an issue the read by name shows on the board is answered, so it is on it.
        return read(issues, access, scope, since, issue -> IssueModel.of(issue, true, board));
    }

    private static Changes answer(
            final IssuesReader issues,
            final ForgeAccess access,
            final String scope,
            final ChangeToken since,
            final Function<TrackerIssue, Issue> model) {
        final IssuePage first =
                issues.board(access, scope, BoardSide.BOARD, null, null, since.value());
        if (first.unchanged()) {
            return new Changes(since, List.of(), List.of(), false);
        }
        final List<TrackerIssue> listed = new ArrayList<>(first.issues());
        final Set<String> cursors = new java.util.HashSet<>();
        IssuePage last = first;
        for (@Nullable String cursor = last.cursor(); cursor != null; cursor = last.cursor()) {
            if (!cursors.add(cursor) || cursors.size() > MOST_PAGES) {
                throw new TrackerException(
                        new Failure.Unreachable("The board's list does not end."));
            }
            last = issues.board(access, scope, BoardSide.BOARD, null, cursor, null);
            listed.addAll(last.issues());
        }
        final @Nullable String next = last.changes();
        if (next == null) {
            throw new TrackerException(new Failure.Unreachable("The board's token is missing."));
        }
        final ChangeToken token = new ChangeToken(next);
        final Set<String> gone = new LinkedHashSet<>(first.delta() ? first.gone() : List.of());
        final Map<String, TrackerIssue> changed = new LinkedHashMap<>();
        final List<String> named = listed.stream().map(TrackerIssue::reference).distinct().toList();
        final Map<String, @Nullable TrackerIssue> byName = byName(issues, access, scope, named);
        for (final String reference : named) {
            final @Nullable TrackerIssue now = byName.get(reference);
            if (now == null || now.archived() == null) {
                // GitHub shows no such issue by name, or shows it off the board, since the list.
                gone.add(reference);
            } else {
                changed.put(reference, now);
            }
        }
        gone.removeAll(changed.keySet());
        return new Changes(
                token,
                changed.values().stream().map(model).toList(),
                first.delta() ? gone.stream().map(IssueRef::new).toList() : List.of(),
                !first.delta());
    }

    /** Reads issues by name as far as each answer reaches, asking again for what it left. */
    private static Map<String, @Nullable TrackerIssue> byName(
            final IssuesReader issues,
            final ForgeAccess access,
            final String scope,
            final List<String> references) {
        final Map<String, @Nullable TrackerIssue> read = new LinkedHashMap<>();
        int from = 0;
        while (from < references.size()) {
            final List<String> asked =
                    references.subList(
                            from,
                            Math.min(references.size(), from + IssuesProtocol.MAX_BOARD_ISSUES));
            final List<@Nullable TrackerIssue> answer = issues.boardIssues(access, scope, asked);
            if (answer.size() > asked.size()) {
                throw new TrackerException(
                        new Failure.Unreachable("A read by name answered more than it was asked."));
            }
            if (answer.isEmpty()) {
                // An answer holds at least one; an empty one is no answer, and no issue is dropped.
                throw new TrackerException(
                        new Failure.Unreachable("A read by name answered none."));
            }
            for (int i = 0; i < answer.size(); i++) {
                read.put(asked.get(i), answer.get(i));
            }
            from += answer.size();
        }
        return read;
    }

    private static Failure failure(final ForgeIssuesRefused refused, final String token) {
        final @Nullable Throwable cause = refused.getCause();
        final @Nullable String said =
                refused.detail() != null
                        ? refused.detail()
                        : cause == null ? null : cause.getMessage();
        final @Nullable String words =
                said == null || token.isEmpty() ? said : said.replace(token, "[token]");
        final String message =
                "GitHub's board read was refused: "
                        + refused.reason().wire()
                        + (words == null ? "." : ": " + words);
        return switch (refused.reason()) {
            case RATE_LIMITED ->
                    refused.retryAfterSeconds() > 0
                            ? new Failure.RateLimited(
                                    Duration.ofSeconds(refused.retryAfterSeconds()), message)
                            : new Failure.RateLimited(
                                    RATE_LIMIT_WAIT,
                                    message + " GitHub named no wait; this one is a default.");
            case CREDENTIAL_REFUSED, NO_ACCOUNT -> new Failure.CredentialRefused(message);
            case NO_SUCH_ISSUE, NO_SUCH_SCOPE ->
                    new Failure.NotFound(refused.reason().wire(), message);
            case UNREACHABLE, WRITE_OUTCOME_UNKNOWN -> new Failure.Unreachable(message);
            case REFUSED -> new Failure.Refused(null, message);
            case CONFLICT -> new Failure.Internal(message);
        };
    }
}
