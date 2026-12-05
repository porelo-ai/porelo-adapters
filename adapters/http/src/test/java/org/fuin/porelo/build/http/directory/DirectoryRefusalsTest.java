package org.fuin.porelo.build.http.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DirectoryRefusalsTest {

    private static final String TOKEN = "fixture-token-8c1f";

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED, CREDENTIAL_REFUSED",
        "NO_SUCH_ACCOUNT, NO_SUCH_ACCOUNT",
        "NO_SUCH_ORGANIZATION, NO_SUCH_ORGANIZATION",
        "NO_SUCH_REPOSITORY, NO_SUCH_REPOSITORY",
        "UNREACHABLE, UNREACHABLE"
    })
    void eachForgeSideFailureIsTheContractsRefusalOfThatName(
            final Kind kind, final ForgeDirectoryRefused.Reason reason) {
        assertThatThrownBy(
                        () ->
                                DirectoryRefusals.answering(
                                        () -> {
                                            throw new DirectoryFailure(kind, "said " + TOKEN);
                                        }))
                .isInstanceOfSatisfying(
                        ForgeDirectoryRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(reason);
                            assertThat(refused.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aRateLimitKeepsItsDelay() {
        assertThatThrownBy(
                        () ->
                                DirectoryRefusals.answering(
                                        () -> {
                                            throw new DirectoryFailure(
                                                    Kind.RATE_LIMITED, "slow", 7);
                                        }))
                .isInstanceOfSatisfying(
                        ForgeDirectoryRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeDirectoryRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).isEqualTo(7);
                        });
    }

    @Test
    void aFunctionTheForgeLacksIsNamedAsTheDescribeSpellsIt() {
        assertThatThrownBy(
                        () ->
                                DirectoryRefusals.answering(
                                        () -> {
                                            throw new DirectoryFailure(
                                                    Kind.NOT_SUPPORTED, "keys:signing");
                                        }))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        lacking -> assertThat(lacking.function()).isEqualTo("keys:signing"));
    }

    @Test
    void aFailureTheContractNamesNoErrorForIsThrownAsItIs() {
        final DirectoryFailure failed = new DirectoryFailure(Kind.FAILED, "api: no instance");

        assertThatThrownBy(
                        () ->
                                DirectoryRefusals.answering(
                                        () -> {
                                            throw failed;
                                        }))
                .isSameAs(failed);
    }

    @Test
    void anAnswerPassesThrough() {
        assertThat(DirectoryRefusals.answering(() -> "kept")).isEqualTo("kept");
    }
}
