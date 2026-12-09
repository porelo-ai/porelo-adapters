package org.fuin.porelo.build.github.tracker;

import java.time.Duration;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.model.Capability;
import org.jspecify.annotations.Nullable;

/**
 * Turns what a GitHub read threw into the interface's {@link Failure}: GitHub's own words, which
 * the forge client keeps as the cause's message, go into the failure's message, and the token lent
 * for the call never does.
 */
final class Failures {

    private Failures() {}

    /**
     * Names a failed read.
     *
     * @param thrown What the read threw.
     * @param what The board, scope or issue the read was about, named when GitHub shows none.
     * @param token The token lent for the call, kept out of every message.
     * @return The exception to throw.
     */
    static TrackerException of(
            final RuntimeException thrown, final String what, final String token) {
        if (thrown instanceof TrackerException tracker) {
            return tracker;
        }
        return new TrackerException(failure(thrown, what, token), null);
    }

    /**
     * Names one refusal, such as a list that failed alone.
     *
     * @param thrown What the read threw.
     * @param what What it was about.
     * @param token The token lent for the call.
     * @return The failure.
     */
    static Failure failure(final RuntimeException thrown, final String what, final String token) {
        if (thrown instanceof ForgeIssuesRefused refused) {
            return refused(refused, what, token);
        }
        if (thrown instanceof IllegalArgumentException) {
            // Found before GitHub was asked: an access that names no GitHub instance.
            return new Failure.Invalid(
                    null, clean("GitHub could not be asked: " + thrown.getMessage(), token));
        }
        return new Failure.Internal(
                clean(
                        "The GitHub read failed: "
                                + thrown.getClass().getSimpleName()
                                + (thrown.getMessage() == null ? "" : ": " + thrown.getMessage()),
                        token));
    }

    /**
     * Names a refusal the read's own lists gave by its reason alone.
     *
     * @param reason The reason's name, as a list's outcome carries it.
     * @param what What it was about.
     * @return The failure.
     */
    static Failure reason(final String reason, final String what) {
        final ForgeIssuesRefused.Reason known;
        try {
            known = ForgeIssuesRefused.Reason.valueOf(reason);
        } catch (final IllegalArgumentException e) {
            return new Failure.Unreachable("GitHub refused the read of " + what + ": " + reason);
        }
        return named(known, what, 0, "GitHub refused the read of " + what + ": " + known.wire());
    }

    private static Failure refused(
            final ForgeIssuesRefused refused, final String what, final String token) {
        final StringBuilder message =
                new StringBuilder("GitHub refused the read of ")
                        .append(what)
                        .append(": ")
                        .append(refused.reason().wire());
        final @Nullable String detail = refused.detail();
        if (detail != null) {
            message.append(": ").append(detail);
        }
        final @Nullable Throwable cause = refused.getCause();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) {
            message.append(": ").append(cause.getMessage());
        }
        return named(
                refused.reason(),
                what,
                refused.retryAfterSeconds(),
                clean(message.toString(), token));
    }

    private static Failure named(
            final ForgeIssuesRefused.Reason reason,
            final String what,
            final long retryAfterSeconds,
            final String message) {
        return switch (reason) {
            case RATE_LIMITED ->
                    new Failure.RateLimited(
                            Duration.ofSeconds(Math.max(1, retryAfterSeconds)), message);
            case CREDENTIAL_REFUSED, NO_ACCOUNT -> new Failure.CredentialRefused(message);
            case NO_SUCH_ISSUE, NO_SUCH_SCOPE -> new Failure.NotFound(what, message);
            case UNREACHABLE, WRITE_OUTCOME_UNKNOWN -> new Failure.Unreachable(message);
            case CONFLICT, REFUSED -> new Failure.Refused(null, message);
        };
    }

    /**
     * Answers a view GitHub cannot give.
     *
     * @param capability What it lacks.
     * @param message One sentence.
     * @return The exception.
     */
    static TrackerException notSupported(final Capability capability, final String message) {
        return new TrackerException(new Failure.NotSupported(capability, message));
    }

    /** Drops the token from a text, should GitHub or a client ever echo it. */
    private static String clean(final String text, final String token) {
        return token.isEmpty() ? text : text.replace(token, "[token]");
    }
}
