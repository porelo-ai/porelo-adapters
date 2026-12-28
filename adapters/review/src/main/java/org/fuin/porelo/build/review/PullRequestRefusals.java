package org.fuin.porelo.build.review;

import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ForgeReviewRefused.Reason;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewFacts;

/**
 * The one place that turns what the forge side of the list, close and fork functions answers or
 * throws into what the review contract carries. A failure the contract names no error for is thrown
 * as it is, which the dispatch answers as {@code Failed} with its message, which holds no token.
 */
public final class PullRequestRefusals {

    private PullRequestRefusals() {}

    /**
     * Runs a list, close or fork call and answers its failure as the contract does.
     *
     * @param <T> What the call returns.
     * @param call The call.
     * @return Its answer.
     * @throws ForgeReviewRefused When the forge would not answer, or a write's fate is unknown.
     */
    public static <T> T answering(Supplier<T> call) {
        try {
            return call.get();
        } catch (PullRequestsFailure failure) {
            throw refused(failure);
        }
    }

    /**
     * Returns what the contract carries for a failure; a repository the forge does not show, or the
     * token may not see, is {@code NoSuchRepository}.
     *
     * @param failure What the forge side threw.
     * @return The exception to throw.
     */
    static RuntimeException refused(PullRequestsFailure failure) {
        if (failure.kind() == PullRequestsFailure.Kind.FAILED) {
            return failure;
        }
        return Caused.byForge(named(failure), failure);
    }

    private static RuntimeException named(PullRequestsFailure failure) {
        return switch (failure.kind()) {
            case RATE_LIMITED -> ForgeReviewRefused.rateLimited(failure.retryAfter());
            case CREDENTIAL_REFUSED -> new ForgeReviewRefused(Reason.CREDENTIAL_REFUSED);
            case NO_SUCH_REPOSITORY -> new ForgeReviewRefused(Reason.NO_SUCH_REPOSITORY);
            case NO_SUCH_PULL_REQUEST -> new ForgeReviewRefused(Reason.NO_SUCH_PULL_REQUEST);
            case UNREACHABLE -> new ForgeReviewRefused(Reason.UNREACHABLE);
            case WRITE_OUTCOME_UNKNOWN -> new ForgeReviewRefused(Reason.WRITE_OUTCOME_UNKNOWN);
            case FAILED -> failure;
        };
    }

    /**
     * Returns a listing as the contract's page.
     *
     * @param listing The forge side's rows and next cursor.
     * @return The page.
     */
    public static PullRequestPage page(PullListing listing) {
        return new PullRequestPage(
                listing.rows().stream().map(PullRequestRefusals::row).toList(), listing.cursor());
    }

    private static PullRequestRow row(PullRow row) {
        return new PullRequestRow(
                row.url(),
                row.number(),
                row.title(),
                row.head(),
                ReviewFacts.State.valueOf(row.state().name()),
                row.opening());
    }
}
