package org.fuin.porelo.build.github.tracker;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.Delivery;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Part;
import org.jspecify.annotations.Nullable;

/**
 * What became of one request part of an {@code execute}, and how GitHub's answers and failures read
 * as the interface's {@link Failure} and {@link CommandResult}. GitHub's own words are kept in
 * every failure; the forge client has already scrubbed them of credentials.
 */
final class Outcomes {

    /** The wait answered when GitHub refused for its rate and named none. */
    private static final Duration UNNAMED_WAIT = Duration.ofMinutes(1);

    /** The wait answered when the hold of a refusal ended while other requests were under way. */
    private static final Duration HOLD_ENDED = Duration.ofSeconds(1);

    private Outcomes() {}

    /** What became of a part. */
    enum Kind {
        /** GitHub saved it. */
        SAVED,
        /** It was not written, for certain: refused, refused for the rate, or found invalid. */
        FAILED,
        /** It was sent and may stand or not. */
        UNKNOWN,
        /** It was not sent. */
        NOT_SENT
    }

    /**
     * One part's outcome.
     *
     * @param kind What became of it.
     * @param value What GitHub answered for a saved part: an item's or a comment's id; else null.
     * @param failure Why a failed part failed; else null.
     * @param cause Why an unknown part is not known, for the adapter's log; else null.
     */
    record Result(
            Kind kind, @Nullable String value, @Nullable Failure failure, @Nullable String cause) {

        static Result saved(final @Nullable String value) {
            return new Result(Kind.SAVED, value, null, null);
        }

        static Result failed(final Failure failure) {
            return new Result(Kind.FAILED, null, failure, null);
        }

        static Result unknown(final String cause) {
            return new Result(Kind.UNKNOWN, null, null, cause);
        }

        static final Result UNKNOWN = new Result(Kind.UNKNOWN, null, null, null);

        static final Result NOT_SENT = new Result(Kind.NOT_SENT, null, null, null);
    }

    /**
     * Reads one part of a batched answer.
     *
     * @param part The part as GitHub answered it.
     * @param held How long writes are held after the answer, or null when they are not.
     * @param refused The part of the issue a refusal is laid on, or null.
     * @return Its outcome.
     */
    static Result of(
            final Batch.Outcome<String> part,
            final @Nullable Duration held,
            final @Nullable Part refused) {
        final String words = Objects.requireNonNullElse(part.error(), "GitHub gave no reason.");
        return switch (part.kind()) {
            case SAVED -> Result.saved(part.value());
            case REFUSED -> Result.failed(new Failure.Refused(refused, words));
            case RATE_LIMITED ->
                    Result.failed(
                            new Failure.RateLimited(
                                    Objects.requireNonNullElse(held, HOLD_ENDED), words));
            case UNKNOWN -> Result.unknown("GitHub's answer to the part: " + words);
            case NOT_SENT -> Result.NOT_SENT;
        };
    }

    /**
     * Reads a write that threw: what the pace refused before sending, what the client refused
     * before sending, or what GitHub answered.
     *
     * @param thrown What the write threw.
     * @param refused The part of the issue a refusal is laid on, or null.
     * @return Its outcome.
     */
    static Result thrown(final RuntimeException thrown, final @Nullable Part refused) {
        if (thrown instanceof ForgeIssuesRefused pace) {
            // The pace throws only before sending, or for GitHub's rate, which applied nothing.
            return pace.reason() == ForgeIssuesRefused.Reason.RATE_LIMITED
                    ? Result.failed(failure(pace))
                    : Result.NOT_SENT;
        }
        if (thrown instanceof IllegalArgumentException invalid) {
            // The client checks every change before its first request, so nothing was sent.
            return Result.failed(new Failure.Invalid(refused, words(invalid)));
        }
        if (thrown instanceof GitHubException github) {
            return switch (github.kind()) {
                case REFUSED -> Result.failed(new Failure.Refused(refused, words(github)));
                case CREDENTIAL_REFUSED ->
                        Result.failed(new Failure.CredentialRefused(words(github)));
                case NOT_FOUND ->
                        Result.failed(
                                new Failure.NotFound(
                                        refused == null ? "" : refused.toString(), words(github)));
                case RATE_LIMITED ->
                        Result.failed(
                                new Failure.RateLimited(
                                        Objects.requireNonNullElse(github.delay(), UNNAMED_WAIT),
                                        words(github)));
                // A write whose answer failed may stand: it is never sent again unseen.
                case WRITE_OUTCOME_UNKNOWN, UNAVAILABLE, MALFORMED, ATTACHMENT_NOT_SHOWN ->
                        github.delivery() == Delivery.NOT_SENT
                                ? Result.NOT_SENT
                                : Result.unknown(github.kind() + ": " + words(github));
            };
        }
        // A failure of the adapter's own: whatever was sent may stand.
        return Result.unknown(thrown.getClass().getName() + ": " + words(thrown));
    }

