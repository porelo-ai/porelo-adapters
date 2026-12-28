package org.fuin.porelo.build.forgejo.review;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.review.CloseComment;
import org.fuin.porelo.build.review.ForkCheck;
import org.fuin.porelo.build.review.ProfileResult;
import org.fuin.porelo.build.review.PullListing;
import org.fuin.porelo.build.review.PullOpenings;
import org.fuin.porelo.build.review.PullRequestCalls;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.build.review.PullRow;
import org.fuin.porelo.build.review.PullState;
import org.fuin.porelo.build.review.ReviewRefusal;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.Page;
import org.fuin.porelo.forge.forgejo.model.CreateForkOption;
import org.fuin.porelo.forge.forgejo.model.PRBranchInfo;
import org.fuin.porelo.forge.forgejo.model.PullRequest;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.fuin.porelo.forge.forgejo.model.User;
import org.jspecify.annotations.Nullable;

/**
 * Lists a repository's pull requests, closes one without merging it and forks a repository, on
 * Forgejo. Every call names the instance by its web address and the token lent for it, keeps
 * neither, and ends within its own length. Nothing here merges or approves.
 */
public final class ForgejoPullRequests implements PullRequestCalls {

    /**
     * Forgejo's sort for newest created first; asked for by name so the order never rests on the
     * instance's default, though Forgejo 17's default was measured to be the same.
     */
    static final String NEWEST = "newest";

    private final ForgejoCalls calls;

    /**
     * Constructor.
     *
     * @param instances Gives the Forgejo client of an instance by its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    public ForgejoPullRequests(Function<String, Forgejo> instances, Duration call, Clock clock) {
        this.calls = new ForgejoCalls(instances, call, clock);
    }

    /**
     * Lists one page of a repository's pull requests in one state, newest created first.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param upstream The repository: its web address or an ssh address on the instance's host.
     * @param state The state to list.
     * @param author Only this author's, compared as Forgejo compares logins, or {@code null}.
     * @param cursor Where the page begins, {@code null} for the first.
     * @return The rows and the next cursor.
     */
    @Override
    public PullListing list(
            String api,
            String token,
            String upstream,
            PullState state,
            @Nullable String author,
            @Nullable String cursor) {
        final Forgejo instance = calls.instance(api);
        final ForgejoReviewReader.Address at =
                ForgejoReviewReader.Address.upstream(instance.webRoot(), upstream);
        if (author != null && !ProfileResult.isName(author)) {
            throw new ForgejoReviewReader.InvalidArgument("author");
        }
        final int first;
        try {
            first = PullListing.firstPage(cursor);
        } catch (IllegalArgumentException ex) {
            throw new ForgejoReviewReader.InvalidArgument("cursor");
        }
        final Forgejo client = calls.within(instance);
        try {
            return PullListing.list(
                    first,
                    page -> {
                        final Page<PullRequest> read =
                                client.pulls(
                                        token,
                                        at.owner(),
                                        at.repo(),
                                        state.forgeList(),
                                        NEWEST,
                                        page,
                                        PullListing.PER_PAGE);
                        return new PullListing.Fetched(
                                rows(read.items(), at, state, author), read.more());
                    });
        } catch (ForgejoException ex) {
            throw failure(ex, false, PullRequestsFailure.Kind.NO_SUCH_REPOSITORY);
        }
    }

    private static List<PullRow> rows(
            List<PullRequest> items,
            ForgejoReviewReader.Address at,
            PullState wanted,
            @Nullable String author) {
        final List<PullRow> rows = new ArrayList<>();
        for (final PullRequest pull : items) {
            final PullState state = state(pull);
            final User user = pull.user();
            if (!PullListing.fits(wanted, state, author, user == null ? null : user.login())) {
                continue;
            }
            final Long number = pull.number();
            final String head = pull.head() == null ? null : pull.head().sha();
            if (number == null || number < 1 || head == null || head.isEmpty()) {
                throw new IllegalStateException(
                        "Forgejo answered a pull request that names no head");
            }
            rows.add(
                    new PullRow(
                            at.pull(number),
                            number,
                            nonNull(pull.title()),
                            head,
                            state,
                            opening(pull)));
        }
        return rows;
    }

