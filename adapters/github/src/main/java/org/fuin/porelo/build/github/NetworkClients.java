package org.fuin.porelo.build.github;

import java.net.URI;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.build.http.Transport;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.GitHubThreads;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The clients of {@code porelo-forge-clients} over the network, all sending through one HTTP client
 * that trusts public roots and the account's configured authorities and follows no redirect.
 */
final class NetworkClients implements GitHubClients {

    private final Http http;

    NetworkClients(final LimitFactors limits, final HttpObserver observer) {
        this.http = new Http(Transport.trusting(limits), observer);
    }

    @Override
    public GitHub forApi(final String api) {
        return GitHubClient.forApi(URI.create(api), http)
                .withListener(CallMeter::heard)
                .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
    }

    @Override
    public GitHub forWeb(final String web) {
        return GitHubClient.forWeb(URI.create(web), http)
                .withListener(CallMeter::heard)
                .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
    }

    @Override
    public GitHubThreads threadsForWeb(final String web) {
        return GitHubGraphQl.forWeb(URI.create(web), http)
                .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
    }

    @Override
    public GitHubProjects projectsForWeb(final String web) {
        return GitHubGraphQl.forWeb(URI.create(web), http)
                .withListener(CallMeter::heard)
                .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
    }
}
