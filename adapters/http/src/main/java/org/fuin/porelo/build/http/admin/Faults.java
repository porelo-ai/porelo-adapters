package org.fuin.porelo.build.http.admin;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Names a failed forge call by the contract's error, judged by the kind of failure alone; nothing
 * the forge said is passed on, as it could carry a token or a key.
 */
public final class Faults {

    private Faults() {}

    /**
     * Names a failure.
     *
     * @param forge The forge's name, for the words.
     * @param fault The client's kind of failure.
     * @param status The HTTP status the client names, or 0.
     * @param delay The wait the forge asked for, or {@code null}.
     * @param write Whether the call was a write, which is never repeated.
     * @param missing The error that the forge not finding what was asked means for this call.
     * @return The failure to throw.
     */
    public static AdminFailure failure(
            String forge,
            Fault fault,
            int status,
            @Nullable Duration delay,
            boolean write,
            AdminFailure.Kind missing) {
        return switch (fault) {
            case WRITE_OUTCOME_UNKNOWN ->
                    write
                            ? new AdminFailure(
                                    AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN,
                                    forge + " may have taken the write; its answer was lost")
                            : new AdminFailure(
                                    AdminFailure.Kind.UNREACHABLE, forge + " did not answer");
            case RATE_LIMITED ->
                    AdminFailure.rateLimited(
                            delay == null ? 0 : Math.max(0, (delay.toMillis() + 999) / 1000));
            case CREDENTIAL_REFUSED ->
                    new AdminFailure(
                            AdminFailure.Kind.CREDENTIAL_REFUSED,
                            forge + " refused the lent token");
            case NOT_FOUND -> new AdminFailure(missing, forge + " names no such target");
            case UNAVAILABLE ->
                    new AdminFailure(AdminFailure.Kind.UNREACHABLE, forge + " did not answer");
            case MALFORMED ->
                    write
                            ? new AdminFailure(
                                    AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN,
                                    forge + " answered the write with nothing readable")
                            : new AdminFailure(
                                    AdminFailure.Kind.FAILED,
                                    forge + " answered with something that is no answer");
            case REFUSED ->
                    new AdminFailure(
                            AdminFailure.Kind.FAILED,
                            forge + " refused the request, answering " + status);
        };
    }

    /**
     * Names a refused add of a deploy key, whose words add a hint for 422.
     *
     * @param forge The forge's name.
     * @param status The HTTP status.
     * @return The failure.
     */
    public static AdminFailure keyRefused(String forge, int status) {
        return new AdminFailure(
                AdminFailure.Kind.FAILED,
                forge
                        + " did not take the key, answering "
                        + status
                        + (status == 422
                                ? "; it may stand on another repository or on a person's account"
                                        + " there"
                                : ""));
    }
}
