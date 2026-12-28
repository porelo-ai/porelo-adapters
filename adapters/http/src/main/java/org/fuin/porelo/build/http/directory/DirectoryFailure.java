package org.fuin.porelo.build.http.directory;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * A directory call that failed, named by the error the directory service answers it with. Its
 * message names what failed in the adapter's own words and, behind them, the forge's answer as its
 * client cleaned it; what the client threw is the cause, for the log.
 */
public final class DirectoryFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The service's errors. */
    public enum Kind {
        /** The forge's rate limit is spent; try again after its delay. */
        RATE_LIMITED("RateLimited"),
        /** The forge refused the token lent for the call. */
        CREDENTIAL_REFUSED("CredentialRefused"),
        /** The forge names no such account. */
        NO_SUCH_ACCOUNT("NoSuchAccount"),
        /** The forge names no such organization. */
        NO_SUCH_ORGANIZATION("NoSuchOrganization"),
        /** The forge names no such repository. */
        NO_SUCH_REPOSITORY("NoSuchRepository"),
        /** The forge could not be reached. */
        UNREACHABLE("Unreachable"),
        /** The forge does not serve the function. */
        NOT_SUPPORTED("NotSupported"),
        /** The call failed for another reason, or its parameters are none the forge takes. */
        FAILED("Failed");

        private final String error;

        Kind(String error) {
            this.error = error;
        }

        /**
         * Returns the error's name as the service spells it.
         *
         * @return Name, such as {@code RateLimited}.
         */
        public String error() {
            return error;
        }
    }

    private final Kind kind;

    private final long retryAfter;

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words; for {@link Kind#NOT_SUPPORTED} the function's name.
     */
    public DirectoryFailure(Kind kind, String message) {
        this(kind, message, 0);
    }

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words.
     * @param cause What the forge's client threw, or {@code null}.
     */
    public DirectoryFailure(Kind kind, String message, @Nullable Throwable cause) {
        this(kind, message, 0, cause);
    }

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words; for {@link Kind#NOT_SUPPORTED} the function's name.
     * @param retryAfter For {@link Kind#RATE_LIMITED}, whole seconds to wait; otherwise 0.
     */
    public DirectoryFailure(Kind kind, String message, long retryAfter) {
        this(kind, message, retryAfter, null);
    }

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words.
     * @param retryAfter For {@link Kind#RATE_LIMITED}, whole seconds to wait; otherwise 0.
     * @param cause What the forge's client threw, or {@code null}.
     */
    public DirectoryFailure(Kind kind, String message, long retryAfter, @Nullable Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.retryAfter = retryAfter;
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
     * Returns how long the forge asked to wait, for {@link Kind#RATE_LIMITED}.
     *
     * @return Whole seconds; 0 when the forge said nothing.
     */
    public long retryAfter() {
        return retryAfter;
    }

    /**
     * Returns the function a {@link Kind#NOT_SUPPORTED} refusal names.
     *
     * @return The function, such as {@code keys:signing}; {@code null} for another kind.
     */
    public @Nullable String function() {
        return kind == Kind.NOT_SUPPORTED ? getMessage() : null;
    }

    /**
     * Rounds a wait up to whole seconds.
     *
     * @param delay The forge's wait, or {@code null} when it said none.
     * @return Whole seconds, rounded up; 0 when none.
     */
    public static long seconds(@Nullable Duration delay) {
        return delay == null ? 0 : Math.max(0, (delay.toMillis() + 999) / 1000);
    }
}