    /**
     * What Forgejo says of where a pull request comes from and when; what it leaves out is not
     * said.
     */
    static PullRequestOpening opening(PullRequest pull) {
        final User user = pull.user();
        final PRBranchInfo head = pull.head();
        final PRBranchInfo base = pull.base();
        final Repository source = head == null ? null : head.repo();
        final User owner = source == null ? null : source.owner();
        return PullOpenings.of(
                user == null ? null : user.login(),
                user == null ? null : user.id(),
                head == null ? null : head.label(),
                owner == null ? null : owner.login(),
                base == null ? null : base.ref(),
                pull.createdAt());
    }

    private static String nonNull(@Nullable String text) {
        return text == null ? "" : text;
    }

    private static PullState state(PullRequest pull) {
        return PullState.of(
                "open".equals(pull.state()),
                Boolean.TRUE.equals(pull.merged()) || pull.mergedAt() != null);
    }

    /**
     * Closes a pull request without merging it. One already closed or merged is done. It is never
     * sent twice: a close whose answer was lost answers {@code WriteOutcomeUnknown}.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param url The pull request's URL.
     * @param comment What to say on it before it is closed, or {@code null} for nothing; one the
     *     account already said is not said again.
     */
    @Override
    public void close(String api, String token, String url, @Nullable String comment) {
        final String said = said(comment);
        final Forgejo instance = calls.instance(api);
        final ForgejoReviewReader.Address at =
                ForgejoReviewReader.Address.pullRequest(instance.webRoot(), url);
        final Forgejo client = calls.within(instance);
        try {
            if (state(client.pull(token, at.owner(), at.repo(), at.number())) != PullState.OPEN) {
                return;
            }
        } catch (ForgejoException ex) {
            throw failure(ex, false, PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST);
        }
        if (said != null) {
            ForgejoCloseComment.post(client, token, at, said);
        }
        final PullRequest closed;
        try {
            closed = client.closePull(token, at.owner(), at.repo(), at.number());
        } catch (ForgejoException ex) {
            if (ex.kind() == FailureKind.REFUSED && settled(client, token, at)) {
                return;
            }
            throw failure(ex, true, PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST);
        }
        if (state(closed) == PullState.OPEN) {
            throw new PullRequestsFailure(
                    PullRequestsFailure.Kind.FAILED,
                    "Forgejo answered the close with the pull request open");
        }
    }

    /** The comment as Forgejo receives it; none when blank. */
    private static @Nullable String said(@Nullable String comment) {
        try {
            return CloseComment.body(comment);
        } catch (ReviewRefusal ex) {
            throw new ForgejoReviewReader.InvalidArgument(
                    "comment", String.valueOf(ex.getMessage()));
        }
    }

    /** Whether the pull request shows closed now, after a close Forgejo refused. */
    private static boolean settled(Forgejo client, String token, ForgejoReviewReader.Address at) {
        try {
            return state(client.pull(token, at.owner(), at.repo(), at.number())) != PullState.OPEN;
        } catch (ForgejoException ex) {
            return false;
        }
    }

