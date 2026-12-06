package org.fuin.porelo.build.forgejo;

import static org.fuin.porelo.build.forgejo.ForgejoBuildCalls.text;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.forgejo.ForgejoBuildCalls.Repository;
import org.fuin.porelo.build.http.BuildFields;
import org.fuin.porelo.build.http.FailedTests;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.ActionRun;
import org.fuin.porelo.forge.forgejo.model.ActionRunJob;
import org.jspecify.annotations.Nullable;

/** One call's reading of a commit's jobs at Forgejo and the ends of their logs. */
final class ForgejoJobs {

    private ForgejoJobs() {}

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

    /** Returns the jobs of the runs read, failed ones kept first, with the log tails wanted. */
    static List<Build.Job> jobs(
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
        for (final Build.Run run : ForgejoBuilds.named(runs)) {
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
                    || ForgejoBuilds.OUTSTANDING.contains(job.result())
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
}
