package org.fuin.porelo.build.forgejo.review;

import org.fuin.porelo.build.api.SignInGrant;
import org.jspecify.annotations.Nullable;

/**
 * How a Forgejo instance grants a token to a person's sign-in: Forgejo offers no device grant, so
 * the browser is sent to the instance's authorization page and comes back to the machine's
 * loopback, with PKCE, for the public client the instance's administrator registered. It only
 * describes the grant; Porelo runs it, and nothing is asked of Forgejo here.
 */
public final class ForgejoSignIn {

    /**
     * The scopes asked: writing the repository (opening a pull request, writing a review comment,
     * and with it every read of a pull request and a build) and reading the account the token
     * stands for.
     */
    static final String SCOPES = "write:repository read:user";

    private ForgejoSignIn() {}

    /**
     * Describes the browser grant at an instance.
     *
     * @param instance The instance's web root, {@code https://<host>[:port][/<prefix>]/}, or the
     *     same over http on the loopback interface.
     * @param clientId The client id the person's settings name for the instance, or {@code null}; a
     *     Forgejo instance has no client this adapter could ship, so it answers the one given.
     * @return The grant.
     * @throws ForgejoReviewReader.InvalidArgument When the address is no instance's web root.
     */
    public static SignInGrant grant(String instance, @Nullable String clientId) {
        final String root = ForgejoInstance.webRoot(instance);
        return new SignInGrant(
                SignInGrant.Kind.BROWSER,
                root + "login/oauth/authorize",
                root + "login/oauth/access_token",
                clientId,
                SCOPES);
    }
}
