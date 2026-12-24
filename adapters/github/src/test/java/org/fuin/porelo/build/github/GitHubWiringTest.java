package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.util.List;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.DirectoryReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;

/**
 * The reader as its main builds it, on the real forge client, which finds nothing listening on port
 * 9: the shipped wiring reaches the address the call names and answers its silence.
 */
class GitHubWiringTest {

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    private static final ForgeAccess SILENT = new ForgeAccess("https://127.0.0.1:9/", TOKEN);

    private final GitHubReader shipped =
            new GitHubReader(
                    limits -> GitHubClients.overNetwork(limits, HttpObserver.NONE),
                    Clock.systemUTC(),
                    LimitFactors.DEFAULT);

    @Test
    void aBuildReadOfAClosedPortIsUnreachable() {
        final GitHubReader reader =
                new GitHubReader(
                        limits -> GitHubClients.overNetwork(limits, HttpObserver.NONE),
                        Clock.systemUTC(),
                        LimitFactors.DEFAULT);

        assertThatThrownBy(
                        () ->
                                reader.build(
                                        new Target(
                                                "https://127.0.0.1:9/example-org/example-repo.git",
                                                "https://127.0.0.1:9/api/v3",
                                                TOKEN),
                                        "0123456789abcdef0123456789abcdef01234567",
                                        Build.Logs.FAILURE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(BuildRefused.Reason.UNREACHABLE);
                            assertThat(refused.detail()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void anApiAddressTheClientDoesNotTakeIsRefusedBeforeAnyRequest() {
        final GitHubReader reader =
                new GitHubReader(
                        limits -> GitHubClients.overNetwork(limits, HttpObserver.NONE),
                        Clock.systemUTC(),
                        LimitFactors.DEFAULT);

        assertThatThrownBy(
                        () ->
                                reader.head(
                                        new Target(
                                                "https://127.0.0.1:9/example-org/example-repo.git",
                                                "https://127.0.0.1:9/elsewhere/",
                                                TOKEN),
                                        "main"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void aDirectoryReadOfAClosedPortIsUnreachableAndNamesNoToken() {
        assertThatThrownBy(() -> shipped.revision(SILENT, "https://127.0.0.1:9/acme/app"))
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
        assertThatThrownBy(() -> shipped.deployKeys(SILENT, "https://127.0.0.1:9/acme/app"))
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
                                shipped.pullRequests(
                                        SILENT,
                                        "https://127.0.0.1:9/acme/app",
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
    void anOrganizationsRepositoriesAreNotListedAndNothingIsAsked() {
        assertThatThrownBy(() -> shipped.repositories(SILENT, "acme", null))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        lacking -> assertThat(lacking.function()).isEqualTo("repositories"));
    }

    @Test
    void anInstanceAddressTheClientDoesNotTakeIsAFailureNotARefusal() {
        final ForgeAccess api = new ForgeAccess("https://127.0.0.1:9/api/v3/", TOKEN);

        assertThatThrownBy(() -> shipped.membership(api, "acme", null))
                .isNotInstanceOf(ForgeDirectoryRefused.class)
                .hasMessageNotContaining(TOKEN);
        assertThatThrownBy(() -> shipped.createRepository(api, "acme", "app", true))
                .isNotInstanceOf(ForgeAdminRefused.class)
                .hasMessageNotContaining(TOKEN);
        assertThatThrownBy(() -> shipped.close(api, "https://127.0.0.1:9/acme/app/pull/1", null))
                .isNotInstanceOf(ForgeReviewRefused.class)
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void theDescribeNamesTheDirectoryAndAdministrationServices() {
        assertThat(shipped).isInstanceOf(DirectoryReader.class);
        assertThat(shipped.describe().serves("directory", "keys")).isTrue();
        assertThat(shipped.describe().serves("directory", "repositories")).isFalse();
        assertThat(shipped.describe().serves("directory", "reachable")).isTrue();
        assertThat(shipped.describe().serves("admin", "deploy-keys")).isTrue();
        assertThat(shipped.describe().serves("review", "fork")).isTrue();
    }

    /**
     * The commands-and-views issues service is the one the reader describes, each function named.
     */
    @Test
    void theDescribeNamesTheCommandsAndViewsIssuesService() {
        // Harm: the planner asks for a function the describe leaves out, or for the old interface.
        assertThat(shipped.describe().service("issues"))
                .as("one issues service, of the commands-and-views interface")
                .hasValueSatisfying(
                        service ->
                                assertThat(service.version())
                                        .as("its version")
                                        .isEqualTo(IssuesContract.CONTRACT.major()));
        for (final String function :
                List.of("read", "unlisted", "comments", "labels", "execute", "attachments")) {
            assertThat(shipped.describe().serves("issues", function))
                    .as("the describe names the issues function %s", function)
                    .isTrue();
        }
    }
}
