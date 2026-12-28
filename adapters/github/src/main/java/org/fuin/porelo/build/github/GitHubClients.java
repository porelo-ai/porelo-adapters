package org.fuin.porelo.build.github;

import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.GitHubThreads;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Makes the forge clients a call speaks through, for the address Porelo names in it. The shipped
 * adapter makes the clients of {@code porelo-forge-clients}; a test makes fakes of them.
 */
public interface GitHubClients {

    /**
     * Returns the REST client for an API address, as a build call names it.
     *
     * @param api {@code https://api.github.com/} or an Enterprise Server's {@code <root>api/v3/}.
     * @return The client.
     * @throws IllegalArgumentException When the address is no GitHub API address.
     */
    GitHub forApi(String api);

    /**
     * Returns the REST client for an instance's web address, as a review call names it.
     *
     * @param web The instance's web root, such as {@code https://github.com/}.
     * @return The client.
     * @throws IllegalArgumentException When the address is no instance's web address.
     */
    GitHub forWeb(String web);

    /**
     * Returns the GraphQL client for an instance's web address.
     *
     * @param web The instance's web root, such as {@code https://github.com/}.
     * @return The client.
     * @throws IllegalArgumentException When the address is no instance's web address.
     */
    GitHubThreads threadsForWeb(String web);

    /**
     * Returns the GraphQL client of issues and projects for an instance's web address.
     *
     * @param web The instance's web root, such as {@code https://github.com/}.
     * @return The client.
     * @throws IllegalArgumentException When the address is no instance's web address.
     */
    GitHubProjects projectsForWeb(String web);

    /**
     * Returns the clients of {@code porelo-forge-clients}, sending through one HTTP client that
     * trusts public roots and the account's configured authorities and follows no redirect.
     *
     * @param limits The time factors, whose {@code services} scales the connect bound and whose
     *     {@code retries} the waits before a read is sent again.
     * @param telemetry Told of each request, and of each failed try of a read.
     * @return The clients.
     * @throws IllegalStateException When the account's certificates cannot be read.
     */
    static GitHubClients overNetwork(final LimitFactors limits, final Telemetry telemetry) {
        return new NetworkClients(limits, telemetry);
    }
}
