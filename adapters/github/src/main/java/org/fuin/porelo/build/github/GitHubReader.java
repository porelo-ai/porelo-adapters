package org.fuin.porelo.build.github;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildAdapter;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.github.admin.GitHubAdmin;
import org.fuin.porelo.build.github.directory.GitHubDirectory;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.review.GitHubPullRequests;
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.build.github.review.GitHubReviewReader;
import org.fuin.porelo.build.github.tracker.Caches;
import org.fuin.porelo.build.github.tracker.GitHubIssueTracker;
import org.fuin.porelo.build.http.AdapterRecording;
import org.fuin.porelo.build.http.FailureLog;
import org.fuin.porelo.build.http.admin.AdminServing;
import org.fuin.porelo.build.http.admin.ForgeAdmin;
import org.fuin.porelo.build.http.directory.DirectoryServing;
import org.fuin.porelo.build.http.directory.ForgeDirectory;
import org.fuin.porelo.build.review.PullRequestCalls;
import org.fuin.porelo.build.review.PullRequestsServing;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.issues.api.IssuesService;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;

/**
 * Reads what GitHub Actions did with a commit: the verdict across every workflow run of it, and for
 * a failure the failing job's name and the end of its log. Every question goes to GitHub through
 * the forge client of {@code porelo-forge-clients}, which keeps the token from a log's blob host.
 */
