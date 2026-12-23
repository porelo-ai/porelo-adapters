package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.DirectoryReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.OptionalAccess;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;

/**
 * The reader as it ships builds the real Forgejo client from what Porelo passes: a build's API
 * address, a review's web address. Port 9 on the loopback interface answers nothing, so every call
 * that reaches the network is unreachable; no answer of Forgejo's takes part.
 */
class ForgejoWiringTest {

    private static final String TOKEN = "lent-token-0123456789";

    private static final ForgeAccess SILENT = new ForgeAccess("https://127.0.0.1:9/", TOKEN);

    private final ForgejoReader reader =
            new ForgejoReader(
                    limits -> ForgejoReader.Clients.overNetwork(limits, HttpObserver.NONE),
                    Clock.systemUTC(),
                    LimitFactors.DEFAULT);

    @Test
    void aBuildAtAnInstanceThatDoesNotAnswerIsUnreachable() {
        final Target target =
                new Target("http://127.0.0.1:9/core/probe.git", "http://127.0.0.1:9/api/v1", TOKEN);
        assertThatThrownBy(
                        () ->
                                reader.build(
                                        target,
                                        "0123456789abcdef0123456789abcdef01234567",
                                        Build.Logs.NONE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        e -> {
                            assertThat(e.reason()).isEqualTo(BuildRefused.Reason.UNREACHABLE);
                            assertThat(e.getMessage().contains(TOKEN)).isFalse();
                        });
    }

    @Test
    void aBuildCallNamingNoForgejoApiIsAWrongCall() {
        // The client is made for an API address alone; an instance's web root is none.
        final Target target =
                new Target("http://127.0.0.1:9/core/probe.git", "http://127.0.0.1:9/", TOKEN);
        assertThatThrownBy(() -> reader.head(target, "main"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Target.api");
    }

    @Test
    void aReviewAtAnInstanceThatDoesNotAnswerIsUnreachable() {
        assertThatThrownBy(
                        () ->
                                reader.pullRequest(
                                        new ForgeAccess("http://127.0.0.1:9/", TOKEN),
                                        "http://127.0.0.1:9/core/probe/pulls/1"))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e -> {
                            assertThat(e.reason()).isEqualTo(ForgeReviewRefused.Reason.UNREACHABLE);
                            assertThat(String.valueOf(e.getMessage()).contains(TOKEN)).isFalse();
                        });
    }

    @Test
    void theSignInNamesTheEndpointsOfTheRealClient() {
        assertThat(reader.signIn("https://forge.example.test/git/", null).authorizationUrl())
                .isEqualTo("https://forge.example.test/git/login/oauth/authorize");
    }

    @Test
    void aDirectoryReadOfAClosedPortIsUnreachableAndNamesNoToken() {
        assertThatThrownBy(() -> reader.revision(SILENT, "https://127.0.0.1:9/core/probe"))
                .isInstanceOfSatisfying(
                        ForgeDirectoryRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeDirectoryRefused.Reason.UNREACHABLE);
                            assertThat(refused.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void anAdministrationReadOfAClosedPortIsUnreachableAndNamesNoToken() {
        assertThatThrownBy(() -> reader.deployKeys(SILENT, "https://127.0.0.1:9/core/probe"))
                .isInstanceOfSatisfying(
                        ForgeAdminRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeAdminRefused.Reason.UNREACHABLE);
                            assertThat(refused.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aPullRequestListOfAClosedPortIsUnreachableAndNamesNoToken() {
        assertThatThrownBy(
                        () ->
                                reader.pullRequests(
                                        SILENT,
                                        "https://127.0.0.1:9/core/probe",
                                        ReviewFacts.State.OPEN,
                                        null,
                                        null))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeReviewRefused.Reason.UNREACHABLE);
                            assertThat(refused.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void installationsAndSigningKeysAreNotServedAndNothingIsAsked() {
        assertThatThrownBy(() -> reader.installation(SILENT))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        lacking -> assertThat(lacking.function()).isEqualTo("installation"));
        assertThatThrownBy(
                        () ->
                                reader.keys(
                                        new OptionalAccess("http://127.0.0.1:9/", null),
                                        "ann",
                                        DirectoryReader.KeyKind.SIGNING))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        lacking -> assertThat(lacking.function()).isEqualTo("keys:signing"));
    }

    @Test
    void aProfileWithoutATokenIsRefusedBeforeAnyRequest() {
        assertThatThrownBy(
                        () ->
                                reader.profile(
                                        new OptionalAccess("http://127.0.0.1:9/", null), "ann"))
                .isInstanceOfSatisfying(
                        ForgeDirectoryRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(
                                                ForgeDirectoryRefused.Reason.CREDENTIAL_REFUSED));
    }

    @Test
    void anInstanceAddressNoForgejoHasIsAFailureNotARefusal() {
        final ForgeAccess api = new ForgeAccess("http://127.0.0.1:9/api/v1/", TOKEN);

        assertThatThrownBy(() -> reader.membership(api, "core", null))
                .isNotInstanceOf(ForgeDirectoryRefused.class)
                .hasMessageNotContaining(TOKEN);
        assertThatThrownBy(() -> reader.createRepository(api, "core", "probe", true))
                .isNotInstanceOf(ForgeAdminRefused.class)
                .hasMessageNotContaining(TOKEN);
        assertThatThrownBy(() -> reader.fork(api, "https://127.0.0.1:9/core/probe"))
                .isNotInstanceOf(ForgeReviewRefused.class)
                .hasMessageNotContaining(TOKEN);
    }
}
