package org.fuin.porelo.build.forgejo.review;

import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.Page;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.jspecify.annotations.Nullable;

/**
 * Finds an account's fork of an upstream under whatever name it bears now, among the upstream's
 * forks and held to being the account's fork of it, so a repository that merely bears the
 * upstream's name, or a fork of a sibling fork, is never taken for it.
 */
final class ForgejoForks {

    /** The most pages of an upstream's forks one call reads. */
    static final int PAGES = 5;

    /** Forks to a page, Forgejo's default maximum. */
    static final int PER_PAGE = 50;

    /** The upstream lists more forks than one call reads, so the account's may lie beyond. */
    static final class TooMany extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** What the refusal says. */
        static final String MESSAGE =
                "Forgejo lists more forks of the upstream than one call reads";

        TooMany() {
            super(MESSAGE);
        }
    }

    private ForgejoForks() {}

    /**
     * The account's fork of the upstream, as Forgejo lists it.
     *
     * @param client The client of the call.
     * @param token The token lent for this call.
     * @param owner The upstream's owner.
     * @param repo The upstream's name.
     * @param login The account's login.
     * @return The fork, or {@code null} when the account holds no fork of the upstream.
     * @throws TooMany When the upstream lists more forks than one call reads.
     * @throws ForgejoException When Forgejo fails the listing.
     */
    static @Nullable Repository of(
            Forgejo client, String token, String owner, String repo, String login) {
        final String upstream = owner + "/" + repo;
        for (int page = 1; page <= PAGES; page++) {
            final Page<Repository> forks = client.forks(token, owner, repo, page, PER_PAGE);
            for (final Repository fork : forks.items()) {
                if (ForgejoPullRequests.isForkOf(fork, login, upstream)) {
                    return fork;
                }
            }
            if (!forks.more()) {
                return null;
            }
        }
        throw new TooMany();
    }

    /**
     * The name part of a fork Forgejo listed.
     *
     * @param fork A fork {@link #of} found, whose full name holds a slash.
     * @return Its name.
     */
    static String name(Repository fork) {
        final String full = String.valueOf(fork.fullName());
        return full.substring(full.indexOf('/') + 1);
    }
}
