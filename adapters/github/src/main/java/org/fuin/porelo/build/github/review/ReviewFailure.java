package org.fuin.porelo.build.github.review;

import java.time.Duration;
import org.fuin.porelo.forge.github.GitHubException;
import org.jspecify.annotations.Nullable;

/**
 * A review call that failed, named by the error the review contract answers it with. Its message
 * names what failed in the adapter's own words; what the client said stays in its cause, for the
 * log.
 */
public final class ReviewFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The contract's errors. */
    public enum Kind {
        /** GitHub's rate limit is spent; try again after its delay. */
        RATE_LIMITED("RateLimited"),
        /** GitHub refused the token lent for the call. */
        CREDENTIAL_REFUSED("CredentialRefused"),
        /**
         * GitHub took the token but shows no account for it, as for an app's installation token.
         */
        NO_ACCOUNT("NoAccount"),
        /** GitHub names no such pull request, or the token may not see it. */
        NO_SUCH_PULL_REQUEST("NoSuchPullRequest"),
        /** GitHub names no such thread. */
        NO_SUCH_THREAD("NoSuchThread"),
        /** GitHub could not be reached; nothing was written. */
        UNREACHABLE("Unreachable"),
        /** A write was sent and no answer came: whether GitHub took it is unknown. */
        WRITE_OUTCOME_UNKNOWN("WriteOutcomeUnknown"),
        /** The document asks for what profile 2 cannot carry. */
        NOT_IN_PROFILE("NotInProfile");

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

    private final transient Kind kind;

    private final String field;

    private final long retryAfter;

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words.
     * @param cause What failed below, for the log alone, or {@code null} when the adapter refused
     *     on its own.
     */
    public ReviewFailure(Kind kind, String message, @Nullable Throwable cause) {
        this(kind, message, cause, "");
    }

    /**
     * Constructor.
     *
     * @param kind The error.
     * @param message What failed, in words.
     * @param cause What failed below, for the log alone, or {@code null} when the adapter refused
     *     on its own.
     * @param field For {@link Kind#NOT_IN_PROFILE}, the first point of the document refused.
     */
    public ReviewFailure(Kind kind, String message, @Nullable Throwable cause, String field) {
        this(kind, message, cause, field, 0);
    }

    private ReviewFailure(
            Kind kind, String message, @Nullable Throwable cause, String field, long retryAfter) {
        super(message, cause);
        this.kind = kind;
        this.field = field;
        this.retryAfter = retryAfter;
    }

    /**
     * Returns the first point of the document refused, for {@link Kind#NOT_IN_PROFILE}.
     *
     * @return A path, or "" for another kind.
     */
    public String field() {
        return field;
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
     * Returns how long GitHub asked to wait, for {@link Kind#RATE_LIMITED}.
     *
     * @return Whole seconds, rounded up; 0 when GitHub said nothing.
     */
    public long retryAfter() {
        return retryAfter;
    }

    /**
     * Names a failed GitHub call by the contract's error, judged by the kind of failure the client
     * names alone, or gives back {@code null} when none fits: a request GitHub refused for another
     * reason, or answered with nothing readable.
     *
     * @param failure What the client threw.
     * @param write Whether the call was a write, which is never repeated.
     * @param missing The error that GitHub not finding what was asked means for this call.
     * @return The failure to answer, or {@code null}.
     */
    public static @Nullable ReviewFailure of(GitHubException failure, boolean write, Kind missing) {
        return switch (failure.kind()) {
            case WRITE_OUTCOME_UNKNOWN ->
                    write
                            ? new ReviewFailure(
                                    Kind.WRITE_OUTCOME_UNKNOWN,
                                    "GitHub may have taken the write; its answer was lost",
                                    failure)
                            : new ReviewFailure(Kind.UNREACHABLE, "GitHub did not answer", failure);
            case RATE_LIMITED ->
                    new ReviewFailure(
                            Kind.RATE_LIMITED,
                            "GitHub's rate limit is spent",
                            failure,
                            "",
                            seconds(failure.delay()));
            case CREDENTIAL_REFUSED ->
                    new ReviewFailure(
                            Kind.CREDENTIAL_REFUSED, "GitHub refused the lent token", failure);
            case NOT_FOUND ->
                    new ReviewFailure(missing, "GitHub names no such " + noun(missing), failure);
            case UNAVAILABLE ->
                    new ReviewFailure(Kind.UNREACHABLE, "GitHub did not answer", failure);
            // A write GitHub answered with nothing readable may have been taken.
            case MALFORMED ->
                    write
                            ? new ReviewFailure(
                                    Kind.WRITE_OUTCOME_UNKNOWN,
                                    "GitHub answered the write with nothing readable",
                                    failure)
                            : null;
            case REFUSED, ATTACHMENT_NOT_SHOWN -> null;
        };
    }

    /**
     * Names a failed GitHub call as {@link #of} does, and one no contract error fits as a failure
     * of the call that names the kind of failure alone.
     *
     * @param failure What the client threw.
     * @param write Whether the call was a write, which is never repeated.
     * @param missing The error that GitHub not finding what was asked means for this call.
     * @return The failure to throw.
     */
    public static RuntimeException named(GitHubException failure, boolean write, Kind missing) {
        final ReviewFailure named = of(failure, write, missing);
        if (named != null) {
            return named;
        }
        return new IllegalStateException(unanswered(failure), failure);
    }

    /**
     * The words for a failure no contract error fits, which name its kind and nothing GitHub said.
     *
     * @param failure What the client threw.
     * @return The words.
     */
    static String unanswered(GitHubException failure) {
        return switch (failure.kind()) {
            case MALFORMED -> "GitHub answered with something that is no answer";
            case REFUSED -> "GitHub refused the request";
            default -> "GitHub failed the request (" + failure.kind() + ")";
        };
    }

    private static String noun(Kind missing) {
        return missing == Kind.NO_SUCH_THREAD ? "thread" : "pull request";
    }

    /** Whole seconds, rounded up; 0 when GitHub said nothing. */
    private static long seconds(@Nullable Duration delay) {
        return delay == null ? 0 : Math.max(0, (delay.toMillis() + 999) / 1000);
    }
}
