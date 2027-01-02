package org.fuin.porelo.build.github.issues;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GraphQlCost;
import org.fuin.porelo.forge.github.RateLimit;
import org.fuin.porelo.forge.http.Before;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuesService;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The pace of GitHub's rate limit in the adapter process, kept between calls for each token at each
 * GitHub instance: a spent limit is answered RateLimited with its wait before any further request
 * of that token there, and writes keep GitHub's spacing for content it creates. Every request of
 * the issues service goes through it. Writes GitHub refuses without naming a wait are held ever
 * longer on their own, while reads go on.
 *
 * <p>The first {@link #BURST} writes go at once, each later one {@link #SPACING} after the last,
 * the burst filling again by one for each spacing the pace stands idle; the contents the writes
 * create stay at most {@link #CREATES} in any {@link #CREATE_WINDOW} and at most {@link
 * #CREATES_PER_HOUR} in any {@link #CREATE_HOUR}. A write is sent once: one whose turn comes later
 * than {@link #MOST_WAIT} allows answers RateLimited unsent, and one whose turn comes at or after
 * the call's deadline answers Unreachable unsent. The lock covers only what the pace keeps, never a
 * request to GitHub.
 *
 * <p>A token is known to the pace only by its salted hash, the salt drawn anew in each process, so
 * what the pace keeps never holds a token.
 */
public class Pace {

    /** What the log lines of the issues service are filed under. */
    private static final String LOGGER = "github issues";

    /** The wait when GitHub names none, before the factor {@code retries}. */
    static final Duration WITHOUT_A_WORD = Duration.ofMinutes(1);

    /** The longest hold, GitHub's rate-limit window, whatever an answer names. */
    static final Duration MOST_HOLD = Duration.ofHours(1);

    /** The writes that go at once after the pace stood idle. */
    static final int BURST = 5;

    /** The least time between two later writes. */
    static final Duration SPACING = Duration.ofSeconds(1);

    /** The most contents GitHub takes in any {@link #CREATE_WINDOW}. */
    static final int CREATES = 80;

    /** The sliding time GitHub counts the content created in. */
    static final Duration CREATE_WINDOW = Duration.ofSeconds(60);

    /** The most contents GitHub takes in any {@link #CREATE_HOUR}. */
    static final int CREATES_PER_HOUR = 500;

    /** The longer sliding time GitHub counts the content created in. */
    static final Duration CREATE_HOUR = Duration.ofHours(1);

    private static final String MINUTE_SPENT =
            "Not sent: GitHub takes at most 80 new issues, comments and attachments a minute.";

    private static final String HOUR_SPENT =
            "Not sent: GitHub takes at most 500 new issues, comments and attachments an hour.";

    /** The longest a write waits for its turn, before the factor {@code retries}. */
    static final Duration MOST_WAIT = Duration.ofSeconds(60);

    /** The longest one writing request may take; GitHub cuts its own work on one at about 10 s. */
    static final Duration WRITE_REQUEST = Duration.ofSeconds(20);

    /**
     * The pause before what an unclear create left is looked up again, before the factor {@code
     * retries}: GitHub's lists may lag behind a write.
     */
    static final Duration LOOK_AGAIN = Duration.ofSeconds(10);

    /** How long what was named is kept, longer than any call may take. */
    private static final Duration NAMED = Duration.ofDays(2);

    /** The most tokens and instances kept; the one used least lately is forgotten first. */
    static final int MOST_KEPT = 256;

    /** Waits; a test's waits move its clock instead. */
    @FunctionalInterface
    public interface Sleeper {

        /**
         * Waits this long.
         *
         * @param wait How long.
         * @throws InterruptedException When the call is stopped while it waits.
         */
        void sleep(Duration wait) throws InterruptedException;
    }

    /** The state of holding some requests back; guarded by the shared lock. */
    private static final class Hold {

        /** Until when they are answered RateLimited, or null while they are not held. */
        private @Nullable Instant until;

        /** Counts the holds set, so an answer to a request begun before a hold does not end it. */
        private long holds;

        /** The refusals naming no wait since GitHub last took one; each doubles the next hold. */
        private int unnamed;

        /** Whether a hold ended and no request has been answered since. */
        private boolean after;

        /** Whether the one request sent after a hold has not been answered yet. */
        private boolean probing;

        /** The look the request after a hold belongs to, whose other requests go with it. */
        private @Nullable Object probeLook;

        /** Whether a request may go: after a hold only one, or those of the one look. */
        boolean free(final @Nullable Object look) {
            return !after || !probing || look != null && probeLook == look;
        }

        /** Lets a free request go, and answers whether it is the one after a hold. */
        boolean probe(final @Nullable Object look) {
            if (!after || probing) {
                return false;
            }
            probing = true;
            probeLook = look;
            return true;
        }

        /** Ends the one request after a hold, answered or refused, so the next may go. */
        void settle(final boolean probe) {
            if (probe) {
                probing = false;
                probeLook = null;
            }
        }

        /** Takes GitHub's answer: what follows goes again. */
        void answered() {
            after = false;
            until = null;
        }
    }

    /** What the pace keeps of one token at one instance; guarded by the shared lock. */
    private static final class Limit {

        /** Holds every request, reads and writes. */
        private final Hold all = new Hold();

        /** Holds the writes alone, which GitHub may refuse for longer while it answers reads. */
        private final Hold writes = new Hold();

        /** The requests GitHub last said are left, or null before an answer said so. */
        private @Nullable Long remaining;

        /** The turn the next write takes once the burst is spent, or null before the first. */
        private @Nullable Instant next;

        /**
         * When each content created within the last hour went or goes, one entry each, in order.
         */
        private final Deque<Instant> created = new ArrayDeque<>();

        /** Until when no write creating content goes, after GitHub refused one for its rate. */
        private @Nullable Instant createsHeld;
    }

    /** What every pace made from one shares, whatever its factors; itself the lock. */
    private static final class Shared {

        private final Clock clock;

        private final Sleeper sleeper;

        private final Duration spacing;

        private final Telemetry telemetry;

        private final IssuesService.Lines lines;

        private final byte[] salt = new byte[32];

        /** The issues and comments made or found, by node id, since when. */
        private final Map<String, Instant> named = new LinkedHashMap<>();

        private final Map<String, Limit> limits =
                new LinkedHashMap<>(16, 0.75f, true) {
                    private static final long serialVersionUID = 1L;

                    @Override
                    protected boolean removeEldestEntry(final Map.Entry<String, Limit> eldest) {
                        return size() > MOST_KEPT;
                    }
                };

        Shared(
                final Clock clock,
                final Sleeper sleeper,
                final Duration spacing,
                final Telemetry telemetry) {
            this.telemetry = telemetry;
            this.lines = telemetry.logger(LOGGER)::line;
            this.clock = clock;
            this.sleeper = sleeper;
            this.spacing = spacing;
            new SecureRandom().nextBytes(salt);
        }
    }

    private final Shared shared;

    private final Duration withoutAWord;

    private final Duration mostWait;

    private final Duration writeRequest;

    private final Duration lookAgain;

    /** Makes the pace on the system's clock with the factors at 1.0. */
    public Pace() {
        this(Clock.systemUTC(), LimitFactors.DEFAULT);
    }

    /**
     * Makes the pace whose waits follow the factor {@code retries}.
     *
     * @param clock What time it is.
     * @param limits The factors.
     */
    public Pace(final Clock clock, final LimitFactors limits) {
        this(clock, limits, Thread::sleep);
    }

    /**
     * Makes the pace with its own way to wait.
     *
     * @param clock What time it is.
     * @param limits The factors.
     * @param sleeper Waits for a write's turn.
     */
    public Pace(final Clock clock, final LimitFactors limits, final Sleeper sleeper) {
        this(clock, limits, sleeper, SPACING);
    }

    /** Makes the pace with a spacing of its own, as a test of the window alone makes it. */
    Pace(
            final Clock clock,
            final LimitFactors limits,
            final Sleeper sleeper,
            final Duration spacing) {
        this(new Shared(clock, sleeper, spacing, Telemetry.off()), limits);
    }

    /**
     * Makes the pace of an adapter that records what it does.
     *
     * @param clock What time it is.
     * @param limits The factors.
     * @param sleeper Waits for a write's turn.
     * @param telemetry What the adapter records with, the calls this paces included.
     */
    public Pace(
            final Clock clock,
            final LimitFactors limits,
            final Sleeper sleeper,
            final Telemetry telemetry) {
        this(new Shared(clock, sleeper, SPACING, telemetry), limits);
    }

    private Pace(final Shared shared, final LimitFactors limits) {
        this.shared = shared;
        this.withoutAWord = limits.retryPause(WITHOUT_A_WORD);
        this.mostWait = limits.retryPause(MOST_WAIT);
        this.writeRequest = limits.services(WRITE_REQUEST);
        this.lookAgain = limits.retryPause(LOOK_AGAIN);
    }

    /**
     * Returns the pace with other factors, keeping every hold, turn and count of this one.
     *
     * @param limits The factors.
     * @return The pace.
     */
    public Pace withLimits(final LimitFactors limits) {
        return new Pace(shared, limits);
    }

    /**
     * Returns what time it is for this pace, a test's clock in a test.
     *
     * @return The clock.
     */
    Clock clock() {
        return shared.clock;
    }

    /** {@return what the adapter records with} */
    public Telemetry telemetry() {
        return shared.telemetry;
    }

    /** {@return where the log lines of the calls this paces go} */
    public IssuesService.Lines lines() {
        return shared.lines;
    }

    /**
     * Returns the way work goes to another thread with the context of the call that hands it on.
     *
     * @return What gives back the work to run there, asked anew for each thread.
     */
    public UnaryOperator<Runnable> carried() {
        return shared.telemetry::carried;
    }

    /** {@return what time it is, for when a write was sent} */
    public Instant now() {
        return shared.clock.instant();
    }

    /**
     * Bounds one client call that writes, so that time is left in its call to look up an answer
     * that never comes.
     *
     * @param call The call.
     * @param requests How many requests the client may make of it, one after the other.
     * @return The call with clients that give up in time; its own deadline stays.
     */
    public IssueCall writing(final IssueCall call, final int requests) {
        final Instant until = now().plus(writeRequest.multipliedBy(requests));
        return new IssueCall(
                call.web(),
                call.token(),
                call.rest().within(until),
                call.projects().within(until),
                call.deadline(),
                call.meter());
    }

    /**
     * Waits before a lookup is made again, when the call has the time for it and a write after it.
     *
     * @param call The call.
     * @return Whether it waited; false when the time is too short or the call was stopped.
     */
    public boolean pause(final IssueCall call) {
        if (!now().plus(lookAgain).plus(writeRequest).isBefore(call.deadline())) {
            return false;
        }
        try {
            shared.sleeper.sleep(lookAgain);
            return true;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Takes an issue or a comment as the one a write made, for every board of this process.
     *
     * @param node Its node id.
     * @return Whether no other write took it before.
     */
    public boolean name(final String node) {
        synchronized (shared) {
            final Instant now = shared.clock.instant();
            shared.named.values().removeIf(at -> at.plus(NAMED).isBefore(now));
            return shared.named.putIfAbsent(node, now) == null;
        }
    }

    /** {@return whether a write took an issue or a comment as its own} */
    boolean named(final @Nullable String node) {
        synchronized (shared) {
            return node != null && shared.named.containsKey(node);
        }
    }

    /** {@return the way this pace waits, a test's moving its clock} */
    Sleeper sleeper() {
        return shared.sleeper;
    }

    /**
     * Sends one read of a call. The pace never repeats it: the client alone sends a read again,
     * inside this one call, and such a try may go into a hold another request has set meanwhile;
     * GitHub's refusal then ends it at once.
     *
     * @param call The call, whose instance and token the pace is kept for.
     * @param read The request.
     * @param <T> What it answers.
     * @return Its answer.
     * @throws ForgeIssuesRefused RateLimited before the request while GitHub's limit of the call's
     *     token is known spent, or when GitHub refused it for its rate, the wait remembered for
     *     every request of that token after it.
     * @throws GitHubException Any other failure of GitHub's, as the client threw it.
     */
    public <T> T read(final IssueCall call, final Supplier<T> read) {
        final CallMeter meter = call.meter();
        final Limit limit;
        final long began;
        final boolean probe;
        synchronized (shared) {
            limit = limit(key(call.web(), call.token()));
            final Duration held = heldFor(limit.all);
            if (held != null) {
                throw held(held);
            }
            final @Nullable Object look = openLook();
            if (!limit.all.free(look)) {
                throw rateLimited(Duration.ofSeconds(1));
            }
            probe = limit.all.probe(look);
            began = limit.all.holds;
        }
        final T answer;
        try {
            ReadFault.Provided.before();
            // The call's meter is told of the answer's bytes on whatever thread the read runs.
            answer = meter.sending(told(new Before(1, Duration.ZERO, Duration.ZERO, ""), read));
        } catch (final GitHubException e) {
            meter.failed(e);
            throw limited(e, named -> refusedRead(limit, named, began));
        } finally {
            synchronized (shared) {
                limit.all.settle(probe);
            }
        }
        meter.answered(answer);
        synchronized (shared) {
            answered(limit, answer, began);
        }
        return answer;
    }

    /**
     * Refuses a request unsent while a hold runs. It has no span of its own, so the current one
     * tells it.
     */
    private ForgeIssuesRefused held(final Duration left) {
        shared.telemetry
                .current()
                .event(
                        "request held back for the rate limit",
                        Map.of("porelo.http.retry_after_seconds", seconds(left)));
        return rateLimited(left);
    }

    /** {@return a wait in whole seconds, rounded up, at least one} */
    private static long seconds(final Duration wait) {
        final long whole = wait.toSeconds();
        return Math.max(1, wait.toNanosPart() > 0 ? whole + 1 : whole);
    }

    /** A client call whose requests are each told what went before them. */
    private static <T> Supplier<T> told(final Before before, final Supplier<T> request) {
        return () -> ScopedValue.where(Http.BEFORE, before).call(request::get);
    }

    /**
     * Sends one write of a call, once, whose turn must come before the call's deadline.
     *
     * @param call The call, whose instance and token the pace is kept for.
     * @param write The request.
     * @param creates How many contents it creates (an issue, a comment, an attachment), which
     *     GitHub counts, at most {@link #CREATES}; 0 for none.
     * @param <T> What it answers.
     * @return Its answer.
     * @throws ForgeIssuesRefused RateLimited, the write unsent, while GitHub's limit is known spent
     *     or when its turn comes later than {@link #MOST_WAIT} after its factor allows; RateLimited
     *     when GitHub refused it for its rate; Unreachable, the write unsent, when its turn comes
     *     at or after the call's deadline, the deadline passed while it waited, or the call was
     *     stopped while it waited.
     * @throws GitHubException Any other failure of GitHub's, as the client threw it.
     */
    public <T> T write(final IssueCall call, final Supplier<T> write, final int creates) {
        if (creates > CREATES) {
            throw new IllegalArgumentException(creates + " contents never find room in one minute");
        }
        final Instant deadline = call.deadline();
        final Limit limit;
        final Duration wait;
        final Turn own;
        synchronized (shared) {
            limit = limit(key(call.web(), call.token()));
            final Duration held = writesHeldFor(limit);
            if (held != null) {
                throw held(held);
            }
            final Instant now = shared.clock.instant();
            final Instant last = limit.next;
            final Instant due = last == null || last.isBefore(now) ? now : last;
            Instant turn = due.minus(shared.spacing.multipliedBy(BURST - 1L));
            if (turn.isBefore(now)) {
                turn = now;
            }
            own = creates > 0 ? createTurn(limit, now, turn, creates) : new Turn(turn, null);
            wait = Duration.between(now, own.at());
            // Before the deadline: a turn past both is told with its wait, never as Unreachable,
            // which is asked again at once.
            if (wait.compareTo(mostWait) > 0) {
                throw rateLimited(wait, own.words());
            }
            if (!own.at().isBefore(deadline)) {
                // Sleeping past the call's time would send a write nobody waits for any more.
                throw IssueCall.unreachable();
            }
            // The create window delays this write alone, never the turns of the others.
            limit.next = due.plus(shared.spacing);
            for (int content = 0; content < creates; content++) {
                limit.created.addLast(own.at());
            }
        }
        final Went went;
        try {
            went = reached(call, limit, wait);
        } catch (final ForgeIssuesRefused e) {
            // Never sent, so GitHub counts nothing of it.
            synchronized (shared) {
                for (int content = 0; content < creates; content++) {
                    limit.created.removeLastOccurrence(own.at());
                }
            }
            throw e;
        }
        final T answer;
        try {
            answer =
                    call.meter()
                            .sending(
                                    told(
                                            new Before(
                                                    1,
                                                    wait,
                                                    Duration.ZERO,
                                                    wait.isPositive() ? "its turn" : ""),
                                            write));
        } catch (final GitHubException e) {
            call.meter().failed(e);
            throw limited(
                    e,
                    named -> {
                        if (creates > 0) {
                            holdCreates(limit);
                        }
                        return refusedWrite(limit, named, went);
                    });
        } finally {
            synchronized (shared) {
                limit.all.settle(went.probesAll());
                limit.writes.settle(went.probesWrites());
            }
        }
        ReadFault.Provided.written();
        call.meter().answered(answer);
        synchronized (shared) {
            wrote(limit, answer, went);
        }
        return answer;
    }

    /**
     * How a write went out.
     *
     * @param all The holds of every request set before it.
     * @param writes The holds of the writes set before it.
     * @param probesAll Whether it is the one request after a hold of every request.
     * @param probesWrites Whether it is the one write after a hold of the writes.
     */
    private record Went(long all, long writes, boolean probesAll, boolean probesWrites) {}

    /**
     * Waits for a write's turn, and answers how it goes out. A hold set while it slept covers it as
     * well.
     */
    private Went reached(final IssueCall call, final Limit limit, final Duration wait) {
        if (wait.isPositive()) {
            try {
                shared.sleeper.sleep(wait);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                final ForgeIssuesRefused stopped = IssueCall.unreachable();
                stopped.initCause(e);
                throw stopped;
            }
            call.meter().paced(wait);
        }
        synchronized (shared) {
            final Duration held = writesHeldFor(limit);
            if (held != null) {
                throw held(held);
            }
            if (wait.isPositive() && !shared.clock.instant().isBefore(call.deadline())) {
                throw IssueCall.unreachable();
            }
            if (!limit.all.free(null) || !limit.writes.free(null)) {
                throw rateLimited(Duration.ofSeconds(1));
            }
            return new Went(
                    limit.all.holds,
                    limit.writes.holds,
                    limit.all.probe(null),
                    limit.writes.probe(null));
        }
    }

    /** Answers the key of a token at an instance: never the token, only its salted hash. */
    private String key(final String web, final String token) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(shared.salt);
            digest.update(token.getBytes(StandardCharsets.UTF_8));
            return web + " " + HexFormat.of().formatHex(digest.digest());
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing from the runtime", e);
        }
    }

    /** Answers what is kept of a key, making it on first use; the caller holds the lock. */
    private Limit limit(final String key) {
        return shared.limits.computeIfAbsent(key, made -> new Limit());
    }

    /**
     * When a write goes.
     *
     * @param at The moment.
     * @param words The limit on created content that set it, or null when none did.
     */
    private record Turn(Instant at, @Nullable String words) {}

    /**
     * The turn of the next write creating content, from its turn among all writes on: the first
     * moment at which both windows leave room for all it creates, never before a hold after a
     * refusal ends.
     */
    private static Turn createTurn(
            final Limit limit, final Instant now, final Instant turn, final int creates) {
        final Instant forgotten = now.minus(CREATE_HOUR);
        limit.created.removeIf(sent -> !sent.isAfter(forgotten));
        Instant at = turn;
        final Instant held = limit.createsHeld;
        if (held != null && held.isAfter(at)) {
            at = held;
        }
        if (!limit.created.isEmpty() && limit.created.getLast().isAfter(at)) {
            at = limit.created.getLast();
        }
        @Nullable String words = null;
        while (true) {
            final Instant minute = room(limit.created, at, creates, CREATES, CREATE_WINDOW);
            final Instant hour =
                    room(limit.created, minute, creates, CREATES_PER_HOUR, CREATE_HOUR);
            if (hour.equals(at)) {
                return new Turn(at, words);
            }
            words = hour.isAfter(minute) ? HOUR_SPENT : MINUTE_SPENT;
            at = hour;
        }
    }

    /** The first moment from one on at which a window has room for more contents. */
    private static Instant room(
            final Deque<Instant> created,
            final Instant at,
            final int creates,
            final int most,
            final Duration window) {
        final Instant from = at.minus(window);
        final List<Instant> counted = new ArrayList<>();
        for (final Instant sent : created) {
            if (sent.isAfter(from) && !sent.isAfter(at)) {
                counted.add(sent);
            }
        }
        final int over = counted.size() + creates - most;
        return over <= 0 ? at : counted.get(over - 1).plus(window);
    }

    /**
     * Notes what an answer said of the rate limit, by its headers or by GitHub's GraphQL cost:
     * requests left end a hold, none left holds until GitHub's window starts anew (or for the wait
     * without a word when the answer names no reset), and a batch with a part refused for the rate
     * holds for the wait it names, as a refusal of a whole request does. An answer to a request
     * begun before the latest hold is older than it and ends no hold. The caller holds the lock.
     */
    private void answered(final Limit limit, final @Nullable Object given, final long began) {
        final @Nullable Object answer = parts(given);
        if (answer instanceof Batch<?> batch && batch.rateLimited()) {
            refusedRead(limit, batch.namedDelay(), began);
            return;
        }
        if (limit.all.holds != began) {
            return;
        }
        limit.all.unnamed = 0;
        limit.all.answered();
        @Nullable Long left = null;
        @Nullable Instant reset = null;
        final @Nullable RateLimit headers =
                answer instanceof Conditional<?> conditional
                        ? conditional.rateLimit()
                        : answer instanceof Batch<?> batch ? batch.rateLimit() : null;
        final @Nullable GraphQlCost cost = cost(answer);
        if (headers != null) {
            left = headers.remaining();
            reset = headers.reset();
        } else if (cost != null) {
            left = (long) cost.remaining();
            reset = cost.resetAt();
        }
        if (left != null) {
            limit.remaining = left;
        }
        if (left != null && left == 0) {
            final @Nullable Duration until =
                    reset == null ? null : Duration.between(shared.clock.instant(), reset);
            if (until == null) {
                unnamed(limit.all, limit.all.holds);
            } else if (until.isPositive()) {
                hold(limit.all, until);
            }
        }
    }

    /**
     * Notes what a write's answer said. Only a write GitHub took, whole or in part, starts the
     * doubling of the writes' wait anew: a read GitHub answers meanwhile says nothing of its limit
     * for writes, and neither does a write it refused for another reason or one begun before the
     * latest hold of any kind. The caller holds the lock.
     */
    private void wrote(final Limit limit, final @Nullable Object given, final Went went) {
        final @Nullable Batch<?> batch = parts(given) instanceof Batch<?> parts ? parts : null;
        final boolean taken =
                batch == null || batch.outcomes().stream().anyMatch(Batch.Outcome::saved);
        if (limit.writes.holds == went.writes()) {
            if (taken && limit.all.holds == went.all()) {
                limit.writes.unnamed = 0;
            }
            if (batch == null || !batch.rateLimited()) {
                limit.writes.answered();
            }
        }
        if (batch != null && batch.rateLimited()) {
            refusedWrite(limit, batch.namedDelay(), went);
        } else {
            answered(limit, given, went.all());
        }
    }

    /** {@return the batch in the answer of a write that reads back; any other answer as it is} */
    static @Nullable Object parts(final @Nullable Object answer) {
        return answer instanceof GitHubGraphQl.Written written ? written.batch() : answer;
    }

    /** Answers the GraphQL cost a read's answer carries, or null for an answer of none. */
    static @Nullable GraphQlCost cost(final @Nullable Object answer) {
        if (answer instanceof GitHubGraphQl.ProjectFields fields) {
            return fields.cost();
        }
        if (answer instanceof GitHubGraphQl.ProjectItems items) {
            return items.cost();
        }
        if (answer instanceof GitHubGraphQl.IssueBoard board) {
            return board.cost();
        }
        if (answer instanceof GitHubGraphQl.ListPage<?> page) {
            return page.cost();
        }
        if (answer instanceof GitHubGraphQl.StatusChanges changes) {
            return changes.cost();
        }
        if (answer instanceof GitHubGraphQl.ItemStamps stamps) {
            return stamps.cost();
        }
        if (answer instanceof GitHubGraphQl.ProjectItemValues values) {
            return values.cost();
        }
        if (answer instanceof GitHubGraphQl.Look look) {
            return look.cost();
        }
        return null;
    }

    /**
     * Answers a failure: GitHub's refusal for its rate is laid on the holds and answered
     * RateLimited with the time they have left and GitHub's failure as its cause; any other is
     * thrown as it is.
     *
     * @param held Lays the wait GitHub named, or null, on the holds and answers the time left.
     */
    private RuntimeException limited(
            final GitHubException failure, final Function<@Nullable Duration, Duration> held) {
        if (failure.kind() != FailureKind.RATE_LIMITED) {
            return failure;
        }
        final Duration left;
        synchronized (shared) {
            left = held.apply(failure.namedDelay());
        }
        final ForgeIssuesRefused refused = rateLimited(left, failure.getMessage());
        refused.initCause(failure);
        return refused;
    }

    /** Holds the writes creating content; the caller holds the lock. */
    private void holdCreates(final Limit limit) {
        // GitHub counts content the pace never saw, so only a whole window leaves room.
        final Instant until = shared.clock.instant().plus(CREATE_WINDOW);
        final Instant before = limit.createsHeld;
        if (before == null || until.isAfter(before)) {
            limit.createsHeld = until;
        }
    }

    /**
     * Holds every request after GitHub refused a read for its rate, and answers the time left; the
     * caller holds the lock.
     */
    private Duration refusedRead(
            final Limit limit, final @Nullable Duration named, final long began) {
        return named != null && named.isPositive()
                ? hold(limit.all, named)
                : unnamed(limit.all, began);
    }

    /**
     * Holds the requests after GitHub refused a write for its rate, and answers the time the writes
     * are held: every request for the wait it named; without one every request for the first wait
     * and the writes alone for a wait that doubles. The caller holds the lock.
     */
    private Duration refusedWrite(
            final Limit limit, final @Nullable Duration named, final Went went) {
        if (named != null && named.isPositive()) {
            hold(limit.all, named);
        } else {
            hold(limit.all, withoutAWord);
            unnamed(limit.writes, went.writes());
        }
        return Objects.requireNonNull(writesHeldFor(limit), "a hold just set");
    }

    /**
     * Holds for a refusal that named no wait, twice as long as the one before it, and answers the
     * time left; a refusal of a request begun before the latest hold is of the burst that hold
     * already counted, and doubles nothing.
     */
    private Duration unnamed(final Hold hold, final long began) {
        final boolean counted = began != hold.holds && hold.unnamed > 0;
        final Duration wait = doubled(counted ? hold.unnamed - 1 : hold.unnamed);
        if (!counted) {
            hold.unnamed++;
        }
        return hold(hold, wait);
    }

    /** Holds for a wait from now, never shorter than before, and answers the time left. */
    private Duration hold(final Hold hold, final Duration wait) {
        final Instant now = shared.clock.instant();
        // An endless wait would hold for good.
        final Instant until = now.plus(wait.compareTo(MOST_HOLD) > 0 ? MOST_HOLD : wait);
        hold.holds++;
        final Instant before = hold.until;
        if (before == null || until.isAfter(before)) {
            hold.until = until;
            return Duration.between(now, until);
        }
        return Duration.between(now, before);
    }

    /** The time left of a hold, or null when none holds; the caller holds the lock. */
    private @Nullable Duration heldFor(final Hold hold) {
        final Instant until = hold.until;
        if (until == null) {
            return null;
        }
        final Duration left = Duration.between(shared.clock.instant(), until);
        if (!left.isPositive()) {
            hold.until = null;
            hold.after = true;
            return null;
        }
        return left;
    }

    /** The time left until a write may go, or null when none is held; the caller holds the lock. */
    private @Nullable Duration writesHeldFor(final Limit limit) {
        final @Nullable Duration all = heldFor(limit.all);
        final @Nullable Duration writes = heldFor(limit.writes);
        return all == null || writes != null && writes.compareTo(all) > 0 ? writes : all;
    }

    /** The look the running thread's requests belong to; threads it starts inherit it. */
    /** One look; it ends when the thread that began it leaves it, whoever inherited it. */
    private static final class Look {

        private volatile boolean open = true;
    }

    /** The look the running thread's requests belong to, or null when it has ended. */
    static @Nullable Object openLook() {
        final @Nullable Look look = LOOK.get();
        return look != null && look.open ? look : null;
    }

    private static final InheritableThreadLocal<@Nullable Look> LOOK =
            new InheritableThreadLocal<>();

    /**
     * Runs a look whose requests GitHub is asked side by side, on this thread and the threads it
     * starts, as one unit: after a hold its requests go together as the one request after the hold
     * would, and a refusal of any holds them all. A look within a look is part of it.
     *
     * @param look The look.
     * @param <T> What it answers.
     * @return Its answer.
     */
    public static <T> T oneLook(final Supplier<T> look) {
        final @Nullable Look before = LOOK.get();
        if (before != null && before.open) {
            return look.get();
        }
        final Look mine = new Look();
        LOOK.set(mine);
        try {
            return look.get();
        } finally {
            // A thread started within it and living on keeps no ended look.
            mine.open = false;
            LOOK.remove();
        }
    }

    /** The hold for a refusal naming no wait: doubled for each before it, at most an hour. */
    private Duration doubled(final int before) {
        Duration hold = withoutAWord;
        for (int i = 0; i < before && hold.compareTo(MOST_HOLD) < 0; i++) {
            hold = hold.multipliedBy(2);
        }
        return hold;
    }

    /**
     * Returns the time left of the hold of every request of a call's token, or null when none
     * holds.
     *
     * @param call The call.
     * @return The time left.
     */
    @Nullable Duration held(final IssueCall call) {
        synchronized (shared) {
            return heldFor(limit(key(call.web(), call.token())).all);
        }
    }

    /**
     * Returns the time left until a call's token may write, or null when its writes are not held.
     *
     * @param call The call.
     * @return The time left.
     */
    public @Nullable Duration writesHeld(final IssueCall call) {
        synchronized (shared) {
            return writesHeldFor(limit(key(call.web(), call.token())));
        }
    }

    /**
     * Returns the requests GitHub last said are left to a call's token.
     *
     * @param call The call.
     * @return The requests, or null before an answer said so.
     */
    @Nullable Long remaining(final IssueCall call) {
        synchronized (shared) {
            return limit(key(call.web(), call.token())).remaining;
        }
    }

    /**
     * Answers RateLimited for a wait, its seconds rounded up and at least one.
     *
     * @param wait The wait.
     * @return The error.
     */
    static ForgeIssuesRefused rateLimited(final Duration wait) {
        return rateLimited(wait, null);
    }

    /**
     * Answers RateLimited for a wait with GitHub's own words of it.
     *
     * @param wait The wait.
     * @param words What GitHub said, or null.
     * @return The error.
     */
    static ForgeIssuesRefused rateLimited(final Duration wait, final @Nullable String words) {
        return ForgeIssuesRefused.rateLimited(seconds(wait), words);
    }
}
