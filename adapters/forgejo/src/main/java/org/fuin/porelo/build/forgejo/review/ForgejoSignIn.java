package org.fuin.porelo.build.forgejo.review;

import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.jspecify.annotations.Nullable;

/**
 * How a Forgejo instance grants a token to a person's sign-in: Forgejo offers no device grant, so
 * the browser is sent to the instance's authorization page and comes back to the machine's
 * loopback, with PKCE, for the public client the instance's administrator registered. It only
 * describes the grant, at the endpoints the instance's client names; Porelo runs it, and nothing is
 * asked of Forgejo here.
 */
public final class ForgejoSignIn {

    /**
     * The scopes asked: writing the repository (opening a pull request, writing a review comment,
     * and with it every read of a pull request and a build), writing issues (the comment a pull
     * request is closed with, which Forgejo keeps as an issue's, and so every issue the person may
     * write), reading the account the token stands for, and reading an organization the person
     * joins: who owns it and its repositories.
     */
    static final String SCOPES = "write:repository write:issue read:user read:organization";

    private ForgejoSignIn() {}

    /**
     * Describes the browser grant at an instance.
     *
     * @param instance The client of the instance, whose endpoints the grant names.
     * @param clientId The client id the person's settings name for the instance, or {@code null}; a
     *     Forgejo instance has no client this adapter could ship, so it answers the one given.
     * @return The grant.
     */
    public static SignInGrant grant(Forgejo instance, @Nullable String clientId) {
        return new SignInGrant(
                SignInGrant.Kind.BROWSER,
                instance.authorizeEndpoint().toString(),
                instance.accessTokenEndpoint().toString(),
                clientId,
                SCOPES);
    }
}
