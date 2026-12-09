package org.fuin.porelo.issues.api;

import org.jspecify.annotations.Nullable;

/** A view that could not be read. A batch never throws it: its result says what became of it. */
public final class TrackerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient Failure failure;

    /**
     * Makes the exception.
     *
     * @param failure why
     * @param cause what the implementation caught, or null
     */
    public TrackerException(final Failure failure, final @Nullable Throwable cause) {
        super(failure.message(), cause);
        this.failure = failure;
    }

    /**
     * Makes the exception without a cause.
     *
     * @param failure why
     */
    public TrackerException(final Failure failure) {
        this(failure, null);
    }

    /**
     * Answers why the view could not be read.
     *
     * @return the failure
     */
    public Failure failure() {
        return failure;
    }
}
