package org.fuin.porelo.build.github.issues;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * Runs the reads of one call side by side, at most {@link #AT_ONCE} at a time on virtual threads,
 * none begun at or after the time given.
 *
 * <p>A failure of any task, GitHub's rate limits among them, ends the run: the tasks running end,
 * none is begun after it, and the first failure is thrown with the others added as suppressed. No
 * task is run again and nothing is waited for here: the pace is the one gate for GitHub's limits,
 * and a refusal for the rate reaches the caller with GitHub's wait.
 */
public final class ParallelReads {

    /** The most tasks running at once, GitHub's advice for requests made concurrently. */
    static final int AT_ONCE = 4;

    private final Pace pace;

    private final int atOnce;

    /**
     * Constructor.
     *
     * @param pace The pace whose clock the run uses.
     */
    public ParallelReads(final Pace pace) {
        this(pace, AT_ONCE);
    }

    /**
     * Constructor for reads that may run more at once than {@link #AT_ONCE}.
     *
     * @param pace The pace whose clock and way to wait the run uses.
     * @param atOnce The most tasks running at once.
     */
    ParallelReads(final Pace pace, final int atOnce) {
        this.pace = pace;
        this.atOnce = atOnce;
    }

    /**
     * Runs the tasks.
     *
     * @param call The call, whose meter counts every request the tasks make.
     * @param tasks The tasks.
     * @param until When no task is begun any more.
     * @return Whether every task has run to its end, not left unbegun for the time.
     */
    public boolean run(final IssueCall call, final List<Runnable> tasks, final Instant until) {
        final ConcurrentLinkedQueue<Integer> waiting = new ConcurrentLinkedQueue<>();
        for (int task = 0; task < tasks.size(); task++) {
            waiting.add(task);
        }
        final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        final AtomicBoolean stop = new AtomicBoolean();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int worker = 0; worker < Math.min(atOnce, tasks.size()); worker++) {
                workers.execute(
                        pace.carried()
                                .apply(() -> work(call, tasks, waiting, failures, stop, until)));
            }
        }
        if (!failures.isEmpty()) {
            throw thrown(new ArrayList<>(failures));
        }
        return waiting.isEmpty();
    }

    /**
     * Opens lanes that take reads while the caller makes reads of its own, each read begun as soon
     * as a lane is free: the caller's own reads count as one of the {@link #AT_ONCE}, so the lanes
     * are one fewer.
     *
     * @param call The call, whose meter counts every request the reads make.
     * @param until When no read is begun any more.
     * @return The lanes, which the caller ends with {@link Lanes#close()}.
     */
    public Lanes open(final IssueCall call, final Instant until) {
        final int lanes = Math.max(1, atOnce - 1);
        return new Lanes(call, until, lanes, lanes);
    }

    /**
     * Opens lanes as {@link #open(IssueCall, Instant)} does, with as many lanes as given beside the
     * caller's own reads, whatever this run's most at once.
     *
     * @param call The call, whose meter counts every request the reads make.
     * @param until When no read is begun any more.
     * @param lanes How many reads the lanes run at once.
     * @param graphQlAtOnce How many of them may be reads {@link Lanes#addGraphQl} queued.
     * @return The lanes, which the caller ends with {@link Lanes#close()}.
     */
    public Lanes open(
            final IssueCall call, final Instant until, final int lanes, final int graphQlAtOnce) {
        return new Lanes(call, until, lanes, graphQlAtOnce);
    }

    /**
     * Reads queued while the caller still reads, at most a set number at once. A failure of any
     * read ends the lanes as {@link #run} ends its tasks: none is begun after it, and {@link
     * #close()} throws it. A read may queue further reads.
     */
    public final class Lanes implements AutoCloseable {

        private final IssueCall call;

        private final Instant until;

        private final Semaphore free;

        /** Held by a GraphQL read before it takes a lane, so one waiting holds no lane. */
        private final Semaphore graphQl;

        private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

        private final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();

        private final AtomicBoolean stop = new AtomicBoolean();

        private final AtomicInteger unbegun = new AtomicInteger();

        /** The reads queued and not yet ended, guarded by itself. */
        private final int[] outstanding = new int[1];

        private Lanes(
                final IssueCall call,
                final Instant until,
                final int lanes,
                final int graphQlAtOnce) {
            if (lanes < 1 || graphQlAtOnce < 1) {
                throw new IllegalArgumentException("Expected at least one lane");
            }
            this.call = call;
            this.until = until;
            this.free = new Semaphore(lanes, true);
            this.graphQl = new Semaphore(Math.min(lanes, graphQlAtOnce), true);
        }

        /**
         * Queues a read, begun when a lane is free.
         *
         * @param read The read.
         */
        public void add(final Runnable read) {
            queue(read, false);
        }

        /**
         * Queues a GraphQL read, begun when a lane is free and fewer GraphQL reads than the lanes'
         * cap run.
         *
         * @param read The read.
         */
        public void addGraphQl(final Runnable read) {
            queue(read, true);
        }

        private void queue(final Runnable read, final boolean isGraphQl) {
            if (stop.get()) {
                // A read failed or the call stops: what it would read is thrown away anyway.
                unbegun.incrementAndGet();
                return;
            }
            synchronized (outstanding) {
                outstanding[0]++;
            }
            try {
                workers.execute(pace.carried().apply(() -> lane(read, isGraphQl)));
            } catch (final RuntimeException | Error e) {
                ended();
                throw e;
            }
        }

        private void ended() {
            synchronized (outstanding) {
                outstanding[0]--;
                outstanding.notifyAll();
            }
        }

        /** {@return whether a read failed, so the caller may stop its own reads early} */
        public boolean failed() {
            return stop.get();
        }

        private void lane(final Runnable read, final boolean isGraphQl) {
            try {
                laneTaken(read, isGraphQl);
            } finally {
                ended();
            }
        }

        private void laneTaken(final Runnable read, final boolean isGraphQl) {
            try {
                if (isGraphQl) {
                    graphQl.acquire();
                }
                try {
                    free.acquire();
                } catch (final InterruptedException e) {
                    if (isGraphQl) {
                        graphQl.release();
                    }
                    throw e;
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                failures.add(new IllegalStateException("a read was interrupted", e));
                stop.set(true);
                return;
            }
            try {
                if (stop.get() || !pace.clock().instant().isBefore(until)) {
                    unbegun.incrementAndGet();
                    return;
                }
                // The meter is a thread's own, so each lane is told of its call's bytes.
                call.meter()
                        .during(
                                () -> {
                                    read.run();
                                    return Boolean.TRUE;
                                });
            } catch (final RuntimeException | Error e) {
                failures.add(e);
                stop.set(true);
            } finally {
                free.release();
                if (isGraphQl) {
                    graphQl.release();
                }
            }
        }

        /** Stops beginning reads; the reads running end. */
        public void stop() {
            stop.set(true);
        }

        /**
         * Waits for every read queued to end, those the reads queued among them.
         *
         * @return Whether every read has run to its end, none left unbegun for the time.
         * @throws RuntimeException The first failure of a read, the others added as suppressed.
         */
        public boolean finish() {
            synchronized (outstanding) {
                while (outstanding[0] > 0) {
                    try {
                        outstanding.wait();
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                        stop.set(true);
                        failures.add(new IllegalStateException("the wait was interrupted", e));
                        break;
                    }
                }
            }
            workers.close();
            if (!failures.isEmpty()) {
                throw thrown(new ArrayList<>(failures));
            }
            return unbegun.get() == 0;
        }

        /** Waits for the reads running to end, without throwing their failures. */
        @Override
        public void close() {
            workers.close();
        }
    }

    private void work(
            final IssueCall call,
            final List<Runnable> tasks,
            final ConcurrentLinkedQueue<Integer> waiting,
            final ConcurrentLinkedQueue<Throwable> failures,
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
                failures.add(e);
                stop.set(true);
            }
        }
    }

    private static RuntimeException thrown(final List<Throwable> all) {
        final Throwable first = all.getFirst();
        for (final Throwable other : all.subList(1, all.size())) {
            first.addSuppressed(other);
        }
        if (first instanceof Error error) {
            throw error;
        }
        return (RuntimeException) first;
    }
}
