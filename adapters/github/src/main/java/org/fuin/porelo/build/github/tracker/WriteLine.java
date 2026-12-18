package org.fuin.porelo.build.github.tracker;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.jspecify.annotations.Nullable;

/**
 * The log line of one write call: where its time went, its requests and GitHub's statuses. It is
 * made of numbers and the board's address alone, so it holds no text of an issue and no token. One
 * thread, the call's own, marks its steps.
 */
final class WriteLine {

    private final int batches;

    private final int commands;

    private final long entered = System.nanoTime();

    private long waiting = entered;

    private long held = entered;

    private long looked = entered;

    private long wrote = entered;

    /** What the call asked of GitHub, or null while it was not started. */
    private @Nullable CallMeter meter;

    /**
     * Begins the line as the call is entered.
     *
     * @param batches The call's batches, of which only the counts are kept.
     */
    WriteLine(final List<Batch> batches) {
        this.batches = batches.size();
        this.commands = batches.stream().mapToInt(batch -> batch.commands().size()).sum();
    }

    /** The call waits for the board's lock from now on. */
    void waiting() {
        waiting = System.nanoTime();
        held = waiting;
        looked = waiting;
        wrote = waiting;
    }

    /** The lock is held: the call looks for changes from now on. */
    void held() {
        held = System.nanoTime();
        looked = held;
        wrote = held;
    }

    /**
     * Takes the meter the call's requests are counted on.
     *
     * @param counted The meter.
     */
    void counted(final CallMeter counted) {
        meter = counted;
    }

    /** The look for changes ended, the board's fields read: the call writes from now on. */
    void looked() {
        looked = System.nanoTime();
        wrote = looked;
    }

    /** The writing ended, the lookup of unclear answers with it. */
    void wrote() {
        wrote = System.nanoTime();
    }

    /**
     * Ends the call and words its line. Every part is cut to whole milliseconds and the rest is
     * what they leave of the total, so the parts always add up to it.
     *
     * @param board The board, whose project the call read from its address already.
     * @return The line.
     */
    String end(final BoardRef board) {
        final CallMeter asked = meter == null ? new CallMeter() : meter;
        final long total = millis(System.nanoTime() - entered);
        final long waited = millis(held - waiting);
        final long look = millis(looked - held);
        final long lookup = millis(asked.lookup().toNanos());
        final long write = millis(wrote - looked - asked.lookup().toNanos());
        final Map<Integer, Integer> statuses = asked.statuses();
        return "github write: "
                + address(board)
                + ", "
                + batches
                + " batches, "
                + commands
                + " commands, waited "
                + waited
                + " ms, look "
                + look
                + " ms, write "
                + write
                + " ms (paced "
                + asked.paced().toMillis()
                + " ms), lookup "
                + lookup
                + " ms, rest "
                + (total - waited - look - write - lookup)
                + " ms, total "
                + total
                + " ms, requests "
                + statuses.values().stream().mapToInt(Integer::intValue).sum()
                + ", statuses "
                + (statuses.isEmpty() ? "-" : words(statuses));
    }

    /** {@return the board's address without the user information one may carry, such as a token} */
    private static String address(final BoardRef board) {
        final URI uri = URI.create(board.value());
        return "https://"
                + uri.getHost()
                + (uri.getPort() < 0 ? "" : ":" + uri.getPort())
                + uri.getRawPath();
    }

    private static String words(final Map<Integer, Integer> statuses) {
        return statuses.entrySet().stream()
                .map(
                        each ->
                                (each.getKey() == CallMeter.NO_ANSWER ? "none" : each.getKey())
                                        + " x"
                                        + each.getValue())
                .collect(Collectors.joining(", "));
    }

    private static long millis(final long nanos) {
        return nanos / 1_000_000;
    }
}
