package org.fuin.porelo.build.github;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.GitHubThreads;

/**
 * Makes the fakes of one scene for the addresses a call names, and records each address asked for.
 * An address other than the scene's own makes no client: the token would go to another host.
 */
public final class FakeClients implements GitHubClients {

    /** The REST fake. */
    public final FakeGitHub rest;

    /** The GraphQL fake. */
    public final FakeGitHubThreads threads;

    /** The GraphQL fake of issues and projects. */
    public final FakeGitHubProjects projects;

    private final String web;

    private final String api;

    /**
     * Every client made, as {@code forApi <address>}, {@code forWeb <address>} or {@code threads
     * <address>}.
     */
    public final List<String> made = new ArrayList<>();

    /**
     * Constructor.
     *
     * @param web The instance's web root, the only one a client is made for.
     * @param api The API address a build call may name instead.
     */
    public FakeClients(final String web, final String api) {
        this.web = web;
        this.api = api;
        this.rest = new FakeGitHub(web);
        this.threads = new FakeGitHubThreads(rest.guard);
        this.projects = new FakeGitHubProjects(rest.guard);
    }

    @Override
    public GitHub forApi(final String address) {
        made.add("forApi " + address);
        if (!api.equals(address)) {
            throw new IllegalStateException("a client for another API address: " + address);
        }
        return rest;
    }

    @Override
    public GitHub forWeb(final String address) {
        made.add("forWeb " + address);
        if (!web.equals(address)) {
            throw new IllegalStateException("a client for another instance: " + address);
        }
        return rest;
    }

    @Override
    public GitHubThreads threadsForWeb(final String address) {
        made.add("threads " + address);
        if (!web.equals(address)) {
            throw new IllegalStateException("a GraphQL client for another instance: " + address);
        }
        return threads;
    }

    @Override
    public GitHubProjects projectsForWeb(final String address) {
        made.add("projects " + address);
        if (!web.equals(address)) {
            throw new IllegalStateException("a GraphQL client for another instance: " + address);
        }
        return projects;
    }
}
