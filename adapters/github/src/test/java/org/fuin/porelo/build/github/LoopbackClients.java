package org.fuin.porelo.build.github;

import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.GitHubThreads;

/**
 * The shipped clients sent to a stand-in on the loopback: the adapter takes only an https address,
 * which a stand-in without a certificate has none of.
 *
 * @param shipped The clients as the adapter ships them.
 * @param standIn The stand-in's web address.
 */
record LoopbackClients(GitHubClients shipped, String standIn) implements GitHubClients {

    @Override
    public GitHub forApi(final String api) {
        return shipped.forApi(standIn + "api/v3/");
    }

    @Override
    public GitHub forWeb(final String web) {
        return shipped.forWeb(standIn);
    }

    @Override
    public GitHubThreads threadsForWeb(final String web) {
        return shipped.threadsForWeb(standIn);
    }

    @Override
    public GitHubProjects projectsForWeb(final String web) {
        return shipped.projectsForWeb(standIn);
    }
}
