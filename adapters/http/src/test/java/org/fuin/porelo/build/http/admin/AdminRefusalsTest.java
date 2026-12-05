package org.fuin.porelo.build.http.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.http.admin.AdminFailure.Kind;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AdminRefusalsTest {

    private static final String TOKEN = "fixture-token-8c1f";

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED, CREDENTIAL_REFUSED",
        "NO_SUCH_ORGANIZATION, NO_SUCH_ORGANIZATION",
        "NO_SUCH_REPOSITORY, NO_SUCH_REPOSITORY",
        "UNREACHABLE, UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN, WRITE_OUTCOME_UNKNOWN"
    })
    void eachForgeSideFailureIsTheContractsRefusalOfThatName(
            final Kind kind, final ForgeAdminRefused.Reason reason) {
        assertThatThrownBy(
                        () ->
                                AdminRefusals.answering(
                                        () -> {
                                            throw new AdminFailure(kind, "said " + TOKEN);
                                        }))
                .isInstanceOfSatisfying(
                        ForgeAdminRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(reason);
                            assertThat(refused.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aParameterTheAdapterRefusesIsFailedWithTheWordsThatNameIt() {
        assertThatThrownBy(
                        () ->
                                AdminRefusals.answering(
                                        () -> {
                                            throw new InvalidArgument("repository");
                                        }))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(Kind.FAILED);
                            assertThat(failure.getMessage()).startsWith("repository:");
                        });
    }

    @Test
    void aRateLimitKeepsItsDelay() {
        assertThatThrownBy(
                        () ->
                                AdminRefusals.answering(
                                        () -> {
                                            throw AdminFailure.rateLimited(7);
                                        }))
                .isInstanceOfSatisfying(
                        ForgeAdminRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeAdminRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).isEqualTo(7);
                        });
    }

    @Test
    void aFunctionTheForgeLacksIsNamedWithoutTheRestOfTheMessage() {
        assertThatThrownBy(
                        () ->
                                AdminRefusals.answering(
                                        () -> {
                                            throw AdminFailure.notSupported("deploy-keys");
                                        }))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        lacking -> assertThat(lacking.function()).isEqualTo("deploy-keys"));
    }

    @Test
    void aFailureTheContractNamesNoErrorForIsThrownAsItIs() {
        final AdminFailure failed = new AdminFailure(Kind.FAILED, "GitHub refused with 422");

        assertThatThrownBy(
                        () ->
                                AdminRefusals.answering(
                                        () -> {
                                            throw failed;
                                        }))
                .isSameAs(failed);
    }
}
