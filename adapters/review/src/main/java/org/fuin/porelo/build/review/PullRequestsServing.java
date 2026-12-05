package org.fuin.porelo.build.review;

import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.jspecify.annotations.Nullable;

/**
 * A {@link ReviewReader} that serves the list, close and fork functions from a forge's {@link
 * PullRequestCalls}, a failure of it answered as {@link PullRequestRefusals} names. A reader
 * implements it by giving the forge's calls; which functions it serves is its describe's.
 */
public interface PullRequestsServing extends ReviewReader {

    /**
     * Returns the forge's list, close and fork calls.
     *
     * @return They.
     */
    PullRequestCalls pullRequestCalls();

    @Override
    default PullRequestPage pullRequests(
            final ForgeAccess access,
            final String upstream,
            final ReviewFacts.State state,
            final @Nullable String author,
            final @Nullable String cursor) {
        return PullRequestRefusals.page(
                PullRequestRefusals.answering(
                        () ->
                                pullRequestCalls()
                                        .list(
                                                access.api(),
                                                access.token(),
                                                upstream,
                                                PullState.valueOf(state.name()),
                                                author,
                                                cursor)));
    }

    @Override
    default void close(final ForgeAccess access, final String url, final @Nullable String comment) {
        PullRequestRefusals.answering(
                () -> {
                    pullRequestCalls().close(access.api(), access.token(), url, comment);
                    return url;
                });
    }

    @Override
    default ForkedRepository fork(final ForgeAccess access, final String upstream) {
        return PullRequestRefusals.answering(
                () -> pullRequestCalls().fork(access.api(), access.token(), upstream));
    }
}
