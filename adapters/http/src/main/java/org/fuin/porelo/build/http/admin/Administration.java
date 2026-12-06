package org.fuin.porelo.build.http.admin;

import java.util.List;
import org.fuin.porelo.build.http.RepositoryAddress;
import org.jspecify.annotations.Nullable;

/**
 * The four administration calls over a forge's {@link Backend}: what each checks before any
 * request, and the order of its requests. The forge adapters supply the backend, which names each
 * failure of the forge's client as an {@link AdminFailure}.
 */
public final class Administration {

    /** The requests one call makes at one forge instance with one token. */
    public interface Backend {

        /**
         * How many deploy keys a page is asked for: at most what the forge gives on one, so a page
         * answered without paging headers is never cut short.
         *
         * @return The page size.
         */
        int keysPerPage();

        /**
         * Lists a page of a repository's deploy keys.
         *
         * @param at The repository.
         * @param page The page, from 1.
         * @param perPage How many are asked for.
         * @return The keys of the page.
         */
        List<DeployKey> keys(RepositoryAddress at, int page, int perPage);

        /**
         * Adds a deploy key, sent once.
         *
         * @param at The repository.
         * @param title What the forge lists it as.
         * @param key The public key.
         * @param readOnly Whether it only reads.
         * @return The key as the forge holds it.
         */
        DeployKey addKey(RepositoryAddress at, String title, String key, boolean readOnly);

        /**
         * Removes a deploy key, sent once.
         *
         * @param at The repository.
         * @param id The key's id.
         */
        void removeKey(RepositoryAddress at, long id);

        /**
         * Reads a repository.
         *
         * @param organization The owner.
         * @param name The name.
         * @return What the token sees of it, or {@code null} when it sees none.
         */
        RepositoryMaker.@Nullable Existing repository(String organization, String name);

        /**
         * Creates an empty repository, sent once.
         *
         * @param organization The owner.
         * @param name The name.
         * @param isPrivate Whether it is private.
         * @throws RepositoryMaker.Taken When the forge says the name is taken.
         */
        void create(String organization, String name, boolean isPrivate);
    }

    private Administration() {}

    private static DeployKeys keys(Backend backend, RepositoryAddress at) {
        return new DeployKeys(
                new DeployKeys.Forge() {
                    @Override
                    public List<DeployKey> page(int page, int perPage) {
                        return backend.keys(at, page, perPage);
                    }

                    @Override
                    public DeployKey add(String title, String key, boolean readOnly) {
                        return backend.addKey(at, title, key, readOnly);
                    }

                    @Override
                    public void remove(long id) {
                        backend.removeKey(at, id);
                    }
                },
                backend.keysPerPage());
    }

    /**
     * Lists a repository's deploy keys.
     *
     * @param backend The forge.
     * @param web The instance's web root.
     * @param repository The repository's https or ssh address.
     * @return The keys.
     */
    public static List<DeployKey> deployKeys(Backend backend, String web, String repository) {
        return keys(backend, Arguments.repository(repository, web)).list();
    }

    /**
     * Adds a deploy key unless the repository holds it with the access asked.
     *
     * @param backend The forge.
     * @param web The instance's web root.
     * @param repository The repository's https or ssh address.
     * @param title What the forge lists it as.
     * @param key The public key.
     * @param readOnly Whether it only reads.
     * @return The key's id and whether this call added it.
     */
    public static DeployKeys.Added addDeployKey(
            Backend backend,
            String web,
            String repository,
            String title,
            String key,
            boolean readOnly) {
        final RepositoryAddress at = Arguments.repository(repository, web);
        Arguments.title(title);
        Arguments.key(key);
        return keys(backend, at).add(title, key, readOnly);
    }

    /**
     * Removes a deploy key; one already gone is done.
     *
     * @param backend The forge.
     * @param web The instance's web root.
     * @param repository The repository's https or ssh address.
     * @param id The key's id, a positive decimal number.
     */
    public static void removeDeployKey(Backend backend, String web, String repository, String id) {
        final RepositoryAddress at = Arguments.repository(repository, web);
        keys(backend, at).remove(Arguments.id(id));
    }

    /**
     * Makes an empty repository, or answers the one there when it is the one asked for.
     *
     * @param backend The forge.
     * @param web The instance's web root.
     * @param organization The owner.
     * @param name The name.
     * @param isPrivate Whether it is private.
     * @return Its address, built from the web root, and whether this call made it.
     */
    public static RepositoryMaker.Made createRepository(
            Backend backend, String web, String organization, String name, boolean isPrivate) {
        Arguments.name("organization", organization);
        Arguments.name("name", name);
        return RepositoryMaker.make(
                new RepositoryMaker.Forge() {
                    @Override
                    public RepositoryMaker.@Nullable Existing existing() {
                        return backend.repository(organization, name);
                    }

                    @Override
                    public void create() {
                        backend.create(organization, name, isPrivate);
                    }
                },
                Arguments.url(web, organization, name),
                isPrivate);
    }
}
