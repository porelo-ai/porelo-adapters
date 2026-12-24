package org.fuin.porelo.issues.api;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import org.fuin.porelo.build.api.AdapterText;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledService;
import org.fuin.porelo.contracts.adapter.issues.IssuesClient;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ErrorKind;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.FetchedAttachment;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.jspecify.annotations.Nullable;

/**
 * The installed issue tracker adapter: found in the catalog by the issues service it offers,
 * started on an owner-only socket, checked to hold that service to {@link IssuesContract#CONTRACT},
 * and asked about boards through {@link InstalledIssueTracker}. One adapter process serves every
 * board opened here, so GitHub's pace is kept in one place for all of them.
 *
 * <p>Each board has a line of its own to that process, through {@link InstalledService}, which
 * starts the adapter again when its process has ended. Calls of one board go one at a time, so that
 * a poll beside a write waits for it; calls of different boards do not wait for each other, and one
 * that breaks off ends its own line alone. A read is asked as a stream, a call takes at most {@link
 * InstalledIssueTracker#MOST_REPLIES} replies, and it ends a while after its own time even when the
 * adapter hangs.
 *
 * <p>A write whose request is out is never cut by {@link #close()}: close marks the trackers
 * closed, so no write starts after it, waits a while for the writes out, and logs any still out
 * when that wait ends before it ends the adapter. A write marks itself out before it reads whether
 * the trackers are closed, so none slips between the two.
 */
public final class InstalledIssueTrackers implements IssueTrackers, AutoCloseable {

    private static final String SERVICE = IssuesContract.CONTRACT.service();

    /** How long close waits for the writes out, before the factor of the services. */
    private static final Duration LAST_WRITES = Duration.ofSeconds(30);

    private static final System.Logger LOG =
            System.getLogger(InstalledIssueTrackers.class.getName());

