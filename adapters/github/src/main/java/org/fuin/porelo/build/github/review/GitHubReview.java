package org.fuin.porelo.build.github.review;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.review.ForkCheck;
import org.fuin.porelo.build.review.PullBody;
import org.fuin.porelo.build.review.ReviewPage;
import org.fuin.porelo.build.review.ReviewRefusal;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubThreads;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.CommitComparison;
import org.fuin.porelo.forge.github.model.MinimalRepository;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullsCreateRequest;
import org.jspecify.annotations.Nullable;

/**
 * One person's review of a pull request on GitHub: its facts, its conversation as profile 2 pages,
 * one released result written and one thread resolved. Every call names the instance by its web
 * address and the token lent for it, keeps neither, and reaches no verdict: nothing here approves,
 * requests changes or merges, and resolving is the only state of a thread it changes. Each call
 * ends within its own length, however many requests it takes.
 */
public final class GitHubReview {

    /** The most pages of an upstream's forks one open reads for the account's fork. */
    static final int FORK_PAGES = 5;

    /** Forks to a page, GitHub's most. */
    static final int FORKS_PER_PAGE = 100;

    /**
     * What opening answered.
     *
     * @param url The pull request's https URL on the web host.
     * @param opened Whether this call opened it, false for one already open.
     */
    public record Opened(String url, boolean opened) {}

    private final Function<String, GitHub> rest;

    private final GitHubCalls clients;

    /**
     * Constructor.
     *
     * @param rest Makes the REST client of an instance from its web root.
     * @param threads Makes the GraphQL client of an instance from its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    public GitHubReview(
            Function<String, GitHub> rest,
            Function<String, GitHubThreads> threads,
            Duration call,
            Clock clock) {
        this.rest = rest;
        this.clients = new GitHubCalls(rest, threads, call, clock);
    }

    private GitHubCalls.Call oneCall(String instance) {
        return clients.oneCall(instance);
    }

    /**
     * Describes how the instance grants a token to a person's sign-in; asks GitHub nothing.
     *
     * @param instance The instance's web address.
     * @param clientId The client id the person's settings name, or {@code null}.
     * @return The grant.
     */
    public SignInGrant signIn(String instance, @Nullable String clientId) {
        return GitHubSignIn.grant(instance, clientId, rest);
    }

