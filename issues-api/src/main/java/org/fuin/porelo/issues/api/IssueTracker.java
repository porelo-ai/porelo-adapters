package org.fuin.porelo.issues.api;

import java.util.List;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.view.View;

/**
 * One board of one tracker, reached with one access. The caller says what it wants read and what it
 * wants changed; the implementation alone decides which requests that takes.
 *
 * <p>The implementation alone owns the durable copy of the board, its change tokens, its marks of
 * the tracker's lists, the handling of lists that lag behind, and the one gate against the
 * tracker's rate limit. The caller keeps its board in memory, and on disk at most a picture it
 * shows at start, never a base to judge a token or a change by; it holds no rate-limit clock of its
 * own and asks again when a {@code RateLimited} failure says. A whole read of the tracker happens
 * only when the implementation has no copy yet, and is logged with its cause.
 */
public interface IssueTracker {

    /**
     * Reads a view.
     *
     * @param view what is read
     * @param <R> the view's answer
     * @return the answer, whole
     * @throws TrackerException when the view could not be read; nothing was written
     */
    default <R> R read(final View<R> view) {
        return read(view, Progress.NONE);
    }

    /**
     * Reads a view and tells how far a long read has come.
     *
     * @param view what is read
     * @param progress told while the read goes on
     * @param <R> the view's answer
     * @return the answer, whole
     * @throws TrackerException when the view could not be read; nothing was written
     */
    <R> R read(View<R> view, Progress progress);

    /**
     * Carries out batches, each checked and answered on its own, all of them read and written
     * together as far as the tracker allows. It never throws for what a tracker answers: a batch of
     * which nothing was written says so in its result.
     *
     * @param batches the batches, independent of each other
     * @return one result per batch, in the order given
     */
    List<BatchResult> execute(List<Batch> batches);

    /**
     * Carries out one batch.
     *
     * @param batch the batch
     * @return its result
     */
    default BatchResult execute(final Batch batch) {
        return execute(List.of(batch)).getFirst();
    }
}
