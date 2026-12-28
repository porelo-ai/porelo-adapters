package org.fuin.porelo.build.github;

import static org.fuin.porelo.build.github.GitHubBuildCalls.lower;
import static org.fuin.porelo.build.github.GitHubBuildCalls.positive;
import static org.fuin.porelo.build.github.GitHubBuildCalls.refused;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.github.GitHubBuildCalls.Repository;
import org.fuin.porelo.build.github.GitHubBuilds.ListedRun;
import org.fuin.porelo.build.http.BuildFields;
import org.fuin.porelo.build.http.FailedTests;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.JobLog;
import org.fuin.porelo.forge.github.model.Job;
import org.jspecify.annotations.Nullable;

/**
 * One call's reading of jobs and their logs.
 *
 * @param github The client, within the call's deadline.
 * @param target What Porelo asked about.
 * @param repository The repository its upstream names.
 */
record GitHubJobs(GitHub github, Target target, Repository repository) {

    /** What GitHub calls a job that failed. */
    private static final List<String> FAILED_JOB = List.of("failure", "timed_out");

    /**
     * What a call read of the jobs.
     *
     * @param jobs The jobs.
     * @param refusedLogs One sentence for each job whose log GitHub refused, in the jobs' order.
     */
    record Read(List<Build.Job> jobs, List<String> refusedLogs) {}

    /**
     * Returns the jobs of every run, in GitHub's order, each with the end of its log when it is
     * wanted: every job's when all are, otherwise each failed one's. Beyond {@link Build#MOST_JOBS}
     * a failed job is kept before one that did not fail.
     */
    Read jobs(final List<ListedRun> runs, final Build.Logs logs) {
        final Map<String, List<Job>> byRun = new LinkedHashMap<>();
        for (final ListedRun run : GitHubBuilds.forJobs(runs)) {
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
                                        GitHubBuilds.MOST_LISTED)
                                .items());
            } catch (GitHubException ex) {
                throw refused(ex, repository);
            }
        }
        final Set<String> named = new HashSet<>();
        for (final Build.Run run : GitHubBuilds.runs(runs)) {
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
        final List<String> refusedLogs = new ArrayList<>();
        for (final ListedJob job : kept(all)) {
            final String id = job.id();
            if (id == null
                    || !job.finished()
                    || logs == Build.Logs.NONE
                    || logs != Build.Logs.ALL && !job.failed()) {
                jobs.add(job.answer(null));
                continue;
            }
            jobs.add(job.answer(log(job.name(), Long.parseLong(id), refusedLogs)));
        }
        return new Read(jobs, refusedLogs);
    }

    /** Whether a job GitHub named so failed. */
    static boolean failed(final String result) {
        return FAILED_JOB.contains(result);
    }

    /**
     * The last {@link Build#TAIL} bytes of a job's log, or {@code null} when GitHub gave none;
     * GitHub not answering ends the call.
     */
    private byte @Nullable [] log(
            final String name, final long job, final List<String> refusedLogs) {
        final JobLog log;
        try {
            log =
                    github.jobLogs(
                            target.token(), repository.owner(), repository.name(), job, Build.TAIL);
        } catch (GitHubException ex) {
            if (ex.kind() == FailureKind.UNAVAILABLE
                    || ex.kind() == FailureKind.CREDENTIAL_REFUSED
                    || ex.kind() == FailureKind.RATE_LIMITED) {
                throw refused(ex, repository);
            }
            // A log GitHub keeps no longer, or will not hand out, leaves the job without one.
            refusedLogs.add(GitHubWords.beside("GitHub gave no log of " + name, ex));
            return null;
        }
        return log.text().getBytes(StandardCharsets.UTF_8);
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
            return GitHubJobs.failed(result);
        }
    }
}
