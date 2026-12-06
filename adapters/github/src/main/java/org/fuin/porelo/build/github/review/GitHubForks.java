package org.fuin.porelo.build.github.review;

import java.util.Objects;
import org.fuin.porelo.build.review.ForkCheck;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.MinimalRepository;
import org.jspecify.annotations.Nullable;

/**
 * Finds an account's fork of an upstream under whatever name it bears now, among the upstream's
 * direct forks, so a repository that merely bears the upstream's name, or a fork of a sibling fork,
 * is never taken for it.
 */
final class GitHubForks {

    /** The most pages of an upstream's forks one call reads. */
    static final int PAGES = 5;

    /** Forks to a page, GitHub's most. */
    static final int PER_PAGE = 100;

    /** The upstream lists more forks than one call reads, so the account's may lie beyond. */
    static final class TooMany extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** What the refusal says. */
        static final String MESSAGE = "GitHub lists more forks of the upstream than one call reads";

        TooMany() {
            super(MESSAGE);
        }
    }

    private GitHubForks() {}

    /**
     * The name of the account's fork of the upstream.
     *
     * @param client The client of the call.
     * @param token The token lent for this call.
     * @param owner The upstream's owner.
     * @param repo The upstream's name.
     * @param login The account's login.
     * @return The fork's name, or {@code null} when the account holds no fork of the upstream.
     * @throws TooMany When the upstream lists more forks than one call reads.
     * @throws GitHubException When GitHub fails the listing.
     */
    static @Nullable String nameOf(
            GitHub client, String token, String owner, String repo, String login) {
        final String upstream = owner + "/" + repo;
        for (int page = 1; page <= PAGES; page++) {
            final Page<MinimalRepository> forks = client.forks(token, owner, repo, page, PER_PAGE);
            for (final MinimalRepository fork : forks.items()) {
                // GitHub lists an upstream's direct forks only, so the upstream is their parent.
                if (ForkCheck.isForkOf(fork.fullName(), fork.fork(), upstream, login, upstream)) {
                    final String full = Objects.requireNonNull(fork.fullName());
                    return full.substring(full.indexOf('/') + 1);
                }
            }
            if (!forks.more()) {
                return null;
            }
        }
        throw new TooMany();
    }
}
