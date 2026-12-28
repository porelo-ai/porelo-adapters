package org.fuin.porelo.build.review;

/**
 * Keeps what a forge client threw behind the error the contract answers, for the adapter's log. The
 * answer carries the error alone, never its cause.
 */
public final class Caused {

    private Caused() {}

    /**
     * Gives an error its cause, where its type takes none when it is made.
     *
     * @param failure The error, made without a cause.
     * @param cause What stood behind it.
     * @param <E> The error's type.
     * @return The error.
     */
    public static <E extends RuntimeException> E by(final E failure, final Throwable cause) {
        failure.initCause(cause);
        return failure;
    }

    /**
     * Gives an error the failure it was named from, when that one has a cause itself; without one
     * the adapter refused on its own, and there is nothing of a forge's to keep.
     *
     * @param failure The error, made without a cause.
     * @param named What it was named from.
     * @param <E> The error's type.
     * @return The error.
     */
    public static <E extends RuntimeException> E byForge(
            final E failure, final RuntimeException named) {
        return named.getCause() == null ? failure : by(failure, named);
    }
}
