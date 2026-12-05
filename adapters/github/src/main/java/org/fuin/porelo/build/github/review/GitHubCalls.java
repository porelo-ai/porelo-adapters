package org.fuin.porelo.build.github.review;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubThreads;

/**
 * Makes the clients of one call to a GitHub instance: only for the instance's web root, so any
 * other address is refused before a client exists, and all of them ask nothing once the call's
 * length has passed.
 */
final class GitHubCalls {

    /**
     * The clients of one call, which ask nothing once its length has passed.
     *
     * @param rest The REST client.
     * @param graphQl Gives the GraphQL client, made when the call needs it.
     * @param web The web root the REST client names for its instance.
     * @param end When the call's length has passed.
     */
    record Call(GitHub rest, Supplier<GitHubThreads> graphQl, URI web, Instant end) {}

    private final Function<String, GitHub> rest;

    private final Function<String, GitHubThreads> threads;

    private final Duration callLength;

    private final Clock clock;

    /**
     * Constructor.
     *
     * @param rest Makes the REST client of an instance from its web root.
     * @param threads Makes the GraphQL client of an instance from its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    GitHubCalls(
            Function<String, GitHub> rest,
            Function<String, GitHubThreads> threads,
            Duration call,
            Clock clock) {
        this.rest = rest;
        this.threads = threads;
        this.callLength = call;
        this.clock = clock;
    }

    /**
     * Constructor for a call that needs no GraphQL client.
     *
     * @param rest Makes the REST client of an instance from its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    GitHubCalls(Function<String, GitHub> rest, Duration call, Clock clock) {
        this(
                rest,
                root -> {
                    throw new IllegalStateException("this call makes no GraphQL client");
                },
                call,
                clock);
    }

    /**
     * The clients for one call to the instance an address names; anything else asks nothing.
     *
     * @param instance The instance's web address.
     * @return The clients.
     * @throws GitHubReview.InvalidArgument When the address is no instance's web root.
     */
    Call oneCall(String instance) {
        final String root = GitHubInstance.webRoot(instance);
        final Instant end = clock.instant().plus(callLength);
        final GitHub client = rest.apply(root).within(end);
        return new Call(client, () -> threads.apply(root).within(end), client.webRoot(), end);
    }
}
