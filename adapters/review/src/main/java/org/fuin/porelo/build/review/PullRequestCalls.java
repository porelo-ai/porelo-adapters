package org.fuin.porelo.build.review;

import org.fuin.porelo.build.api.ForkedRepository;
import org.jspecify.annotations.Nullable;

/**
 * The list, close and fork calls of one forge, each naming the instance by its web address and
 * carrying the token lent for the call, and failing with a {@link PullRequestsFailure}.
 */
public interface PullRequestCalls {

    /**
     * Lists one page of a repository's pull requests in one state, newest created first.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param upstream The repository's address.
     * @param state The state to list.
     * @param author Only this author's, or {@code null}.
     * @param cursor Where the page begins, {@code null} for the first.
     * @return The rows and the next cursor.
     */
    PullListing list(
            String api,
            String token,
            String upstream,
            PullState state,
            @Nullable String author,
            @Nullable String cursor);

    /**
     * Closes a pull request without merging it; one already closed or merged is done.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param url The pull request's address.
     * @param comment What to say on it before it is closed, or {@code null} for nothing; one the
     *     account already said is not said again, and a pull request already closed gets none.
     */
    void close(String api, String token, String url, @Nullable String comment);

    /**
     * Forks the repository into the account the token stands for, or answers the fork already
     * there.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param upstream The repository's address.
     * @return The fork's https address and whether this call made it.
     */
    ForkedRepository fork(String api, String token, String upstream);
}
