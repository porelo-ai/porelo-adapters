package org.fuin.porelo.build.github.directory;

import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.forge.github.GitHubException;

/** Names a failed GitHub call by the directory service's error, judged by its kind alone. */
final class GitHubFailures {

    private GitHubFailures() {}

    /**
     * Returns the failure to answer, with no word of GitHub's, which could carry the token.
     *
     * @param failure What the client threw.
     * @param missing The error that GitHub not finding what was asked means for this call.
     * @return The failure.
     */
    static DirectoryFailure of(GitHubException failure, Kind missing) {
        if (failure.singleSignOnRequired()) {
            return new DirectoryFailure(Kind.FAILED, "GitHub wants the token authorized for SSO");
        }
        return switch (failure.kind()) {
            case RATE_LIMITED ->
                    new DirectoryFailure(
                            Kind.RATE_LIMITED,
                            "GitHub's rate limit is spent",
                            DirectoryFailure.seconds(failure.delay()));
            case CREDENTIAL_REFUSED ->
                    new DirectoryFailure(Kind.CREDENTIAL_REFUSED, "GitHub refused the lent token");
            case NOT_FOUND -> new DirectoryFailure(missing, "GitHub names nothing of that name");
            case UNAVAILABLE, WRITE_OUTCOME_UNKNOWN ->
                    new DirectoryFailure(Kind.UNREACHABLE, "GitHub did not answer");
            case MALFORMED, ATTACHMENT_NOT_SHOWN ->
                    new DirectoryFailure(Kind.FAILED, "GitHub answered with something unreadable");
            case REFUSED -> new DirectoryFailure(Kind.FAILED, "GitHub refused the request");
        };
    }
}
