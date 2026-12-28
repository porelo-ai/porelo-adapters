package org.fuin.porelo.build.github.directory;

import org.fuin.porelo.build.github.GitHubWords;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.forge.github.GitHubException;

/** Names a failed GitHub call by the directory service's error, judged by its kind alone. */
final class GitHubFailures {

    private GitHubFailures() {}

    /**
     * Returns the failure to answer, GitHub's answer behind the adapter's words.
     *
     * @param failure What the client threw.
     * @param missing The error that GitHub not finding what was asked means for this call.
     * @return The failure.
     */
    static DirectoryFailure of(GitHubException failure, Kind missing) {
        if (failure.singleSignOnRequired()) {
            return named(Kind.FAILED, "GitHub wants the token authorized for SSO", failure);
        }
        return switch (failure.kind()) {
            case RATE_LIMITED ->
                    new DirectoryFailure(
                            Kind.RATE_LIMITED,
                            GitHubWords.beside("GitHub's rate limit is spent", failure),
                            DirectoryFailure.seconds(failure.delay()),
                            failure);
            case CREDENTIAL_REFUSED ->
                    named(Kind.CREDENTIAL_REFUSED, "GitHub refused the lent token", failure);
            case NOT_FOUND -> named(missing, "GitHub names nothing of that name", failure);
            case UNAVAILABLE, WRITE_OUTCOME_UNKNOWN ->
                    named(Kind.UNREACHABLE, "GitHub did not answer", failure);
            case MALFORMED, ATTACHMENT_NOT_SHOWN ->
                    named(Kind.FAILED, "GitHub answered with something unreadable", failure);
            case REFUSED -> named(Kind.FAILED, "GitHub refused the request", failure);
        };
    }

    /**
     * Returns a failure in the adapter's words, GitHub's answer behind them.
     *
     * @param kind The error.
     * @param own What failed, in the adapter's words.
     * @param failure What the client threw.
     * @return The failure.
     */
    static DirectoryFailure named(Kind kind, String own, GitHubException failure) {
        return new DirectoryFailure(kind, GitHubWords.beside(own, failure), failure);
    }
}
