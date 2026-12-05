package org.fuin.porelo.build.github;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.build.github.review.GitHubReviewReader;
import org.fuin.porelo.build.http.BuildFields;
import org.fuin.porelo.build.http.FailedTests;
import org.fuin.porelo.build.http.Http;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.JsonException;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * Reads what GitHub Actions did with a commit: the verdict across every workflow run of it, and for
 * a failure the failing job's name and the end of its log.
 *
 * <p>A job's log is behind a redirect to a host of GitHub's blob storage; the request there carries
 * no header at all, so the token stays with GitHub's API.
 */
public final class GitHubReader implements BuildReader, ReviewReader {

    /** What this adapter serves. */
    static final AdapterDescription DESCRIPTION =
            AdapterDescription.of(
                    "github",
                    List.of("https://<host>/", "ssh://git@<host>/"),
                    AdapterDescription.Service.of(
                            ForgeContracts.REVIEW,
                            List.of("token"),
                            "read",
                            "open",
                            "comment",
                            "thread-open",
                            "thread-resolve",
                            "account",
                            "sign-in"),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"));

    /** GitHub's own address for its API. */
    public static final String API = "https://api.github.com";

    /**
     * {@code git@host:owner/name(.git)}, {@code ssh://git@host/owner/name(.git)}, {@code
     * https://host/owner/name(.git)}.
     */
    // A status outside these is unknown, never running: running would keep a caller waiting.
    private static final List<String> OUTSTANDING =
            List.of("in_progress", "queued", "requested", "waiting", "pending");

    private static final Pattern UPSTREAM =
            Pattern.compile(
                    "^(?:[a-z+]+://)?(?:[^@/]+@)?[^:/]+[:/](?:\\d+/)?([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?$");

    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]+");

    /** What GitHub calls a run that failed. */
    private static final List<String> FAILED_RUN =
            List.of("failure", "timed_out", "startup_failure");

    /** What GitHub calls a job that failed. */
    private static final List<String> FAILED_JOB = List.of("failure", "timed_out");

    /** The most entries GitHub hands out in one page of a list. */
    private static final int PER_PAGE = 100;

    /** The most pages of a list read: GitHub lists at most 1000 runs of one commit. */
    private static final int MOST_PAGES = 10;

    private final Function<LimitFactors, Http> transport;

    private final Http http;

    private final Clock clock;

    /** How long one call may take, {@link Http#CALL} times {@code limits.services}. */
    private final Duration call;

    private final Function<LimitFactors, ReviewReader> reviews;

    private final ReviewReader review;

    /**
     * Constructor.
     *
     * @param transport Makes how a GET is sent, its deadlines scaled by the factors given.
     * @param clock What time it is, for how long a rate limit lasts and what a call has left.
     * @param limits The time factors, whose {@code services} scales each deadline.
     */
    public GitHubReader(
            final Function<LimitFactors, Http> transport,
            final Clock clock,
            final LimitFactors limits) {
        this(transport, clock, limits, l -> reviewOverNetwork(l, clock));
    }

    private static ReviewReader reviewOverNetwork(final LimitFactors limits, final Clock clock) {
        // One client per limits: each holds a selector thread and has read the certificates.
        final java.net.http.HttpClient client = Http.trusting(limits);
        return new GitHubReviewReader(
                new GitHubReview(
                        () -> client,
                        limits.services(Http.REQUEST),
                        limits.services(Http.CALL),
                        clock));
    }

    /**
     * Constructor for a reader whose review calls go through the given reader.
     *
     * @param transport Makes how a GET is sent, its deadlines scaled by the factors given.
     * @param clock What time it is, for how long a rate limit lasts and what a call has left.
     * @param limits The time factors, whose {@code services} scales each deadline.
     * @param reviews Makes what answers the review contract, its deadlines scaled by the factors.
     */
    public GitHubReader(
            final Function<LimitFactors, Http> transport,
            final Clock clock,
            final LimitFactors limits,
            final Function<LimitFactors, ReviewReader> reviews) {
        this(
                transport,
                clock,
                limits.services(Http.CALL),
                transport.apply(limits),
                reviews,
                reviews.apply(limits));
    }

    private GitHubReader(
            final Function<LimitFactors, Http> transport,
            final Clock clock,
            final Duration call,
            final Http http,
            final Function<LimitFactors, ReviewReader> reviews,
            final ReviewReader review) {
        this.transport = transport;
        this.reviews = reviews;
        this.clock = clock;
        this.call = call;
        this.http = http;
        this.review = review;
    }

    /**
     * Returns a reader for one call, each of whose requests waits no longer than the call has left.
     */
    private GitHubReader oneCall() {
        final Instant end = clock.instant().plus(call);
        return new GitHubReader(
                transport,
                clock,
                call,
                http.within(() -> Duration.between(clock.instant(), end)),
                reviews,
                review);
    }

