package org.fuin.porelo.build.github.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Supplier;
import org.fuin.porelo.build.http.CallDeadline;
import org.fuin.porelo.build.http.Http;
import org.fuin.porelo.build.review.ReviewPage;
import org.fuin.porelo.build.review.ReviewRefusal;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullsCreateRequest;
import org.jspecify.annotations.Nullable;

/**
 * One person's review of a pull request on GitHub: its facts, its conversation as profile 2 pages,
 * one released result written and one thread resolved. Every call takes the REST base URL and the
 * token lent for it, keeps neither, and reaches no verdict: nothing here approves, requests changes
 * or merges, and resolving is the only state of a thread it changes. Each call ends within its own
 * length, however many requests it takes.
 */
public final class GitHubReview {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The most of a branch's answer read; GitHub's is a few kilobytes. */
    private static final int MOST_BRANCH_BYTES = 262144;

    /** The version of GitHub's REST API the client sends, which the branch read sends too. */
    private static final String API_VERSION = "2026-03-10";

    /**
     * What opening answered.
     *
     * @param url The pull request's https URL on the web host.
     * @param opened Whether this call opened it, false for one already open.
     */
    public record Opened(String url, boolean opened) {}

    private final Supplier<HttpClient> http;

    private final Duration requestTimeout;

    private final Duration callLength;

    private final Clock clock;

    /**
     * Constructor with the client's own request timeout and {@link Http#CALL} for a call.
     *
     * @param http Gives the client each call sends with: trusting the account's authorities,
     *     following no redirect.
     */
    public GitHubReview(Supplier<HttpClient> http) {
        this(http, GitHubClient.DEFAULT_REQUEST_TIMEOUT, Http.CALL, Clock.systemUTC());
    }

