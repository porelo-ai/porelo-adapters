package org.fuin.porelo.build.github.review;

import java.util.function.Function;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.forge.github.GitHub;
import org.jspecify.annotations.Nullable;

/**
 * How a GitHub instance grants a token to a person's sign-in: the device grant of RFC 8628 at the
 * endpoints the forge client names for the instance, as github.com and an Enterprise Server both
 * offer it to a GitHub App. It only describes the grant; Porelo runs it, and nothing is asked of
 * GitHub here.
 */
public final class GitHubSignIn {

    /**
     * The scopes asked: none, since a GitHub App's user token reaches what the App's permissions
     * and the person's own access both allow, whatever scopes are named.
     */
    static final String SCOPES = "";

    /**
     * The public client id of Porelo's own GitHub App, which signs in at github.com; it is no
     * secret, and the App has no client secret.
     */
    static final String GITHUB_COM_CLIENT = "Iv23likeZdwz8w0pG8kw";

    private GitHubSignIn() {}

    /**
     * Describes the device grant at an instance.
     *
     * @param instance The instance's web address, such as {@code https://github.com/}: https, a
     *     host and an optional port, no path.
     * @param clientId The client id the person's settings name for the instance, or {@code null}. A
     *     client id given is answered as it is, so an organization may sign in with an App of its
     *     own; with none given, github.com answers Porelo's own App and any other instance none.
     * @param clients Makes the instance's client from its web address, which names the endpoints.
     * @return The grant.
     * @throws GitHubReview.InvalidArgument When the address is no instance's web address.
     */
    public static SignInGrant grant(
            String instance, @Nullable String clientId, Function<String, GitHub> clients) {
        final String root = GitHubInstance.webRoot(instance);
        final GitHub client = clients.apply(root);
        return new SignInGrant(
                SignInGrant.Kind.DEVICE,
                client.deviceCodeEndpoint().toString(),
                client.accessTokenEndpoint().toString(),
                clientId != null && !clientId.isBlank()
                        ? clientId
                        : GitHubInstance.isGitHubCom(root) ? GITHUB_COM_CLIENT : null,
                SCOPES);
    }
}
