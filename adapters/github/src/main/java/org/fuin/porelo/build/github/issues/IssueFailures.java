package org.fuin.porelo.build.github.issues;

import java.time.Duration;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/** Names a failed GitHub call by the issues service's error, judged by its kind. */
public final class IssueFailures {

    private IssueFailures() {}

    /**
     * Returns the error to answer, GitHub's own failure kept as its cause, never the token.
     *
     * @param failure What the client threw.
     * @param missing What GitHub not finding what was asked means for this call: NoSuchIssue or
     *     NoSuchScope.
     * @param write Whether the call wrote, so GitHub's silence leaves its outcome unknown.
     * @return The error.
     */
    public static ForgeIssuesRefused of(
            final GitHubException failure,
            final ForgeIssuesRefused.Reason missing,
            final boolean write) {
        final ForgeIssuesRefused refused =
                switch (failure.kind()) {
                    case RATE_LIMITED -> ForgeIssuesRefused.rateLimited(seconds(failure.delay()));
                    case CREDENTIAL_REFUSED ->
                            new ForgeIssuesRefused(ForgeIssuesRefused.Reason.CREDENTIAL_REFUSED);
                    case NOT_FOUND -> new ForgeIssuesRefused(missing);
                    case WRITE_OUTCOME_UNKNOWN ->
                            new ForgeIssuesRefused(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
                    case UNAVAILABLE ->
                            new ForgeIssuesRefused(
                                    write
                                            ? ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN
                                            : ForgeIssuesRefused.Reason.UNREACHABLE);
                    case MALFORMED -> new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
                    case REFUSED -> refused(failure, missing);
                };
        refused.initCause(failure);
        return refused;
    }

    private static ForgeIssuesRefused refused(
            final GitHubException failure, final ForgeIssuesRefused.Reason missing) {
        if (failure.singleSignOnRequired()) {
            return new ForgeIssuesRefused(ForgeIssuesRefused.Reason.CREDENTIAL_REFUSED);
        }
        if (IssueLists.tooCostly(failure)) {
            // GitHub's limit on what one query may cost says nothing of whether the scope or the
            // issue exists.
            return new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        return new ForgeIssuesRefused(missing);
    }

    /** A wait in whole seconds, rounded up so a wait under a second is never answered as none. */
    private static long seconds(final @Nullable Duration delay) {
        if (delay == null) {
            return 1;
        }
        final long whole = delay.toSeconds();
        return Math.max(1, delay.toNanosPart() > 0 ? whole + 1 : whole);
    }
}
