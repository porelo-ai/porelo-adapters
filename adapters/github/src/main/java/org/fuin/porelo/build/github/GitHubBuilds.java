package org.fuin.porelo.build.github;

import static org.fuin.porelo.build.github.GitHubBuildCalls.lower;
import static org.fuin.porelo.build.github.GitHubBuildCalls.positive;
import static org.fuin.porelo.build.github.GitHubBuildCalls.refused;
import static org.fuin.porelo.build.github.GitHubBuildCalls.repository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.github.GitHubBuildCalls.Repository;
import org.fuin.porelo.build.http.BuildFields;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Listing;
import org.fuin.porelo.forge.github.model.GitRef;
import org.fuin.porelo.forge.github.model.WorkflowRun;
import org.jspecify.annotations.Nullable;

/**
 * Reads what GitHub Actions did with a commit, for the build service: a branch's head, and the
 * verdict across every workflow run of a commit with its jobs.
 */
final class GitHubBuilds {

    /** github.com's web address, the forge a build call that names no API address reads. */
    private static final String GITHUB_COM = "https://github.com/";

    /** The most runs of a commit, and jobs of a run, read: GitHub lists at most 1000 runs. */
    static final int MOST_LISTED = 1000;

    // A status outside these is unknown, never running: running would keep a caller waiting.
    private static final List<String> OUTSTANDING =
            List.of("in_progress", "queued", "requested", "waiting", "pending");

    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]+");

    /** What GitHub calls a run that failed. */
    private static final List<String> FAILED_RUN =
            List.of("failure", "timed_out", "startup_failure");

    private final GitHubClients clients;

    private final Clock clock;

    /** How long one call may take. */
    private final Duration call;

    /**
     * Constructor.
     *
     * @param clients Makes the forge clients.
     * @param clock What time it is, for what a call has left.
     * @param call How long one call may take, all of its requests together.
     */
    GitHubBuilds(final GitHubClients clients, final Clock clock, final Duration call) {
        this.clients = clients;
        this.clock = clock;
        this.call = call;
    }

    /** Returns the head commit of the named branch, or an empty string when absent. */
    String head(final Target target, final String branch) {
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
    Build build(final Target target, final String commit, final Build.Logs logs) {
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
        final GitHubJobs read = new GitHubJobs(github, target, repository);
        if (failed) {
            // A failed run is the verdict even while another still runs: the task can start on it
            // now.
            final GitHubJobs.Read jobs =
                    read.jobs(
                            found,
                            logs == Build.Logs.NONE
                                    ? Build.Logs.NONE
                                    : logs == Build.Logs.ALL && !running
                                            ? Build.Logs.ALL
                                            : Build.Logs.FAILURE);
            return new Build(
                    Build.FAILURE,
                    jobs.jobs(),
                    detail(
                            jobs.jobs().stream().anyMatch(job -> GitHubJobs.failed(job.result()))
                                    ? ""
                                    : "no single job failed; the workflow did",
                            jobs),
                    runs(found));
        }
        if (!unknown.isEmpty()) return Build.unknown(unknown);
        if (running) {
            return new Build(queued ? Build.QUEUED : Build.RUNNING, List.of(), "", runs(found));
        }
        final String verdict = cancelled ? Build.CANCELLED : Build.SUCCESS;
        final GitHubJobs.Read jobs = read.jobs(found, logs);
        return new Build(verdict, jobs.jobs(), detail("", jobs), runs(found));
    }

    /** What more there is to say of a build: its own detail, then each log GitHub refused. */
    private static String detail(final String own, final GitHubJobs.Read jobs) {
        return Stream.concat(Stream.of(own), jobs.refusedLogs().stream())
                .filter(each -> !each.isEmpty())
                .collect(Collectors.joining("; "));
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
    static List<Build.Run> runs(final List<ListedRun> found) {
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
}
