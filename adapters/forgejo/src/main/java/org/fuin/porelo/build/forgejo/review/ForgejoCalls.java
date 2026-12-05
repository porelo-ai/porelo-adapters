package org.fuin.porelo.build.forgejo.review;

import java.time.Clock;
import java.time.Duration;
import java.util.function.Function;
import org.fuin.porelo.forge.forgejo.Forgejo;

/**
 * Makes the client of one call to a Forgejo instance: only for the instance's web root, so any
 * other address is refused before a client exists, and it asks nothing once the call's length has
 * passed.
 */
final class ForgejoCalls {

    private final Function<String, Forgejo> instances;

    private final Duration callLength;

    private final Clock clock;

    /**
     * Constructor.
     *
     * @param instances Gives the Forgejo client of an instance by its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    ForgejoCalls(Function<String, Forgejo> instances, Duration call, Clock clock) {
        this.instances = instances;
        this.callLength = call;
        this.clock = clock;
    }

    /**
     * The client of the instance Porelo names, made only for its web root; any other address is
     * refused before a client exists.
     *
     * @param api The address Porelo names.
     * @return The client.
     * @throws ForgejoReviewReader.InvalidArgument When the address is no instance's web root.
     */
    Forgejo instance(String api) {
        final String root = ForgejoInstance.webRoot(api);
        try {
            return instances.apply(root);
        } catch (IllegalArgumentException ex) {
            throw new ForgejoReviewReader.InvalidArgument("api");
        }
    }

    /**
     * The client for one call: its requests together end within the call's length.
     *
     * @param instance The instance's client.
     * @return The client bounded by the call's length.
     */
    Forgejo within(Forgejo instance) {
        return instance.within(clock.instant().plus(callLength));
    }
}
