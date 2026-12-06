package org.fuin.porelo.build.github.review;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.review.CloseComment;
import org.fuin.porelo.build.review.ProfileResult;
import org.fuin.porelo.build.review.PullListing;
import org.fuin.porelo.build.review.PullRequestCalls;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.build.review.PullRow;
import org.fuin.porelo.build.review.PullState;
import org.fuin.porelo.build.review.ReviewRefusal;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullRequestSimple;
import org.jspecify.annotations.Nullable;

/**
 * Lists a repository's pull requests, closes one without merging it and forks a repository, on
 * GitHub. Every call names the instance by its web address and the token lent for it, keeps
 * neither, and ends within its own length. Nothing here merges or approves.
 */
public final class GitHubPullRequests implements PullRequestCalls {

    /** Waits between two reads of a fork's contents. */
    @FunctionalInterface
    public interface Pause {
        /**
         * Waits.
         *
         * @param time How long.
         * @throws InterruptedException When the wait is cut short.
         */
        void sleep(Duration time) throws InterruptedException;
    }

    private final GitHubCalls calls;

    private final GitHubFork fork;

    /**
     * Constructor.
     *
     * @param rest Makes the REST client of an instance from its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    public GitHubPullRequests(Function<String, GitHub> rest, Duration call, Clock clock) {
        this(rest, call, clock, time -> Thread.sleep(time));
    }

    /**
     * Constructor.
     *
     * @param rest Makes the REST client of an instance from its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     * @param pause How the call waits for a fork's contents.
     */
    public GitHubPullRequests(
            Function<String, GitHub> rest, Duration call, Clock clock, Pause pause) {
        this.calls = new GitHubCalls(rest, call, clock);
        this.fork = new GitHubFork(clock, pause);
    }

    /**
     * Lists one page of a repository's pull requests in one state, newest created first.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param upstream The repository: its https address or an ssh address on the forge's host.
     * @param state The state to list.
     * @param author Only this author's, compared as GitHub compares logins, or {@code null}.
     * @param cursor Where the page begins, {@code null} for the first.
     * @return The rows and the next cursor.
     */
    @Override
    public PullListing list(
            String instance,
            String token,
            String upstream,
            PullState state,
            @Nullable String author,
            @Nullable String cursor) {
        final GitHubCalls.Call call = calls.oneCall(instance);
        final PullRequestFacts.Address repository = upstream(call, upstream);
        final String host = PullRequestFacts.webHost(call.web());
        if (author != null && !ProfileResult.isName(author)) {
            throw new GitHubReview.InvalidArgument("author: not a login");
        }
        final int first;
        try {
            first = PullListing.firstPage(cursor);
        } catch (IllegalArgumentException ex) {
            throw new GitHubReview.InvalidArgument("cursor: not one this adapter gave");
        }
        try {
            return PullListing.list(
                    first,
                    page -> {
                        final Page<PullRequestSimple> read =
                                pulls(call.rest(), token, repository, state, page);
                        return new PullListing.Fetched(
                                rows(read.items(), host, repository, state, author), read.more());
                    });
        } catch (GitHubException ex) {
            throw failure(ex, false, PullRequestsFailure.Kind.NO_SUCH_REPOSITORY);
        }
    }

    /**
     * The one place that reads a page of a repository's pull requests of a state, in the order
     * GitHub lists them by default, recorded as newest created first.
     */
    private static Page<PullRequestSimple> pulls(
            GitHub client,
            String token,
            PullRequestFacts.Address repository,
            PullState state,
            int page) {
        return client.pulls(
                token,
                repository.owner(),
                repository.repo(),
                state.forgeList(),
                page,
                PullListing.PER_PAGE);
    }

    private static List<PullRow> rows(
            List<PullRequestSimple> items,
            String host,
            PullRequestFacts.Address repository,
            PullState wanted,
            @Nullable String author) {
        final List<PullRow> rows = new ArrayList<>();
        for (final PullRequestSimple pull : items) {
            final PullState state =
                    PullState.of("open".equals(pull.state()), pull.mergedAt() != null);
            final String login = pull.user() == null ? null : pull.user().login();
            if (!PullListing.fits(wanted, state, author, login)) {
                continue;
            }
            final Integer number = pull.number();
            if (number == null
                    || number < 1
                    || pull.head() == null
                    || pull.head().sha() == null
                    || pull.head().sha().isEmpty()) {
                throw new IllegalStateException(
                        "GitHub answered a pull request that names no head");
            }
            rows.add(
                    new PullRow(
                            PullRequestFacts.webUrl(host, repository, number),
                            number,
                            pull.title() == null ? "" : pull.title(),
                            pull.head().sha(),
                            state,
                            PullRequestFacts.opening(
                                    pull.user(),
                                    pull.head().ref(),
                                    pull.head().repo(),
                                    pull.base() == null ? null : pull.base().ref(),
                                    pull.createdAt())));
        }
        return rows;
    }

