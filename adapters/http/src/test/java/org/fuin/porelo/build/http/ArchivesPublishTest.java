package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** The archives of macOS and Windows, published by the Build against a curl that only records. */
@EnabledOnOs(value = OS.LINUX, disabledReason = "the Build publishes on Linux alone")
class ArchivesPublishTest {
    private static final String VERSION = "0.5.1~snapshot.42";

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private static final String MAC = "porelo-adapters-" + VERSION + "-macos-arm64.tar.gz";

    private static final String WINDOWS = "porelo-adapters-" + VERSION + "-windows-x64.zip";

    /** Answers the HEAD with the stored digest, the pointer with what is published, a PUT 201. */
    private static final String CURL =
            """
            #!/bin/bash
            printf '%s\\n' "$*" >> "$HOME/calls"
            case " $* " in
                *' -T '*) cat > /dev/null; echo 201 ;;
                *' -fsSI '*) [ -n "$STORED" ] || exit 22; printf 'HTTP/2 200\\r\\nx-checksum-sha256: %s\\r\\n' "$STORED" ;;
                *)
                    while [ "$1" != -o ]; do shift; done
                    if [ -n "$PUBLISHED" ]; then
                        printf '{"version":"%s"}' "$PUBLISHED" > "$2"
                        printf 200
                    else
                        printf 404
                    fi
                    ;;
            esac
            """;

    private static final String POINT =
            """
            set -euo pipefail
            . "$SCRIPTS/artifactory.sh"
            pinned_pause() { return 1; }
            artifactory_point out/pointers/macos-arm64/latest.json snapshots macos-arm64
            echo went-on
            """;

    @TempDir Path dir;

    @BeforeEach
    void setUp() throws Exception {
        final Path curl = Files.createDirectories(dir.resolve("bin")).resolve("curl");
        Files.writeString(curl, CURL);
        Files.setPosixFilePermissions(curl, PosixFilePermissions.fromString("rwx------"));
        Files.createDirectories(dir.resolve("in"));
        Files.writeString(dir.resolve("in").resolve(MAC), "mac");
        Files.writeString(dir.resolve("in").resolve(WINDOWS), "windows");
    }

    @Test
    void bothArchivesAreLaidOutWithTheirSumsAndPointers() throws Exception {
        final Result run = complete(VERSION);

        assertThat(run.exit()).as("exit:%n%s", run.output()).isZero();
        assertThat(Files.readString(dir.resolve("out/pointers/windows-x64/latest.json")))
                .as("the pointer names the archive, its digest and the commit")
                .isEqualTo(
                        "{\"version\":\"%s\",\"file\":\"%s\",\"sha256\":\"%s\",\"commit\":\"%s\"}\n"
                                .formatted(VERSION, WINDOWS, sumOf(WINDOWS), COMMIT));
        final Result checked =
                run("cd 'out/" + VERSION + "' && sha256sum -c --strict SHA256SUMS", Map.of());
        assertThat(checked.exit()).as("the sums hold:%n%s", checked.output()).isZero();
        assertThat(checked.output()).as("both are summed").contains(MAC, WINDOWS);
    }

    @Test
    void aMissingASecondOrAnotherVersionsArchiveIsRefused() throws Exception {
        assertThat(complete("0.5.1~snapshot.43").exit()).as("another version").isNotZero();

        Files.writeString(dir.resolve("in/other.zip"), "other");
        assertThat(complete(VERSION).exit()).as("a third file").isNotZero();

        Files.delete(dir.resolve("in/other.zip"));
        Files.delete(dir.resolve("in").resolve(MAC));
        assertThat(complete(VERSION).exit()).as("one archive alone").isNotZero();
        assertThat(dir.resolve("out")).as("what is uploaded").doesNotExist();
    }

    @Test
    void theArchivesAndTheirSumsGoToTheFolderOfTheirVersion() throws Exception {
        complete(VERSION);
        final Result run =
                run(
                        "bash \"$SCRIPTS/packages-left.sh\" snapshots list out/" + VERSION + "/*",
                        Map.of());

        assertThat(run.exit()).as("exit:%n%s", run.output()).isZero();
        final String folder = "\tporelo-files/porelo-adapters/" + VERSION + "/\t";
        final String from = "out/" + VERSION + "/";
        assertThat(Files.readAllLines(dir.resolve("list")))
                .as("the files to upload")
                .containsExactlyInAnyOrder(
                        from + "SHA256SUMS" + folder, from + MAC + folder, from + WINDOWS + folder);
    }