    /**
     * Forks the repository into the account the token stands for, or answers the fork already
     * there.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param upstream The repository: its web address or an ssh address on the instance's host.
     * @return The fork's web address and whether this call made it.
     */
    @Override
    public ForkedRepository fork(String api, String token, String upstream) {
        final Forgejo instance = calls.instance(api);
        final ForgejoReviewReader.Address at =
                ForgejoReviewReader.Address.upstream(instance.webRoot(), upstream);
        final Forgejo client = calls.within(instance);
        try {
            final String login = login(client, token);
            if (login.equalsIgnoreCase(at.owner())) {
                throw new PullRequestsFailure(
                        PullRequestsFailure.Kind.FAILED, "the repository is the account's own");
            }
            final String source = at.owner() + "/" + at.repo();
            final Repository there = existing(client, token, login, at, source);
            final Repository fork = there != null ? there : made(client, token, at);
            final String full = fork.fullName();
            if (!isForkOf(fork, login, source) || full == null) {
                throw new PullRequestsFailure(
                        PullRequestsFailure.Kind.FAILED,
                        "Forgejo answered the fork with a repository that is not the account's"
                                + " fork");
            }
            // A fork made now carries the upstream's name; another name is an older, renamed one.
            return new ForkedRepository(
                    at.web() + full, there == null && ForkCheck.sameName(full, at.repo()));
        } catch (ForgejoException ex) {
            // The fork write itself is mapped in made(), where a lost answer is unknown.
            throw failure(ex, false, PullRequestsFailure.Kind.NO_SUCH_REPOSITORY);
        }
    }

    /** Asks Forgejo to fork; an answer lost on this write leaves its outcome unknown. */
    private static Repository made(Forgejo client, String token, ForgejoReviewReader.Address at) {
        try {
            return client.fork(token, at.owner(), at.repo(), new CreateForkOption(null, null));
        } catch (ForgejoException ex) {
            throw PullRequestsFailure.of(
                    "Forgejo",
                    ex.kind().name(),
                    ex.delay(),
                    true,
                    PullRequestsFailure.Kind.NO_SUCH_REPOSITORY,
                    ex);
        }
    }

    /** The login of the account the token stands for; an account Forgejo does not show is none. */
    static String login(Forgejo client, String token) {
        final User account;
        try {
            account = client.user(token);
        } catch (ForgejoException ex) {
            if (ex.kind() == FailureKind.NOT_FOUND) {
                throw new PullRequestsFailure(
                        PullRequestsFailure.Kind.CREDENTIAL_REFUSED,
                        "Forgejo shows no account for the token",
                        ex);
            }
            throw ex;
        }
        final String login = account == null ? null : account.login();
        if (login == null || login.isEmpty()) {
            throw new IllegalStateException("Forgejo answered an account with no login");
        }
        return login;
    }

    /** Whether the repository is the fork of the source the account {@code login} holds. */
    static boolean isForkOf(Repository repository, String login, String source) {
        final Repository parent = repository.parent();
        return ForkCheck.isForkOf(
                repository.fullName(),
                repository.fork(),
                parent == null ? null : parent.fullName(),
                login,
                source);
    }

    /**
     * The account's fork of the upstream under whatever name it bears now, found among the
     * upstream's forks; else none, once no repository of the upstream's name stands in the way of a
     * new fork.
     */
    private static @Nullable Repository existing(
            Forgejo client,
            String token,
            String login,
            ForgejoReviewReader.Address at,
            String source) {
        final Repository listed;
        try {
            listed = ForgejoForks.of(client, token, at.owner(), at.repo(), login);
        } catch (ForgejoForks.TooMany ex) {
            throw new PullRequestsFailure(
                    PullRequestsFailure.Kind.FAILED, ForgejoForks.TooMany.MESSAGE);
        }
        if (listed != null) {
            return listed;
        }
        final Repository found;
        try {
            found = client.repository(token, login, at.repo());
        } catch (ForgejoException ex) {
            if (ex.kind() == FailureKind.NOT_FOUND) {
                return null;
            }
            throw ex;
        }
        if (!isForkOf(found, login, source)) {
            throw new PullRequestsFailure(
                    PullRequestsFailure.Kind.FAILED,
                    "the account holds a repository of that name that is no fork of it");
        }
        return found;
    }

    /**
     * Forgejo's failure as the contract names it, judged by its kind alone; Forgejo's words stay in
     * its cause, for the log.
     */
    private static PullRequestsFailure failure(
            ForgejoException ex, boolean write, PullRequestsFailure.Kind missing) {
        return PullRequestsFailure.of("Forgejo", ex.kind().name(), ex.delay(), write, missing, ex);
    }
}
