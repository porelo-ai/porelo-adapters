package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * Speaks the review contract to GitHub's adapter as Porelo does: an executable on a socket, wired
 * to the real forge client, which finds nothing listening on port 9.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "starts the adapter by a shell script; the native check asks the program")
class GitHubReviewProcessTest {

    private static final String TOKEN = "ghp_lentToTheProcessOnly0123456789";

    // Port 9 answers nothing: whatever reaches GitHub here fails as unreachable.
    private static final ForgeAccess ACCESS = new ForgeAccess("https://127.0.0.1:9", TOKEN);

    private static final String NATIVE = "porelo.adapter.native";

    private Path scratch;

    @BeforeEach
    void scratch() throws IOException {
        Files.createDirectories(Path.of("target"));
        scratch = Files.createTempDirectory(Path.of("target"), "r-");
    }

    @AfterEach
    void clean() throws IOException {
        try (Stream<Path> paths = Files.walk(scratch)) {
            for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    @Test
    void theAdapterServesTheReviewContractBesideTheBuildContract() throws IOException {
        try (InstalledReviewReader reader = reader()) {
            assertThat(reader.forge()).as("the handshake named the forge").isEqualTo("github");
        }
    }

    @Test
    void theAdapterDescribesWhatItServes() throws IOException {
        try (InstalledReviewReader reader = reader()) {
            assertThat(reader.description()).isEqualTo(GitHubReader.DESCRIPTION);
        }
    }

    @Test
    void aFunctionTheAdapterDoesNotServeIsNotSupportedAndNothingIsSent() throws IOException {
        try (InstalledReviewReader reader = reader()) {
            assertThatThrownBy(
                            () ->
                                    reader.approve(
                                            ACCESS,
                                            "https://127.0.0.1:9/example-org/example-repo/pull/1",
                                            "ddb2cdaa1ee183a0c5a021a6a9145a3b8a53a7cf"))
                    .as("GitHub's adapter approves nothing")
                    .isInstanceOf(FunctionNotSupported.class);
        }
    }

    @Test
    void aResolveIsServedAcrossTheSocketAndAForgeNotReachedIsNoWriteOfUnknownOutcome()
            throws IOException {
        try (InstalledReviewReader reader = reader()) {
            assertThatThrownBy(
                            () ->
                                    reader.resolve(
                                            new ForgeAccess("https://127.0.0.1:9/", TOKEN),
                                            "https://127.0.0.1:9/example-org/example-repo/pull/1",
                                            "17"))
                    .as("the thread is looked up before any write, and the forge is not there")
                    .isInstanceOf(ForgeReviewRefused.class)
                    .satisfies(
                            e -> {
                                assertThat(((ForgeReviewRefused) e).reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.UNREACHABLE);
                                assertThat(String.valueOf(e.getMessage())).doesNotContain(TOKEN);
                            });
        }
    }

    @Test
    void aFailedCallIsOneRecordOnStandardErrorAndHoldsNoToken() throws IOException {
        // Harm: a failure nobody can explain, or the lent token in the log Porelo keeps.
        final Path errors = scratch.resolve("errors").toAbsolutePath();
        final Path logging = scratch.resolve("logging");
        Files.writeString(
                logging, "#!/bin/sh\nexec '" + executable() + "' \"$@\" 2>> '" + errors + "'\n");
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "github",
                        JavaExecutable.catalog(scratch.resolve("lc"), "github", logging),
                        scratch.resolve("l"),
                        address -> () -> {})) {
            assertThatThrownBy(
                            () ->
                                    reader.pullRequest(
                                            new ForgeAccess("https://127.0.0.1:9/", TOKEN),
                                            "https://127.0.0.1:9/example-org/example-repo/pull/1"))
                    .as("nothing listens on port 9")
                    .isInstanceOf(ForgeReviewRefused.class);
        }

        final String written = Files.readString(errors);
        assertThat(written.lines().filter(line -> line.startsWith("PullRequest failed: ")))
                .as("one record: " + written)
                .hasSize(1);
        assertThat(written)
                .as("the class of the lost connection, also in the native image")
                .contains("caused by java.net.ConnectException")
                .doesNotContain(TOKEN);
    }

    @Test
    void theDescribeAnswersInTheClearedEnvironmentTheHostStartsItIn() throws Exception {
        final Path output = scratch.resolve("describe.out");
        final ProcessBuilder builder =
                new ProcessBuilder(executable().toString(), "describe")
                        .redirectErrorStream(true)
                        .redirectOutput(output.toFile());
        builder.environment().clear();
        builder.environment().put("PATH", "/usr/bin:/bin");
        final Process process = builder.start();
        assertThat(process.waitFor(2, TimeUnit.MINUTES))
                .as("the describe ends on its own")
                .isTrue();
        final String answer = Files.readString(output);
        assertThat(process.exitValue())
                .as("a host describes every adapter without HOME or any other variable: " + answer)
                .isZero();
        assertThat(answer).as("the describe names the forge").contains("github");
    }

    private InstalledReviewReader reader() throws IOException {
        return new InstalledReviewReader(
                "github",
                JavaExecutable.catalog(scratch, "github", executable()),
                scratch.resolve("s"),
                // An empty hold for every address: each one here is https.
                address -> () -> {});
    }

    /**
     * The adapter on the test class path, or the native image {@value #NATIVE} names once it is
     * built, so the same calls run against what ships.
     */
    private Path executable() throws IOException {
        final String named = System.getProperty(NATIVE, "");
        if (named.isEmpty()) {
            return JavaExecutable.write(scratch, GitHubReader.class);
        }
        final Path image = Path.of(named).toAbsolutePath();
        assumeTrue(Files.isExecutable(image), "the native image is not built yet");
        return image;
    }
}