    /**
     * Closes a pull request without merging it. One already closed or merged is done. It is never
     * sent twice: a close whose answer was lost answers {@code WriteOutcomeUnknown}.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param url The pull request's URL.
     * @param comment What to say on it before it is closed, or {@code null} for nothing; one the
     *     account already said is not said again.
     */
    @Override
    public void close(String instance, String token, String url, @Nullable String comment) {
        final String said = said(comment);
        final GitHubCalls.Call call = calls.oneCall(instance);
        final PullRequestFacts.Address address;
        try {
            address = PullRequestFacts.address(call.web(), url);
        } catch (IllegalArgumentException ex) {
            throw new GitHubReview.InvalidArgument("url: " + ex.getMessage());
        }
        final GitHub client = call.rest();
        try {
            if (!open(client.pull(token, address.owner(), address.repo(), address.number()))) {
                return;
            }
        } catch (GitHubException ex) {
            throw failure(ex, false, PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST);
        }
        if (said != null) {
            GitHubCloseComment.post(client, token, address, said);
        }
        final PullRequest closed;
        try {
            closed = client.closePull(token, address.owner(), address.repo(), address.number());
        } catch (GitHubException ex) {
            if (ex.kind() == FailureKind.REFUSED && settled(client, token, address)) {
                return;
            }
            throw failure(ex, true, PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST);
        }
        if (open(closed)) {
            throw new PullRequestsFailure(
                    PullRequestsFailure.Kind.FAILED,
                    "GitHub answered the close with the pull request open");
        }
    }

    /** The comment as GitHub receives it; none when blank. */
    private static @Nullable String said(@Nullable String comment) {
        try {
            return CloseComment.body(comment);
        } catch (ReviewRefusal ex) {
            throw new GitHubReview.InvalidArgument("comment: " + ex.getMessage());
        }
    }

    /** Whether the pull request shows closed now, after a close GitHub refused. */
    private static boolean settled(GitHub client, String token, PullRequestFacts.Address at) {
        try {
            return !open(client.pull(token, at.owner(), at.repo(), at.number()));
        } catch (GitHubException ex) {
            return false;
        }
    }

    private static boolean open(PullRequest pull) {
        return pull.state() == PullRequest.StateEnum.OPEN;
    }

    /**
     * Forks the repository into the account the token stands for, or answers the fork already
     * there. GitHub documents that a fork's contents may not be there when it answers, so the call
     * waits, within its length, until the fork's default branch reads.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param upstream The repository: its https address or an ssh address on the forge's host.
     * @return The fork's https address and whether this call made it.
     */
    @Override
    public ForkedRepository fork(String instance, String token, String upstream) {
        final GitHubCalls.Call call = calls.oneCall(instance);
        final PullRequestFacts.Address source = upstream(call, upstream);
        try {
            return fork.fork(call, token, source);
        } catch (GitHubException ex) {
            // The fork write itself is mapped in GitHubFork, where a lost answer is unknown.
            throw failure(ex, false, PullRequestsFailure.Kind.NO_SUCH_REPOSITORY);
        }
    }

    private static PullRequestFacts.Address upstream(GitHubCalls.Call call, String upstream) {
        try {
            return PullRequestFacts.upstream(call.web(), upstream);
        } catch (IllegalArgumentException ex) {
            throw new GitHubReview.InvalidArgument("upstream: " + ex.getMessage());
        }
    }

    /**
     * GitHub's failure as the contract names it, judged by its kind alone; no word of GitHub's,
     * which may carry the token, is passed on.
     */
    private static PullRequestsFailure failure(
            GitHubException ex, boolean write, PullRequestsFailure.Kind missing) {
        return PullRequestsFailure.of("GitHub", ex.kind().name(), ex.delay(), write, missing);
    }
}
