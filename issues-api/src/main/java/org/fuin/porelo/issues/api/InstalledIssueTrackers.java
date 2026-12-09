package org.fuin.porelo.issues.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.build.api.AdapterText;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledService;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;

/**
 * The installed issue tracker adapter: found in the catalog by the issues service it offers,
 * started on an owner-only socket, checked to hold that service to {@link IssuesContract#ISSUES},
 * and asked about boards through {@link InstalledIssueTracker}. One adapter process and one socket
 * serve every board opened here.
 *
 * <p>Each call goes through the adapter's {@link InstalledService}, which starts the adapter again
 * when its process has ended, over its one connection, one call at a time, so that a poll beside a
 * write waits for it rather than mixing their replies; a read is asked with varlink {@code more},
 * and a call takes at most {@link InstalledIssueTracker#MOST_REPLIES} replies.
 *
 * <p>A write whose request is out is never cut by {@link #close()}: close marks the trackers
 * closed, so no write starts after it, waits a while for the writes out, and logs any still out
 * when that wait ends before it ends the adapter. A write marks itself out before it reads whether
 * the trackers are closed, so none slips between the two.
 */
public final class InstalledIssueTrackers implements IssueTrackers, AutoCloseable {

    private static final String SERVICE = IssuesContract.ISSUES.name();

    /** How long close waits for the writes out, before the factor of the services. */
    private static final Duration LAST_WRITES = Duration.ofSeconds(30);

    private static final System.Logger LOG =
            System.getLogger(InstalledIssueTrackers.class.getName());

    private final Adapter adapter;

    private final LimitFactors limits;

    private final Object lock = new Object();

    private boolean closed;

    private int writing;

    /**
     * Finds the adapter in the running account's catalog ({@link AdapterDirectory#account()}),
     * starts it and checks its describe.
     *
     * @param implementation The adapter's name, or {@code null} to take the only one offering the
     *     issues service.
     * @param socket Where it creates its socket; in an owner-only directory.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When the lookup refuses, the adapter does not start, or its
     *     describe does not hold the issues service to its contract.
     */
    public InstalledIssueTrackers(
            final @Nullable String implementation, final Path socket, final LimitFactors limits) {
        this(implementation, AdapterDirectory.account(), socket, limits);
    }

    /**
     * Finds the adapter in the given catalog, starts it and checks its describe.
     *
     * @param implementation The adapter's name, or {@code null} to take the only one offering the
     *     issues service.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; in an owner-only directory.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When the lookup refuses, the adapter does not start, or its
     *     describe does not hold the issues service to its contract.
     */
    public InstalledIssueTrackers(
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits) {
        this.adapter = new Adapter(implementation, catalog, socket, limits);
        this.limits = limits;
        try {
            adapter.description().checkedFor(SERVICE, List.of(IssuesContract.ISSUES));
        } catch (AdapterRefused ex) {
            adapter.close();
            throw new BuildReaderException(
                    "The adapter "
                            + adapter.implementation()
                            + " does not hold the "
                            + SERVICE
                            + " service to its contract: "
                            + AdapterText.shown(ex.getMessage(), null),
                    ex);
        }
    }

    /**
     * Answers the adapter's name, as the catalog gives it.
     *
     * @return The name.
     */
    public String implementation() {
        return adapter.implementation();
    }

    @Override
    public IssueTracker open(final Access access, final BoardRef board) {
        return new Board(access, board);
    }

