package org.fuin.porelo.build.github.issues;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.jspecify.annotations.Nullable;

/**
 * The board as one look found it right before a write through the adapter: its last change and its
 * count of items. A copy the write is laid on is told only of the write when the board stood then
 * as the copy holds it; otherwise someone else changed it, and the next look asks GitHub.
 *
 * @param at When GitHub says the board last changed.
 * @param items How many items it holds.
 */
public record BoardBefore(Instant at, int items) {

    /**
     * A read before a write, and the board's look sent side by side with it.
     *
     * @param read What the read answered.
     * @param before The board as the look found it; null when the look failed.
     * @param <T> What the read answers.
     */
    public record Beside<T>(T read, @Nullable BoardBefore before) {}

    /**
     * Sends one look at a board side by side with a read before a write, so the look costs no wait
     * of its own.
     *
     * @param call The call; the look counts on its meter.
     * @param pace The pace the look goes through.
     * @param projectId The board's node id.
     * @param read The read before the write, run on the caller's thread.
     * @param <T> What the read answers.
     * @return What the read answered and the board as the look found it.
     */
    public static <T> Beside<T> beside(
            final IssueCall call, final Pace pace, final String projectId, final Supplier<T> read) {
        final T answer;
        @Nullable BoardBefore before;
        try (ExecutorService side = Executors.newVirtualThreadPerTaskExecutor()) {
            final Future<@Nullable BoardBefore> look =
                    side.submit(() -> call.meter().during(() -> look(call, pace, projectId)));
            try {
                answer = read.get();
            } catch (final RuntimeException e) {
                look.cancel(true);
                throw e;
            }
            try {
                before = look.get();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                before = null;
            } catch (final java.util.concurrent.ExecutionException e) {
                before = null;
            }
        }
        return new Beside<>(answer, before);
    }

    private static @Nullable BoardBefore look(
            final IssueCall call, final Pace pace, final String projectId) {
        try {
            final GitHubGraphQl.Look look =
                    pace.read(
                            call,
                            () ->
                                    call.projects()
                                            .look(call.token(), projectId, List.of(), List.of()));
            return new BoardBefore(look.projectUpdatedAt(), look.itemCount());
        } catch (final RuntimeException e) {
            // A look that failed proves nothing: the write is laid as unsure.
            return null;
        }
    }
}
