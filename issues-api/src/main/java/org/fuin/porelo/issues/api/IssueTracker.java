package org.fuin.porelo.issues.api;

import java.util.List;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.view.View;

/**
 * One board of one tracker, reached with one access. The caller says what it wants read and what it
 * wants changed; the implementation alone decides which requests that takes.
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
