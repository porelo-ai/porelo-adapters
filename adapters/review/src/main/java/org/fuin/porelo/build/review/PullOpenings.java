package org.fuin.porelo.build.review;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.function.Function;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.jspecify.annotations.Nullable;

/**
 * Reads what a forge says about where a pull request comes from and when into the contract's {@link
 * PullRequestOpening}. A part the forge did not say, or said in a form the contract refuses, is
 * absent; nothing is made up.
 */
public final class PullOpenings {

    private PullOpenings() {}

    /**
     * Reads the parts as a forge gave them; one that is empty, too long, holds a refused character
     * or is no name the contract accepts is absent.
     *
     * @param author The login that opened it.
     * @param authorId The author's numeric id.
     * @param branch The head branch.
     * @param sourceOwner The owner of the head repository: the fork's owner for a pull request from
     *     a fork, absent once the fork is gone.
     * @param baseBranch The base branch.
     * @param openedAt When it was created.
     * @return The opening.
     */
    public static PullRequestOpening of(
            @Nullable String author,
            @Nullable Long authorId,
            @Nullable String branch,
            @Nullable String sourceOwner,
            @Nullable String baseBranch,
            @Nullable OffsetDateTime openedAt) {
        // An id below one is the forge's placeholder for an account that is gone: no author either.
        final boolean gone = authorId != null && authorId < 1;
        return new PullRequestOpening(
                gone
                        ? null
                        : kept(
                                author,
                                ReviewText.DISPLAY_NAME_LIMIT,
                                name -> only(name, null, null, null)),
                authorId == null || authorId < 1
                        ? null
                        : kept(Long.toString(authorId), 64, id -> only(null, id, null, null)),
                kept(branch, 255, name -> only(null, null, name, null)),
                kept(
                        sourceOwner,
                        ReviewText.DISPLAY_NAME_LIMIT,
                        name -> only(null, null, null, name)),
                kept(baseBranch, 255, name -> only(null, null, name, null)),
                instant(openedAt));
    }

    /**
     * Writes a moment to the second, as the contract states a time.
     *
     * @param at The moment, or {@code null}.
     * @return The moment, or {@code null} for none.
     */
    public static @Nullable Instant instant(@Nullable OffsetDateTime at) {
        return at == null ? null : at.toInstant().truncatedTo(ChronoUnit.SECONDS);
    }

    private static @Nullable String kept(
            @Nullable String value, int limit, Function<String, PullRequestOpening> contractsRule) {
        if (value == null
                || value.isEmpty()
                || value.codePointCount(0, value.length()) > limit
                || RefusedCharacters.find(value) != null) {
            return null;
        }
        try {
            contractsRule.apply(value);
        } catch (IllegalArgumentException refused) {
            return null;
        }
        return value;
    }

    /** A value alone in an opening, which the contract's own checks then accept or refuse. */
    private static PullRequestOpening only(
            @Nullable String author,
            @Nullable String authorId,
            @Nullable String branch,
            @Nullable String sourceOwner) {
        return new PullRequestOpening(author, authorId, branch, sourceOwner, null, null);
    }
}
