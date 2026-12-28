package org.fuin.porelo.build.http.admin;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Names a failed forge call by the contract's error, judged by the kind of failure alone. The
 * forge's answer stands behind the adapter's words, as its client cleaned it.
 */
public final class Faults {

    /**
     * What a forge's client says of a failed call.
     *
     * @param fault The client's kind of failure.
     * @param status The HTTP status the client names, or 0.
     * @param delay The wait the forge asked for, or {@code null}.
     * @param said The forge's answer in the client's one line, or {@code null} when none came.
     * @param cause What the client threw.
     */
    public record Failed(
            Fault fault,
            int status,
            @Nullable Duration delay,
            @Nullable String said,
            RuntimeException cause) {

        private String beside(final String own) {
            return said == null ? own : own + ": " + said;
        }
    }

    private Faults() {}

    /**
     * Names a failure.
     *
     * @param forge The forge's name, for the words.
     * @param failed What its client says of the call.
     * @param write Whether the call was a write, which is never repeated.
     * @param missing The error that the forge not finding what was asked means for this call.
     * @return The failure to throw.
     */
    public static AdminFailure failure(
            String forge, Failed failed, boolean write, AdminFailure.Kind missing) {
        final Duration delay = failed.delay();
        return switch (failed.fault()) {
            case WRITE_OUTCOME_UNKNOWN ->
                    write
                            ? named(
                                    AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN,
                                    forge + " may have taken the write; its answer was lost",
                                    failed)
                            : named(
                                    AdminFailure.Kind.UNREACHABLE,
                                    forge + " did not answer",
                                    failed);
            case RATE_LIMITED ->
                    AdminFailure.rateLimited(
                            delay == null ? 0 : Math.max(0, (delay.toMillis() + 999) / 1000),
                            failed.cause());
            case CREDENTIAL_REFUSED ->
                    named(
                            AdminFailure.Kind.CREDENTIAL_REFUSED,
                            forge + " refused the lent token",
                            failed);
            case NOT_FOUND -> named(missing, forge + " names no such target", failed);
            case UNAVAILABLE ->
                    named(AdminFailure.Kind.UNREACHABLE, forge + " did not answer", failed);
            case MALFORMED ->
                    write
                            ? named(
                                    AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN,
                                    forge + " answered the write with nothing readable",
                                    failed)
                            : named(
                                    AdminFailure.Kind.FAILED,
                                    forge + " answered with something that is no answer",
                                    failed);
            case REFUSED -> named(AdminFailure.Kind.FAILED, forge + " refused the request", failed);
        };
    }

    private static AdminFailure named(AdminFailure.Kind kind, String own, Failed failed) {
        return new AdminFailure(kind, failed.beside(own), failed.cause());
    }

    /**
     * Names a refused add of a deploy key, whose words add a hint for 422. The key is taken out of
     * the forge's words, which may repeat it.
     *
     * @param forge The forge's name.
     * @param failed What its client says of the call.
     * @param key The key that was sent.
     * @return The failure.
     */
    public static AdminFailure keyRefused(String forge, Failed failed, String key) {
        final String own =
                forge
                        + " did not take the key"
                        + (failed.status() == 422
                                ? "; it may stand on another repository or on a person's account"
                                        + " there"
                                : "");
        return new AdminFailure(
                AdminFailure.Kind.FAILED, without(failed.beside(own), key), failed.cause());
    }

    /** The words without the key as sent and without its middle, which names it alone. */
    private static String without(String words, String key) {
        String left = words;
        final String sent = key.strip();
        if (!sent.isEmpty()) {
            left = left.replace(sent, "***");
        }
        final String[] parts = sent.split("\\s+");
        if (parts.length > 1) {
            left = left.replace(parts[1], "***");
        }
        return left;
    }
}