public final class GitHubReader
        implements BuildReader, PullRequestsServing, DirectoryServing, AdminServing {

    /** What this adapter serves. */
    static final AdapterDescription DESCRIPTION =
            AdapterDescription.of(
                            "github",
                            // github.com named beside the any-host forms, so an address there is
                            // GitHub's alone and not tied with another adapter that covers any
                            // host.
                            List.of(
                                    "https://<host>/",
                                    "ssh://git@<host>/",
                                    "https://github.com/",
                                    "ssh://git@github.com/"),
                            AdapterDescription.Service.of(
                                    ForgeContracts.REVIEW,
                                    List.of("token"),
                                    "read",
                                    "open",
                                    "comment",
                                    "thread-open",
                                    "thread-resolve",
                                    "account",
                                    "sign-in",
                                    "list",
                                    "close",
                                    "fork"),
                            AdapterDescription.Service.of(
                                    ForgeContracts.BUILD,
                                    List.of("token"),
                                    "read-status",
                                    "read-log"),
                            // GitHub's client lists no organization's repositories:
                            // "repositories" is left out.
                            AdapterDescription.Service.of(
                                    ForgeContracts.DIRECTORY,
                                    List.of("token"),
                                    "profile",
                                    "keys",
                                    "membership",
                                    "reach",
                                    "reachable",
                                    "installation",
                                    "revision",
                                    "host-keys"),
                            AdapterDescription.Service.of(
                                    ForgeContracts.ADMIN,
                                    List.of("token"),
                                    "deploy-keys",
                                    "repository-create"),
                            AdapterDescription.Service.of(
                                    IssuesContract.CONTRACT,
                                    List.of("token"),
                                    "read",
                                    "unlisted",
                                    "comments",
                                    "labels",
                                    "execute",
                                    "attachments"))
                    .withFacts(
                            new ForgeFacts(
                                    List.of(".github/workflows/", ".github/actions/"),
                                    List.of(
                                            new ForgeFacts.ApiAlias(
                                                    "github.com", "api.github.com")),
                                    new ForgeFacts.RevocationHints(
                                            Map.of(
                                                    "Iv",
                                                    "on GitHub under Settings \u2192 Applications \u2192 Authorized GitHub Apps",
                                                    "Ov",
                                                    "on GitHub under Settings \u2192 Applications \u2192 Authorized OAuth Apps"),
                                            "on GitHub under Settings \u2192 Applications \u2192 Authorized GitHub Apps, or Authorized OAuth Apps"),
                                    "settings/keys",
                                    List.of(
                                            new ForgeFacts.KnownHost(
                                                    "githubusercontent.com", "GitHub")),
                                    "<login>.keys",
                                    "<owner>/<repository>/settings/keys",
                                    "refs/pull/<number>/head",
                                    "x-access-token",
                                    "GitHub"));

    /**
     * How long one call of Porelo's, all of its requests together, may take, before {@code
     * limits.services}; Porelo's own bound on a call lies above it, so this answer arrives first.
     */
    static final Duration CALL = Duration.ofSeconds(300);

    private final Function<LimitFactors, GitHubClients> clientsFor;

    private final Clock clock;

    private final GitHubBuilds builds;

    private final ReviewReader review;

    private final GitHubPullRequests pullRequests;

    private final GitHubDirectory directory;

    private final GitHubAdmin admin;

    private final Pace pace;

    private final FailureLog failures;

    private final IssueCall.Maker calls;

    /**
     * The process's caches of GitHub projects, one per project and credential, shared with every
     * reader made by a change of limits.
     */
    private final ProcessCaches caches;

    /** The process's caches, made on the first issues call so a build read never needs them. */
    private static final class ProcessCaches {

        private final Telemetry telemetry;

        private @Nullable Caches made;

        ProcessCaches(final Telemetry telemetry) {
            this.telemetry = telemetry;
        }

        synchronized Caches get() {
            Caches held = made;
            if (held == null) {
                held = Caches.fromEnvironment(telemetry);
                made = held;
            }
            return held;
        }
    }

    /**
     * Constructor.
     *
     * @param clients Makes the forge clients, their connect bound scaled by the factors given.
     * @param clock What time it is, for what a call has left.
     * @param limits The time factors, whose {@code services} scales each deadline.
     */
    public GitHubReader(
            final Function<LimitFactors, GitHubClients> clients,
            final Clock clock,
            final LimitFactors limits) {
        this(clients, clock, limits, Telemetry.off());
    }

    /**
     * Constructor.
     *
     * @param clients Makes the forge clients, their connect bound scaled by the factors given.
     * @param clock What time it is, for what a call has left.
     * @param limits The time factors, whose {@code services} scales each deadline.
     * @param telemetry What the issues service, its pace and its caches record with, and what a
     *     failed review call is logged with.
     */
    GitHubReader(
            final Function<LimitFactors, GitHubClients> clients,
            final Clock clock,
            final LimitFactors limits,
            final Telemetry telemetry) {
        this(clients, clock, limits, new Pace(clock, limits, Thread::sleep, telemetry));
    }

    private GitHubReader(
            final Function<LimitFactors, GitHubClients> clients,
            final Clock clock,
            final LimitFactors limits,
            final Pace pace) {
        this(clients, clock, limits, pace, new ProcessCaches(pace.telemetry()));
    }

    /**
     * Keeps what the pace holds and the project caches of the process across a change of limits,
     * the pace's waits following the new factors.
     */
    private GitHubReader(
            final Function<LimitFactors, GitHubClients> clients,
            final Clock clock,
            final LimitFactors limits,
            final Pace pace,
            final ProcessCaches caches) {
        this.clientsFor = clients;
        this.clock = clock;
        final Duration call = limits.services(CALL);
        final GitHubClients made = clients.apply(limits);
        this.builds = new GitHubBuilds(made, clock, call);
        this.review =
                new GitHubReviewReader(
                        new GitHubReview(made::forWeb, made::threadsForWeb, call, clock));
        this.pullRequests = new GitHubPullRequests(made::forWeb, call, clock);
        this.directory = new GitHubDirectory(made::forWeb, call, clock);
        this.admin = new GitHubAdmin(made::forWeb, call, clock);
        this.pace = pace;
        this.failures = new FailureLog(pace.telemetry());
        this.caches = caches;
        this.calls = new IssueCall.Maker(made::forWeb, made::projectsForWeb, call, clock);
    }

    /**
     * Returns the commands-and-views issues service, each call's board answered by a tracker on
     * this process's project caches and pace.
     *
     * @return The service.
     */
    public IssuesService issues() {
        return new IssuesService(
                (access, board) -> new GitHubIssueTracker(calls, pace, access, board, caches.get()),
                pace.lines(),
                pace.carried());
    }

    /**
     * Returns the forge-side pull request calls; a caller outside the dispatch skips the refusal
     * mapping.
     */
    @Override
    public PullRequestCalls pullRequestCalls() {
        return pullRequests;
    }

    /**
     * Returns the forge-side directory reads; a caller outside the dispatch skips the refusal
     * mapping.
     */
    @Override
    public ForgeDirectory forgeDirectory() {
        return directory;
    }

    /** Returns the log a failed directory, administration or review call is written to. */
    @Override
    public FailureLog failures() {
        return failures;
    }

    /**
     * Returns the forge-side administration calls; a caller outside the dispatch skips the refusal
     * mapping.
     */
    @Override
    public ForgeAdmin forgeAdmin() {
        return admin;
    }

    /** Returns this reader with the deadlines Porelo's limits line scales. */
    @Override
    public GitHubReader withLimits(final LimitFactors limits) {
        return new GitHubReader(clientsFor, clock, limits, pace.withLimits(limits), caches);
    }

    /**
     * Runs the reader as an executable.
     *
     * @param arguments As every reader takes them.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(
                AdapterRecording.of("porelo-adapter-github"),
                (telemetry, limits) -> {
                    final GitHubReader reader =
                            new GitHubReader(
                                    factors ->
                                            GitHubClients.overNetwork(
                                                    factors, telemetry.observer()),
                                    Clock.systemUTC(),
                                    limits,
                                    telemetry);
                    return new BuildAdapter(reader, List.of(reader.issues()));
                },
                arguments);
    }

    /** Returns a pull request's facts, as {@link GitHubReviewReader} reads them. */
    @Override
    public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
        return failures.answering(
                "PullRequest", access.token(), () -> review.pullRequest(access, url));
    }

    /** Returns the account the lent token stands for, as {@link GitHubReviewReader} reads it. */
    @Override
    public ReviewAccount account(final ForgeAccess access) {
        return failures.answering("Account", access.token(), () -> review.account(access));
    }

    /** Describes how the instance grants a token to a person's sign-in; asks GitHub nothing. */
    @Override
    public SignInGrant signIn(final String api, final @Nullable String clientId) {
        return failures.answering("SignIn", null, () -> review.signIn(api, clientId));
    }

    /** Returns the open pull request from a branch of upstream or of a fork, opening none. */
    @Override
    public @Nullable FoundPullRequest pullRequestOf(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String from) {
        return failures.answering(
                "PullRequestOf",
                access.token(),
                () -> review.pullRequestOf(access, upstream, branch, from));
    }

    /** Opens the branch's pull request into the default branch, or returns the open one. */
    @Override
    public org.fuin.porelo.build.api.PullRequest open(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String title,
            final @Nullable String from,
            final @Nullable String body) {
        return failures.answering(
                "OpenPullRequest",
                access.token(),
                () -> review.open(access, upstream, branch, title, from, body));
    }

    /** Returns one page of a pull request's conversation. */
    @Override
    public ConversationPage comments(
            final ForgeAccess access, final String url, final @Nullable String cursor) {
        return failures.answering(
                "Comments", access.token(), () -> review.comments(access, url, cursor));
    }

    /** Writes one released result, once. */
    @Override
    public String post(
            final ForgeAccess access,
            final String url,
            final String document,
            final boolean opens) {
        return failures.answering(
                "Post", access.token(), () -> review.post(access, url, document, opens));
    }

    /** Marks one thread of a pull request resolved. */
    @Override
    public void resolve(final ForgeAccess access, final String url, final String thread) {
        failures.answering(
                "Resolve",
                access.token(),
                () -> {
                    review.resolve(access, url, thread);
                    return thread;
                });
    }

    /** Returns one page of a repository's pull requests. */
    @Override
    public PullRequestPage pullRequests(
            final ForgeAccess access,
            final String upstream,
            final ReviewFacts.State state,
            final @Nullable String author,
            final @Nullable String cursor) {
        return failures.answering(
                "PullRequests",
                access.token(),
                () ->
                        PullRequestsServing.super.pullRequests(
                                access, upstream, state, author, cursor));
    }

    /** Closes a pull request, with a comment when one is given. */
    @Override
    public void close(final ForgeAccess access, final String url, final @Nullable String comment) {
        failures.answering(
                "Close",
                access.token(),
                () -> {
                    PullRequestsServing.super.close(access, url, comment);
                    return url;
                });
    }

    /** Forks a repository into the account the token stands for, or answers its fork. */
    @Override
    public ForkedRepository fork(final ForgeAccess access, final String upstream) {
        return failures.answering(
                "Fork", access.token(), () -> PullRequestsServing.super.fork(access, upstream));
    }

    /** Returns what this adapter serves. */
    @Override
    public AdapterDescription describe() {
        return DESCRIPTION;
    }

    /** Returns the head commit of the named branch, or an empty string when absent. */
    @Override
    public String head(final Target target, final String branch) {
        return builds.head(target, branch);
    }

    /** Reads the commit's aggregate verdict, bounded run and job lists, and requested log tails. */
    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        return builds.build(target, commit, logs);
    }
}
