package org.fuin.porelo.build.github.tracker;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.telemetry.Span;
import org.jspecify.annotations.Nullable;

/**
 * Records one refresh of a board's cache: a span with what it cost at GitHub, and the length of one
 * that succeeded.
 */
enum Refresh {
    /** The project read anew because no cache was held. */
    HARD_EMPTY("hard refresh of a board", "hard", "empty"),
    /** The project read anew because a person asked for it. */
    HARD_RELOAD("hard refresh of a board", "hard", "reload"),
    /** What moved, read before a write or for a poll. */
    SOFT("soft refresh of a board", "soft", null);

    private final String title;

    private final Map<String, String> kind;

    Refresh(final String title, final String refresh, final @Nullable String cause) {
        this.title = title;
        final Map<String, String> made = new HashMap<>();
        made.put("porelo.cache.refresh", refresh);
        if (cause != null) {
            made.put("porelo.cache.cause", cause);
        }
        this.kind = Map.copyOf(made);
    }

    /**
     * Runs a refresh and records it.
     *
     * @param call The call, whose meter also counts what it asks outside the refresh.
     * @param pace The pace the refresh goes through.
     * @param project The project.
     * @param cache Its cache.
     * @param work The refresh.
     * @param <T> What it answers.
     * @return Its answer.
     */
    <T> T recorded(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final Cache cache,
            final Supplier<T> work) {
        final Cost before = Cost.of(call.meter());
        final long began = System.nanoTime();
        try (Span span = pace.telemetry().span(title).start()) {
            kind.forEach(span::put);
            try {
                final T answer = work.get();
                // A refused one ends at once, so its length would say nothing of a refresh.
                pace.telemetry()
                        .duration("porelo.cache.refresh.duration")
                        .record(Duration.ofNanos(System.nanoTime() - began), kind);
                return answer;
            } catch (final RuntimeException e) {
                span.failed(
                        e instanceof ForgeIssuesRefused refused
                                ? refused.reason().wire()
                                : e.getClass().getSimpleName());
                throw e;
            } finally {
                // Until GitHub answered for it, the board's name is only what a caller wrote.
                span.put(
                        "porelo.board",
                        cache.loaded() ? project.owner() + "/" + project.number() : "unknown");
                Cost.of(call.meter()).since(before).putInto(span);
            }
        }
    }

    /** What a call asked of GitHub up to a moment. */
    private record Cost(long requests, long notModified, long points, long bytes) {

        static Cost of(final CallMeter meter) {
            // A client call may send several requests, so the answers are counted, not the calls.
            return new Cost(
                    meter.statuses().values().stream().mapToLong(Integer::longValue).sum(),
                    meter.notModified(),
                    meter.points(),
                    meter.bytes());
        }

        Cost since(final Cost before) {
            return new Cost(
                    requests - before.requests,
                    notModified - before.notModified,
                    points - before.points,
                    bytes - before.bytes);
        }

        void putInto(final Span span) {
            span.put("porelo.cache.requests", requests)
                    .put("porelo.cache.not_modified", notModified)
                    .put("porelo.graphql.cost", points)
                    .put("porelo.cache.bytes", bytes);
        }
    }
}
