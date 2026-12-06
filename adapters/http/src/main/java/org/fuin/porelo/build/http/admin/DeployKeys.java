package org.fuin.porelo.build.http.admin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A repository's deploy keys: the whole list read page by page, a key added unless its material is
 * there, one removed by id. The forge's calls are the {@link Forge}'s.
 */
public final class DeployKeys {

    /** The most keys read: a repository does not hold this many. */
    static final int MOST_KEYS = 2000;

    /** What the forge is asked; each call answers or throws an {@link AdminFailure}. */
    public interface Forge {

        /**
         * Lists one page of the repository's deploy keys; an empty page is the end.
         *
         * @param page The page, from 1.
         * @param perPage How many are asked for.
         * @return The page's keys, as many as the forge gives, which may be fewer than asked.
         */
        List<DeployKey> page(int page, int perPage);

        /**
         * Adds a key; sent once.
         *
         * @param title What the forge lists it as.
         * @param key The public key.
         * @param readOnly Whether it only reads.
         * @return The key as the forge now holds it.
         */
        DeployKey add(String title, String key, boolean readOnly);

        /**
         * Removes a key; sent once. A key the forge does not find, or a repository, is a {@link
         * AdminFailure.Kind#NO_SUCH_REPOSITORY}, as the forge does not tell which.
         *
         * @param id The key's id.
         */
        void remove(long id);
    }

    /**
     * What an add answered.
     *
     * @param id The key's id.
     * @param added Whether this call added it; false for a key already there.
     */
    public record Added(String id, boolean added) {}

    private final Forge forge;

    private final int perPage;

    /**
     * Constructor.
     *
     * @param forge The forge's calls for one repository.
     * @param perPage Keys asked for per page, at most what the forge gives on one.
     */
    public DeployKeys(Forge forge, int perPage) {
        if (perPage < 1 || perPage > MOST_KEYS) {
            throw new IllegalArgumentException("perPage: not between 1 and " + MOST_KEYS);
        }
        this.forge = forge;
        this.perPage = perPage;
    }

    /**
     * Reads every key.
     *
     * @return The keys, in the forge's order.
     * @throws AdminFailure {@code Failed} for a list that repeats a key or does not end within the
     *     bound.
     */
    public List<DeployKey> list() {
        final List<DeployKey> all = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (int page = 1; page <= MOST_KEYS / perPage; page++) {
            // A forge may cap a page below what is asked, and a proxy may strip the headers that
            // say more follows: only an empty page is the end.
            final List<DeployKey> read = forge.page(page, perPage);
            if (read.isEmpty()) {
                return all;
            }
            for (final DeployKey key : read) {
                if (!seen.add(key.id())) {
                    throw new AdminFailure(
                            AdminFailure.Kind.FAILED, "the forge lists the same key twice");
                }
                all.add(key);
            }
        }
        throw new AdminFailure(AdminFailure.Kind.FAILED, "the forge lists more keys than are read");
    }

    /**
     * Adds a key unless the repository holds its material already, under any title and with the
     * access asked; the same material with other access is refused.
     *
     * @param title What the forge lists it as.
     * @param key The public key.
     * @param readOnly Whether it only reads.
     * @return The key's id and whether this call added it.
     */
    public Added add(String title, String key, boolean readOnly) {
        for (final DeployKey held : list()) {
            if (KeyMaterial.same(held.key(), key)) {
                if (held.readOnly() != readOnly) {
                    throw new AdminFailure(
                            AdminFailure.Kind.FAILED,
                            "the key stands on the repository with other access");
                }
                return new Added(held.id(), false);
            }
        }
        final DeployKey made = forge.add(title, key, readOnly);
        return new Added(made.id(), true);
    }

    /**
     * Removes a key by id; one already gone is done.
     *
     * @param id The key's id, a positive decimal number.
     * @throws AdminFailure {@code NoSuchRepository} when the repository is not there either.
     */
    public void remove(long id) {
        try {
            forge.remove(id);
        } catch (AdminFailure ex) {
            if (ex.kind() != AdminFailure.Kind.NO_SUCH_REPOSITORY) {
                throw ex;
            }
            // 404 names the key or the repository: the list tells, and fails for a missing one.
            for (final DeployKey held : list()) {
                if (held.id().equals(Long.toString(id))) {
                    throw new AdminFailure(
                            AdminFailure.Kind.FAILED, "the forge did not remove the key");
                }
            }
        }
    }
}