    /**
     * Reads a pull request's facts.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param url The pull request's URL.
     * @return Its facts.
     */
    public PullRequestFacts.Facts pullRequest(String instance, String token, String url) {
        final GitHubCalls.Call call = oneCall(instance);
        final PullRequestFacts.Address address = address(call.web(), url);
        return reading(
                () -> {
                    final PullRequestFacts facts = new PullRequestFacts(call.rest());
                    PullRequestFacts.Facts read = facts.read(token, address);
                    if ("merged".equals(read.state())) {
                        read =
                                read.withMergeCommit(
                                        PullRequestFacts.mergeCommit(
                                                call.graphQl().get(), token, address));
                    }
                    return read.with(facts.account(token));
                },
                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
    }

    /**
     * Reads the account the token stands for.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @return Its account.
     */
    public PullRequestFacts.Account account(String instance, String token) {
        final GitHubCalls.Call call = oneCall(instance);
        try {
            return new PullRequestFacts(call.rest()).account(token);
        } catch (GitHubException ex) {
            if (showsNoAccount(ex)) {
                throw new ReviewFailure(
                        ReviewFailure.Kind.NO_ACCOUNT,
                        "GitHub took the lent token but shows no account for it",
                        null);
            }
            // The account read has nothing to miss: GitHub finding none says the token reaches
            // none.
            throw ReviewFailure.named(ex, false, ReviewFailure.Kind.CREDENTIAL_REFUSED);
        }
    }

    /**
     * Whether GitHub refused the account read with a 403 that is neither a rate limit nor a single
     * sign-on refusal: it took the token, which stands for no account, such as an app's
     * installation token.
     */
    private static boolean showsNoAccount(GitHubException refused) {
        return refused.status() == 403
                && refused.kind() == FailureKind.CREDENTIAL_REFUSED
                && !refused.singleSignOnRequired();
    }

    /**
     * Finds the open pull request from a branch into a repository, opening none.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param upstream The repository, in any form {@link #open} takes: its https address or an ssh
     *     address on the forge's web host.
     * @param branch The branch's name.
     * @param from The owner of the fork the branch lies in, or {@code null} for the repository's
     *     own branch.
     * @return The pull request's URL, or {@code null} when none is open.
     */
    public @Nullable String pullRequestOf(
            String instance, String token, String upstream, String branch, @Nullable String from) {
        final GitHubCalls.Call call = oneCall(instance);
        final PullRequestFacts.Address repository = upstream(call.web(), upstream);
        checkFrom(from);
        try {
            PullRequestFacts.checkBranch(branch);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("branch: " + ex.getMessage());
        }
        return reading(
                () ->
                        new PullRequestFacts(call.rest())
                                .openOf(
                                        token,
                                        repository,
                                        branch,
                                        from,
                                        PullRequestFacts.webHost(call.web())),
                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
    }

    /**
     * Opens the branch's pull request into the repository's default branch, or answers the one
     * already open from it, so a call cut off before its answer finds it open when asked again. It
     * is never sent twice: a create GitHub refused reads the open one again.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param upstream The repository: its web address, or an ssh address on the same host.
     * @param branch The branch to open from.
     * @param title The title, or {@code null} or blank for the subject of the branch's newest
     *     commit.
     * @param from The owner of the fork the branch lies in, or {@code null} for the repository's
     *     own branch.
     * @param body The description, or {@code null} for none; it is held to the text rules of a
     *     posted document and a mention in it is made a code span.
     * @return The pull request's URL and whether this call opened it.
     */
    public Opened open(
            String instance,
            String token,
            String upstream,
            String branch,
            @Nullable String title,
            @Nullable String from,
            @Nullable String body) {
        final GitHubCalls.Call call = oneCall(instance);
        final PullRequestFacts.Address repository = upstream(call.web(), upstream);
        checkFrom(from);
        try {
            PullRequestFacts.checkOpenBranch(branch);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("branch: " + ex.getMessage());
        }
        final String described = description(body);
        final String host = PullRequestFacts.webHost(call.web());
        final GitHub client = call.rest();
        final PullRequestFacts facts = new PullRequestFacts(client);
        final String into =
                reading(
                                () ->
                                        client.repository(
                                                token, repository.owner(), repository.repo()),
                                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST)
                        .defaultBranch();
        if (into.isEmpty()) {
            throw new IllegalStateException("GitHub names no default branch for the repository");
        }
        final String open =
                reading(
                        () -> facts.openOf(token, repository, branch, from, host),
                        ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
        if (open != null) {
            return new Opened(open, false);
        }
        final String named =
                title != null && !title.isBlank()
                        ? title
                        : subject(client, token, repository, from, branch);
        final PullRequest created;
        try {
            created =
                    client.createPull(
                            token,
                            repository.owner(),
                            repository.repo(),
                            new PullsCreateRequest(
                                    named,
                                    from == null ? branch : from + ":" + branch,
                                    null,
                                    into,
                                    described,
                                    null,
                                    null,
                                    null));
        } catch (GitHubException ex) {
            if (ex.kind() == FailureKind.REFUSED) {
                // GitHub refuses a second pull request from a branch: one may be open already.
                final String found =
                        reading(
                                () -> facts.openOf(token, repository, branch, from, host),
                                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
                if (found != null) {
                    return new Opened(found, false);
                }
            }
            throw unopened(ex);
        }
        final Integer number = created.number();
        if (number < 1) {
            // It may stand; asking again finds it open.
            throw new ReviewFailure(
                    ReviewFailure.Kind.UNREACHABLE,
                    "GitHub answered the create with no number",
                    null);
        }
        return new Opened(PullRequestFacts.webUrl(host, repository, number), true);
    }

    private static void checkFrom(@Nullable String from) {
        if (from == null) {
            return;
        }
        try {
            PullRequestFacts.checkOwner(from);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("from: " + ex.getMessage());
        }
    }

    /** The description as the forge receives it, or {@code null} for none. */
    private static @Nullable String description(@Nullable String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return PullBody.of(body);
        } catch (ReviewRefusal ex) {
            throw new InvalidArgument("body: " + ex.getMessage());
        }
    }

    /**
     * Why a create was not answered: a refused credential, a missing repository and a rate limit as
     * the reading side names them; anything else may have opened it, so the call is retryable and
     * the retry finds it open.
     */
    private static RuntimeException unopened(GitHubException failure) {
        return switch (failure.kind()) {
            case CREDENTIAL_REFUSED, NOT_FOUND, RATE_LIMITED -> {
                final ReviewFailure named =
                        ReviewFailure.of(failure, false, ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
                yield named == null
                        ? new IllegalStateException(ReviewFailure.unanswered(failure))
                        : named;
            }
            default ->
                    new ReviewFailure(
                            ReviewFailure.Kind.UNREACHABLE,
                            "GitHub did not open the pull request; asking again finds it open if"
                                    + " it did",
                            null);
        };
    }

    /**
     * The first line of the message of the branch's newest commit, or the branch's name when it has
     * none: the commit the branch names, read as the base of comparing the branch with itself.
     */
    private static String subject(
            GitHub client,
            String token,
            PullRequestFacts.Address repository,
            @Nullable String from,
            String branch) {
        final CommitComparison compared;
        try {
            compared =
                    from == null
                            ? client.compare(
                                    token, repository.owner(), repository.repo(), branch, branch)
                            : client.compare(
                                    token,
                                    from,
                                    forkOf(client, token, repository, from),
                                    branch,
                                    branch);
        } catch (GitHubException ex) {
            if (ex.kind() == FailureKind.NOT_FOUND || ex.kind() == FailureKind.REFUSED) {
                // No branch to open a pull request from, as the forge says now.
                throw new ReviewFailure(
                        ReviewFailure.Kind.UNREACHABLE, "GitHub names no such branch", null);
            }
            throw ReviewFailure.named(ex, false, ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
        }
        final String text = compared.baseCommit().commit().message().strip();
        final int end = text.indexOf('\n');
        final String first = (end < 0 ? text : text.substring(0, end)).strip();
        return first.isEmpty() ? branch : first;
    }

    /**
     * The name of the account's fork of the upstream, under whatever name it bears now: found among
     * the upstream's direct forks, so a repository that merely bears the upstream's name, or a fork
     * of a sibling fork, is never read.
     *
     * @throws ReviewFailure When the account holds no fork of the upstream, or the upstream lists
     *     more forks than one call reads.
     * @throws GitHubException When GitHub fails the listing.
     */
    private static String forkOf(
            GitHub client, String token, PullRequestFacts.Address repository, String from) {
        final String upstream = repository.owner() + "/" + repository.repo();
        for (int page = 1; page <= FORK_PAGES; page++) {
            final Page<MinimalRepository> forks =
                    client.forks(
                            token, repository.owner(), repository.repo(), page, FORKS_PER_PAGE);
            for (final MinimalRepository fork : forks.items()) {
                // The list holds the upstream's direct forks only, so the upstream is their parent.
                if (ForkCheck.isForkOf(fork.fullName(), fork.fork(), upstream, from, upstream)) {
                    final String full = Objects.requireNonNull(fork.fullName());
                    return full.substring(full.indexOf('/') + 1);
                }
            }
            if (!forks.more()) {
                throw new ReviewFailure(
                        ReviewFailure.Kind.UNREACHABLE, "GitHub names no such branch", null);
            }
        }
        throw new ReviewFailure(
                ReviewFailure.Kind.UNREACHABLE,
                "GitHub lists more forks of the upstream than one call reads",
                null);
    }

    /**
     * Reads one page of a pull request's conversation.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param url The pull request's URL.
     * @param cursor Where the page begins, {@code null} for the first.
     * @return The page and the next page's cursor.
     */
    public ReviewPage.Page comments(
            String instance, String token, String url, @Nullable String cursor) {
        final GitHubCalls.Call call = oneCall(instance);
        final PullRequestFacts.Address address = address(call.web(), url);
        final String host = PullRequestFacts.webHost(call.web());
        return reading(
                () -> {
                    final PullRequestFacts.Facts facts =
                            new PullRequestFacts(call.rest()).read(token, address);
                    final Conversation.Read read =
                            Conversation.read(
                                    host,
                                    new ConversationSource(call.rest(), call.graphQl().get())
                                            .read(
                                                    token,
                                                    address.owner(),
                                                    address.repo(),
                                                    address.number()));
                    final ReviewPage.Run run =
                            new ReviewPage.Run(
                                    facts.repository(), url, facts.head(), facts.mergeBase());
                    try {
                        return ReviewPage.page(
                                read.results(),
                                read.complete(),
                                cursor,
                                (taken, word) -> ReviewPage.document(run, taken, word));
                    } catch (IllegalArgumentException ex) {
                        throw new InvalidArgument("cursor: " + ex.getMessage());
                    }
                },
                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
    }

    /**
     * Writes a released submission's one result as exactly one comment or reply. It is never sent
     * twice: a write whose answer was lost answers {@code WriteOutcomeUnknown}.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param url The pull request's URL, which the submission must name.
     * @param submission The submission, already read and held to profile 2.
     * @return The thread written to, as a decimal string.
     */
    public String post(String instance, String token, String url, JsonNode submission) {
        final GitHubCalls.Call call = oneCall(instance);
        final PullRequestFacts.Address address = address(call.web(), url);
        final JsonNode run = submission.path("runs").path(0);
        if (!url.equals(run.path("properties").path("porelo/pullRequest").asText())) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NOT_IN_PROFILE,
                    "the submission names another pull request",
                    null,
                    "runs[0].properties.porelo/pullRequest");
        }
        // A resolve comes through resolve alone: posting the result and dropping the list would
        // leave the threads open without a word.
        if (run.path("properties").has("porelo/resolveThreads")) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NOT_IN_PROFILE,
                    "a post resolves no thread",
                    null,
                    "runs[0].properties.porelo/resolveThreads");
        }
        final JsonNode results = run.path("results");
        if (!results.isArray() || results.size() != 1) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NOT_IN_PROFILE,
                    "a post carries exactly one result",
                    null,
                    "runs[0].results");
        }
        if (results.get(0).path("properties").has("porelo/judgment")) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NOT_IN_PROFILE,
                    "a judgment never reaches a forge",
                    null,
                    "runs[0].results[0].properties.porelo/judgment");
        }
        final String commit =
                run.path("versionControlProvenance").path(0).path("revisionId").asText();
        final SubmissionWrite.Call write;
        try {
            write = SubmissionWrite.render(results.get(0), commit);
        } catch (ReviewRefusal ex) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NOT_IN_PROFILE,
                    ex.getMessage() + " at " + ex.path(),
                    ex,
                    "runs[0].results[0]." + ex.path());
        }
        try {
            return SubmissionWrite.send(
                    call.rest(), token, address.owner(), address.repo(), address.number(), write);
        } catch (GitHubException ex) {
            throw ReviewFailure.named(
                    ex,
                    true,
                    write.replyTo() == null
                            ? ReviewFailure.Kind.NO_SUCH_PULL_REQUEST
                            : ReviewFailure.Kind.NO_SUCH_THREAD);
        }
    }

    /**
     * Marks one thread of a pull request resolved, as the account the token stands for. A thread
     * GitHub already shows resolved is done without a write. It is the one state the adapter
     * changes: nothing here reopens a thread.
     *
     * @param instance The instance's web address.
     * @param token The token lent for this call.
     * @param url The pull request's URL.
     * @param thread The thread, named by its root comment's REST id as a decimal string.
     */
    public void resolve(String instance, String token, String url, String thread) {
        final GitHubCalls.Call call = oneCall(instance);
        final PullRequestFacts.Address address = address(call.web(), url);
        final long root = root(thread);
        final GitHubThreads graphQl = call.graphQl().get();
        final ConversationSource.Found found =
                reading(
                        () ->
                                new ConversationSource(call.rest(), graphQl)
                                        .thread(
                                                token,
                                                address.owner(),
                                                address.repo(),
                                                address.number(),
                                                root),
                        ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
        final GitHubGraphQl.ReviewThread open = found.thread();
        if (open == null) {
            if (found.complete()) {
                throw new ReviewFailure(
                        ReviewFailure.Kind.NO_SUCH_THREAD,
                        "the pull request holds no thread of that id",
                        null);
            }
            throw new IllegalStateException(
                    "the pull request's threads were not read to their end, and the thread is not"
                            + " among those read");
        }
        if (Boolean.TRUE.equals(open.isResolved())) {
            return;
        }
        final GitHubGraphQl.ResolveResponse answer;
        try {
            answer = graphQl.resolveReviewThread(token, open.id());
        } catch (GitHubException ex) {
            throw ReviewFailure.named(ex, true, ReviewFailure.Kind.NO_SUCH_THREAD);
        }
        final GitHubGraphQl.ThreadState now = state(answer);
        if (now == null) {
            // Sent, and answered without the thread: whether GitHub resolved it is unknown.
            throw new ReviewFailure(
                    ReviewFailure.Kind.WRITE_OUTCOME_UNKNOWN,
                    "GitHub answered the resolve without the thread's state",
                    null);
        }
        if (!open.id().equals(now.id()) || !Boolean.TRUE.equals(now.isResolved())) {
            throw new IllegalStateException(
                    "GitHub answered the resolve without showing the thread resolved");
        }
    }

    /** The thread's state a resolve answered, or {@code null} when it names none. */
    private static GitHubGraphQl.@Nullable ThreadState state(
            GitHubGraphQl.@Nullable ResolveResponse answer) {
        if (answer == null || answer.data() == null) {
            return null;
        }
        final GitHubGraphQl.ResolveData data = answer.data();
        if (data.resolveReviewThread() == null) {
            return null;
        }
        return data.resolveReviewThread().thread();
    }

    /** A thread's id as Porelo names it: its root comment's REST id, a positive decimal. */
    private static long root(String thread) {
        if (!thread.matches("[1-9][0-9]{0,18}")) {
            throw new InvalidArgument("thread: not a positive decimal id");
        }
        try {
            return Long.parseLong(thread);
        } catch (NumberFormatException ex) {
            throw new InvalidArgument("thread: not a positive decimal id");
        }
    }

    private static <T> T reading(Supplier<T> call, ReviewFailure.Kind missing) {
        try {
            return call.get();
        } catch (GitHubException ex) {
            throw ReviewFailure.named(ex, false, missing);
        } catch (ConversationSource.NoSuchPullRequest ex) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NO_SUCH_PULL_REQUEST, String.valueOf(ex.getMessage()), ex);
        }
    }

    private static PullRequestFacts.Address address(URI web, String url) {
        try {
            return PullRequestFacts.address(web, url);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("url: " + ex.getMessage());
        }
    }

    private static PullRequestFacts.Address upstream(URI web, String upstream) {
        try {
            return PullRequestFacts.upstream(web, upstream);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("upstream: " + ex.getMessage());
        }
    }

    /** A parameter the call cannot take; its words name the parameter, never a token. */
    public static final class InvalidArgument extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message Which parameter and why.
         */
        public InvalidArgument(String message) {
            super(message);
        }
    }
}
