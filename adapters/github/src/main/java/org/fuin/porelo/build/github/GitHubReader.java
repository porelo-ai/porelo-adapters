package org.fuin.porelo.build.github;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.BuildRefused;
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
import org.fuin.porelo.build.github.review.GitHubPullRequests;
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.build.github.review.GitHubReviewReader;
import org.fuin.porelo.build.http.BuildFields;
import org.fuin.porelo.build.http.FailedTests;
import org.fuin.porelo.build.http.admin.AdminServing;
import org.fuin.porelo.build.http.admin.ForgeAdmin;
import org.fuin.porelo.build.http.directory.DirectoryServing;
import org.fuin.porelo.build.http.directory.ForgeDirectory;
import org.fuin.porelo.build.review.PullRequestCalls;
import org.fuin.porelo.build.review.PullRequestsServing;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.JobLog;
import org.fuin.porelo.forge.github.Listing;
import org.fuin.porelo.forge.github.model.GitRef;
import org.fuin.porelo.forge.github.model.Job;
import org.fuin.porelo.forge.github.model.WorkflowRun;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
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
                    // github.com named beside the any-host forms, so an address there is GitHub's
                    // alone and not tied with another adapter that covers any host.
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
                            ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"),
                    // GitHub's client lists no organization's repositories: "repositories" is left
                    // out.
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
                            "repository-create"));

    /** github.com's web address, the forge a build call that names no API address reads. */
    static final String GITHUB_COM = "https://github.com/";

    /**
     * How long one call of Porelo's, all of its requests together, may take, before {@code
     * limits.services}; Porelo's own bound on a call lies above it, so this answer arrives first.
     */
    static final Duration CALL = Duration.ofSeconds(300);

    /** The most runs of a commit, and jobs of a run, read: GitHub lists at most 1000 runs. */
    static final int MOST_LISTED = 1000;

    // A status outside these is unknown, never running: running would keep a caller waiting.
    private static final List<String> OUTSTANDING =
            List.of("in_progress", "queued", "requested", "waiting", "pending");

    /**
     * {@code git@host:owner/name(.git)}, {@code ssh://git@host/owner/name(.git)}, {@code
     * https://host/owner/name(.git)}.
     */
    private static final Pattern UPSTREAM =
            Pattern.compile(
                    "^(?:[a-z+]+://)?(?:[^@/]+@)?[^:/]+[:/](?:\\d+/)?([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?$");

    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]+");

    /** What GitHub calls a run that failed. */
    private static final List<String> FAILED_RUN =
            List.of("failure", "timed_out", "startup_failure");

    /** What GitHub calls a job that failed. */
    private static final List<String> FAILED_JOB = List.of("failure", "timed_out");

    private final Function<LimitFactors, GitHubClients> clientsFor;

    private final GitHubClients clients;

    private final Clock clock;

    /** How long one call may take, {@link #CALL} times {@code limits.services}. */
    private final Duration call;

    private final ReviewReader review;

    private final GitHubPullRequests pullRequests;

    private final GitHubDirectory directory;

    private final GitHubAdmin admin;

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
        this.clientsFor = clients;
        this.clients = clients.apply(limits);
        this.clock = clock;
        this.call = limits.services(CALL);
        final GitHubClients made = this.clients;
        this.review =
                new GitHubReviewReader(
                        new GitHubReview(made::forWeb, made::threadsForWeb, call, clock));
        this.pullRequests = new GitHubPullRequests(made::forWeb, call, clock);
        this.directory = new GitHubDirectory(made::forWeb, call, clock);
        this.admin = new GitHubAdmin(made::forWeb, call, clock);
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
        return new GitHubReader(clientsFor, clock, limits);
    }

    /**
     * Runs the reader as an executable.
     *
     * @param arguments As every reader takes them.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(
                new GitHubReader(
                        GitHubClients::overNetwork, Clock.systemUTC(), LimitFactors.DEFAULT),
                arguments);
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
        final Repository repository = repository(target);
        if (!BRANCH.matcher(branch).matches() || branch.contains("..")) {
            throw new IllegalArgumentException("'" + branch + "' is not a branch Porelo names");
        }
        final GitHub github = oneCall(target);
        // Asked of the git refs, which a credential reads with Contents: Read beside Actions: Read.
        // Not of the Actions runs: a push GitHub starts no run for would never be seen, and its "no
        // build" never said.
        final GitRef ref;
        try {
            ref =
                    github.ref(
                            target.token(),
                            repository.owner(),
                            repository.name(),
                            "heads/" + branch);
        } catch (GitHubException ex) {
            if (ex.kind() != FailureKind.NOT_FOUND) {
                throw refused(ex, repository);
            }
            // The same answer for a branch it lacks and for a repository it does not show; asking
            // for the repository tells them apart.
            try {
                github.repository(target.token(), repository.owner(), repository.name());
            } catch (GitHubException missing) {
                throw refused(missing, repository);
            }
            return "";
        }
        final var object = ref._object();
        return object == null || object.sha() == null ? "" : object.sha();
    }

    /** Reads the commit's aggregate verdict, bounded run and job lists, and requested log tails. */
    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        final Repository repository = repository(target);
        if (!commit.matches("[0-9a-f]{40}")) {
            return Build.unknown("'" + commit + "' is not a full commit sha");
        }
        final GitHub github = oneCall(target);
        final Listing<WorkflowRun> listed;
        try {
            listed =
                    github.runsUpTo(
                            target.token(),
                            repository.owner(),
                            repository.name(),
                            commit,
                            MOST_LISTED);
        } catch (GitHubException ex) {
            throw refused(ex, repository);
        }
        if (!listed.whole()) {
            // A run left unread can be the one that failed.
            return Build.unknown(
                    "more runs of "
                            + commit.substring(0, 12)
                            + " at "
                            + repository
                            + " than GitHub lists");
        }
        final List<ListedRun> found = distinct(listed.items());
        if (found.isEmpty()) {
            return Build.unknown(
                    "no build of " + commit.substring(0, 12) + " at " + repository + " yet");
        }
        boolean running = false;
        boolean queued = true;
        boolean cancelled = false;
        boolean failed = false;
        String unknown = "";
        for (final ListedRun run : found) {
            final String status = run.status();
            final String conclusion = run.conclusion();
            if (!"completed".equals(status) && !OUTSTANDING.contains(status)) {
                unknown = "unknown GitHub status: " + (status.isEmpty() ? "<none>" : status);
            } else if (!"completed".equals(status)) {
                running = true;
                queued &= !"in_progress".equals(status);
            } else if (FAILED_RUN.contains(conclusion)) {
                failed = true;
            } else if ("cancelled".equals(conclusion)) {
                cancelled = true;
            } else if (!List.of("success", "skipped", "neutral").contains(conclusion)) {
                unknown =
                        "unknown GitHub conclusion: "
                                + (conclusion.isEmpty() ? "<none>" : conclusion);
            }
        }
        final Read read = new Read(github, target, repository);
        if (failed) {
            // A failed run is the verdict even while another still runs: the task can start on it
            // now.
            final List<Build.Job> jobs =
                    read.jobs(
                            found,
                            logs == Build.Logs.NONE
                                    ? Build.Logs.NONE
                                    : logs == Build.Logs.ALL && !running
                                            ? Build.Logs.ALL
                                            : Build.Logs.FAILURE);
            return new Build(
                    Build.FAILURE,
                    jobs,
                    jobs.stream().anyMatch(job -> FAILED_JOB.contains(job.result()))
                            ? ""
                            : "no single job failed; the workflow did",
                    runs(found));
        }
        if (!unknown.isEmpty()) return Build.unknown(unknown);
        if (running) {
            return new Build(queued ? Build.QUEUED : Build.RUNNING, List.of(), "", runs(found));
        }
        final String verdict = cancelled ? Build.CANCELLED : Build.SUCCESS;
        return new Build(verdict, read.jobs(found, logs), "", runs(found));
    }

    /**
     * The REST client for the call's API, which asks nothing once the call's time has passed: one
     * deadline for every request of the call, its runs, jobs and logs together.
     */
    private GitHub oneCall(final Target target) {
        final Instant end = clock.instant().plus(call);
        final GitHub github =
                target.api().isEmpty() ? clients.forWeb(GITHUB_COM) : clients.forApi(target.api());
        return github.within(end);
    }

    /** Each run in GitHub's order with its conclusion, or its state while it has none. */
    private static List<Build.Run> runs(final List<ListedRun> found) {
        return found.stream()
                .limit(Build.MOST_RUNS)
                .map(
                        run ->
                                new Build.Run(
                                        run.name(),
                                        run.conclusion().isEmpty()
                                                ? run.status()
                                                : run.conclusion(),
                                        run.event(),
                                        run.id()))
                .toList();
    }

    /** Keeps the first appearance of each id, and every run without one, in GitHub's order. */
    static List<ListedRun> distinct(final List<WorkflowRun> runs) {
        final Set<String> seen = new HashSet<>();
        final List<ListedRun> distinct = new ArrayList<>();
        for (final WorkflowRun run : runs) {
            final ListedRun listed = ListedRun.of(run);
            final String id = listed.id();
            if (id == null || seen.add(id)) distinct.add(listed);
        }
        return List.copyOf(distinct);
    }

    /**
     * Selects at most {@link Build#MOST_RUNS} runs whose jobs are read: those with an id, the
     * failed ones before the others, each in GitHub's order.
     */
    static List<ListedRun> forJobs(final List<ListedRun> runs) {
        final List<ListedRun> selected = new ArrayList<>();
        for (final boolean failures : List.of(true, false)) {
            for (final ListedRun run : runs) {
                if (selected.size() == Build.MOST_RUNS) return List.copyOf(selected);
                if (run.id() != null && run.failed() == failures) selected.add(run);
            }
        }
        return List.copyOf(selected);
    }

    /**
     * A workflow run as GitHub lists it.
     *
     * @param id Its number at GitHub, or {@code null} when it names none that is positive.
     * @param name Its workflow's name.
     * @param status How far it is, in lower case.
     * @param conclusion What became of it, in lower case, or "" while it has none.
     * @param event What started it, or {@code null} when GitHub names nothing printable.
     */
    record ListedRun(
            @Nullable String id,
            String name,
            String status,
            String conclusion,
            @Nullable String event) {

        static ListedRun of(final WorkflowRun run) {
            final String name = run.name();
            return new ListedRun(
                    positive(run.id()),
                    name == null ? "" : name,
                    lower(run.status()),
                    lower(run.conclusion()),
                    BuildFields.event(run.event()));
        }

        /** Whether it failed. */
        boolean failed() {
            return FAILED_RUN.contains(conclusion);
        }
    }

    /**
     * One call's reading of jobs and their logs.
     *
     * @param github The client, within the call's deadline.
     * @param target What Porelo asked about.
     * @param repository The repository its upstream names.
     */
    private record Read(GitHub github, Target target, Repository repository) {

        /**
         * Returns the jobs of every run, in GitHub's order, each with the end of its log when it is
         * wanted: every job's when all are, otherwise each failed one's. Beyond {@link
         * Build#MOST_JOBS} a failed job is kept before one that did not fail.
         */
        List<Build.Job> jobs(final List<ListedRun> runs, final Build.Logs logs) {
            final Map<String, List<Job>> byRun = new LinkedHashMap<>();
            for (final ListedRun run : forJobs(runs)) {
                final String id = run.id();
                if (id == null) continue;
                try {
                    // A run holds at most 256 jobs, so the list is whole.
                    byRun.put(
                            id,
                            github.jobsUpTo(
                                            target.token(),
                                            repository.owner(),
                                            repository.name(),
                                            Long.parseLong(id),
                                            MOST_LISTED)
                                    .items());
                } catch (GitHubException ex) {
                    throw refused(ex, repository);
                }
            }
            final Set<String> named = new HashSet<>();
            for (final Build.Run run : runs(runs)) {
                final String id = run.id();
                if (id != null) named.add(id);
            }
            final List<ListedJob> all = new ArrayList<>();
            for (final ListedRun run : runs) {
                final String id = run.id();
                if (id == null) continue;
                for (final Job job : byRun.getOrDefault(id, List.of())) {
                    // A job naming another run is never attributed to this one, nor its log read.
                    if (!id.equals(positive(job.runId()))) continue;
                    final String status = lower(job.status().getValue());
                    final Job.ConclusionEnum ended = job.conclusion();
                    final String conclusion = ended == null ? "" : lower(ended.getValue());
                    // Finished, what became of it; not yet, how far it is.
                    all.add(
                            new ListedJob(
                                    run.name() + " / " + job.name(),
                                    conclusion.isEmpty() ? status : conclusion,
                                    "completed".equals(status),
                                    positive(job.id()),
                                    named.contains(id) ? id : null,
                                    BuildFields.page(job.htmlUrl(), target.upstream())));
                }
            }
            final List<Build.Job> jobs = new ArrayList<>();
            for (final ListedJob job : kept(all)) {
                final String id = job.id();
                if (id == null
                        || !job.finished()
                        || logs == Build.Logs.NONE
                        || logs != Build.Logs.ALL && !job.failed()) {
                    jobs.add(job.answer(null));
                    continue;
                }
                jobs.add(job.answer(log(Long.parseLong(id))));
            }
            return jobs;
        }

        /**
         * The last {@link Build#TAIL} bytes of a job's log, or {@code null} when GitHub gave none;
         * GitHub not answering ends the call.
         */
        private byte @Nullable [] log(final long job) {
            final JobLog log;
            try {
                log =
                        github.jobLogs(
                                target.token(),
                                repository.owner(),
                                repository.name(),
                                job,
                                Build.TAIL);
            } catch (GitHubException ex) {
                if (ex.kind() == FailureKind.UNAVAILABLE
                        || ex.kind() == FailureKind.CREDENTIAL_REFUSED
                        || ex.kind() == FailureKind.RATE_LIMITED) {
                    throw refused(ex, repository);
                }
                // A log GitHub keeps no longer, or will not hand out, leaves the job without one.
                return null;
            }
            return log.text().getBytes(StandardCharsets.UTF_8);
        }
    }

    /**
     * Returns at most {@link Build#MOST_JOBS} of the jobs, in their order: every failed one first,
     * then those that did not fail, so the job that failed is never the one left out.
     */
    static List<ListedJob> kept(final List<ListedJob> all) {
        if (all.size() <= Build.MOST_JOBS) {
            return all;
        }
        final long failed = all.stream().filter(ListedJob::failed).count();
        final long others = Math.max(0, Build.MOST_JOBS - failed);
        long keptFailed = 0;
        long keptOthers = 0;
        final List<ListedJob> kept = new ArrayList<>();
        for (final ListedJob job : all) {
            if (job.failed() && keptFailed < Build.MOST_JOBS) {
                kept.add(job);
                keptFailed++;
            } else if (!job.failed() && keptOthers < others) {
                kept.add(job);
                keptOthers++;
            }
        }
        return kept;
    }

    /**
     * A job as GitHub lists it, before its log is asked for.
     *
     * @param name Workflow and job, as GitHub spells them.
     * @param result What became of it, or how far it is.
     * @param finished Whether it completed.
     * @param id Its number at GitHub.
     * @param run Its run's number, when the run is among those answered.
     * @param url Its page on the forge's web host.
     */
    record ListedJob(
            String name,
            String result,
            boolean finished,
            @Nullable String id,
            @Nullable String run,
            @Nullable String url) {

        Build.Job answer(final byte @Nullable [] log) {
            return new Build.Job(
                    name,
                    result,
                    log,
                    run,
                    failed() && log != null ? FailedTests.read(log) : null,
                    url);
        }

        /** Whether it failed. */
        boolean failed() {
            return FAILED_JOB.contains(result);
        }
    }

    /**
     * Refuses as GitHub refused - a rate limit, a credential it does not take, a repository it does
     * not show, no answer - judged by the kind of failure the client names alone. The detail names
     * the repository, never what the client said, which could carry what was sent.
     *
     * @param failure What the client threw.
     * @param repository The repository asked about.
     * @return The refusal.
     */
    static BuildRefused refused(final GitHubException failure, final Repository repository) {
        return switch (failure.kind()) {
            case CREDENTIAL_REFUSED ->
                    new BuildRefused(
                            BuildRefused.Reason.CREDENTIAL_REFUSED,
                            "GitHub does not take this credential for "
                                    + repository
                                    + ": it is expired, revoked or wrong, or lacks Actions: Read"
                                    + " and Contents: Read");
            case NOT_FOUND ->
                    new BuildRefused(
                            BuildRefused.Reason.NO_SUCH_REPOSITORY,
                            "GitHub shows no repository " + repository + " to this credential");
            case RATE_LIMITED ->
                    new BuildRefused(
                            BuildRefused.Reason.RATE_LIMITED,
                            "GitHub's rate limit for this credential is used up",
                            seconds(failure.delay()));
            case MALFORMED ->
                    new BuildRefused(
                            BuildRefused.Reason.UNREACHABLE,
                            "GitHub answered " + repository + " with something that is no answer");
            case REFUSED ->
                    new BuildRefused(
                            BuildRefused.Reason.UNREACHABLE,
                            "GitHub refused what was asked of " + repository);
            case UNAVAILABLE, WRITE_OUTCOME_UNKNOWN ->
                    new BuildRefused(BuildRefused.Reason.UNREACHABLE, "GitHub did not answer");
        };
    }

    /** How long to wait, in whole seconds rounded up; a minute when GitHub said nothing. */
    private static long seconds(final @Nullable Duration delay) {
        if (delay == null) {
            return 60;
        }
        return Math.max(1, (delay.toMillis() + 999) / 1000);
    }

    /**
     * Returns the repository an upstream address names.
     *
     * @param target What Porelo asked about.
     * @return Its owner and name.
     */
    static Repository repository(final Target target) {
        final Matcher matcher = UPSTREAM.matcher(target.upstream().strip());
        // "." and ".." would take the API path, and the token with it, outside the repository.
        if (!matcher.matches()
                || List.of(".", "..").contains(matcher.group(1))
                || List.of(".", "..").contains(matcher.group(2))) {
            // The upstream is not repeated: an address may carry credentials.
            throw new IllegalArgumentException(
                    "The upstream names no GitHub repository as owner/name");
        }
        return new Repository(matcher.group(1), matcher.group(2));
    }

    /**
     * A repository on GitHub.
     *
     * @param owner Its owner.
     * @param name Its name.
     */
    record Repository(String owner, String name) {

        /** Returns the repository's owner and name as the forge spells them. */
        @Override
        public String toString() {
            return owner + "/" + name;
        }
    }

    /** A positive id in decimal, or {@code null} for anything else. */
    private static @Nullable String positive(final @Nullable Long value) {
        return value != null && value > 0 ? Long.toString(value) : null;
    }

    /** A status or a conclusion, compared in lower case. */
    private static String lower(final @Nullable String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
