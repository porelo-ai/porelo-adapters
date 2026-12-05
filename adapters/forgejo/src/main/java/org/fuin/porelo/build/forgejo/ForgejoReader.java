package org.fuin.porelo.build.forgejo;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.forgejo.admin.ForgejoAdmin;
import org.fuin.porelo.build.forgejo.directory.ForgejoDirectory;
import org.fuin.porelo.build.forgejo.review.ForgejoPullRequests;
import org.fuin.porelo.build.forgejo.review.ForgejoReviewReader;
import org.fuin.porelo.build.http.BuildFields;
import org.fuin.porelo.build.http.FailedTests;
import org.fuin.porelo.build.http.Transport;
import org.fuin.porelo.build.http.admin.AdminServing;
import org.fuin.porelo.build.http.admin.ForgeAdmin;
import org.fuin.porelo.build.http.directory.DirectoryServing;
import org.fuin.porelo.build.http.directory.ForgeDirectory;
import org.fuin.porelo.build.review.PullRequestCalls;
import org.fuin.porelo.build.review.PullRequestsServing;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoClient;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.Listing;
import org.fuin.porelo.forge.forgejo.model.ActionRun;
import org.fuin.porelo.forge.forgejo.model.ActionRunJob;
import org.fuin.porelo.forge.forgejo.model.Branch;
import org.fuin.porelo.forge.forgejo.model.PayloadCommit;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * Reads Forgejo Actions through the Forgejo client of the instance Porelo names; it asks nothing of
 * Forgejo itself and judges every failure by the client's kind alone.
 */
