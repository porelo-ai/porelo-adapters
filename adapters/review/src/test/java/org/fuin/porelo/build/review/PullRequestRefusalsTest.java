package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.review.PullRequestsFailure.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PullRequestRefusalsTest {

    private static final PullRequestOpening OPENING =
            new PullRequestOpening(
                    "opener",
                    "7",
                    "feature/x",
                    "forker",
                    "main",
                    java.time.Instant.parse("2026-12-05T18:50:00Z"));

    private static final String TOKEN = "fixture-token-8c1f";

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED, CREDENTIAL_REFUSED",
        "NO_SUCH_PULL_REQUEST, NO_SUCH_PULL_REQUEST",
        "NO_SUCH_REPOSITORY, NO_SUCH_REPOSITORY",
        "UNREACHABLE, UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN, WRITE_OUTCOME_UNKNOWN"
    })
    void eachForgeSideFailureIsTheContractsRefusal(
            final Kind kind, final ForgeReviewRefused.Reason reason) {
        assertThatThrownBy(
                        () ->
                                PullRequestRefusals.answering(
                                        () -> {
                                            throw new PullRequestsFailure(kind, "said " + TOKEN);
                                        }))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(reason);
                            assertThat(refused.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aRateLimitKeepsItsDelay() {
        assertThatThrownBy(
                        () ->
                                PullRequestRefusals.answering(
                                        () -> {
                                            throw PullRequestsFailure.rateLimited(
                                                    Duration.ofMillis(1500));
                                        }))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeReviewRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).isEqualTo(2);
                        });
    }

    @Test
    void aFailureTheContractNamesNoErrorForIsThrownAsItIs() {
        final PullRequestsFailure failed = new PullRequestsFailure(Kind.FAILED, "no single fork");

        assertThatThrownBy(
                        () ->
                                PullRequestRefusals.answering(
                                        () -> {
                                            throw failed;
                                        }))
                .isSameAs(failed);
    }

    @Test
    void aListingBecomesThePageWithItsRowsAndCursor() {
        final PullListing listing =
                new PullListing(
                        List.of(
                                new PullRow(
                                        "https://h/o/r/pull/7",
                                        7,
                                        "T",
                                        "a".repeat(40),
                                        PullState.MERGED,
                                        OPENING)),
                        "2");

        final var page = PullRequestRefusals.page(listing);

        assertThat(page.cursor()).isEqualTo("2");
        assertThat(page.pullRequests())
                .containsExactly(
                        new PullRequestRow(
                                "https://h/o/r/pull/7",
                                7,
                                "T",
                                "a".repeat(40),
                                ReviewFacts.State.MERGED,
                                OPENING));
    }
}