    /**
     * Ends the adapter once the writes out have answered or the wait for them ended; no write
     * starts after this.
     */
    @Override
    public void close() {
        final int cut;
        synchronized (lock) {
            closed = true;
            final long end = System.nanoTime() + limits.services(LAST_WRITES).toNanos();
            long left = end - System.nanoTime();
            while (writing > 0 && left > 0) {
                try {
                    lock.wait(Math.max(1, left / 1_000_000));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
                left = end - System.nanoTime();
            }
            cut = writing;
        }
        if (cut > 0) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "issue tracker adapter {0} ended with {1} write(s) still out after {2} s:"
                            + " their outcome is unknown",
                    adapter.implementation(),
                    cut,
                    limits.services(LAST_WRITES).toSeconds());
        }
        adapter.close();
    }

    private boolean writeStarts() {
        synchronized (lock) {
            writing++;
            if (closed) {
                writing--;
                lock.notifyAll();
                return false;
            }
            return true;
        }
    }

    private void writeEnded() {
        synchronized (lock) {
            writing--;
            lock.notifyAll();
        }
    }

    private boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    private InstalledIssueTracker reached(final Access access, final BoardRef board) {
        return new InstalledIssueTracker(
                adapter.line(),
                access,
                board,
                VarlinkClient.deadline(limits),
                InstalledIssueTracker.MOST_REPLIES);
    }

    /** One board of the adapter, reached anew for each call. */
    private final class Board implements IssueTracker {

        private final Access access;

        private final BoardRef board;

        Board(final Access access, final BoardRef board) {
            this.access = access;
            this.board = board;
        }

        @Override
        public <R> R read(final View<R> view, final Progress progress) {
            if (isClosed()) {
                throw new TrackerException(
                        new Failure.Unreachable("The issue tracker adapter is closed"));
            }
            try (InstalledIssueTracker tracker = reached(access, board)) {
                return tracker.read(view, progress);
            }
        }

        @Override
        public List<BatchResult> execute(final List<Batch> batches) {
            if (!writeStarts()) {
                throw new TrackerException(
                        new Failure.Unreachable(
                                "The issue tracker adapter is closed; nothing was sent"));
            }
            try (InstalledIssueTracker tracker = reached(access, board)) {
                return tracker.execute(batches);
            } finally {
                writeEnded();
            }
        }
    }

    /**
     * The adapter's process, started and started again as every installed service is, and the line
     * every tracker's call goes through.
     */
    private static final class Adapter extends InstalledService {

        Adapter(
                final @Nullable String implementation,
                final AdapterDirectory catalog,
                final Path socket,
                final LimitFactors limits) {
            super(SERVICE, implementation, catalog, socket, limits);
        }

        /**
         * The calls through the adapter's one connection, one at a time: replies of two calls on it
         * would mix, the adapter be ended under both, and a write's outcome be lost.
         */
        private final Object calls = new Object();

        /** The line through this service; its calls go over the one connection in turn. */
        InstalledIssueTracker.Line line() {
            return new InstalledIssueTracker.Line() {
                @Override
                public Map<String, Object> call(
                        final String method,
                        final Map<String, Object> parameters,
                        final String token,
                        final boolean write) {
                    synchronized (calls) {
                        return Adapter.this.call(method, parameters, token, write);
                    }
                }

                @Override
                public void callMore(
                        final String method,
                        final Map<String, Object> parameters,
                        final String token,
                        final boolean write,
                        final Duration eachReply,
                        final int mostReplies,
                        final Consumer<Map<String, Object>> each) {
                    final List<Map<String, Object>> replies;
                    synchronized (calls) {
                        replies =
                                Adapter.this.callMore(
                                        method, parameters, token, write, eachReply, mostReplies);
                    }
                    replies.forEach(each);
                }

                @Override
                public void abandon() {
                    // The service closes each call's connection; the adapter stays.
                }
            };
        }

        @Override
        protected RuntimeException outcomeUnknown() {
            // The tracker answers every command of a batch whose results did not arrive unknown.
            return new BuildReaderException("The adapter's answer did not arrive");
        }

        @Override
        protected RuntimeException contractRefusal(
                final String errorName,
                final Map<String, Object> said,
                final @Nullable String token) {
            // The tracker makes the interface's errors what its caller expects, without the token.
            return new VarlinkException(errorName, said);
        }
    }
}
