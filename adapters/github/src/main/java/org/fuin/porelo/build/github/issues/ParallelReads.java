package org.fuin.porelo.build.github.issues;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * Runs the reads of one call side by side, at most {@link #AT_ONCE} at a time on virtual threads,
 * none begun at or after the time given.
 *
 * <p>A task may be run again after GitHub refused it, so it keeps where it stood and goes on from
 * there. When GitHub answers with its secondary rate limit, the tasks running end, and the task
 * refused and every task not yet begun run one after another, none before the wait GitHub named; a
 * primary rate limit, as any other failure, fails the run. The first failure is thrown with the
 * others added as suppressed.
 */
final class ParallelReads {

    /** The most tasks running at once, GitHub's advice for requests made concurrently. */
    static final int AT_ONCE = 4;

    /** The most times one task is held back by the secondary limit before the run fails. */
    static final int MOST_PAUSES = 3;

    private final Pace pace;

    /**
     * Constructor.
     *
     * @param pace The pace whose clock and way to wait the run uses.
     */
    ParallelReads(final Pace pace) {
        this.pace = pace;
    }

    /** One task that failed, and the wait GitHub named when it was the secondary limit. */
    private record Failure(Throwable error, @Nullable Duration pause, boolean held, int task) {}

    /**
     * Runs the tasks.
     *
     * @param call The call, whose meter counts every request the tasks make.
     * @param tasks The tasks, each safe to run again from where it stood.
     * @param until When no task is begun any more.
     * @return Whether every task has run to its end, not left unbegun for the time.
     */
    boolean run(final IssueCall call, final List<Runnable> tasks, final Instant until) {
        final ConcurrentLinkedQueue<Integer> waiting = new ConcurrentLinkedQueue<>();
        for (int task = 0; task < tasks.size(); task++) {
            waiting.add(task);
        }
        final ConcurrentLinkedQueue<Failure> failures = new ConcurrentLinkedQueue<>();
        final AtomicBoolean stop = new AtomicBoolean();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int worker = 0; worker < Math.min(AT_ONCE, tasks.size()); worker++) {
                workers.execute(() -> work(call, tasks, waiting, failures, stop, until));
            }
        }
        final List<Failure> refused = new ArrayList<>();
        final List<Failure> broken = new ArrayList<>();
        sort(failures, refused, broken);
        if (!broken.isEmpty()) {
            throw thrown(broken, refused);
        }
        // A task must end every run in one of the three: run to its end, refused, or unbegun.
        refused.sort((a, b) -> Integer.compare(a.task, b.task));
        boolean complete = refused.isEmpty() && waiting.isEmpty();
        if (!complete) {
            complete = serially(call, tasks, refused, waiting, until);
        }
        return complete;
    }

    private void work(
            final IssueCall call,
            final List<Runnable> tasks,
            final ConcurrentLinkedQueue<Integer> waiting,
            final ConcurrentLinkedQueue<Failure> failures,
            final AtomicBoolean stop,
            final Instant until) {
        while (!stop.get() && pace.clock().instant().isBefore(until)) {
            final @Nullable Integer task = waiting.poll();
            if (task == null) {
                return;
            }
            try {
                // The meter is a thread's own, so each worker is told of its call's bytes.
                call.meter()
                        .during(
                                () -> {
                                    tasks.get(task).run();
                                    return Boolean.TRUE;
                                });
            } catch (final RuntimeException | Error e) {
                failures.add(failure(e, task));
                stop.set(true);
            }
        }
    }

    private static Failure failure(final Throwable error, final int task) {
        final @Nullable Duration secondary = secondary(error);
        if (secondary != null) {
            return new Failure(error, secondary, false, task);
        }
        final boolean held =
                error instanceof ForgeIssuesRefused refused
                        && refused.reason() == ForgeIssuesRefused.Reason.RATE_LIMITED
                        && refused.getCause() == null;
        return new Failure(
                error,
                held ? Duration.ofSeconds(((ForgeIssuesRefused) error).retryAfterSeconds()) : null,
                held,
                task);
    }

    /**
     * Returns the wait of an answer that is GitHub's secondary rate limit, or null for any other
     * failure: a refusal for the rate whose answer says requests remain or whose words name the
     * secondary limit.
     */
    static @Nullable Duration secondary(final Throwable error) {
        if (!(error instanceof ForgeIssuesRefused refused)
                || refused.reason() != ForgeIssuesRefused.Reason.RATE_LIMITED
                || !(refused.getCause() instanceof GitHubException cause)
                || !cause.rateLimited()) {
            return null;
        }
        final var limit = cause.rateLimit();
        final @Nullable String words =
                cause.forgeMessage() != null ? cause.forgeMessage() : cause.getMessage();
        final boolean named =
                words != null && words.toLowerCase(java.util.Locale.ROOT).contains("secondary");
        final boolean left = limit != null && limit.remaining() != null && limit.remaining() > 0;
        if (!named && !left) {
            return null;
        }
        final @Nullable Duration wait = cause.delay();
        return wait != null ? wait : Duration.ofSeconds(refused.retryAfterSeconds());
    }

    /** Sorts the failures: those the secondary limit refused, which are run again, and the rest. */
    private static void sort(
            final ConcurrentLinkedQueue<Failure> failures,
            final List<Failure> refused,
            final List<Failure> broken) {
        final boolean secondary = failures.stream().anyMatch(f -> f.pause != null && !f.held);
        for (final Failure failure : failures) {
            // A hold the pace set for the secondary limit refuses the others with no cause of
            // their own; with no secondary answer among them it is a limit as before.
            if ((failure.pause != null && !failure.held) || (failure.held && secondary)) {
                refused.add(failure);
            } else {
                broken.add(failure);
            }
        }
    }

    private static RuntimeException thrown(final List<Failure> broken, final List<Failure> more) {
        final List<Failure> all = new ArrayList<>(broken);
        all.addAll(more);
        final Throwable first = all.getFirst().error;
        for (final Failure other : all.subList(1, all.size())) {
            first.addSuppressed(other.error);
        }
        if (first instanceof Error error) {
            throw error;
        }
        return (RuntimeException) first;
    }

    /** Runs the refused tasks and those not begun one after another, none before its wait. */
    private boolean serially(
            final IssueCall call,
            final List<Runnable> tasks,
            final List<Failure> refused,
            final ConcurrentLinkedQueue<Integer> waiting,
            final Instant until) {
        final boolean limited = !refused.isEmpty();
        final List<Integer> rest = new ArrayList<>();
        Instant notBefore = pace.clock().instant();
        for (final Failure failure : refused) {
            rest.add(failure.task);
            final @Nullable Duration wait = failure.pause;
            if (wait != null) {
                final Instant at = pace.clock().instant().plus(wait);
                notBefore = at.isAfter(notBefore) ? at : notBefore;
            }
        }
        rest.addAll(waiting);
        for (final int task : rest) {
            int pauses = 0;
            while (true) {
                if (!pace.clock().instant().isBefore(until)) {
                    return false;
                }
                final Duration wait = Duration.between(pace.clock().instant(), notBefore);
                if (wait.isPositive()) {
                    if (!pace.clock().instant().plus(wait).isBefore(until)) {
                        return false;
                    }
                    sleep(wait);
                }
                try {
                    call.meter()
                            .during(
                                    () -> {
                                        tasks.get(task).run();
                                        return Boolean.TRUE;
                                    });
                    break;
                } catch (final RuntimeException e) {
                    final Failure again = failure(e, task);
                    if (again.pause == null || (again.held && !limited) || ++pauses > MOST_PAUSES) {
                        throw e;
                    }
                    final Instant at = pace.clock().instant().plus(again.pause);
                    notBefore = at.isAfter(notBefore) ? at : notBefore;
                }
            }
        }
        return true;
    }

    private void sleep(final Duration wait) {
        try {
            pace.sleeper().sleep(wait);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            final ForgeIssuesRefused stopped = IssueCall.unreachable();
            stopped.initCause(e);
            throw stopped;
        }
    }
}
