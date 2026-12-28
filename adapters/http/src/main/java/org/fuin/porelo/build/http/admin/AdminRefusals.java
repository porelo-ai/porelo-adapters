package org.fuin.porelo.build.http.admin;

import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeAdminRefused.Reason;
import org.fuin.porelo.build.http.FailureLog;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * The one place that turns a forge-side {@link AdminFailure} into what the administration contract
 * carries: its refusal, or {@link FunctionNotSupported} for a function the forge lacks. A failure
 * the contract names no error for, and an {@link InvalidArgument}, is thrown as it is, which the
 * dispatch answers as {@code Failed} with its message, which holds no token and no key.
 */
public final class AdminRefusals {

    private AdminRefusals() {}

    /**
     * Runs an administration call and answers its failure as the contract does.
     *
     * @param <T> What the call returns.
     * @param call The call.
     * @return Its answer.
     * @throws ForgeAdminRefused When the forge would not answer, or a write's fate is unknown.
     * @throws FunctionNotSupported When the forge lacks the function.
     */
    public static <T> T answering(Supplier<T> call) {
        try {
            return call.get();
        } catch (AdminFailure failure) {
            throw refused(failure);
        } catch (InvalidArgument invalid) {
            // The contract names no error for a parameter it cannot take: as the other services
            // answer it, Failed with the words that name the parameter and never its value.
            throw new AdminFailure(AdminFailure.Kind.FAILED, String.valueOf(invalid.getMessage()));
        }
    }

    /**
     * Runs a call as {@link #answering(Supplier)} does and writes what a forge failed to the log.
     *
     * @param <T> What the call returns.
     * @param failures The log.
     * @param method The contract's method.
     * @param token The token lent for the call, or {@code null} when none was.
     * @param call The call.
     * @return Its answer.
     */
    static <T> T answering(
            FailureLog failures, String method, @Nullable String token, Supplier<T> call) {
        return failures.answering(method, token, () -> answering(call));
    }

    /**
     * Returns what the contract carries for a failure.
     *
     * @param failure What the forge side threw.
     * @return The exception to throw.
     */
    static RuntimeException refused(AdminFailure failure) {
        final RuntimeException refused = named(failure);
        // The contract's error has no words: what the forge said goes to the log with the cause.
        if (refused != failure && failure.getCause() != null) {
            refused.initCause(failure);
        }
        return refused;
    }

    private static RuntimeException named(AdminFailure failure) {
        return switch (failure.kind()) {
            case RATE_LIMITED -> ForgeAdminRefused.rateLimited(failure.retryAfter());
            case CREDENTIAL_REFUSED -> new ForgeAdminRefused(Reason.CREDENTIAL_REFUSED);
            case NO_SUCH_ORGANIZATION -> new ForgeAdminRefused(Reason.NO_SUCH_ORGANIZATION);
            case NO_SUCH_REPOSITORY -> new ForgeAdminRefused(Reason.NO_SUCH_REPOSITORY);
            case UNREACHABLE -> new ForgeAdminRefused(Reason.UNREACHABLE);
            case WRITE_OUTCOME_UNKNOWN -> new ForgeAdminRefused(Reason.WRITE_OUTCOME_UNKNOWN);
            case NOT_SUPPORTED ->
                    new FunctionNotSupported(Objects.requireNonNull(failure.function()));
            case FAILED -> failure;
        };
    }
}
