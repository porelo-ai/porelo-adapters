package org.fuin.porelo.build.http.admin;

import org.jspecify.annotations.Nullable;

/**
 * An administration call that failed, named by the error the contract answers it with. Its message
 * names what failed in the adapter's own words and, behind them, the forge's answer as its client
 * cleaned it; what the client threw is the cause, for the log.
 */
public final class AdminFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The contract's errors. */
    public enum Kind {
        /** The forge's rate limit is spent; try again after its delay. */
        RATE_LIMITED("RateLimited"),
        /** The forge refused the token lent for the call. */
        CREDENTIAL_REFUSED("CredentialRefused"),
        /** The forge names no such organization. */
        NO_SUCH_ORGANIZATION("NoSuchOrganization"),
        /** The forge names no such repository, or the token may not see it. */
        NO_SUCH_REPOSITORY("NoSuchRepository"),
        /** The forge could not be reached; nothing was written. */
        UNREACHABLE("Unreachable"),
        /** A write was sent and no answer came: whether the forge took it is unknown. */
        WRITE_OUTCOME_UNKNOWN("WriteOutcomeUnknown"),
        /** The forge does not offer a function. */
        NOT_SUPPORTED("NotSupported"),
        /** The call failed for a reason the other errors do not name. */
        FAILED("Failed");

        private final String error;

        Kind(String error) {
            this.error = error;
        }

        /**
         * Returns the error's name as the contract spells it.
         *
         * @return Name, such as {@code RateLimited}.
         */
        public String error() {
            return error;
        }
    }

    private final Kind kind;

    private final long retryAfter;

    private AdminFailure(Kind kind, String message, long retryAfter, @Nullable Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.retryAfter = retryAfter;
    }

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words that carry no token and no key.
     */
    public AdminFailure(Kind kind, String message) {
        this(kind, message, 0, null);
    }

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words that carry no token and no key.
     * @param cause What the forge's client threw, or {@code null}.
     */
    public AdminFailure(Kind kind, String message, @Nullable Throwable cause) {
        this(kind, message, 0, cause);
    }

    /**
     * A rate limit.
     *
     * @param seconds How long the forge asked to wait, in whole seconds; 0 when it said nothing.
     * @return The failure.
     */
    public static AdminFailure rateLimited(long seconds) {
        return rateLimited(seconds, null);
    }

    /**
     * A rate limit the forge answered.
     *
     * @param seconds How long the forge asked to wait, in whole seconds; 0 when it said nothing.
     * @param cause What the forge's client threw, or {@code null}.
     * @return The failure.
     */
    public static AdminFailure rateLimited(long seconds, @Nullable Throwable cause) {
        return new AdminFailure(
                Kind.RATE_LIMITED, "the forge's rate limit is spent", seconds, cause);
    }

    /**
     * A function the forge does not offer.
     *
     * @param function The function's name.
     * @return The failure.
     */
    public static AdminFailure notSupported(String function) {
        return new AdminFailure(Kind.NOT_SUPPORTED, function, 0, null);
    }

    /**
     * Returns the error.
     *
     * @return Kind.
     */
    public Kind kind() {
        return kind;
    }

    /**
     * Returns the function a {@link Kind#NOT_SUPPORTED} failure names.
     *
     * @return The function; {@code null} for another kind.
     */
    public @Nullable String function() {
        return kind == Kind.NOT_SUPPORTED ? getMessage() : null;
    }

    /**
     * Returns how long the forge asked to wait, for {@link Kind#RATE_LIMITED}.
     *
     * @return Whole seconds; 0 for another kind or when the forge said nothing.
     */
    public long retryAfter() {
        return retryAfter;
    }
}
