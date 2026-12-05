package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/**
 * The reader as its main builds it, on the real forge client, which finds nothing listening on port
 * 9: the shipped wiring reaches the address the call names and answers its silence.
 */
class GitHubWiringTest {

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    @Test
    void aBuildReadOfAClosedPortIsUnreachable() {
        final GitHubReader reader =
                new GitHubReader(
                        GitHubClients::overNetwork, Clock.systemUTC(), LimitFactors.DEFAULT);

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
                        GitHubClients::overNetwork, Clock.systemUTC(), LimitFactors.DEFAULT);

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
}
