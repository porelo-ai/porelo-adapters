package org.fuin.porelo.build.review;

import java.io.Serial;
import org.jspecify.annotations.Nullable;

/**
 * A listing, closing or forking call that failed, named by the error the contract answers it with.
 * Its message names what failed in the adapter's own words; what the forge said stays in its cause,
 * for the log.
 */
public final class PullRequestsFailure extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    /** The contract's errors. */
    public enum Kind {
        /** The forge's rate limit is spent; try again after its delay. */
        RATE_LIMITED("RateLimited", ""),
        /** The forge refused the token lent for the call. */
        CREDENTIAL_REFUSED("CredentialRefused", ""),
        /** The forge names no such repository, or the token may not see it. */
        NO_SUCH_REPOSITORY("NoSuchRepository", "repository"),
        /** The forge names no such pull request, or the token may not see it. */
        NO_SUCH_PULL_REQUEST("NoSuchPullRequest", "pull request"),
        /** The forge could not be reached; nothing was written, or a retry finds it done. */
        UNREACHABLE("Unreachable", ""),
        /** A write was sent and no answer came: whether the forge took it is unknown. */
        WRITE_OUTCOME_UNKNOWN("WriteOutcomeUnknown", ""),
        /** The call cannot be done, for a reason the message names. */
        FAILED("Failed", "");

        private final String error;

        private final String noun;

        Kind(String error, String noun) {
            this.error = error;
            this.noun = noun;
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

    private final transient Kind kind;

    private final long retryAfter;

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words; never a forge's words, a token or an address.
     */
    public PullRequestsFailure(Kind kind, String message) {
        this(kind, message, 0);
    }

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words; never a forge's words, a token or an address.
     * @param cause What the forge's client threw, for the log alone, or {@code null}.
     */
    public PullRequestsFailure(Kind kind, String message, @Nullable Throwable cause) {
        this(kind, message, 0);
        initCause(cause);
    }

    private PullRequestsFailure(Kind kind, String message, long retryAfter) {
        super(message);
        this.kind = kind;
        this.retryAfter = retryAfter;
    }

    /**
     * Names a rate limit.
     *
     * @param delay How long the forge asked to wait, or {@code null} when it said nothing.
     * @return The failure.
     */
    public static PullRequestsFailure rateLimited(java.time.@Nullable Duration delay) {
        final long seconds = delay == null ? 0 : Math.max(0, (delay.toMillis() + 999) / 1000);
        return new PullRequestsFailure(
                Kind.RATE_LIMITED, "the forge's rate limit is spent", seconds);
    }

    /**
     * Names a failed forge call by the contract's error, judged by the kind of failure the client
     * names alone; no word of the forge's reaches the message, only the cause, for the log.
     *
     * @param forge The forge's name, for the message, such as {@code GitHub}.
     * @param kind The client's failure kind by name: {@code CREDENTIAL_REFUSED}, {@code NOT_FOUND},
     *     {@code RATE_LIMITED}, {@code UNAVAILABLE}, {@code WRITE_OUTCOME_UNKNOWN}, {@code
     *     MALFORMED} or {@code REFUSED}.
     * @param delay How long the forge asked to wait, or {@code null}.
     * @param write Whether the call was a write, whose lost answer is never repeated.
     * @param missing What the forge not finding the thing asked for means: {@link
     *     Kind#NO_SUCH_REPOSITORY} or {@link Kind#NO_SUCH_PULL_REQUEST}.
     * @param cause What the client threw.
     * @return The failure to throw.
     */
    public static PullRequestsFailure of(
            String forge,
            String kind,
            java.time.@Nullable Duration delay,
            boolean write,
            Kind missing,
            Throwable cause) {
        return Caused.by(named(forge, kind, delay, write, missing), cause);
    }

    private static PullRequestsFailure named(
            String forge,
            String kind,
            java.time.@Nullable Duration delay,
            boolean write,
            Kind missing) {
        return switch (kind) {
            case "CREDENTIAL_REFUSED" ->
                    new PullRequestsFailure(
                            Kind.CREDENTIAL_REFUSED, forge + " refused the lent token");
            case "NOT_FOUND" ->
                    new PullRequestsFailure(missing, forge + " names no such " + missing.noun);
            case "RATE_LIMITED" -> rateLimited(delay);
            case "UNAVAILABLE" ->
                    new PullRequestsFailure(Kind.UNREACHABLE, forge + " did not answer");
            case "WRITE_OUTCOME_UNKNOWN" ->
                    write
                            ? new PullRequestsFailure(
                                    Kind.WRITE_OUTCOME_UNKNOWN,
                                    forge + " may have taken the write; its answer was lost")
                            : new PullRequestsFailure(Kind.UNREACHABLE, forge + " did not answer");
            case "MALFORMED" ->
                    write
                            ? new PullRequestsFailure(
                                    Kind.WRITE_OUTCOME_UNKNOWN,
                                    forge + " answered the write with nothing readable")
                            : new PullRequestsFailure(
                                    Kind.FAILED,
                                    forge + " answered with something that is no answer");
            default -> new PullRequestsFailure(Kind.FAILED, forge + " refused the request");
        };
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
     * @return Whole seconds, rounded up; 0 when the forge said nothing.
     */
    public long retryAfter() {
        return retryAfter;
    }
}
