package org.fuin.porelo.build.github.issues;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.UnlistedList;
import org.fuin.porelo.issues.api.UnlistedPage;
import org.jspecify.annotations.Nullable;

/**
 * Reads the open issues of several repositories not on a board in one call: each repository's list
 * on its own, {@link #MOST_AT_ONCE} at a time, and the issues of all of them cut into the pages of
 * one read.
 *
 * <p>The combined result of a read that needs more than one page is held in memory for its
 * follow-up pages, named in the cursor by a random id that only the credential which made it can
 * use, until {@link #KEPT_FOR} after it was made, and at most {@link #MOST_HELD} reads at once, the
 * oldest dropped first. The lock covers only what is kept, never a request to GitHub.
 */
final class UnlistedReads {

    /**
     * The most repositories read at once: a quiet board's lists each cost one request's time, so a
     * board of two dozen repositories answers in one round; GitHub allows a hundred requests in
     * flight, and its secondary limit, should it answer, turns the rest to one at a time.
     */
    static final int MOST_AT_ONCE = 24;

    /** The most reads held for their follow-up pages. */
    static final int MOST_HELD = 8;

    /** How long a read is held after it was made. */
    static final Duration KEPT_FOR = Duration.ofMinutes(5);

    /** The most bytes of answered issues one held read may hold. */
    static final long MOST_HELD_BYTES = 64L << 20;

    /** The longest the call waits out GitHub's secondary limit before reading on one by one. */
    static final Duration MOST_BACKOFF = Duration.ofSeconds(10);

    /** The time a call keeps after waiting out a limit, for its own answer. */
    static final Duration MARGIN = Duration.ofSeconds(5);

    /** The bytes of a page kept for its own members and the lists a last page answers. */
    private static final long RESERVED_BYTES = 64L << 10;

    private static final String KIND = "l";

    private final Pace pace;

    private final BoardReads reads;

    private final BoardChanges changes;

    private final SecureRandom random = new SecureRandom();

    private final Map<String, Held> held = new LinkedHashMap<>();

    private final Consumer<String> log;

    /**
     * Constructor.
     *
     * @param pace The pace every request goes through, whose clock times the held reads.
     * @param reads Reads one repository's list.
     * @param changes The board's change tokens, whose key names the call's credential.
     */
    UnlistedReads(final Pace pace, final BoardReads reads, final BoardChanges changes) {
        this(pace, reads, changes, line -> {});
    }

    /**
     * Constructor.
     *
     * @param pace The pace every request goes through, whose clock times the held reads.
     * @param reads Reads one repository's list.
     * @param changes The board's change tokens, whose key names the call's credential.
     * @param log Takes one line per first page: where its time went.
     */
    UnlistedReads(
            final Pace pace,
            final BoardReads reads,
            final BoardChanges changes,
            final Consumer<String> log) {
        this.pace = pace;
        this.reads = reads;
        this.changes = changes;
        this.log = log;
    }

    /** What a read holds for its follow-up pages. */
    private record Held(
            String holder,
            String board,
            List<String> scopes,
            List<TrackerIssue> issues,
            List<UnlistedList> lists,
            Instant at) {}

    /** One repository's list: its issues, and how it came out. */
    private record Listed(List<TrackerIssue> issues, UnlistedList list) {}

    /**
     * Reads one page.
     *
     * @param call The call.
     * @param board The board's scope.
     * @param scopes The repositories' scopes.
     * @param since Each repository's change token, for those that have one.
     * @param cursor Where the page starts, or null for the first.
     * @return The page.
     * @throws ForgeIssuesRefused For the board GitHub does not show, or when GitHub's rate limit
     *     would hit every list; a limit or failure of one repository alone refuses its list.
     * @throws IllegalArgumentException When the cursor is no cursor of this read.
     */
    UnlistedPage page(
            final IssueCall call,
            final String board,
            final List<String> scopes,
            final Map<String, String> since,
            final @Nullable String cursor) {
        final String holder = changes.key(call, "", "unlisted", board).holder();
        if (cursor != null) {
            return following(holder, board, scopes, cursor);
        }
        // The board is looked at before any list, so one GitHub does not show fails the call.
        final References.Project project = References.project(board);
        final long start = System.nanoTime();
        call.meter().during(() -> changes.fields(call, project));
        final long looked = System.nanoTime();
        final Map<String, Long> times = new java.util.concurrent.ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicLong membersTook =
                new java.util.concurrent.atomic.AtomicLong(-1);
        final List<Listed> all = readAll(call, board, scopes, since, times, membersTook);
        log.accept(times(looked - start, membersTook.get(), times, System.nanoTime() - start));
        final List<TrackerIssue> issues = new ArrayList<>();
        final List<UnlistedList> lists = new ArrayList<>();
        long bytes = 0;
        for (final Listed each : all) {
            lists.add(each.list());
            for (final TrackerIssue issue : each.issues()) {
                issues.add(issue);
                bytes += IssueAnswers.bytes(issue);
            }
        }
        if (bytes > MOST_HELD_BYTES) {
            throw IssueCall.unreachable();
        }
        final Instant now = pace.clock().instant();
        final String id = hold(new Held(holder, board, List.copyOf(scopes), issues, lists, now));
        return cut(id, issues, lists, 0);
    }

