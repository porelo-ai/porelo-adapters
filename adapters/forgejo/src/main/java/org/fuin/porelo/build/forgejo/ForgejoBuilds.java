package org.fuin.porelo.build.forgejo;

import static org.fuin.porelo.build.forgejo.ForgejoBuildCalls.refused;
import static org.fuin.porelo.build.forgejo.ForgejoBuildCalls.repository;
import static org.fuin.porelo.build.forgejo.ForgejoBuildCalls.text;
import static org.fuin.porelo.build.forgejo.ForgejoBuildCalls.unreachable;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.forgejo.ForgejoBuildCalls.Repository;
import org.fuin.porelo.build.forgejo.review.ForgejoInstance;
import org.fuin.porelo.build.http.BuildFields;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.Listing;
import org.fuin.porelo.forge.forgejo.model.ActionRun;
import org.fuin.porelo.forge.forgejo.model.Branch;
import org.fuin.porelo.forge.forgejo.model.PayloadCommit;

/**
 * Reads what Forgejo Actions did with a commit, for the build service: a branch's head, and the
 * verdict across every run of a commit with its jobs.
 */
final class ForgejoBuilds {

    /** The most runs of a commit read; a run left unread may be the one that failed. */
    static final int MOST_RUNS_READ = 1000;

    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]+");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");

    /** A run in one of these states has not ended. */
    static final List<String> OUTSTANDING = List.of("waiting", "blocked", "running");

    private static final List<String> STATUSES =
            List.of("waiting", "blocked", "running", "failure", "cancelled", "success", "skipped");

    private final ForgejoReader.Clients clients;
    private final Clock clock;

    /** How long one call may take. */
    private final Duration call;

    /**
     * Constructor.
     *
     * @param clients Makes the clients of the instances Porelo names.
     * @param clock What a call is timed by.
     * @param call How long one call may take, all of its requests together.
     */
    ForgejoBuilds(final ForgejoReader.Clients clients, final Clock clock, final Duration call) {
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
    Build build(final Target target, final String commit, final Build.Logs logs) {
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
        final List<Build.Job> jobs = ForgejoJobs.jobs(forgejo, target, repository, runs, wanted);
        return new Build(
                failed ? Build.FAILURE : cancelled ? Build.CANCELLED : Build.SUCCESS,
                jobs,
                failed && jobs.stream().noneMatch(job -> job.result().equals("failure"))
                        ? "no single job failed; the workflow did"
                        : "",
                named(runs));
    }

    /** Each run in Forgejo's order, named by its workflow file, with its status. */
    static List<Build.Run> named(final List<ActionRun> runs) {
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
     * Whether the API would carry the token over http to a host other than the loopback one, or is
     * no address at all.
     */
    private static boolean inTheClear(final String api) {
        final URI address;
        try {
            address = new URI(api);
        } catch (URISyntaxException ex) {
            // Another parser might read a host here that this one does not: refused, not guessed.
            return true;
        }
        final String host = address.getHost();
        return "http".equalsIgnoreCase(address.getScheme())
                && (host == null || !ForgejoInstance.loopback(host.toLowerCase(Locale.ROOT)));
    }

    /** The client of the target's instance, its every request ending within this one call. */
    private Forgejo oneCall(final Target target) {
        if (target.api().isBlank())
            throw new IllegalArgumentException(
                    "Target.api is required: Forgejo has no public default API");
        if (inTheClear(target.api()))
            throw new IllegalArgumentException(
                    "Target.api must be an address, and over http name the loopback interface"
                            + " (127.0.0.1, [::1] or localhost); any other host needs https");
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
}
