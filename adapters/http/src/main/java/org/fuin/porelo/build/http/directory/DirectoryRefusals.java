package org.fuin.porelo.build.http.directory;

import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.ForgeDirectoryRefused.Reason;
import org.fuin.porelo.build.http.FailureLog;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * The one place that turns a forge-side {@link DirectoryFailure} into what the directory contract
 * carries: its refusal, or {@link FunctionNotSupported} for a function the forge lacks. A failure
 * the contract names no error for is thrown as it is, which the dispatch answers as {@code Failed}
 * with its message, which holds no token.
 */
public final class DirectoryRefusals {

    private DirectoryRefusals() {}

    /**
     * Runs a directory call and answers its failure as the contract does.
     *
     * @param <T> What the call returns.
     * @param call The call.
     * @return Its answer.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     * @throws FunctionNotSupported When the forge lacks the function.
     */
    public static <T> T answering(Supplier<T> call) {
        try {
            return call.get();
        } catch (DirectoryFailure failure) {
            throw refused(failure);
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
    static RuntimeException refused(DirectoryFailure failure) {
        final RuntimeException refused = named(failure);
        // The contract's error has no words: what the forge said goes to the log with the cause.
        if (refused != failure && failure.getCause() != null) {
            refused.initCause(failure);
        }
        return refused;
    }

    private static RuntimeException named(DirectoryFailure failure) {
        return switch (failure.kind()) {
            case RATE_LIMITED -> ForgeDirectoryRefused.rateLimited(failure.retryAfter());
            case CREDENTIAL_REFUSED -> new ForgeDirectoryRefused(Reason.CREDENTIAL_REFUSED);
            case NO_SUCH_ACCOUNT -> new ForgeDirectoryRefused(Reason.NO_SUCH_ACCOUNT);
            case NO_SUCH_ORGANIZATION -> new ForgeDirectoryRefused(Reason.NO_SUCH_ORGANIZATION);
            case NO_SUCH_REPOSITORY -> new ForgeDirectoryRefused(Reason.NO_SUCH_REPOSITORY);
            case UNREACHABLE -> new ForgeDirectoryRefused(Reason.UNREACHABLE);
            case NOT_SUPPORTED ->
                    new FunctionNotSupported(Objects.requireNonNull(failure.function()));
            case FAILED -> failure;
        };
    }
}