    private UnlistedPage following(
            final String holder,
            final String board,
            final List<String> scopes,
            final String cursor) {
        final String[] parts = cursor.split("\\|", 3);
        int offset = -1;
        if (parts.length == 3 && KIND.equals(parts[0])) {
            try {
                offset = Integer.parseInt(parts[2]);
            } catch (final NumberFormatException e) {
                offset = -1;
            }
        }
        final @Nullable Held read = offset < 0 ? null : named(parts[1], holder, board, scopes);
        if (read == null || offset > read.issues().size()) {
            // A read dropped, made by another credential or for other repositories.
            throw new IllegalArgumentException("cursor is no cursor of this read");
        }
        return cut(parts[1], read.issues(), read.lists(), offset);
    }

    /** Cuts the page that starts at an offset: at most 100 issues and a page's bytes. */
    private static UnlistedPage cut(
            final String id,
            final List<TrackerIssue> issues,
            final List<UnlistedList> lists,
            final int from) {
        long bytes = 0;
        int end = from;
        while (end < issues.size() && end - from < IssuePage.MAX_ISSUES) {
            final long next = IssueAnswers.bytes(issues.get(end));
            if (end > from && bytes + next > IssueAnswers.MOST_PAGE_BYTES - RESERVED_BYTES) {
                break;
            }
            if (end == from && next > IssueAnswers.MOST_PAGE_BYTES - RESERVED_BYTES) {
                throw new IllegalStateException("one issue alone is more than a page may answer");
            }
            bytes += next;
            end++;
        }
        final boolean last = end >= issues.size();
        return new UnlistedPage(
                issues.subList(from, end),
                last ? null : KIND + "|" + id + "|" + end,
                last ? lists : List.of());
    }

    private String hold(final Held read) {
        final byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        final String id = HexFormat.of().formatHex(bytes);
        synchronized (this) {
            drop(read.at());
            held.put(id, read);
            drop(read.at());
        }
        return id;
    }

    private synchronized @Nullable Held named(
            final String id, final String holder, final String board, final List<String> scopes) {
        drop(pace.clock().instant());
        final @Nullable Held read = held.get(id);
        if (read == null
                || !read.holder().equals(holder)
                || !read.board().equals(board)
                || !read.scopes().equals(scopes)) {
            return null;
        }
        return read;
    }

    /** Drops what the bounds no longer let keep, the oldest first; under the lock. */
    private void drop(final Instant now) {
        final Iterator<Held> eldest = held.values().iterator();
        while (eldest.hasNext()) {
            final Held read = eldest.next();
            if (!now.isBefore(read.at().plus(KEPT_FOR)) || held.size() > MOST_HELD) {
                eldest.remove();
            }
        }
    }

