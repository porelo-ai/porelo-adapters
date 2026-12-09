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
 * Every changed issue is read by name before it is answered, so none is older than that read would
 * show it.
 */
public final class ChangedSinceReads {

    /** How long a caller is told to wait when GitHub did not say. */
    private static final Duration RATE_LIMIT_WAIT = Duration.ofMinutes(1);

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
            throw new TrackerException(failure(e), e);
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
        // Every issue listed here is an item of the board; one GitHub shows no more is gone.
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
        IssuePage last = first;
        while (last.cursor() != null) {
            last = issues.board(access, scope, BoardSide.BOARD, null, last.cursor(), null);
            listed.addAll(last.issues());
        }
        final @Nullable String next = last.changes();
        if (next == null) {
            throw new TrackerException(new Failure.Unreachable("The board's token is missing."));
        }
        final ChangeToken token = new ChangeToken(next);
        if (!first.delta()) {
            return new Changes(token, listed.stream().map(model).toList(), List.of(), true);
        }
        final Set<String> gone = new LinkedHashSet<>(first.gone());
        final Map<String, TrackerIssue> changed = new LinkedHashMap<>();
        final List<String> named = listed.stream().map(TrackerIssue::reference).distinct().toList();
        final Map<String, @Nullable TrackerIssue> byName = byName(issues, access, scope, named);
        for (final String reference : named) {
            final @Nullable TrackerIssue now = byName.get(reference);
            if (now == null) {
                // GitHub shows the issue no more: it is no longer on the board for the caller.
                gone.add(reference);
            } else {
                changed.put(reference, now);
            }
        }
        gone.removeAll(changed.keySet());
        return new Changes(
                token,
                changed.values().stream().map(model).toList(),
                gone.stream().map(IssueRef::new).toList(),
                false);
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

    private static Failure failure(final ForgeIssuesRefused refused) {
        final @Nullable String words = refused.detail();
        final String message =
                "GitHub's board read was refused: "
                        + refused.reason().wire()
                        + (words == null ? "." : ": " + words);
        return switch (refused.reason()) {
            case RATE_LIMITED ->
                    new Failure.RateLimited(
                            refused.retryAfterSeconds() > 0
                                    ? Duration.ofSeconds(refused.retryAfterSeconds())
                                    : RATE_LIMIT_WAIT,
                            message);
            case CREDENTIAL_REFUSED, NO_ACCOUNT -> new Failure.CredentialRefused(message);
            case NO_SUCH_ISSUE, NO_SUCH_SCOPE ->
                    new Failure.NotFound(refused.reason().wire(), message);
            case UNREACHABLE, WRITE_OUTCOME_UNKNOWN -> new Failure.Unreachable(message);
            case CONFLICT, REFUSED -> new Failure.Internal(message);
        };
    }
}