    /** Returns this reader with the deadlines Porelo's limits line scales. */
    @Override
    public GitHubReader withLimits(final LimitFactors limits) {
        return new GitHubReader(transport, clock, limits, reviews);
    }

    /**
     * Runs the reader as an executable.
     *
     * @param arguments As every reader takes them.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(
                new GitHubReader(Http::overNetwork, Clock.systemUTC(), LimitFactors.DEFAULT),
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

    /** Returns the open pull request from a branch, opening none. */
    @Override
    public @Nullable String pullRequestOf(
            final ForgeAccess access, final String upstream, final String branch) {
        return review.pullRequestOf(access, upstream, branch);
    }

    /** Opens the branch's pull request into the default branch, or returns the open one. */
    @Override
    public org.fuin.porelo.build.api.PullRequest open(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String title) {
        return review.open(access, upstream, branch, title);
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
        return oneCall().headWithin(target, branch);
    }

    private String headWithin(final Target target, final String branch) {
        final Repository repository = repository(target);
        if (!BRANCH.matcher(branch).matches() || branch.contains("..")) {
            throw new IllegalArgumentException("'" + branch + "' is not a branch Porelo names");
        }
        // Asked of the git refs, which a credential reads with Contents: Read beside Actions: Read.
        // Not of the Actions runs: a push GitHub starts no run for would never be seen, and its "no
        // build" never said.
        final String asked = repository.path() + "/git/ref/heads/" + branch;
        final Http.Response ref = api(target, asked, 0);
        if (ref.status() == 404) {
            // The same 404 for a branch it lacks and for a repository it does not show; asking for
            // the repository tells them apart.
            refuse(api(target, repository.path(), 0), repository, repository.path());
            return "";
        }
        refuse(ref, repository, asked);
        if (json(ref, asked) instanceof Map<?, ?> found
                && found.get("object") instanceof Map<?, ?> object
                && object.get("sha") instanceof String sha) {
            return sha;
        }
        return "";
    }