    @Test
    void aFirstPointerIsUploadedAfterTheArchiveWasReadBack() throws Exception {
        final Result run = point(true, "");

        assertThat(run.exit()).as("exit:%n%s", run.output()).isZero();
        assertThat(calls()).as("the archive, the pointer there, the new one").hasSize(3);
        assertThat(calls().getFirst()).as("read back first").contains("-fsSI").endsWith(MAC);
        assertThat(calls().getLast())
                .as("the pointer last")
                .contains(" -T ")
                .endsWith("/porelo-files/porelo-adapters/snapshots/macos-arm64/latest.json");
    }

    @Test
    void aPointerToAnArchiveThatIsNotThereIsNotUploaded() throws Exception {
        final Result run = point(false, "");

        assertThat(run.exit()).as("exit:%n%s", run.output()).isNotZero();
        assertThat(calls()).as("uploads").noneMatch(call -> call.contains(" -T "));
        assertThat(run.output()).as("the step's output").doesNotContain("went-on");
    }

    @Test
    void aPointerNeverMovesBackToAnOlderRun() throws Exception {
        final Result run = point(true, "0.5.1~snapshot.100");

        assertThat(run.exit()).as("exit:%n%s", run.output()).isZero();
        assertThat(calls()).as("uploads").noneMatch(call -> call.contains(" -T "));
        assertThat(run.output()).as("why it stays").contains("0.5.1~snapshot.100");
    }

    @Test
    void aPointerToAnOlderOrTheSameRunIsReplaced() throws Exception {
        for (final String published : List.of("0.5.1~snapshot.9", VERSION)) {
            Files.deleteIfExists(dir.resolve("calls"));
            final Result run = point(true, published);

            assertThat(run.exit()).as("exit over %s:%n%s", published, run.output()).isZero();
            assertThat(calls()).as("uploads over %s", published).anyMatch(c -> c.contains(" -T "));
        }
    }

    private Result point(final boolean stored, final String published) throws Exception {
        if (!Files.exists(dir.resolve("out"))) {
            complete(VERSION);
        }
        return run(POINT, Map.of("STORED", stored ? sumOf(MAC) : "", "PUBLISHED", published));
    }

    private Result complete(final String version) throws Exception {
        return run(
                "bash \"$SCRIPTS/archives-complete.sh\" in out '" + version + "' " + COMMIT,
                Map.of());
    }

    private String sumOf(final String archive) throws Exception {
        return java.util.HexFormat.of()
                .formatHex(
                        java.security.MessageDigest.getInstance("SHA-256")
                                .digest(Files.readAllBytes(dir.resolve("in").resolve(archive))));
    }

    private List<String> calls() throws Exception {
        return Files.readAllLines(dir.resolve("calls"));
    }

    private Result run(final String script, final Map<String, String> environment)
            throws Exception {
        final Path out = Files.createTempFile("archives", ".out");
        try {
            final ProcessBuilder builder = new ProcessBuilder("bash", "-c", script);
            builder.directory(dir.toFile()).redirectErrorStream(true).redirectOutput(out.toFile());
            builder.environment().clear();
            builder.environment().put("PATH", dir.resolve("bin") + ":/usr/bin:/bin");
            builder.environment().put("HOME", dir.toString());
            builder.environment().put("JF_URL", "https://artifactory.example.org");
            builder.environment().put("JF_ACCESS_TOKEN", "not-a-real-token");
            builder.environment()
                    .put(
                            "SCRIPTS",
                            Path.of("../../.github/scripts")
                                    .toAbsolutePath()
                                    .normalize()
                                    .toString());
            builder.environment().putAll(environment);
            final Process process = builder.start();
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("the script still runs: " + Files.readString(out));
            }
            return new Result(process.exitValue(), Files.readString(out));
        } finally {
            Files.delete(out);
        }
    }

    private record Result(int exit, String output) {}
}