    /**
     * Reads every repository's list, {@link #MOST_AT_ONCE} at a time on virtual threads, all of
     * them ended by the call's deadline.
     */
    private List<Listed> readAll(
            final IssueCall call,
            final String board,
            final List<String> scopes,
            final Map<String, String> since,
            final Map<String, Long> times,
            final java.util.concurrent.atomic.AtomicLong membersTook) {
        final Members members =
                new Members(
                        () -> {
                            final long asked = System.nanoTime();
                            try {
                                return reads.boardMembers(call, board, scopes);
                            } finally {
                                membersTook.set(System.nanoTime() - asked);
                            }
                        });
        final Semaphore slots = new Semaphore(MOST_AT_ONCE);
        final AtomicBoolean oneAtATime = new AtomicBoolean();
        final ReentrantLock alone = new ReentrantLock();
        final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            final List<Future<Listed>> futures = new ArrayList<>();
            for (final String scope : scopes) {
                futures.add(
                        pool.submit(
                                () ->
                                        call.meter()
                                                .during(
                                                        () -> {
                                                            final long began = System.nanoTime();
                                                            try {
                                                                return slotted(
                                                                        call,
                                                                        scope,
                                                                        board,
                                                                        since.get(scope),
                                                                        members,
                                                                        slots,
                                                                        oneAtATime,
                                                                        alone);
                                                            } finally {
                                                                times.put(
                                                                        scope,
                                                                        System.nanoTime() - began);
                                                            }
                                                        })));
            }
            final List<Listed> all = new ArrayList<>();
            for (final Future<Listed> future : futures) {
                all.add(await(call, future));
            }
            return all;
        } finally {
            // Whatever has not ended is stopped: a failed call leaves no read running.
            pool.shutdownNow();
        }
    }

    private Listed await(final IssueCall call, final Future<Listed> future) {
        final Duration left = Duration.between(pace.clock().instant(), call.deadline());
        try {
            return future.get(Math.max(0, left.toMillis()), TimeUnit.MILLISECONDS);
        } catch (final TimeoutException e) {
            throw IssueCall.unreachable();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw IssueCall.unreachable();
        } catch (final ExecutionException e) {
            final Throwable cause = e.getCause();
            if (cause instanceof RuntimeException failure) {
                throw failure;
            }
            if (cause instanceof Error failure) {
                throw failure;
            }
            throw new IllegalStateException(cause);
        }
    }

    /** Where a first page's time went: the board's look, its members, the slowest lists. */
    private static String times(
            final long look, final long members, final Map<String, Long> lists, final long all) {
        final StringBuilder line =
                new StringBuilder("unlisted times: look ")
                        .append(look / 1_000_000)
                        .append(" ms, members ")
                        .append(members < 0 ? "not asked" : members / 1_000_000 + " ms")
                        .append(", lists");
        lists.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(5)
                .forEach(
                        each ->
                                line.append(' ')
                                        .append(each.getKey().replaceFirst("^https://[^/]+/", ""))
                                        .append(' ')
                                        .append(each.getValue() / 1_000_000)
                                        .append(" ms"));
        return line.append(" of ")
                .append(lists.size())
                .append(", all ")
                .append(all / 1_000_000)
                .append(" ms")
                .toString();
    }

    /**
     * Reads one repository's list in one of the slots; once GitHub's rate limit has answered (its
     * secondary limit is one that concurrency causes), one repository at a time, and the one it
     * answered is read again after the hold, if that is short.
     */
    private Listed slotted(
            final IssueCall call,
            final String scope,
            final String board,
            final @Nullable String token,
            final Members members,
            final Semaphore slots,
            final AtomicBoolean oneAtATime,
            final ReentrantLock alone) {
        try {
            slots.acquire();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw IssueCall.unreachable();
        }
        try {
            try {
                return attempt(call, scope, board, token, members, oneAtATime.get(), alone);
            } catch (final ForgeIssuesRefused limited) {
                // A limit of GitHub's, secondary or not, holds every request of the token, so a
                // read of another repository meets the same hold; a hold that ends soon is waited
                // out once, one by one, any longer one fails the call.
                if (limited.reason() != ForgeIssuesRefused.Reason.RATE_LIMITED) {
                    throw limited;
                }
                oneAtATime.set(true);
                final @Nullable Duration held = pace.held(call);
                final Duration wait = held == null ? Duration.ZERO : held;
                final Instant after = pace.clock().instant().plus(wait).plus(MARGIN);
                if (wait.compareTo(MOST_BACKOFF) > 0 || !after.isBefore(call.deadline())) {
                    throw limited;
                }
                pause(wait);
                // A second limit fails the call: GitHub is not to be asked more of now.
                return attempt(call, scope, board, token, members, true, alone);
            }
        } finally {
            slots.release();
        }
    }

    private Listed attempt(
            final IssueCall call,
            final String scope,
            final String board,
            final @Nullable String token,
            final Members members,
            final boolean serial,
            final ReentrantLock alone) {
        if (!serial) {
            return list(call, scope, board, token, members);
        }
        alone.lock();
        try {
            return list(call, scope, board, token, members);
        } finally {
            alone.unlock();
        }
    }

    private static void pause(final Duration wait) {
        try {
            Thread.sleep(wait);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw IssueCall.unreachable();
        }
    }

    /**
     * One repository's list, all its pages; a refusal of this repository alone refuses its list.
     */
    private Listed list(
            final IssueCall call,
            final String scope,
            final String board,
            final @Nullable String token,
            final Members members) {
        try {
            IssuePage page = reads.unlisted(call, scope, board, null, token, members);
            if (page.unchanged()) {
                return new Listed(
                        List.of(),
                        new UnlistedList(scope, true, false, List.of(), page.changes(), null));
            }
            final List<TrackerIssue> issues = new ArrayList<>(page.issues());
            while (page.cursor() != null) {
                page = reads.unlisted(call, scope, board, page.cursor(), null, members);
                issues.addAll(page.issues());
            }
            return new Listed(
                    issues, new UnlistedList(scope, false, false, List.of(), page.changes(), null));
        } catch (final ForgeIssuesRefused refused) {
            if (refused.reason() == ForgeIssuesRefused.Reason.RATE_LIMITED) {
                // The limit would hit every list.
                throw refused;
            }
            return new Listed(
                    List.of(),
                    new UnlistedList(
                            scope, false, false, List.of(), null, refused.reason().name()));
        }
    }

    /**
     * The board's issues, taken once for all the repositories' reads that ask: the first asks, the
     * others wait for its answer, and a failure is every asker's.
     */
    private static final class Members implements Supplier<@Nullable Set<String>> {

        private final Supplier<@Nullable Set<String>> source;

        private final ReentrantLock lock = new ReentrantLock();

        private boolean asked;

        private @Nullable Set<String> answer;

        private @Nullable RuntimeException failure;

        Members(final Supplier<@Nullable Set<String>> source) {
            this.source = source;
        }

        @Override
        public @Nullable Set<String> get() {
            lock.lock();
            try {
                if (!asked) {
                    asked = true;
                    try {
                        answer = source.get();
                    } catch (final RuntimeException e) {
                        failure = e;
                    }
                }
                final @Nullable RuntimeException failed = failure;
                if (failed != null) {
                    throw failed;
                }
                return answer;
            } finally {
                lock.unlock();
            }
        }
    }
}