    private static final String NO_TURN =
            "Another call of the board took the whole time; nothing was sent";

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
     * Finds the adapter in the running account's catalog as {@link #InstalledIssueTrackers(String,
     * Path, LimitFactors)} does, and hands the caller's trace on with every call.
     *
     * @param implementation The adapter's name, or {@code null} to take the only one offering the
     *     issues service.
     * @param socket Where it creates its socket; in an owner-only directory.
     * @param limits The factors its time limits follow.
     * @param tracer Asked once for each call, on the caller's thread, for the trace to send.
     * @throws BuildReaderException As the constructor without a tracer.
     */
    public InstalledIssueTrackers(
            final @Nullable String implementation,
            final Path socket,
            final LimitFactors limits,
            final ClientTracer tracer) {
        this(implementation, AdapterDirectory.account(), socket, limits, tracer);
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
        this(new Adapter(implementation, catalog, socket, limits), limits);
    }

    /**
     * Finds the adapter in the given catalog as {@link #InstalledIssueTrackers(String,
     * AdapterDirectory, Path, LimitFactors)} does, and hands the caller's trace on with every call.
     *
     * @param implementation The adapter's name, or {@code null} to take the only one offering the
     *     issues service.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; in an owner-only directory.
     * @param limits The factors its time limits follow.
     * @param tracer Asked once for each call, on the caller's thread, for the trace to send.
     * @throws BuildReaderException As the constructor without a tracer.
     */
    public InstalledIssueTrackers(
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final ClientTracer tracer) {
        this(new Adapter(implementation, catalog, socket, limits, tracer), limits);
    }

    private InstalledIssueTrackers(final Adapter adapter, final LimitFactors limits) {
        this.adapter = adapter;
        this.limits = limits;
        try {
            adapter.description().checkedFor(SERVICE, List.of(IssuesContract.CONTRACT));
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

    /**
     * Answers the name of the adapter's product to show to a person, as its describe gives it.
     *
     * @return The name, or {@code null} where the adapter gives none; {@link #implementation()} is
     *     then what can be shown.
     */
    public @Nullable String displayName() {
        return adapter.description().facts().displayName();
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
        return reached(adapter.line(access, board), access, board);
    }

    private InstalledIssueTracker reached(
            final InstalledIssueTracker.Line line, final Access access, final BoardRef board) {
        return new InstalledIssueTracker(
                line,
                access,
                board,
                // A call that answers once is cut off where a read is: a slow tracker is no fault.
                limits.services(InstalledIssueTracker.READ.plus(InstalledIssueTracker.HANGS)),
                limits.call(),
                limits.services(InstalledIssueTracker.READ.plus(InstalledIssueTracker.HANGS)),
                limits.services(InstalledIssueTracker.HANGS),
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
            final ReentrantLock turn = adapter.turn(access, board);
            if (left(
                            turn,
                            limits.services(
                                    InstalledIssueTracker.READ.plus(InstalledIssueTracker.HANGS)))
                    == null) {
                throw new TrackerException(new Failure.Unreachable(NO_TURN));
            }
            try (InstalledIssueTracker tracker = reached(access, board)) {
                return tracker.read(view, progress);
            } finally {
                turn.unlock();
            }
        }

        @Override
        public List<BatchResult> execute(final List<Batch> batches, final Duration within) {
            if (!writeStarts()) {
                throw new TrackerException(
                        new Failure.Unreachable(
                                "The issue tracker adapter is closed; nothing was sent"));
            }
            try {
                final ReentrantLock turn = adapter.turn(access, board);
                final @Nullable Duration left = left(turn, within);
                if (left == null) {
                    return batches.stream()
                            .<BatchResult>map(
                                    each ->
                                            new BatchResult.NotWritten(
                                                    each.id(),
                                                    null,
                                                    new Failure.Unreachable(NO_TURN)))
                            .toList();
                }
                try (InstalledIssueTracker tracker = reached(access, board)) {
                    return tracker.execute(batches, left);
                } finally {
                    turn.unlock();
                }
            } finally {
                writeEnded();
            }
        }

        @Override
        public URI attach(
                final IssueRef issue, final Path file, final String name, final String type) {
            if (!writeStarts()) {
                throw new TrackerException(
                        new Failure.Unreachable(
                                "The issue tracker adapter is closed; nothing was sent"));
            }
            try {
                return apart(tracker -> tracker.attach(issue, file, name, type));
            } finally {
                writeEnded();
            }
        }

        @Override
        public FetchedAttachment fetch(final IssueRef issue, final URI address, final Path into) {
            if (isClosed()) {
                throw new TrackerException(
                        new Failure.Unreachable("The issue tracker adapter is closed"));
            }
            return apart(tracker -> tracker.fetch(issue, address, into));
        }

        /** Runs a transfer on a line of its own, so the board's polls and writes go on. */
        private <T> T apart(final Function<IssueTracker, T> transfer) {
            try (InstalledService.Line line = adapter.fresh();
                    InstalledIssueTracker tracker = reached(adapter.over(line), access, board)) {
                return transfer.apply(tracker);
            }
        }

        /**
         * Waits for the board's turn, so that a call whose caller gave up is never sent late.
         *
         * @return What is left of the time with the turn taken; null without it.
         */
        private static @Nullable Duration left(final ReentrantLock turn, final Duration within) {
            final long asked = System.nanoTime();
            try {
                if (!turn.tryLock(within.toNanos(), TimeUnit.NANOSECONDS)) {
                    return null;
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            final Duration left = within.minusNanos(System.nanoTime() - asked);
            if (left.toMillis() <= 0) {
                turn.unlock();
                return null;
            }
            return left;
        }
    }

    /**
     * The adapter's process, started and started again as every installed service is, and the line
     * of each board.
     */
    private static final class Adapter extends InstalledService {

        /** Where a board is: its tracker's address, null for the tracker's own, and its name. */
        private record At(@Nullable URI api, BoardRef board) {}

        Adapter(
                final @Nullable String implementation,
                final AdapterDirectory catalog,
                final Path socket,
                final LimitFactors limits) {
            super(SERVICE, implementation, catalog, socket, limits);
        }

        Adapter(
                final @Nullable String implementation,
                final AdapterDirectory catalog,
                final Path socket,
                final LimitFactors limits,
                final ClientTracer tracer) {
            super(SERVICE, implementation, catalog, socket, limits, tracer);
        }

        /** The line of each board called so far, kept until the service closes. */
        private final Map<At, Line> lines = new ConcurrentHashMap<>();

        /** Whose turn it is on each board's line, in the order they asked. */
        private final Map<At, ReentrantLock> turns = new ConcurrentHashMap<>();

        /** The turn a call of a board takes before its line, whose own queue knows no time. */
        ReentrantLock turn(final Access access, final BoardRef board) {
            return turns.computeIfAbsent(
                    new At(access.api(), board), opened -> new ReentrantLock(true));
        }

        /** The line of a board, the same for every tracker of it; its calls go in turn. */
        InstalledIssueTracker.Line line(final Access access, final BoardRef board) {
            return over(lines.computeIfAbsent(new At(access.api(), board), opened -> line()));
        }

        /** A line of its own for one transfer, which its caller closes. */
        Line fresh() {
            return line();
        }

        /** How a tracker asks over a line of the adapter. */
        InstalledIssueTracker.Line over(final Line line) {
            return new InstalledIssueTracker.Line() {
                @Override
                public <A> A call(
                        final String token, final InstalledIssueTracker.Asking<A> asking) {
                    return line.asked(token, false, client -> asking.ask(new IssuesClient(client)));
                }

                @Override
                public <A extends WireRecord> void stream(
                        final String token,
                        final boolean write,
                        final InstalledIssueTracker.Streaming<A> streaming,
                        final Consumer<InstalledIssueTracker.Event<A>> each) {
                    // Judged once all have arrived: a wrong answer leaves the line as it is.
                    line.asked(token, write, client -> gathered(client, streaming)).forEach(each);
                }

                @Override
                public void abandon() {
                    // The line closes its own connection when a call breaks off; the adapter stays.
                }
            };
        }

        private static <A extends WireRecord> List<InstalledIssueTracker.Event<A>> gathered(
                final HttpClient client, final InstalledIssueTracker.Streaming<A> streaming)
                throws CallFailedException {
            final List<InstalledIssueTracker.Event<A>> events = new ArrayList<>();
            final HttpClient.@Nullable Answered<A> last =
                    streaming.ask(
                            client,
                            answered ->
                                    events.add(new InstalledIssueTracker.Event<>(answered, false)));
            if (last != null) {
                events.add(new InstalledIssueTracker.Event<>(last, true));
            }
            return events;
        }

        @Override
        protected RuntimeException outcomeUnknown() {
            // The tracker answers every command of a batch whose results did not arrive unknown.
            return new BuildReaderException("The adapter's answer did not arrive");
        }

        @Override
        protected RuntimeException contractRefusal(
                final String errorName,
                final Map<String, @Nullable Object> said,
                final @Nullable String token) {
            // The tracker makes the interface's errors what its caller expects, without the token.
            return new ContractException(errorName, ErrorKind.FAILED.status(), said);
        }
    }
}
