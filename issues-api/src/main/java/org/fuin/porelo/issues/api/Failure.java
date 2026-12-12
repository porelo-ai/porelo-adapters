package org.fuin.porelo.issues.api;

import java.time.Duration;
import org.fuin.porelo.issues.api.model.Capability;
import org.fuin.porelo.issues.api.model.Part;
import org.jspecify.annotations.Nullable;

/**
 * Why something was not read or not written. The same failures answer a view, a batch and one
 * command, so a caller judges them in one place.
 */
public sealed interface Failure {

    /** One sentence for a log or a person, never a secret. */
    String message();

    /**
     * The tracker's rate limit.
     *
     * @param retryAfter how long to wait before the next call
     * @param message one sentence
     */
    record RateLimited(Duration retryAfter, String message) implements Failure {}

    /**
     * The tracker refused the token.
     *
     * @param message one sentence
     */
    record CredentialRefused(String message) implements Failure {}

    /**
     * The tracker shows no such board, scope, issue or label to this token.
     *
     * @param what the reference not found, as it was given
     * @param message one sentence
     */
    record NotFound(String what, String message) implements Failure {}

    /**
     * The tracker does not offer this.
     *
     * @param capability what it lacks
     * @param message one sentence
     */
    record NotSupported(Capability capability, String message) implements Failure {}

    /**
     * The call itself cannot be carried out, found before anything was sent: a column, field or
     * option the board does not have, a value of the wrong kind, a text too long.
     *
     * @param part the part at fault, or null when it is none of an issue's
     * @param message one sentence
     */
    record Invalid(@Nullable Part part, String message) implements Failure {}

    /**
     * The tracker refused a write: a rule of its workflow, a missing permission.
     *
     * @param part the part refused, or null when the tracker named none
     * @param message one sentence
     */
    record Refused(@Nullable Part part, String message) implements Failure {}

    /**
     * The tracker could not be reached, or answered out of its own contract.
     *
     * @param message one sentence
     */
    record Unreachable(String message) implements Failure {}

    /**
     * The implementation holds no copy of the board to answer from, and does not read the whole
     * board for this call: the caller reads the board whole first and then asks again.
     *
     * @param message one sentence
     */
    record NotLoaded(String message) implements Failure {}

    /**
     * The implementation failed.
     *
     * @param message one sentence
     */
    record Internal(String message) implements Failure {}
}
