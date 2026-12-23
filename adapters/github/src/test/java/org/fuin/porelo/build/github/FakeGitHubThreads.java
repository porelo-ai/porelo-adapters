package org.fuin.porelo.build.github;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubThreads;
import org.jspecify.annotations.Nullable;

/**
 * A hand-written fake of the forge client's GraphQL interface: it answers the threads a test
 * scripted, one page of them, and records each call asked of it with its token and arguments and
 * the deadline a call set. It knows no query, URL or JSON.
 */
public final class FakeGitHubThreads implements GitHubThreads {

    private final FakeGitHub.Guard guard;

    /**
     * Constructor.
     *
     * @param guard What every call must carry, shared with the scene's REST fake.
     */
    public FakeGitHubThreads(final FakeGitHub.Guard guard) {
        this.guard = guard;
    }

    /** Every call asked, in order. */
    public final List<FakeGitHub.Call> calls = new ArrayList<>();

    /** The deadlines set with {@link #within}, in order. */
    public final List<Instant> deadlines = new ArrayList<>();

    /** Failures to throw, by method. */
    public final Map<String, GitHubException> failing = new HashMap<>();

    /** The pull request's threads, all on one page; {@code null} for no such pull request. */
    public @Nullable List<GitHubGraphQl.ReviewThread> threads = new ArrayList<>();

    /** Further comment pages of a thread, by its id; a {@code null} page names no node. */
    public final Map<String, GitHubGraphQl.@Nullable CommentsNode> morePages = new HashMap<>();

    /**
     * Whether the threads come on two pages that both name every thread, as a page cursor that
     * moved may make GitHub answer.
     */
    public boolean repeated;

    /** What a resolve answers the thread's state to be; {@code null} answers no state at all. */
    public @Nullable Boolean resolvedState = Boolean.TRUE;

    /** The merge commit {@link #mergeCommit} answers. */
    public @Nullable String mergeCommit;

    /**
     * Returns the calls of one method.
     *
     * @param method The method's name.
     * @return Them, in order.
     */
    public List<FakeGitHub.Call> calls(final String method) {
        return calls.stream().filter(call -> call.method().equals(method)).toList();
    }

    private void asked(
            final String method,
            final String token,
            final String owner,
            final String repo,
            final @Nullable Object... arguments) {
        calls.add(
                new FakeGitHub.Call(
                        method, token, owner, repo, java.util.Arrays.asList(arguments)));
        if (method.equals("resolveReviewThread")) {
            FakedCase.wrote("resolveThread");
        }
        guard.check(token, owner, repo);
        final GitHubException failure = failing.get(method);
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public GitHubThreads within(final Instant deadline) {
        deadlines.add(deadline);
        return this;
    }

    /** The most bytes of a successful answer this client was given, in the order asked. */
    public final List<Integer> mostAnswerBytes = new ArrayList<>();

    @Override
    public GitHubThreads withMostAnswerBytes(final int most) {
        mostAnswerBytes.add(most);
        return this;
    }

    @Override
    public GitHubGraphQl.ThreadsResponse reviewThreads(
            final String token,
            final String owner,
            final String repo,
            final int number,
            final @Nullable String after) {
        asked("reviewThreads", token, owner, repo, number, after);
        final List<GitHubGraphQl.ReviewThread> all = threads;
        return new GitHubGraphQl.ThreadsResponse(
                new GitHubGraphQl.ThreadsData(
                        all == null
                                ? null
                                : new GitHubGraphQl.Repository(
                                        new GitHubGraphQl.PullRequest(
                                                new GitHubGraphQl.Threads(
                                                        List.copyOf(all),
                                                        new GitHubGraphQl.PageInfo(
                                                                repeated && after == null,
                                                                repeated && after == null
                                                                        ? "cGFnZTI="
                                                                        : null))))));
    }

    @Override
    public GitHubGraphQl.CommentsResponse threadComments(
            final String token, final String thread, final @Nullable String after) {
        asked("threadComments", token, "", "", thread, after);
        return new GitHubGraphQl.CommentsResponse(
                new GitHubGraphQl.CommentsData(morePages.get(thread)));
    }

    @Override
    public GitHubGraphQl.ResolveResponse resolveReviewThread(
            final String token, final String thread) {
        asked("resolveReviewThread", token, "", "", thread);
        final Boolean state = resolvedState;
        if (state == null) {
            // The client reads an answer without the thread's state as no answer at all.
            throw GitHubException.of(
                    org.fuin.porelo.forge.github.FailureKind.MALFORMED,
                    "the answer names no thread",
                    null);
        }
        return new GitHubGraphQl.ResolveResponse(
                new GitHubGraphQl.ResolveData(
                        new GitHubGraphQl.ThreadPayload(
                                new GitHubGraphQl.ThreadState(thread, state))));
    }

    @Override
    public GitHubGraphQl.UnresolveResponse unresolveReviewThread(
            final String token, final String thread) {
        throw new UnsupportedOperationException("the adapter reopens no thread");
    }

    @Override
    public String mergeCommit(
            final String token, final String owner, final String repo, final int number) {
        asked("mergeCommit", token, owner, repo, number);
        final String commit = mergeCommit;
        if (commit == null) {
            throw new UnsupportedOperationException("no merge commit scripted");
        }
        return commit;
    }

    /**
     * A thread as the client models it.
     *
     * @param id Its node id.
     * @param resolved Whether it is resolved.
     * @param path The file it is on.
     * @param side Its side, {@code LEFT} or {@code RIGHT}.
     * @param more Whether its comments go on past those given.
     * @param comments Its first page of comments.
     * @return The thread.
     */
    public static GitHubGraphQl.ReviewThread thread(
            final String id,
            final boolean resolved,
            final String path,
            final String side,
            final boolean more,
            final GitHubGraphQl.Comment... comments) {
        return new GitHubGraphQl.ReviewThread(
                id,
                resolved,
                false,
                path,
                null,
                side,
                null,
                null,
                new GitHubGraphQl.Comments(
                        List.of(comments),
                        new GitHubGraphQl.PageInfo(more, more ? "Y3Vyc29y" : null)));
    }

    /**
     * A thread's comment as the client models it.
     *
     * @param id Its REST id, or {@code null} when GitHub shows none.
     * @param body Its text.
     * @param state {@code SUBMITTED} or {@code PENDING}.
     * @return The comment.
     */
    public static GitHubGraphQl.Comment comment(
            final @Nullable Long id, final String body, final String state) {
        return new GitHubGraphQl.Comment(
                "PRRC_" + id, id, body, OffsetDateTime.parse("2026-10-30T09:14:02Z"), null, state);
    }
}
