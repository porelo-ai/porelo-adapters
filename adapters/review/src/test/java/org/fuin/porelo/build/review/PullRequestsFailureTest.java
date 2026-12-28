package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PullRequestsFailureTest {

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED, false, CREDENTIAL_REFUSED",
        "NOT_FOUND, false, NO_SUCH_PULL_REQUEST",
        "UNAVAILABLE, false, UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN, false, UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN, true, WRITE_OUTCOME_UNKNOWN",
        "MALFORMED, false, FAILED",
        "MALFORMED, true, WRITE_OUTCOME_UNKNOWN",
        "REFUSED, true, FAILED",
        "SOMETHING_NEW, true, FAILED"
    })
    void aClientsKindIsNamedByTheContractsError(
            final String kind, final boolean write, final PullRequestsFailure.Kind named) {
        final PullRequestsFailure failure =
                PullRequestsFailure.of(
                        "Forge",
                        kind,
                        null,
                        write,
                        PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST,
                        new IllegalStateException("the client's"));

        assertThat(failure.kind()).isEqualTo(named);
    }

    @Test
    void aMissingThingIsNamedByItsNounAndARateLimitByWholeSecondsRoundedUp() {
        assertThat(
                        PullRequestsFailure.of(
                                        "Forge",
                                        "NOT_FOUND",
                                        null,
                                        false,
                                        PullRequestsFailure.Kind.NO_SUCH_REPOSITORY,
                                        new IllegalStateException("the client's"))
                                .getMessage())
                .isEqualTo("Forge names no such repository");
        assertThat(
                        PullRequestsFailure.of(
                                        "Forge",
                                        "RATE_LIMITED",
                                        Duration.ofMillis(1001),
                                        false,
                                        PullRequestsFailure.Kind.NO_SUCH_REPOSITORY,
                                        new IllegalStateException("the client's"))
                                .retryAfter())
                .isEqualTo(2);
    }

    @Test
    void aForkIsTheAccountsOwnOfTheUpstreamOnly() {
        assertThat(ForkCheck.isForkOf("Me/x", true, "Up/X", "me", "up/x")).isTrue();
        assertThat(ForkCheck.isForkOf("you/x", true, "up/x", "me", "up/x")).isFalse();
        assertThat(ForkCheck.isForkOf("me/x", true, "other/x", "me", "up/x")).isFalse();
        assertThat(ForkCheck.isForkOf("me/x", true, null, "me", "up/x")).isFalse();
        assertThat(ForkCheck.isForkOf("me/x", false, "up/x", "me", "up/x")).isFalse();
        assertThat(ForkCheck.isForkOf("me/x", null, "up/x", "me", "up/x")).isFalse();
        assertThat(ForkCheck.isForkOf(null, true, "up/x", "me", "up/x")).isFalse();
        assertThat(ForkCheck.sameName("me/X", "x")).isTrue();
        assertThat(ForkCheck.sameName("me/renamed", "x")).isFalse();
    }
}
