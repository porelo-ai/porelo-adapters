package org.fuin.porelo.build.github.issues;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Function;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.review.GitHubInstance;
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;

/**
 * One call of the issues service: the instance's web root, the token lent for this call alone and
 * the clients whose requests all end by the call's deadline.
 *
 * @param web The instance's web root, such as {@code https://github.com/}.
 * @param token The token lent for this call; never logged, never in an answer.
 * @param rest The REST client, bound to the call's deadline.
 * @param projects The GraphQL client of issues and projects, bound to the call's deadline.
 * @param deadline When the call's requests must have ended.
 * @param meter What the call asked of GitHub, counted as its requests are answered.
 */
public record IssueCall(
        String web,
        String token,
        GitHub rest,
        GitHubProjects projects,
        Instant deadline,
        CallMeter meter) {

    /**
     * A call that counts its requests from none.
     *
     * @param web The instance's web root.
     * @param token The token lent for this call.
     * @param rest The REST client, bound to the call's deadline.
     * @param projects The GraphQL client, bound to the call's deadline.
     * @param deadline When the call's requests must have ended.
     */
    public IssueCall(
            final String web,
            final String token,
            final GitHub rest,
            final GitHubProjects projects,
            final Instant deadline) {
        this(web, token, rest, projects, deadline, new CallMeter());
    }

    /** {@return the token, kept out of the record's text} */
    @Override
    public String toString() {
        return "IssueCall[web=" + web + "]";
    }

    /**
     * Makes the calls of the issues service, one per question Porelo asks.
     *
     * @param rest Makes the REST client of an instance from its web root.
     * @param projects Makes the GraphQL client of an instance from its web root.
     * @param length How long one call may take, all its requests together.
     * @param clock What time it is.
     */
    public record Maker(
            Function<String, GitHub> rest,
            Function<String, GitHubProjects> projects,
            Duration length,
            Clock clock) {

        /**
         * Starts one call.
         *
         * @param access The instance's address and the token lent for this call.
         * @return The call.
         * @throws IllegalArgumentException When the address is no GitHub instance's; nothing is
         *     asked.
         */
        public IssueCall start(final ForgeAccess access) {
            return start(access, length);
        }

        /**
         * Starts one call that may take the time given.
         *
         * @param access The instance's address and the token lent for this call.
         * @param within How long the call may take, all its requests together.
         * @return The call.
         * @throws IllegalArgumentException When the address is no GitHub instance's; nothing is
         *     asked.
         */
        public IssueCall start(final ForgeAccess access, final Duration within) {
            final String web = web(access.api());
            final Instant deadline = clock.instant().plus(within);
            return new IssueCall(
                    web,
                    access.token(),
                    rest.apply(web).within(deadline),
                    projects.apply(web).within(deadline),
                    deadline);
        }

        private static String web(final String api) {
            try {
                return GitHubInstance.webRoot(api);
            } catch (final GitHubReview.InvalidArgument e) {
                throw new IllegalArgumentException("api is no GitHub instance's address", e);
            }
        }
    }

    /**
     * Answers whether the call's time is spent, for a read that would start another request.
     *
     * @param clock What time it is.
     * @return Whether no time is left.
     */
    public boolean spent(final Clock clock) {
        return !clock.instant().isBefore(deadline);
    }

    /** {@return the refusal a call answers when GitHub does not answer in its time} */
    static ForgeIssuesRefused unreachable() {
        return new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }
}
