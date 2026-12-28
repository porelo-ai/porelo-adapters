package org.fuin.porelo.build.forgejo.directory;

import org.fuin.porelo.build.forgejo.ForgejoWords;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;

/** Names a failed Forgejo call by the directory service's error, judged by its kind alone. */
final class ForgejoFailures {

    private ForgejoFailures() {}

    /**
     * Returns the failure to answer, Forgejo's answer behind the adapter's words.
     *
     * @param failure What the client threw.
     * @param missing The error that Forgejo not finding what was asked means for this call.
     * @return The failure.
     */
    static DirectoryFailure of(ForgejoException failure, Kind missing) {
        return switch (failure.kind()) {
            case RATE_LIMITED ->
                    new DirectoryFailure(
                            Kind.RATE_LIMITED,
                            ForgejoWords.beside("Forgejo's rate limit is spent", failure),
                            DirectoryFailure.seconds(failure.delay()),
                            failure);
            case CREDENTIAL_REFUSED ->
                    named(Kind.CREDENTIAL_REFUSED, "Forgejo refused the lent token", failure);
            case NOT_FOUND -> named(missing, "Forgejo names nothing of that name", failure);
            case UNAVAILABLE, WRITE_OUTCOME_UNKNOWN ->
                    named(Kind.UNREACHABLE, "Forgejo did not answer", failure);
            case MALFORMED ->
                    named(Kind.FAILED, "Forgejo answered with something unreadable", failure);
            case REFUSED -> named(Kind.FAILED, "Forgejo refused the request", failure);
        };
    }

    /**
     * Whether Forgejo refused for a scope the token lacks, which is no refusal of the token itself.
     *
     * @param failure What the client threw.
     * @return Whether it is a 403 the client judges a refused credential.
     */
    static boolean lacksScope(ForgejoException failure) {
        return failure.kind() == FailureKind.CREDENTIAL_REFUSED && failure.status() == 403;
    }

    /**
     * Returns a failure in the adapter's words, Forgejo's answer behind them.
     *
     * @param kind The error.
     * @param own What failed, in the adapter's words.
     * @param failure What the client threw.
     * @return The failure.
     */
    static DirectoryFailure named(Kind kind, String own, ForgejoException failure) {
        return new DirectoryFailure(kind, ForgejoWords.beside(own, failure), failure);
    }
}
