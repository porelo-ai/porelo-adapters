package org.fuin.porelo.issues.api;

import java.io.Serial;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The tracker would not answer an issues call, or a write's fate is unknown, for a reason Porelo
 * acts on; never the tracker's own text and never the token.
 */
public final class ForgeIssuesRefused extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    /** Why, as the issues contract names it. */
    public enum Reason {

        /** The tracker limits how often it is asked, and the limit is reached. */
        RATE_LIMITED("RateLimited"),

        /**
         * The tracker refused the token: expired, revoked, wrong, or without the scope it needs.
         */
        CREDENTIAL_REFUSED("CredentialRefused"),

        /** The tracker takes the token but shows no account for it. */
        NO_ACCOUNT("NoAccount"),

        /** The tracker knows no issue of that reference, or the token may not see it. */
        NO_SUCH_ISSUE("NoSuchIssue"),

        /** The tracker knows no such scope, or the token may not see it. */
        NO_SUCH_SCOPE("NoSuchScope"),

        /** The tracker did not answer, or answered something that is not an answer. */
        UNREACHABLE("Unreachable"),

        /**
         * A write was sent and no answer says whether it was made; Porelo reads before it sends
         * again.
         */
        WRITE_OUTCOME_UNKNOWN("WriteOutcomeUnknown"),

        /** The issue changed since the version given; nothing was written. */
        CONFLICT("Conflict"),

        /** The tracker would not hold a member, a field or a create's step; nothing was written. */
        REFUSED("Refused");

        private final String wire;

        Reason(final String wire) {
            this.wire = wire;
        }

        /**
         * Returns the error's name on the wire, without the interface.
         *
         * @return It.
         */
        public String wire() {
            return wire;
        }

        /**
         * Returns the reason a wire name stands for.
         *
         * @param wire A fully qualified error name.
         * @return It, or {@code null} when the name is none of these.
         */
        static @Nullable Reason of(final @Nullable String wire) {
            for (final Reason reason : values()) {
                if (IssuesProtocol.error(reason).equals(wire)) {
                    return reason;
                }
            }
            return null;
        }
    }

    private final Reason reason;

    private final long retryAfterSeconds;

    private final @Nullable String detail;

    private final @Nullable String version;

    private final @Nullable String field;

    private final @Nullable String reference;

    /**
     * Constructor, for every reason but those that carry more: {@link #conflict} and {@link
     * #refused} make those.
     *
     * @param reason Why.
     * @throws IllegalArgumentException For {@link Reason#CONFLICT} or {@link Reason#REFUSED}, which
     *     carry a version or a field.
     */
    public ForgeIssuesRefused(final Reason reason) {
        this(carriesNothing(reason), 0, null, null, null, null);
    }

    private static Reason carriesNothing(final Reason reason) {
        if (reason == Reason.CONFLICT || reason == Reason.REFUSED) {
            throw new IllegalArgumentException(
                    reason.wire() + " carries what it names; make it with its factory");
        }
        return reason;
    }

    private ForgeIssuesRefused(
            final Reason reason,
            final long retryAfterSeconds,
            final @Nullable String version,
            final @Nullable String field,
            final @Nullable String reference,
            final @Nullable String detail) {
        super(message(reason, retryAfterSeconds));
        this.reason = reason;
        this.retryAfterSeconds = Math.max(0, retryAfterSeconds);
        this.detail = detail == null || detail.isBlank() ? null : detail;
        this.version = version;
        this.field = field;
        this.reference = reference;
    }

    /**
     * Returns a conflict: the issue changed since the version given.
     *
     * @param version The version it has now.
     * @return The refusal.
     */
    public static ForgeIssuesRefused conflict(final String version) {
        return new ForgeIssuesRefused(
                Reason.CONFLICT, 0, Answers.required(version, "version"), null, null, null);
    }

    /**
     * Returns a refusal of what the tracker would not hold.
     *
     * @param field The member, field or create's step it would not hold.
     * @param reference The issue a create made before the step failed; {@code null} otherwise.
     * @return The refusal.
     * @throws IllegalArgumentException When the field is blank, or the reference given is none.
     */
    public static ForgeIssuesRefused refused(final String field, final @Nullable String reference) {
        return new ForgeIssuesRefused(
                Reason.REFUSED,
                0,
                null,
                Answers.required(field, "field"),
                reference == null ? null : IssuesProtocol.reference(reference),
                null);
    }

    /**
     * Returns the version the issue has now, for {@link Reason#CONFLICT}.
     *
     * @return It; {@code null} for any other reason.
     */
    public @Nullable String version() {
        return version;
    }

    /**
     * Returns what the tracker would not hold, for {@link Reason#REFUSED}.
     *
     * @return It; {@code null} for any other reason.
     */
    public @Nullable String field() {
        return field;
    }

    /**
     * Returns the issue a create made before a step failed, for {@link Reason#REFUSED}.
     *
     * @return It; {@code null} when none was made.
     */
    public @Nullable String reference() {
        return reference;
    }

    /** Checks the reason first, so a missing one is named rather than failing the message. */
    private static String message(final Reason reason, final long retryAfterSeconds) {
        Objects.requireNonNull(reason, "reason");
        return reason.wire()
                + (reason == Reason.RATE_LIMITED
                        ? " for " + Math.max(0, retryAfterSeconds) + " seconds"
                        : "");
    }

    /**
     * Returns a rate limit.
     *
     * @param retryAfterSeconds When asking again can succeed; 0 when the forge did not say.
     * @return The refusal.
     */
    public static ForgeIssuesRefused rateLimited(final long retryAfterSeconds) {
        return rateLimited(retryAfterSeconds, null);
    }

    /**
     * Returns a rate limit with the tracker's own words.
     *
     * @param retryAfterSeconds When asking again can succeed; 0 when the forge did not say.
     * @param detail What the tracker said of the limit, never a token; null when it said nothing.
     * @return The refusal.
     */
    public static ForgeIssuesRefused rateLimited(
            final long retryAfterSeconds, final @Nullable String detail) {
        return new ForgeIssuesRefused(
                Reason.RATE_LIMITED, retryAfterSeconds, null, null, null, detail);
    }

    /**
     * Returns what the tracker said of a rate limit, for {@link Reason#RATE_LIMITED}.
     *
     * @return Its words; {@code null} when it said none, and for any other reason.
     */
    public @Nullable String detail() {
        return detail;
    }

    /**
     * Returns why.
     *
     * @return The reason.
     */
    public Reason reason() {
        return reason;
    }

    /**
     * Returns when asking again can succeed, for {@link Reason#RATE_LIMITED}.
     *
     * @return Seconds; 0 when the forge did not say.
     */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
