package org.fuin.porelo.build.http.admin;

import java.util.List;

/**
 * The writes of one forge's administration, each naming the instance by its web address and
 * carrying the token lent for the call, and failing with an {@link AdminFailure}.
 */
public interface ForgeAdmin {

    /**
     * Lists a repository's deploy keys, every page.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's address.
     * @return The keys.
     */
    List<DeployKey> deployKeys(String api, String token, String repository);

    /**
     * Adds a deploy key unless the repository holds its key material already.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's address.
     * @param title What the forge lists it as.
     * @param key The public key.
     * @param readOnly Whether it only reads.
     * @return The key's id and whether this call added it.
     */
    DeployKeys.Added addDeployKey(
            String api,
            String token,
            String repository,
            String title,
            String key,
            boolean readOnly);

    /**
     * Removes a deploy key by id; one already gone is done.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's address.
     * @param id The key's id.
     */
    void removeDeployKey(String api, String token, String repository, String id);

    /**
     * Makes a repository in an organization, or answers the one already there.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The owner.
     * @param name The repository's name.
     * @param isPrivate Whether it is private.
     * @return Its https address and whether this call made it.
     */
    RepositoryMaker.Made createRepository(
            String api, String token, String organization, String name, boolean isPrivate);
}
