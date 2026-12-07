package org.fuin.porelo.adapters.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What the live-forge step helpers keep from the test machine, which no scenario can show because
 * it passes either way: a token stays out of every argument, file and text, and a value goes in
 * quoted as one word. The input is harmless throughout.
 */
class StepGuardsTest {

    private static final String TOKEN = "github-test-value-never-shown";

    private static final String ORGANIZATION = "example-org";

    /** A value with a single quote, the one character a single-quoted word must escape. */
    private static final String APOSTROPHE = "it's refused";

    /** The same value as one single-quoted shell word. */
    private static final String QUOTED = "'it'\\''s refused'";

    @Test
    void theCertificateOperationAndReceiptGoInQuotedAsOneWordEach() {
        assertThat(ForgejoReviewSteps.certificateCommand("add", APOSTROPHE))
                .as("the CA's operation and receipt, each one word")
                .endsWith(" 'add' " + QUOTED);
    }

    @Test
    void aMissingTokenOrBlankOrganizationFailsNamingItsVariableNeverTheToken() {
        assertThatThrownBy(
                        () ->
                                GitHubScratch.Identity.of(
                                        Map.of("PORELO_GITHUB_TEST_ORG", ORGANIZATION)::get,
                                        "PORELO_GITHUB_TEST_TOKEN",
                                        "PORELO_GITHUB_TEST_ORG"))
                .as("the identity without a token")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("PORELO_GITHUB_TEST_TOKEN");
        assertThatThrownBy(
                        () ->
                                GitHubScratch.Identity.of(
                                        Map.of(
                                                        "PORELO_GITHUB_TEST_TOKEN",
                                                        TOKEN,
                                                        "PORELO_GITHUB_TEST_ORG",
                                                        " ")
                                                ::get,
                                        "PORELO_GITHUB_TEST_TOKEN",
                                        "PORELO_GITHUB_TEST_ORG"))
                .as("the identity with a blank organization")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("PORELO_GITHUB_TEST_ORG")
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void aTokenWithWhitespaceAroundItIsRefusedSoTheRedactedValueIsTheOneUsed() {
        assertThatThrownBy(
                        () ->
                                GitHubScratch.Identity.of(
                                        Map.of(
                                                        "PORELO_GITHUB_TEST_TOKEN",
                                                        TOKEN + "\n",
                                                        "PORELO_GITHUB_TEST_ORG",
                                                        ORGANIZATION)
                                                ::get,
                                        "PORELO_GITHUB_TEST_TOKEN",
                                        "PORELO_GITHUB_TEST_ORG"))
                .as("a token the world would redact other than it is sent")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("PORELO_GITHUB_TEST_TOKEN")
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void theGitHubIdentityAndItsHelperNeverShowTheToken() {
        final GitHubScratch.Identity identity = new GitHubScratch.Identity(TOKEN, ORGANIZATION);

        assertThat(identity.toString()).as("the identity's text").doesNotContain(TOKEN);
        assertThat(new GitHubScratch(identity, Path.of("target", "unused")).toString())
                .as("the helper's text")
                .doesNotContain(TOKEN);
    }

    @Test
    void gitIsGivenTheTokenInItsEnvironmentAndAFailureShowsNeitherItNorItsHeader() {
        final Map<String, String> environment = GitHubScratch.gitEnvironment(TOKEN);
        final List<String> command =
                GitHubScratch.gitCommand(
                        Path.of("target", "checkout"),
                        List.of(
                                "push",
                                "-q",
                                "https://github.com/example-org/scratch.git",
                                "main"));

        assertThat(command)
                .as("git's arguments")
                .noneMatch(one -> one.contains(TOKEN) || one.contains(basic()));
        assertThat(environment)
                .as("git's environment")
                .containsEntry("GIT_CONFIG_KEY_0", "http.https://github.com/.extraHeader")
                .containsEntry("GIT_CONFIG_VALUE_0", "Authorization: Basic " + basic())
                .containsEntry("GIT_TERMINAL_PROMPT", "0")
                .containsEntry("GIT_CONFIG_KEY_1", "credential.helper")
                .containsEntry("GIT_CONFIG_VALUE_1", "");
        assertThat(
                        GitHubScratch.hide(
                                "fatal: header Authorization: Basic " + basic() + " and " + TOKEN,
                                TOKEN))
                .as("the failure shown")
                .doesNotContain(TOKEN)
                .doesNotContain(basic());
    }

    private static String basic() {
        return Base64.getEncoder()
                .encodeToString(("x-access-token:" + TOKEN).getBytes(StandardCharsets.UTF_8));
    }
}
