package org.fuin.porelo.build.forgejo.directory;

import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;

/** Names a failed Forgejo call by the directory service's error, judged by its kind alone. */
final class ForgejoFailures {

    private ForgejoFailures() {}

    /**
     * Returns the failure to answer, with no word of Forgejo's, which could carry the token.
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
                            "Forgejo's rate limit is spent",
                            DirectoryFailure.seconds(failure.delay()));
            case CREDENTIAL_REFUSED ->
                    new DirectoryFailure(Kind.CREDENTIAL_REFUSED, "Forgejo refused the lent token");
            case NOT_FOUND -> new DirectoryFailure(missing, "Forgejo names nothing of that name");
            case UNAVAILABLE, WRITE_OUTCOME_UNKNOWN ->
                    new DirectoryFailure(Kind.UNREACHABLE, "Forgejo did not answer");
            case MALFORMED ->
                    new DirectoryFailure(Kind.FAILED, "Forgejo answered with something unreadable");
            case REFUSED -> new DirectoryFailure(Kind.FAILED, "Forgejo refused the request");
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
}