    /**
     * Reads a failure of a read, before anything was written.
     *
     * @param thrown What the read threw.
     * @param board The board, named by a failure to find it.
     * @return The failure.
     */
    static Failure ofRead(final RuntimeException thrown, final String board) {
        if (thrown instanceof ForgeIssuesRefused refused) {
            return switch (refused.reason()) {
                case RATE_LIMITED -> failure(refused);
                case CREDENTIAL_REFUSED, NO_ACCOUNT ->
                        new Failure.CredentialRefused(words(refused));
                case NO_SUCH_SCOPE, NO_SUCH_ISSUE -> new Failure.NotFound(board, words(refused));
                case UNREACHABLE, WRITE_OUTCOME_UNKNOWN -> new Failure.Unreachable(words(refused));
                case CONFLICT, REFUSED -> new Failure.Internal(words(refused));
            };
        }
        if (thrown instanceof GitHubException github) {
            return switch (github.kind()) {
                case CREDENTIAL_REFUSED -> new Failure.CredentialRefused(words(github));
                case NOT_FOUND -> new Failure.NotFound(board, words(github));
                case RATE_LIMITED ->
                        new Failure.RateLimited(
                                Objects.requireNonNullElse(github.delay(), UNNAMED_WAIT),
                                words(github));
                default -> new Failure.Unreachable(words(github));
            };
        }
        return new Failure.Internal(words(thrown));
    }

    /**
     * Answers what became of one command from the outcomes of its parts, in order.
     *
     * @param command The command.
     * @param parts Its parts' outcomes; none when nothing of it was sent.
     * @return Its result.
     */
    static CommandResult command(final CommandId command, final List<Result> parts) {
        if (parts.isEmpty()) {
            return new CommandResult.NotSent(command);
        }
        boolean saved = false;
        boolean sent = false;
        @Nullable Failure first = null;
        for (final Result part : parts) {
            switch (part.kind()) {
                case UNKNOWN -> {
                    return new CommandResult.Unknown(command, unclear(part));
                }
                case SAVED -> {
                    saved = true;
                    sent = true;
                }
                case FAILED -> {
                    sent = true;
                    if (first == null) {
                        first = part.failure();
                    }
                }
                case NOT_SENT -> {
                    // Neither written nor failed: it counts only when nothing else happened.
                }
            }
        }
        if (first == null) {
            return saved
                    ? (parts.stream().allMatch(part -> part.kind() == Kind.SAVED)
                            ? new CommandResult.Done(command)
                            : new CommandResult.Partly(
                                    command,
                                    new Failure.Internal("A later step of it was not sent.")))
                    : new CommandResult.NotSent(command);
        }
        return saved
                ? new CommandResult.Partly(command, first)
                : sent
                        ? new CommandResult.Failed(command, first)
                        : new CommandResult.NotSent(command);
    }

    /** Why an unknown part is not known, in GitHub's words where its answer had any. */
    private static Failure unclear(final Result part) {
        return new Failure.Unreachable(
                Objects.requireNonNullElse(part.cause(), "GitHub's answer does not tell."));
    }

    private static Failure failure(final ForgeIssuesRefused rate) {
        return new Failure.RateLimited(
                Duration.ofSeconds(Math.max(1, rate.retryAfterSeconds())), words(rate));
    }

    /** GitHub's own words where a cause carries them, else the failure's own message. */
    static String words(final Throwable thrown) {
        for (@Nullable Throwable at = thrown; at != null; at = at.getCause()) {
            if (at instanceof GitHubException github) {
                final @Nullable String forge = github.forgeMessage();
                if (forge != null && !forge.isBlank()) {
                    return forge;
                }
                final @Nullable String message = github.getMessage();
                if (message != null && !message.isBlank()) {
                    return message;
                }
            }
        }
        if (thrown instanceof ForgeIssuesRefused refused) {
            final @Nullable String detail = refused.detail();
            if (detail != null) {
                return detail;
            }
        }
        final @Nullable String message = thrown.getMessage();
        return message == null || message.isBlank() ? thrown.getClass().getSimpleName() : message;
    }
}
