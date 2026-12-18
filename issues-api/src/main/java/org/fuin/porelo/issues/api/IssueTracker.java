package org.fuin.porelo.issues.api;

import java.time.Duration;
import java.util.List;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.view.View;

/**
 * One board of one tracker, reached with one access. The caller says what it wants read and what it
 * wants changed; the implementation alone decides which requests that takes.
 *
 * <p>The implementation alone owns its cache of the board, a durable list of the board's issues,
 * each with its cache time, the time the cache last took a change of it; and the one gate against
 * the tracker's rate limit. {@link View.Reload} is a hard refresh: it reads the board anew into the
 * cache, for a person's reload alone. {@link View.ChangedSince} runs a soft refresh: one quick
 * check of the tracker, and reads of only what moved. {@link View.WholeBoard}, {@link
 * View.Unlisted}, {@link View.Issues} and {@link View.BoardSchema} answer from the cache; a cache
 * that holds nothing is read anew first. {@link #execute(List, Duration)} checks the tracker once
 * before a batch, checks the batch's expectations against the cache just brought up to date, and
 * reads nothing back after a write. A change token holds a cache time; the caller passes it back
 * and never judges it. The caller holds no rate-limit clock of its own and asks again when a {@code
 * RateLimited} failure says.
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
     * <p>The time given counts from the call's arrival at the implementation, its wait for another
     * call of the board included. Once it is over nothing more is sent: what was not sent is
     * answered so, and what was sent without a clear answer is unknown.
     *
     * @param batches the batches, independent of each other
     * @param within how long the whole call may take
     * @return one result per batch, in the order given
     */
    List<BatchResult> execute(List<Batch> batches, Duration within);

    /**
     * Carries out one batch.
     *
     * @param batch the batch
     * @param within how long the call may take
     * @return its result
     */
    default BatchResult execute(final Batch batch, final Duration within) {
        return execute(List.of(batch), within).getFirst();
    }
}