    /** Reads the commit's aggregate verdict, bounded run and job lists, and requested log tails. */
    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        return oneCall().buildWithin(target, commit, logs);
    }

    private Build buildWithin(final Target target, final String commit, final Build.Logs logs) {
        final Repository repository = repository(target);
        if (!commit.matches("[0-9a-f]{40}")) {
            return Build.unknown("'" + commit + "' is not a full commit sha");
        }
        final Listed runs =
                listed(
                        target,
                        repository,
                        repository.path() + "/actions/runs?head_sha=" + commit,
                        "workflow_runs");
        final List<Map<?, ?>> found = BuildFields.distinct(runs.entries());
        if (!runs.whole()) {
            // A run left unread can be the one that failed.
            return Build.unknown(
                    "more runs of "
                            + commit.substring(0, 12)
                            + " at "
                            + repository
                            + " than GitHub lists");
        }
        if (found.isEmpty()) {
            return Build.unknown(
                    "no build of " + commit.substring(0, 12) + " at " + repository + " yet");
        }
        boolean running = false;
        boolean queued = true;
        boolean cancelled = false;
        boolean failed = false;
        String unknown = "";
        for (final Map<?, ?> run : found) {
            final String status = lower(run.get("status"));
            final String conclusion = lower(run.get("conclusion"));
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
        if (failed) {
            // A failed run is the verdict even while another still runs: the task can start on it
            // now.
            final List<Build.Job> jobs =
                    jobs(
                            target,
                            repository,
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
        return new Build(verdict, jobs(target, repository, found, logs), "", runs(found));
    }

    /** Each run in GitHub's order with its conclusion, or its state while it has none. */
    private static List<Build.Run> runs(final List<Map<?, ?>> found) {
        return found.stream()
                .limit(Build.MOST_RUNS)
                .map(
                        run ->
                                new Build.Run(
                                        name(run.get("name")),
                                        run.get("conclusion") == null
                                                ? lower(run.get("status"))
                                                : lower(run.get("conclusion")),
                                        BuildFields.event(run.get("event")),
                                        BuildFields.id(run.get("id"))))
                .toList();
    }

    /**
     * Returns the jobs of every run, in GitHub's order, each with the end of its log when it is
     * wanted: every job's when all are, otherwise each failed one's. Beyond {@link Build#MOST_JOBS}
     * a failed job is kept before one that did not fail.
     */
    private List<Build.Job> jobs(
            final Target target,
            final Repository repository,
            final List<Map<?, ?>> runs,
            final Build.Logs logs) {
        final List<ListedJob> all = new ArrayList<>();
        final Map<String, List<Map<?, ?>>> byRun = new LinkedHashMap<>();
        for (final Map<?, ?> run :
                BuildFields.forJobs(
                        runs, each -> FAILED_RUN.contains(lower(each.get("conclusion"))))) {
            final String id = BuildFields.id(run.get("id"));
            if (id == null) continue;
            // A run holds at most 256 jobs, so the list is whole.
            final Listed listed =
                    listed(
                            target,
                            repository,
                            repository.path() + "/actions/runs/" + id + "/jobs",
                            "jobs");
            byRun.put(id, listed.entries());
        }
        final java.util.Set<String> named = new java.util.HashSet<>();
        for (final Build.Run run : runs(runs)) {
            if (run.id() != null) named.add(run.id());
        }
        for (final Map<?, ?> run : runs) {
            final String id = BuildFields.id(run.get("id"));
            if (id == null) continue;
            for (final Map<?, ?> job : byRun.getOrDefault(id, List.of())) {
                if (job.containsKey("run_id") && !id.equals(BuildFields.id(job.get("run_id"))))
                    continue;
                // Finished, what became of it; not yet, how far it is.
                final String result =
                        job.get("conclusion") == null
                                ? lower(job.get("status"))
                                : lower(job.get("conclusion"));
                all.add(
                        new ListedJob(
                                name(run.get("name")) + " / " + name(job.get("name")),
                                result,
                                "completed".equals(lower(job.get("status"))),
                                BuildFields.id(job.get("id")),
                                named.contains(id) ? id : null,
                                BuildFields.page(job.get("html_url"), target.upstream())));
            }
        }
        final List<Build.Job> jobs = new ArrayList<>();
        for (final ListedJob job : kept(all)) {
            if (job.id() == null
                    || !job.finished()
                    || logs == Build.Logs.NONE
                    || logs != Build.Logs.ALL && !job.failed()) {
                jobs.add(job.answer(null));
                continue;
            }
            final Http.Response log =
                    follow(
                            api(
                                    target,
                                    repository.path() + "/actions/jobs/" + job.id() + "/logs",
                                    Build.TAIL));
            jobs.add(job.answer(log.status() == 200 ? log.body() : null));
        }
        return jobs;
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
     * What a list GitHub hands out in pages held.
     *
     * @param entries Its entries, in GitHub's order.
     * @param whole Whether they are all of them: false when there are more than {@link #MOST_PAGES}
     *     pages hold.
     */
    record Listed(List<Map<?, ?>> entries, boolean whole) {}

    /** Returns every entry of a list GitHub hands out in pages, as far as {@link #MOST_PAGES}. */
    private Listed listed(
            final Target target, final Repository repository, final String path, final String key) {
        final List<Map<?, ?>> found = new ArrayList<>();
        for (int page = 1; page <= MOST_PAGES; page++) {
            final Http.Response answer =
                    api(
                            target,
                            path
                                    + (path.contains("?") ? "&" : "?")
                                    + "per_page="
                                    + PER_PAGE
                                    + "&page="
                                    + page,
                            0);
            refuse(answer, repository, path);
            final @Nullable Object json = json(answer, path);
            final List<Map<?, ?>> entries = entries(json, key);
            found.addAll(entries);
            final long total = json instanceof Map<?, ?> map ? number(map.get("total_count")) : -1;
            if (entries.size() < PER_PAGE || total >= 0 && found.size() >= total) {
                return new Listed(found, true);
            }
        }
        return new Listed(found, false);
    }

    /** Follows a redirect to its target without a single header, so the token stays with GitHub. */
    private Http.Response follow(final Http.Response answer) {
        Http.Response current = answer;
        for (int hop = 0; hop < 5 && current.status() >= 300 && current.status() < 400; hop++) {
            final String location = current.header("location");
            if (location.isEmpty()) {
                return current;
            }
            current = send(URI.create(location), Map.of(), Build.TAIL);
        }
        return current;
    }

    private Http.Response api(final Target target, final String path, final int tail) {
        final Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + target.token());
        headers.put("Accept", "application/vnd.github+json");
        headers.put("X-GitHub-Api-Version", "2022-11-28");
        final String api = target.api().isEmpty() ? API : target.api();
        return send(
                URI.create((api.endsWith("/") ? api.substring(0, api.length() - 1) : api) + path),
                headers,
                tail);
    }

    private Http.Response send(final URI uri, final Map<String, String> headers, final int tail) {
        try {
            return http.get(uri, headers, tail);
        } catch (IOException ex) {
            throw new BuildRefused(
                    BuildRefused.Reason.UNREACHABLE,
                    "GitHub did not answer: "
                            + (ex.getMessage() == null
                                    ? ex.getClass().getSimpleName()
                                    : ex.getMessage()));
        }
    }

    /**
     * Refuses as GitHub refused - a rate limit, a credential it does not take, a repository it does
     * not show - and returns when it answered.
     */
    void refuse(final Http.Response answer, final Repository repository, final String asked) {
        final int status = answer.status();
        if (status >= 200 && status < 300) {
            return;
        }
        if (status >= 300 && status < 400) {
            // The token never follows a redirect, and its body is no answer to what was asked.
            throw new BuildRefused(
                    BuildRefused.Reason.NO_SUCH_REPOSITORY,
                    "GitHub answered "
                            + asked
                            + " with a redirect ("
                            + status
                            + "): "
                            + repository
                            + " has moved or was renamed; the project file names its old address");
        }
        if ((status == 403 || status == 429)
                && "0".equals(answer.header("x-ratelimit-remaining"))) {
            final String reset = answer.header("x-ratelimit-reset");
            final long seconds =
                    reset.matches("\\d+")
                            ? Math.max(1, Long.parseLong(reset) - clock.instant().getEpochSecond())
                            : 60;
            throw new BuildRefused(
                    BuildRefused.Reason.RATE_LIMITED,
                    "GitHub's rate limit for this credential is used"
                            + " up"
                            + (reset.matches("\\d+")
                                    ? "; it resets at "
                                            + Instant.ofEpochSecond(Long.parseLong(reset))
                                    : ""),
                    seconds);
        }
        final String said = said(answer);
        // A secondary rate limit comes as a 403 too, and a credential that is right must not be
        // reported as refused.
        final String after = answer.header("retry-after");
        if (status == 429
                || status == 403
                        && (after.matches("\\d+")
                                || said.toLowerCase(Locale.ROOT).contains("rate limit"))) {
            throw new BuildRefused(
                    BuildRefused.Reason.RATE_LIMITED,
                    "GitHub asks to slow down (" + status + "): " + said,
                    after.matches("\\d+") ? Long.parseLong(after) : 60);
        }
        if (status == 401) {
            throw new BuildRefused(
                    BuildRefused.Reason.CREDENTIAL_REFUSED,
                    "GitHub does not take this credential (401): it is expired, revoked or wrong");
        }
        if (status == 403) {
            // GitHub's own words: a guess at the missing permission was wrong once and sent a
            // person to change a token that was right.
            throw new BuildRefused(
                    BuildRefused.Reason.CREDENTIAL_REFUSED,
                    "GitHub refused this credential "
                            + asked
                            + " (403): "
                            + said
                            + ". A build reader needs Actions: Read and Contents: Read on "
                            + repository);
        }
        if (status == 404) {
            throw new BuildRefused(
                    BuildRefused.Reason.NO_SUCH_REPOSITORY,
                    "GitHub shows no repository " + repository + " to this credential (404)");
        }
        throw new BuildRefused(BuildRefused.Reason.UNREACHABLE, "GitHub answered HTTP " + status);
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
            throw new IllegalArgumentException(
                    "'" + target.upstream() + "' names no GitHub repository as owner/name");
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

        /** Its path in the API. */
        String path() {
            return "/repos/" + owner + "/" + name;
        }

        /** Returns the repository's owner and name as the forge spells them. */
        @Override
        public String toString() {
            return owner + "/" + name;
        }
    }

    /** An answer that is not JSON - a proxy's page, a cut connection - is no answer from GitHub. */
    private static @Nullable Object json(final Http.Response answer, final String asked) {
        try {
            return Json.parseExact(new String(answer.body(), StandardCharsets.UTF_8));
        } catch (JsonException ex) {
            throw new BuildRefused(
                    BuildRefused.Reason.UNREACHABLE,
                    "GitHub answered " + asked + " with something that is not JSON");
        }
    }

    /** GitHub's own words for a refusal, or that it gave none. */
    private static String said(final Http.Response answer) {
        try {
            return Json.parse(new String(answer.body(), StandardCharsets.UTF_8))
                                    instanceof Map<?, ?> map
                            && map.get("message") instanceof String message
                    ? message
                    : "no reason given";
        } catch (JsonException ex) {
            return "no reason given";
        }
    }

    private static List<Map<?, ?>> entries(final @Nullable Object json, final String key) {
        final List<Map<?, ?>> found = new ArrayList<>();
        if (json instanceof Map<?, ?> map && map.get(key) instanceof List<?> entries) {
            for (final Object entry : entries) {
                if (entry instanceof Map<?, ?> each) {
                    found.add(each);
                }
            }
        }
        return found;
    }

    /** A status or a conclusion, compared in lower case. */
    private static String lower(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value).toLowerCase(Locale.ROOT);
    }

    /** A name as GitHub spells it: a job's or a workflow's, shown to a person and the agent. */
    private static String name(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static long number(final @Nullable Object value) {
        return value instanceof Number each ? each.longValue() : -1;
    }
}
