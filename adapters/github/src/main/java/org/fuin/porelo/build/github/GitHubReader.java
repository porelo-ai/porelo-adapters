package org.fuin.porelo.build.github;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.github.admin.GitHubAdmin;
import org.fuin.porelo.build.github.directory.GitHubDirectory;
import org.fuin.porelo.build.github.issues.BoardChanges;
import org.fuin.porelo.build.github.issues.GitHubIssues;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.review.GitHubPullRequests;
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.build.github.review.GitHubReviewReader;
import org.fuin.porelo.build.http.admin.AdminServing;
import org.fuin.porelo.build.http.admin.ForgeAdmin;
import org.fuin.porelo.build.http.directory.DirectoryServing;
import org.fuin.porelo.build.http.directory.ForgeDirectory;
import org.fuin.porelo.build.review.PullRequestCalls;
import org.fuin.porelo.build.review.PullRequestsServing;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.IssueComment;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.IssuesContract;
import org.fuin.porelo.issues.api.IssuesReader;
import org.fuin.porelo.issues.api.IssuesService;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.UnlistedPage;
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
        implements BuildReader, PullRequestsServing, DirectoryServing, AdminServing, IssuesReader {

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
                                    "installation",
                                    "revision"),
                            AdapterDescription.Service.of(
                                    ForgeContracts.ADMIN,
                                    List.of("token"),
                                    "deploy-keys",
                                    "repository-create"),
                            AdapterDescription.Service.of(
                                    IssuesContract.ISSUES,
                                    List.of("token"),
                                    "read",
                                    "create",
                                    "edit",
                                    "comment",
                                    "board",
                                    "labels",
                                    "label-edit",
                                    "account",
                                    "sign-in"))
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
                                                    "githubusercontent.com", "GitHub"))));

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

    private final BoardChanges changes;

    private final GitHubIssues issues;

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
        this(clients, clock, limits, new Pace(clock, limits));
    }

    private GitHubReader(
            final Function<LimitFactors, GitHubClients> clients,
            final Clock clock,
            final LimitFactors limits,
            final Pace pace) {
        this(clients, clock, limits, pace, BoardChanges.withFiles(pace));
    }

    /**
     * Keeps what the pace holds and the board's change tokens of the process across a change of
     * limits, the pace's waits following the new factors.
     */
    private GitHubReader(
            final Function<LimitFactors, GitHubClients> clients,
            final Clock clock,
            final LimitFactors limits,
            final Pace pace,
            final BoardChanges changes) {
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
        this.changes = changes;
        this.issues =
                new GitHubIssues(
                        new IssueCall.Maker(made::forWeb, made::projectsForWeb, call, clock),
                        pace,
                        changes);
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
        return new GitHubReader(clientsFor, clock, limits, pace.withLimits(limits), changes);
    }

    /**
     * Runs the reader as an executable.
     *
     * @param arguments As every reader takes them.
     */
    public static void main(final String[] arguments) {
        final GitHubReader reader =
                new GitHubReader(
                        GitHubClients::overNetwork, Clock.systemUTC(), LimitFactors.DEFAULT);
        BuildMain.run(reader, arguments, List.of(new IssuesService(reader)));
    }

    /** Returns a pull request's facts, as {@link GitHubReviewReader} reads them. */
    @Override
    public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
        return review.pullRequest(access, url);
    }

    /** Returns the account the lent token stands for, as {@link GitHubReviewReader} reads it. */
    @Override
    public ReviewAccount account(final ForgeAccess access) {
        return review.account(access);
    }

    /** Describes how the instance grants a token to a person's sign-in; asks GitHub nothing. */
    @Override
    public SignInGrant signIn(final String api, final @Nullable String clientId) {
        return review.signIn(api, clientId);
    }

    /** Returns the open pull request from a branch of upstream or of a fork, opening none. */
    @Override
    public @Nullable String pullRequestOf(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String from) {
        return review.pullRequestOf(access, upstream, branch, from);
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
        return review.open(access, upstream, branch, title, from, body);
    }

    /** Returns one page of a pull request's conversation. */
    @Override
    public ConversationPage comments(
            final ForgeAccess access, final String url, final @Nullable String cursor) {
        return review.comments(access, url, cursor);
    }

    /** Writes one released result, once. */
    @Override
    public String post(
            final ForgeAccess access,
            final String url,
            final String document,
            final boolean opens) {
        return review.post(access, url, document, opens);
    }

    /** Marks one thread of a pull request resolved. */
    @Override
    public void resolve(final ForgeAccess access, final String url, final String thread) {
        review.resolve(access, url, thread);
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

    /** Reads one issue with its own fields. */
    @Override
    public TrackerIssue issue(final ForgeAccess access, final String reference) {
        return issues.issue(access, reference);
    }

    /** Creates an issue and places it on its board. */
    @Override
    public TrackerIssue create(final ForgeAccess access, final String scope, final NewIssue issue) {
        return issues.create(access, scope, issue);
    }

    /** Edits an issue at the version read. */
    @Override
    public TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        return issues.edit(access, reference, changes, version);
    }

    /** Posts a comment to an issue, once. */
    @Override
    public IssueComment comment(
            final ForgeAccess access, final String reference, final String text) {
        return issues.comment(access, reference, text);
    }

    /** Returns one page of an issue's comments. */
    @Override
    public CommentPage issueComments(
            final ForgeAccess access, final String reference, final @Nullable String cursor) {
        return issues.issueComments(access, reference, cursor);
    }

    /** Returns one page of a project's board, or of a repository's issues not on it. */
    @Override
    public IssuePage board(
            final ForgeAccess access,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        return issues.board(access, scope, which, board, cursor, since);
    }

    /** Returns one page of several repositories' issues not on a board. */
    @Override
    public UnlistedPage unlisted(
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final java.util.Map<String, String> since,
            final @Nullable String cursor) {
        return issues.unlisted(access, board, scopes, since, cursor);
    }

    /** Returns named issues with their values on a project's board. */
    @Override
    public List<@Nullable TrackerIssue> boardIssues(
            final ForgeAccess access, final String scope, final List<String> references) {
        return issues.boardIssues(access, scope, references);
    }

    /** Writes a board's changes, each answered by its own outcome. */
    @Override
    public List<BoardOutcome> boardWrite(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        return issues.boardWrite(access, scope, changes);
    }

    /** Lists a repository's labels. */
    @Override
    public List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        return issues.labels(access, scope);
    }

    /** Adds a label a repository lacks. */
    @Override
    public boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        return issues.addLabel(access, scope, label);
    }

    /** Deletes a repository's label. */
    @Override
    public boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        return issues.deleteLabel(access, scope, name);
    }

    /** Updates a repository's label. */
    @Override
    public @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        return issues.updateLabel(access, scope, name, changes);
    }
}