public final class ForgejoReader
        implements BuildReader, PullRequestsServing, DirectoryServing, AdminServing {

    /** What this adapter serves. */
    static final AdapterDescription DESCRIPTION =
            AdapterDescription.of(
                    "forgejo",
                    List.of("https://<host>/"),
                    AdapterDescription.Service.of(
                            ForgeContracts.REVIEW,
                            List.of("token"),
                            "read",
                            "open",
                            "thread-open",
                            "account",
                            "sign-in",
                            "list",
                            "close",
                            "fork"),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"),
                    // Forgejo has no installations: "installation" is left out. It lists no
                    // signing keys, which "keys" answers per call as NotSupported("keys:signing").
                    AdapterDescription.Service.of(
                            ForgeContracts.DIRECTORY,
                            List.of("token"),
                            "profile",
                            "keys",
                            "membership",
                            "reach",
                            "repositories",
                            "revision"),
                    AdapterDescription.Service.of(
                            ForgeContracts.ADMIN,
                            List.of("token"),
                            "deploy-keys",
                            "repository-create"));

    /**
     * How long one call of Porelo's, all of its requests together, may take, before {@code
     * limits.services}; Porelo's own bound on a call lies above it, so this answer arrives first.
     */
    public static final Duration CALL = Duration.ofSeconds(300);

    /** The most runs of a commit read; a run left unread may be the one that failed. */
    static final int MOST_RUNS_READ = 1000;

    private static final Pattern UPSTREAM =
            Pattern.compile(
                    "^(?:[a-z+]+://)?(?:[^@/]+@)?[^:/]+[:/](?:\\d+/)?([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?$");
    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]+");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final List<String> OUTSTANDING = List.of("waiting", "blocked", "running");
    private static final List<String> STATUSES =
            List.of("waiting", "blocked", "running", "failure", "cancelled", "success", "skipped");

    /** Makes the Forgejo clients of the instances Porelo names. */
    public interface Clients {

        /**
         * Returns the client of the instance whose API a build call names.
         *
         * @param api The API address, {@code <root>api/v1}.
         * @return Its client.
         * @throws IllegalArgumentException When the address is no Forgejo API.
         */
        Forgejo api(String api);

        /**
         * Returns the client of the instance whose web address a review call names.
         *
         * @param web The instance's web address, {@code <root>}.
         * @return Its client.
         * @throws IllegalArgumentException When the address is no instance's.
         */
        Forgejo web(String web);

        /**
         * Returns the clients that reach Forgejo over the network through one transport.
         *
         * @param limits The time factors, whose {@code services} scales the connect bound.
         * @return They.
         */
        static Clients overNetwork(final LimitFactors limits) {
            final HttpClient http = Transport.trusting(limits);
            return new Clients() {
                @Override
                public Forgejo api(final String api) {
                    return ForgejoClient.forApi(URI.create(api), http);
                }

                @Override
                public Forgejo web(final String web) {
                    return ForgejoClient.forWeb(URI.create(web), http);
                }
            };
        }
    }

    private final Function<LimitFactors, Clients> made;
    private final Clients clients;
    private final Clock clock;

    /** How long one call may take, {@link #CALL} times {@code limits.services}. */
    private final Duration call;

    private final ReviewReader review;

    private final ForgejoPullRequests pullRequests;

    private final ForgejoDirectory directory;

    private final ForgejoAdmin admin;

    /**
     * Creates a reader.
     *
     * @param clients Makes the clients, their connects bounded by the factors given.
     * @param clock What a call is timed by.
     * @param limits The time factors, whose {@code services} scales each deadline.
     */
    public ForgejoReader(
            final Function<LimitFactors, Clients> clients,
            final Clock clock,
            final LimitFactors limits) {
        this.made = clients;
        this.clients = clients.apply(limits);
        this.clock = clock;
        this.call = limits.services(CALL);
        this.review = new ForgejoReviewReader(this.clients::web, call, clock);
        this.pullRequests = new ForgejoPullRequests(this.clients::web, call, clock);
        this.directory = new ForgejoDirectory(this.clients::web, call, clock);
        this.admin = new ForgejoAdmin(this.clients::web, call, clock);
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
    public ForgejoReader withLimits(final LimitFactors limits) {
        return new ForgejoReader(made, clock, limits);
    }

    /**
     * Runs the build protocol server.
     *
     * @param arguments The build executable's command and socket path.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(
                new ForgejoReader(Clients::overNetwork, Clock.systemUTC(), LimitFactors.DEFAULT),
                arguments);
    }

    /** Returns a pull request's facts, as {@link ForgejoReviewReader} reads them. */
    @Override
    public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
        return review.pullRequest(access, url);
    }

    /** Returns the account the lent token stands for, as {@link ForgejoReviewReader} reads it. */
    @Override
    public ReviewAccount account(final ForgeAccess access) {
        return review.account(access);
    }

    /** Describes how the instance grants a token to a person's sign-in; asks Forgejo nothing. */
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

    /** Returns one page of a pull request's conversation. */
    @Override
    public ConversationPage comments(
            final ForgeAccess access, final String url, final @Nullable String cursor) {
        return review.comments(access, url, cursor);
    }

    /** Opens the branch's pull request, or answers the open one, as {@link ForgejoReviewReader}. */
    @Override
    public PullRequest open(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String title,
            final @Nullable String from,
            final @Nullable String body) {
        return review.open(access, upstream, branch, title, from, body);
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
        final Forgejo forgejo = oneCall(target);
        final Branch found;
        try {
            found = forgejo.branch(target.token(), repository.owner(), repository.name(), branch);
        } catch (ForgejoException ex) {
            if (ex.kind() != FailureKind.NOT_FOUND) throw refused(ex);
            // Forgejo answers an absent branch and an invisible repository alike.
            try {
                forgejo.repository(target.token(), repository.owner(), repository.name());
            } catch (ForgejoException missing) {
                throw refused(missing);
            }
            return "";
        }
        final PayloadCommit commit = found.commit();
        final String sha = commit == null ? null : commit.id();
        if (sha == null || !SHA.matcher(sha).matches())
            throw unreachable("Forgejo returned no branch commit id");
        return sha;
    }

    /** Reads the commit's aggregate verdict, bounded run and job lists, and requested log tails. */
    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        final Repository repository = repository(target);
        if (!SHA.matcher(commit).matches())
            return Build.unknown("'" + commit + "' is not a full commit sha");
        final Forgejo forgejo = oneCall(target);
        try {
            return build(forgejo, target, repository, commit, logs);
        } catch (ForgejoException ex) {
            throw refused(ex);
        }
    }

    private Build build(
            final Forgejo forgejo,
            final Target target,
            final Repository repository,
            final String commit,
            final Build.Logs logs) {
        final Listing<ActionRun> listed =
                forgejo.runsUpTo(
                        target.token(),
                        repository.owner(),
                        repository.name(),
                        commit,
                        MOST_RUNS_READ);
        if (!listed.whole()) {
            // A run left unread can be the one that failed.
            return Build.unknown(
                    "more runs of "
                            + commit.substring(0, 12)
                            + " at "
                            + repository
                            + " than the forge lists");
        }
        final List<ActionRun> runs = distinct(listed.items());
        if (runs.isEmpty())
            return Build.unknown(
                    "no build of " + commit.substring(0, 12) + " at " + repository + " yet");
        boolean failed = false;
        boolean outstanding = false;
        boolean running = false;
        boolean cancelled = false;
        String unknown = "";
        for (final ActionRun run : runs) {
            final String status = text(run.status());
            if (!STATUSES.contains(status)) unknown = "unknown Forgejo status: " + status;
            failed |= status.equals("failure");
            outstanding |= OUTSTANDING.contains(status);
            running |= status.equals("running");
            cancelled |= status.equals("cancelled");
        }
        if (!failed && !unknown.isEmpty()) return Build.unknown(unknown);
        if (!failed && outstanding)
            return new Build(running ? Build.RUNNING : Build.QUEUED, List.of(), "", named(runs));
        final Build.Logs wanted =
                logs == Build.Logs.ALL && (outstanding || !unknown.isEmpty())
                        ? Build.Logs.FAILURE
                        : logs;
        final List<Build.Job> jobs = jobs(forgejo, target, repository, runs, wanted);
        return new Build(
                failed ? Build.FAILURE : cancelled ? Build.CANCELLED : Build.SUCCESS,
                jobs,
                failed && jobs.stream().noneMatch(job -> job.result().equals("failure"))
                        ? "no single job failed; the workflow did"
                        : "",
                named(runs));
    }

    /** Each run in Forgejo's order, named by its workflow file, with its status. */
    private static List<Build.Run> named(final List<ActionRun> runs) {
        return runs.stream()
                .limit(Build.MOST_RUNS)
                .map(
                        run ->
                                new Build.Run(
                                        text(run.workflowId()),
                                        text(run.status()),
                                        BuildFields.event(run.event()),
                                        BuildFields.id(run.id())))
                .toList();
    }

    /** The first appearance of each valid id, keeping runs without one for the verdict. */
    private static List<ActionRun> distinct(final List<ActionRun> runs) {
        final Set<String> seen = new HashSet<>();
        final List<ActionRun> distinct = new ArrayList<>();
        for (final ActionRun run : runs) {
            final String id = BuildFields.id(run.id());
            if (id == null || seen.add(id)) distinct.add(run);
        }
        return distinct;
    }

    /**
     * At most {@link Build#MOST_RUNS} runs with an id, the failed ones first, in Forgejo's order.
     */
    private static List<ActionRun> forJobs(final List<ActionRun> runs) {
        final List<ActionRun> selected = new ArrayList<>();
        for (final boolean failures : List.of(true, false)) {
            for (final ActionRun run : runs) {
                if (selected.size() == Build.MOST_RUNS) return selected;
                if (BuildFields.id(run.id()) != null && "failure".equals(run.status()) == failures)
                    selected.add(run);
            }
        }
        return selected;
    }

    private static List<Build.Job> jobs(
            final Forgejo forgejo,
            final Target target,
            final Repository repository,
            final List<ActionRun> runs,
            final Build.Logs logs) {
        final Map<Long, List<ActionRunJob>> byRun = new LinkedHashMap<>();
        for (final ActionRun run : forJobs(runs)) {
            final long id = Objects.requireNonNull(run.id());
            byRun.put(id, forgejo.jobs(target.token(), repository.owner(), repository.name(), id));
        }
        final Set<String> named = new HashSet<>();
        for (final Build.Run run : named(runs)) {
            if (run.id() != null) named.add(run.id());
        }
        final List<ListedJob> all = new ArrayList<>();
        for (final ActionRun run : runs) {
            final String id = BuildFields.id(run.id());
            if (id == null) continue;
            final List<ActionRunJob> listed = byRun.getOrDefault(run.id(), List.of());
            for (int index = 0; index < listed.size(); index++) {
                final ActionRunJob job = listed.get(index);
                all.add(
                        new ListedJob(
                                text(run.workflowId()) + " / " + text(job.name()),
                                text(job.status()),
                                BuildFields.id(job.id()) == null ? null : job.id(),
                                named.contains(id) ? id : null,
                                jobPage(run, index, target)));
            }
        }
        final List<Build.Job> jobs = new ArrayList<>();
        for (final ListedJob job : kept(all)) {
            final Long id = job.id();
            if (id == null
                    || logs == Build.Logs.NONE
                    || OUTSTANDING.contains(job.result())
                    || logs == Build.Logs.FAILURE && !job.failed()) {
                jobs.add(job.answer(null));
            } else {
                jobs.add(job.answer(log(forgejo, target, repository, id)));
            }
        }
        return jobs;
    }

    /** A job's log's last {@link Build#TAIL} bytes, or none for a job that never ran. */
    private static byte @Nullable [] log(
            final Forgejo forgejo,
            final Target target,
            final Repository repository,
            final long job) {
        try {
            return forgejo.jobLogs(
                            target.token(), repository.owner(), repository.name(), job, Build.TAIL)
                    .text()
                    .getBytes(StandardCharsets.UTF_8);
        } catch (ForgejoException ex) {
            // A job that never ran has no log; its result still stands.
            if (ex.kind() == FailureKind.NOT_FOUND) return null;
            throw ex;
        }
    }

    private static List<ListedJob> kept(final List<ListedJob> all) {
        if (all.size() <= Build.MOST_JOBS) return all;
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

    /** A job's page: its run's page on the upstream's host, and the job's place in the run. */
    private static @Nullable String jobPage(
            final ActionRun run, final int index, final Target target) {
        final String page = BuildFields.page(run.htmlUrl(), target.upstream());
        if (page == null) return null;
        final URI address = URI.create(page);
        if (address.getRawQuery() != null || address.getRawFragment() != null) return null;
        return BuildFields.page(page + "/jobs/" + index, target.upstream());
    }

    private record ListedJob(
            String name,
            String result,
            @Nullable Long id,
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

        boolean failed() {
            return result.equals("failure");
        }
    }

    /** The client of the target's instance, its every request ending within this one call. */
    private Forgejo oneCall(final Target target) {
        if (target.api().isBlank())
            throw new IllegalArgumentException(
                    "Target.api is required: Forgejo has no public default API");
        final Forgejo forgejo;
        try {
            forgejo = clients.api(target.api());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Target.api must name a Forgejo API, <root>api/v1, without credentials, query"
                            + " or fragment");
        }
        return forgejo.within(clock.instant().plus(call));
    }

    /**
     * A failure as the build contract names it, judged by its kind alone; its words are this
     * adapter's, never Forgejo's, which may carry the token.
     */
    private static BuildRefused refused(final ForgejoException ex) {
        return switch (ex.kind()) {
            case CREDENTIAL_REFUSED ->
                    new BuildRefused(
                            BuildRefused.Reason.CREDENTIAL_REFUSED,
                            "Forgejo refused this credential");
            case NOT_FOUND ->
                    new BuildRefused(
                            BuildRefused.Reason.NO_SUCH_REPOSITORY,
                            "Forgejo shows no repository at this address");
            case RATE_LIMITED ->
                    new BuildRefused(
                            BuildRefused.Reason.RATE_LIMITED,
                            "Forgejo asks to slow down",
                            seconds(ex.delay()));
            case MALFORMED -> unreachable("Forgejo answered something this adapter cannot read");
            case REFUSED -> unreachable("Forgejo refused the request");
            case WRITE_OUTCOME_UNKNOWN, UNAVAILABLE -> unreachable("Forgejo did not answer");
        };
    }

    /** A wait in whole seconds, rounded up; a rate limit that names none waits a minute. */
    private static long seconds(final @Nullable Duration delay) {
        if (delay == null) return 60;
        return Math.max(0, (delay.toMillis() + 999) / 1000);
    }

    private static String text(final @Nullable String value) {
        if (value != null) return value;
        throw unreachable("Forgejo returned no text where one was required");
    }

    private static BuildRefused unreachable(final String detail) {
        return new BuildRefused(BuildRefused.Reason.UNREACHABLE, detail);
    }

    private static Repository repository(final Target target) {
        final Matcher matcher = UPSTREAM.matcher(target.upstream().strip());
        if (!matcher.matches()
                || List.of(".", "..").contains(matcher.group(1))
                || List.of(".", "..").contains(matcher.group(2))) {
            throw new IllegalArgumentException(
                    "The upstream names no Forgejo repository as owner/name");
        }
        return new Repository(matcher.group(1), matcher.group(2));
    }

    private record Repository(String owner, String name) {
        /** Returns the repository's owner and name as the forge spells them. */
        @Override
        public String toString() {
            return owner + "/" + name;
        }
    }
}
