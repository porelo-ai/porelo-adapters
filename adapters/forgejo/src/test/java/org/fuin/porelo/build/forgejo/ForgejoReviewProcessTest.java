package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * Speaks to Forgejo's adapter as it ships, as Porelo does: an executable on a socket, the native
 * image once built. Only what needs no answer of Forgejo's: the describe, what it does not serve, a
 * refusal before any request, and an instance that does not answer.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "starts the adapter by a shell script; the native check asks the program")
class ForgejoReviewProcessTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef01234567";

    // Port 9 answers nothing: whatever reaches Forgejo here fails as unreachable.
    private static final ForgeAccess ACCESS = new ForgeAccess("https://127.0.0.1:9/", TOKEN);

    private static final String PULL = "https://127.0.0.1:9/core/probe/pulls/1";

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
            assertThat(reader.forge()).as("the handshake named the forge").isEqualTo("forgejo");
        }
    }

    @Test
    void aResolveIsNotSupportedAndNeverSent() throws IOException {
        try (InstalledReviewReader reader = reader()) {
            assertThat(reader.serves("thread-resolve"))
                    .as("the describe leaves resolving out")
                    .isFalse();
            assertThatThrownBy(() -> reader.resolve(ACCESS, PULL, "2"))
                    .as("Forgejo's API has no call to resolve a conversation")
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            e -> assertThat(e.function()).isEqualTo("thread-resolve"));
        }
    }

    @Test
    void aReplySentAsANewThreadIsRefusedOverTheSocketBeforeAnyRequest() throws IOException {
        final byte[] reply =
                ("{\"runs\":[{\"properties\":{\"porelo/pullRequest\":\""
                                + PULL
                                + "\"},\"results\":[{\"message\":{\"text\":\"Done.\"},"
                                + "\"properties\":{\"porelo/replyTo\":\"2\"}}]}]}")
                        .getBytes(StandardCharsets.UTF_8);
        try (InstalledReviewReader reader = reader()) {
            assertThat(reader.serves("comment")).as("the describe leaves replies out").isFalse();
            assertThatThrownBy(() -> reader.post(ACCESS, PULL, reply, true))
                    .as(
                            "the call opens a thread, its document answers one: refused before"
                                    + " Forgejo, which nothing answers here, is asked")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            e ->
                                    assertThat(e.field())
                                            .isEqualTo(
                                                    "runs[0].results[0].properties.porelo/replyTo"));
        }
    }

    @Test
    void aBuildThatReachesNoForgejoIsUnreachableAndNamesNoToken() throws IOException {
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "forgejo",
                        JavaExecutable.catalog(scratch.resolve("bc"), "forgejo", executable()),
                        scratch.resolve("b"))) {
            assertThatThrownBy(
                            () ->
                                    reader.head(
                                            new Target(
                                                    "https://127.0.0.1:9/core/probe.git",
                                                    "https://127.0.0.1:9/api/v1",
                                                    TOKEN),
                                            "main"))
                    .as("nothing listens on port 9")
                    .isInstanceOfSatisfying(
                            BuildRefused.class,
                            e -> {
                                assertThat(e.reason()).isEqualTo(BuildRefused.Reason.UNREACHABLE);
                                assertThat(String.valueOf(e.getMessage())).doesNotContain(TOKEN);
                            });
        }
    }

    @Test
    void aReadThatReachesNoForgejoIsUnreachableAndNamesNoToken() throws IOException {
        try (InstalledReviewReader reader = reader()) {
            assertThatThrownBy(() -> reader.pullRequest(ACCESS, PULL))
                    .as("nothing listens on port 9")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            e -> {
                                assertThat(e.reason())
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
                        "forgejo",
                        JavaExecutable.catalog(scratch.resolve("lc"), "forgejo", logging),
                        scratch.resolve("l"),
                        address -> () -> {})) {
            assertThatThrownBy(() -> reader.pullRequest(ACCESS, PULL))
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
        assertThat(answer).as("the describe names the forge").contains("forgejo");
    }

    private InstalledReviewReader reader() throws IOException {
        return new InstalledReviewReader(
                "forgejo",
                JavaExecutable.catalog(scratch.resolve("sc"), "forgejo", executable()),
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
            return JavaExecutable.write(scratch, ForgejoReader.class);
        }
        final Path image = Path.of(named).toAbsolutePath();
        assumeTrue(Files.isExecutable(image), "the native image is not built yet");
        return image;
    }
}
