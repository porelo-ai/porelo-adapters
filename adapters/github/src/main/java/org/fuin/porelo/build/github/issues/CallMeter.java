package org.fuin.porelo.build.github.issues;

import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.Delivery;
import org.fuin.porelo.forge.github.Exchange;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.http.Retry;
import org.jspecify.annotations.Nullable;

/**
 * What one call of the issues service asked of GitHub: its requests, the 304 answers among them,
 * the GraphQL points they cost, the bytes GitHub sent and the status of each answer, so what a call
 * costs is measured, never guessed; and for a write how long it waited for its turns and looked up
 * unclear answers.
 */
public final class CallMeter {

    /** The place in {@link #statuses()} of the requests GitHub gave no answer to. */
    public static final int NO_ANSWER = 0;

    /** The meter of the call the current thread serves, told of every answer the clients read. */
    private static final ThreadLocal<CallMeter> CURRENT = new ThreadLocal<>();

    private final AtomicLong bytes = new AtomicLong();

    private final AtomicInteger requests = new AtomicInteger();

    private final AtomicInteger notModified = new AtomicInteger();

    private final AtomicLong points = new AtomicLong();

    private final Map<Integer, Integer> statuses = new ConcurrentHashMap<>();

    private final AtomicLong pacedNanos = new AtomicLong();

    private final AtomicLong lookupNanos = new AtomicLong();

    /** The answers heard on the current thread, by which a request without one is known. */
    private final ThreadLocal<Integer> heardHere = ThreadLocal.withInitial(() -> 0);

    /**
     * The failure counted last on the current thread: it is thrown on when the wait after its try
     * is cut short, and through each request it stands inside of, and is still one request.
     */
    private final ThreadLocal<@Nullable Exception> countedHere = new ThreadLocal<>();

    /**
     * Counts one request and what its answer says of its cost.
     *
     * @param answer The answer.
     */
    void answered(final @Nullable Object answer) {
        requests.incrementAndGet();
        if (answer instanceof Conditional<?> conditional && !conditional.changed()) {
            notModified.incrementAndGet();
        }
        final var cost = Pace.cost(answer);
        if (cost != null) {
            points.addAndGet(cost.cost());
        }
    }

    /**
     * Counts one request that failed, once however often the same failure comes by, and as {@link
     * #NO_ANSWER} when it was sent and got none.
     *
     * @param failure What was thrown.
     */
    void failed(final Exception failure) {
        if (countedHere.get() == failure) {
            return;
        }
        countedHere.set(failure);
        requests.incrementAndGet();
        if (failure instanceof GitHubException e && e.delivery() == Delivery.SENT_UNANSWERED) {
            statuses.merge(NO_ANSWER, 1, Integer::sum);
        }
    }

    /**
     * Runs a call with this meter told of the bytes of every answer read on this thread.
     *
     * @param call The call.
     * @param <T> What it answers.
     * @return Its answer.
     */
    <T> T during(final java.util.function.Supplier<T> call) {
        final @Nullable CallMeter before = CURRENT.get();
        CURRENT.set(this);
        try {
            return call.get();
        } finally {
            if (before == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(before);
            }
        }
    }

    /**
     * Sends one request of the call with this meter told of its answers. The client splits the
     * changes of one issue that pass one request's most into several, each of whose answers counts;
     * one of those that got none is named in the client's answer instead of thrown, and is counted
     * as {@link #NO_ANSWER} only when no other was answered. The caller tells {@link #failed} what
     * is thrown.
     *
     * @param request The request.
     * @param <T> What it answers.
     * @return Its answer.
     */
    <T> T sending(final Supplier<T> request) {
        final int before = heardHere.get();
        final T answer = during(request);
        if (unknown(answer) && heardHere.get() == before) {
            statuses.merge(NO_ANSWER, 1, Integer::sum);
        }
        return answer;
    }

    /** {@return whether an answer names a part GitHub may or may not have saved} */
    private static boolean unknown(final @Nullable Object answer) {
        return Pace.parts(answer) instanceof Batch<?> batch
                && batch.outcomes().stream().anyMatch(Batch.Outcome::isUnknown);
    }

    /**
     * Adds the time a write waited for its turn.
     *
     * @param wait The wait.
     */
    void paced(final Duration wait) {
        pacedNanos.addAndGet(wait.toNanos());
    }

    /**
     * Adds the time the call looked up what unclear answers left.
     *
     * @param time The time, with what was sent again after it.
     */
    public void lookedUp(final Duration time) {
        lookupNanos.addAndGet(time.toNanos());
    }

    /**
     * Takes one answer a client read, for the call the current thread serves; an answer read
     * outside a call is not counted. Never throws, as a listener that throws fails the request.
     *
     * @param exchange The answer.
     */
    public static void heard(final Exchange exchange) {
        final @Nullable CallMeter meter = CURRENT.get();
        if (meter != null) {
            meter.bytes.addAndGet(exchange.bytes());
            meter.statuses.merge(exchange.status(), 1, Integer::sum);
            meter.heardHere.set(meter.heardHere.get() + 1);
        }
    }

    /**
     * Counts a try of a read that failed and is followed by another, for the call the current
     * thread serves; its answer, if it had one, was heard already.
     *
     * @param failed The try.
     */
    public static void failedTry(final Retry.FailedTry failed) {
        final @Nullable CallMeter meter = CURRENT.get();
        if (meter != null) {
            meter.failed(failed.failure());
        }
    }

    /** {@return the bytes of the answers' bodies GitHub sent} */
    public long bytes() {
        return bytes.get();
    }

    /** {@return the requests sent} */
    public int requests() {
        return requests.get();
    }

    /** {@return the 304 answers among them} */
    public int notModified() {
        return notModified.get();
    }

    /** {@return the GraphQL points they cost, as GitHub's answers said} */
    public long points() {
        return points.get();
    }

    /**
     * {@return how many requests GitHub answered with each status, in the statuses' order, those
     * without an answer under {@link #NO_ANSWER}}
     */
    public Map<Integer, Integer> statuses() {
        return new TreeMap<>(statuses);
    }

    /**
     * {@return how long the writes waited for their turns at GitHub's pace, the waits of writes
     * sent side by side added together}
     */
    public Duration paced() {
        return Duration.ofNanos(pacedNanos.get());
    }

    /** {@return how long the call looked up what unclear answers left} */
    public Duration lookup() {
        return Duration.ofNanos(lookupNanos.get());
    }
}