    /**
     * Constructor.
     *
     * @param http Gives the client each call sends with: trusting the account's authorities,
     *     following no redirect.
     * @param requestTimeout How long one request to GitHub may take.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    public GitHubReview(
            Supplier<HttpClient> http, Duration requestTimeout, Duration call, Clock clock) {
        this.http = http;
        this.requestTimeout = requestTimeout;
        this.callLength = call;
        this.clock = clock;
    }

    /**
     * Reads a pull request's facts.
     *
     * @param api The REST base URL.
     * @param token The token lent for this call.
     * @param url The pull request's URL.
     * @return Its facts.
     */
    public PullRequestFacts.Facts pullRequest(String api, String token, String url) {
        final HttpClient within = oneCall();
        final URI base = base(api);
        final PullRequestFacts.Address address = address(base, url);
        return reading(
                () -> {
                    final PullRequestFacts facts = new PullRequestFacts(rest(base, within));
                    PullRequestFacts.Facts read = facts.read(token, address);
                    if ("merged".equals(read.state())) {
                        read =
                                read.withMergeCommit(
                                        PullRequestFacts.mergeCommit(
                                                graphQl(base, within), token, address));
                    }
                    return read.with(facts.account(token));
                },
                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
    }

    /**
     * Reads the account the token stands for.
     *
     * @param api The REST base URL.
     * @param token The token lent for this call.
     * @return Its account.
     */
    public PullRequestFacts.Account account(String api, String token) {
        final HttpClient within = oneCall();
        final URI base = base(api);
        // GET /user has nothing to miss: a 404 there says the token reaches no account.
        return reading(
                () -> new PullRequestFacts(rest(base, within)).account(token),
                ReviewFailure.Kind.CREDENTIAL_REFUSED);
    }

    /**
     * Finds the open pull request from a branch into a repository, opening none.
     *
     * @param api The REST base URL.
     * @param token The token lent for this call.
     * @param upstream The repository, in any form {@link #open} takes: its https address or an ssh
     *     address on the forge's web host.
     * @param branch The branch's name.
     * @return The pull request's URL, or {@code null} when none is open.
     */
    public @Nullable String pullRequestOf(
            String api, String token, String upstream, String branch) {
        final HttpClient within = oneCall();
        final URI base = base(api);
        final PullRequestFacts.Address repository;
        try {
            repository = PullRequestFacts.upstream(base, upstream);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("upstream: " + ex.getMessage());
        }
        try {
            PullRequestFacts.checkBranch(branch);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("branch: " + ex.getMessage());
        }
        return reading(
                () ->
                        new PullRequestFacts(rest(base, within))
                                .openOf(token, repository, branch, PullRequestFacts.webHost(base)),
                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
    }

    /**
     * Opens the branch's pull request into the repository's default branch, or answers the one
     * already open from it, so a call cut off before its answer finds it open when asked again. It
     * is never sent twice: a create GitHub says it refused as a duplicate reads the open one again.
     *
     * @param api The REST base URL.
     * @param token The token lent for this call.
     * @param upstream The repository: its web address, or an ssh address on the same host.
     * @param branch The repository's own branch to open from.
     * @param title The title, or {@code null} or blank for the subject of the branch's newest
     *     commit.
     * @return The pull request's URL and whether this call opened it.
     */
    public Opened open(
            String api, String token, String upstream, String branch, @Nullable String title) {
        final HttpClient within = oneCall();
        final URI base = base(api);
        final PullRequestFacts.Address repository;
        try {
            repository = PullRequestFacts.upstream(base, upstream);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("upstream: " + ex.getMessage());
        }
        try {
            PullRequestFacts.checkOpenBranch(branch);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("branch: " + ex.getMessage());
        }
        final String host = PullRequestFacts.webHost(base);
        final GitHubClient rest = rest(base, within);
        final PullRequestFacts facts = new PullRequestFacts(rest);
        final String into =
                reading(
                                () -> rest.repository(token, repository.owner(), repository.repo()),
                                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST)
                        .defaultBranch();
        if (into == null || into.isEmpty()) {
            throw new IllegalStateException("GitHub names no default branch for the repository");
        }
        final String open =
                reading(
                        () -> facts.openOf(token, repository, branch, host),
                        ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
        if (open != null) {
            return new Opened(open, false);
        }
        final String named =
                title != null && !title.isBlank()
                        ? title
                        : subject(within, base, token, repository, branch);
        final PullRequest created;
        try {
            created =
                    rest.createPull(
                            token,
                            repository.owner(),
                            repository.repo(),
                            new PullsCreateRequest(
                                    named, branch, null, into, null, null, null, null));
        } catch (GitHubException ex) {
            if (alreadyExists(ex)) {
                final String found =
                        reading(
                                () -> facts.openOf(token, repository, branch, host),
                                ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
                if (found != null) {
                    return new Opened(found, false);
                }
            }
            throw unopened(ex);
        }
        final Integer number = created.number();
        if (number == null || number < 1) {
            // It may stand; asking again finds it open.
            throw new ReviewFailure(
                    ReviewFailure.Kind.UNREACHABLE,
                    "GitHub answered the create with no number",
                    null);
        }
        return new Opened(PullRequestFacts.webUrl(host, repository, number), true);
    }

    /**
     * Whether GitHub refused a create because a pull request from the branch is already open: a 422
     * whose error says so.
     */
    private static boolean alreadyExists(GitHubException failure) {
        return failure.status() == 422
                && (failure.forgeDetails().stream()
                                .anyMatch(
                                        detail -> detail.contains("A pull request already exists"))
                        || String.valueOf(failure.forgeMessage())
                                .contains("A pull request already exists"));
    }

    /**
     * Why a create was not answered: a refused credential, a missing repository and a rate limit as
     * the reading side names them; anything else may have opened it, so the call is retryable and
     * the retry finds it open.
     */
    private static RuntimeException unopened(GitHubException failure) {
        final RuntimeException named =
                ReviewFailure.of(failure, false, ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
        if (named instanceof ReviewFailure && failure.status() != 0) {
            return named;
        }
        return new ReviewFailure(
                ReviewFailure.Kind.UNREACHABLE,
                "GitHub did not answer the create: " + failure.getMessage(),
                failure);
    }

    /**
     * The first line of the message of the branch's newest commit, or the branch's name when it has
     * none. Read here because the client has no call for a branch; the request carries the token to
     * the API only and follows no redirect.
     */
    private String subject(
            HttpClient within,
            URI base,
            String token,
            PullRequestFacts.Address repository,
            String branch) {
        final HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create(
                                        base.toString().replaceAll("/+$", "")
                                                + "/repos/"
                                                + repository.owner()
                                                + "/"
                                                + repository.repo()
                                                + "/branches/"
                                                + branch))
                        .timeout(requestTimeout)
                        .header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", API_VERSION)
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build();
        final int status;
        final byte[] body;
        final boolean spent;
        try {
            final HttpResponse<InputStream> response =
                    within.send(request, HttpResponse.BodyHandlers.ofInputStream());
            status = response.statusCode();
            spent =
                    response.headers().firstValue("retry-after").isPresent()
                            || "0"
                                    .equals(
                                            response.headers()
                                                    .firstValue("x-ratelimit-remaining")
                                                    .orElse(""));
            try (InputStream in = response.body()) {
                body = in.readNBytes(MOST_BRANCH_BYTES + 1);
            }
        } catch (IOException ex) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.UNREACHABLE, "GitHub did not answer the branch read", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ReviewFailure(
                    ReviewFailure.Kind.UNREACHABLE, "the branch read was interrupted", ex);
        }
        final JsonNode answer;
        try {
            answer = body.length > MOST_BRANCH_BYTES ? null : JSON.readTree(body);
        } catch (IOException ex) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.UNREACHABLE, "GitHub's branch answer is no JSON", ex);
        }
        final String said = answer == null ? "" : answer.path("message").asText("");
        if (status == 401
                || status == 403
                        && (said.startsWith("Resource not accessible by")
                                || said.startsWith(
                                        "Resource protected by organization SAML enforcement"))) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.CREDENTIAL_REFUSED, "GitHub refused the token", null);
        }
        if (status == 429 || status == 403 && spent) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.RATE_LIMITED, "GitHub's rate limit is spent", null);
        }
        if (status == 404 || status == 422) {
            // No branch to open a pull request from, as the forge says now.
            throw new ReviewFailure(
                    ReviewFailure.Kind.UNREACHABLE, "GitHub names no such branch", null);
        }
        if (status / 100 != 2 || answer == null) {
            throw new IllegalStateException("GitHub answered " + status + " for the branch");
        }
        final String message = answer.path("commit").path("commit").path("message").asText("");
        final String text = message.strip();
        final int end = text.indexOf('\n');
        final String first = (end < 0 ? text : text.substring(0, end)).strip();
        return first.isEmpty() ? branch : first;
    }

    /**
     * Reads one page of a pull request's conversation.
     *
     * @param api The REST base URL.
     * @param token The token lent for this call.
     * @param url The pull request's URL.
     * @param cursor Where the page begins, {@code null} for the first.
     * @return The page and the next page's cursor.
     */
    public ReviewPage.Page comments(String api, String token, String url, @Nullable String cursor) {
        final HttpClient within = oneCall();
        final URI base = base(api);
        final PullRequestFacts.Address address = address(base, url);
        final String host = PullRequestFacts.webHost(base);
        return reading(
                () -> {
                    final GitHubClient rest = rest(base, within);
                    final PullRequestFacts.Facts facts =
                            new PullRequestFacts(rest).read(token, address);
                    final Conversation.Read read =
                            Conversation.read(
                                    host,
                                    new ConversationSource(rest, graphQl(base, within))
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
     * @param api The REST base URL.
     * @param token The token lent for this call.
     * @param url The pull request's URL, which the submission must name.
     * @param submission The submission, already read and held to profile 2.
     * @return The thread written to, as a decimal string.
     */
    public String post(String api, String token, String url, JsonNode submission) {
        final HttpClient within = oneCall();
        final URI base = base(api);
        final PullRequestFacts.Address address = address(base, url);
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
        final SubmissionWrite.Call call;
        try {
            call = SubmissionWrite.render(results.get(0), commit);
        } catch (ReviewRefusal ex) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NOT_IN_PROFILE,
                    ex.getMessage() + " at " + ex.path(),
                    ex,
                    "runs[0].results[0]." + ex.path());
        }
        try {
            return SubmissionWrite.send(
                    rest(base, within),
                    token,
                    address.owner(),
                    address.repo(),
                    address.number(),
                    call);
        } catch (GitHubException ex) {
            throw ReviewFailure.of(
                    ex,
                    true,
                    call.replyTo() == null
                            ? ReviewFailure.Kind.NO_SUCH_PULL_REQUEST
                            : ReviewFailure.Kind.NO_SUCH_THREAD);
        }
    }

    /**
     * Marks one thread of a pull request resolved, as the account the token stands for. A thread
     * GitHub already shows resolved is done without a write. It is the one state the adapter
     * changes: nothing here reopens a thread.
     *
     * @param api The REST base URL.
     * @param token The token lent for this call.
     * @param url The pull request's URL.
     * @param thread The thread, named by its root comment's REST id as a decimal string.
     */
    public void resolve(String api, String token, String url, String thread) {
        final HttpClient within = oneCall();
        final URI base = base(api);
        final PullRequestFacts.Address address = address(base, url);
        final long root = root(thread);
        final GitHubGraphQl graphQl = graphQl(base, within);
        final ConversationSource.Found found;
        try {
            found =
                    new ConversationSource(rest(base, within), graphQl)
                            .thread(token, address.owner(), address.repo(), address.number(), root);
        } catch (GitHubException ex) {
            throw ReviewFailure.ofGraphQl(ex, false, ReviewFailure.Kind.NO_SUCH_PULL_REQUEST);
        } catch (ConversationSource.NoSuchPullRequest ex) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NO_SUCH_PULL_REQUEST, String.valueOf(ex.getMessage()), ex);
        }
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
        final GitHubGraphQl.ThreadState now;
        try {
            now =
                    graphQl.resolveReviewThread(token, open.id())
                            .data()
                            .resolveReviewThread()
                            .thread();
        } catch (GitHubException ex) {
            throw ReviewFailure.ofGraphQl(ex, true, ReviewFailure.Kind.NO_SUCH_THREAD);
        }
        if (!open.id().equals(now.id()) || !Boolean.TRUE.equals(now.isResolved())) {
            throw new IllegalStateException(
                    "GitHub answered the resolve without showing the thread resolved");
        }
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
            throw ReviewFailure.of(ex, false, missing);
        } catch (ConversationSource.NoSuchPullRequest ex) {
            throw new ReviewFailure(
                    ReviewFailure.Kind.NO_SUCH_PULL_REQUEST, String.valueOf(ex.getMessage()), ex);
        }
    }

    /** The client for one call, which sends nothing once the call's length has passed. */
    private HttpClient oneCall() {
        return new CallDeadline(http.get(), clock, clock.instant().plus(callLength));
    }

    private GitHubClient rest(URI base, HttpClient within) {
        return new GitHubClient(
                base,
                URI.create("https://" + PullRequestFacts.webHost(base) + "/"),
                within,
                Strictness.LENIENT,
                requestTimeout,
                GitHubClient.DEFAULT_RATE_LIMIT_DELAY);
    }

    private GitHubGraphQl graphQl(URI base, HttpClient within) {
        return new GitHubGraphQl(
                graphQlBase(base),
                within,
                Strictness.LENIENT,
                requestTimeout,
                GitHubClient.DEFAULT_RATE_LIMIT_DELAY);
    }

    /**
     * The base the client puts {@code graphql} under: the REST base on github.com, {@code
     * https://<host>/api/} on an Enterprise Server, whose REST base is {@code /api/v3}.
     */
    static URI graphQlBase(URI base) {
        final String path = base.getRawPath() == null ? "" : base.getRawPath();
        return path.startsWith("/api/v3") ? base.resolve("/api/") : base;
    }

    private static URI base(String api) {
        try {
            final URI base = new URI(api);
            PullRequestFacts.webHost(base);
            return base;
        } catch (java.net.URISyntaxException | IllegalArgumentException ex) {
            throw new InvalidArgument("api: " + ex.getMessage());
        }
    }

    private static PullRequestFacts.Address address(URI base, String url) {
        try {
            return PullRequestFacts.address(base, url);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("url: " + ex.getMessage());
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
