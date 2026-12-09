package org.fuin.porelo.build.github.issues;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.Exchange;
import org.jspecify.annotations.Nullable;

/**
 * What one call of the issues service asked of GitHub: its requests, the 304 answers among them,
 * the GraphQL points they cost and the bytes GitHub sent, so what a read costs is measured, never
 * guessed.
 */
public final class CallMeter {

    /** The meter of the call the current thread serves, told of every answer the clients read. */
    private static final ThreadLocal<CallMeter> CURRENT = new ThreadLocal<>();

    private final AtomicLong bytes = new AtomicLong();

    private final AtomicInteger requests = new AtomicInteger();

    private final AtomicInteger notModified = new AtomicInteger();

    private final AtomicLong points = new AtomicLong();

    /**
     * Counts one request and what its answer says of its cost.
     *
     * @param answer The answer, or null for a request that failed.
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
     * Takes one answer a client read, for the call the current thread serves; an answer read
     * outside a call is not counted. Never throws, as a listener that throws fails the request.
     *
     * @param exchange The answer.
     */
    public static void heard(final Exchange exchange) {
        final @Nullable CallMeter meter = CURRENT.get();
        if (meter != null) {
            meter.bytes.addAndGet(exchange.bytes());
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
}
