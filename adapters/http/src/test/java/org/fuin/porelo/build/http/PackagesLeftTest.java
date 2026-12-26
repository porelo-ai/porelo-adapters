package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Which packages the Build uploads, run against a porelo-release that answers what it is told. */
@EnabledOnOs(value = OS.LINUX, disabledReason = "the Build publishes on Linux alone")
class PackagesLeftTest {
    private static final String DEB_LINE =
            "github.deb\tporelo-dist-deb/pool/main/p/porelo-adapter-github/\t"
                    + "deb.distribution=%s;deb.component=main;deb.architecture=arm64";

    private static final String RPM_LINE = "github.rpm\tporelo-dist-rpm/%s/\t";

    private static final String JAVA =
            """
            #!/bin/bash
            printf '%s\\n' "$@" > "$HOME/asked"
            printf '%b' "$LEFT"
            exit "$CODE"
            """;

    private static final String DPKG_DEB =
            """
            #!/bin/bash
            case $3 in
                Package) echo porelo-adapter-github ;;
                Architecture) echo arm64 ;;
            esac
            """;

    @TempDir Path dir;

    @BeforeEach
    void setUp() throws Exception {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        for (final var tool : List.of(List.of("java", JAVA), List.of("dpkg-deb", DPKG_DEB))) {
            final Path file = Files.writeString(bin.resolve(tool.getFirst()), tool.getLast());
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        }
        Files.writeString(dir.resolve("classpath"), "tools.jar");
        Files.writeString(dir.resolve("github.deb"), "deb");
        Files.writeString(dir.resolve("github.rpm"), "rpm");
    }

    @Test
    void aSnapshotIsUploadedWholeWithoutAsking() throws Exception {
        final Result run = left("snapshots", "", 1);

        assertThat(run.exit()).as("exit for a snapshot:%n%s", run.output()).isZero();
        assertThat(Files.readAllLines(dir.resolve("list")))
                .as("the packages to upload")
                .containsExactly(DEB_LINE.formatted("snapshots"), RPM_LINE.formatted("snapshots"));
        assertThat(dir.resolve("asked")).as("a question to the channel").doesNotExist();
    }

    @Test
    void ofAReleaseOnlyWhatIsLeftIsUploaded() throws Exception {
        final Result run = left("releases", "github.rpm\\n", 0);

        assertThat(run.exit()).as("exit for a release:%n%s", run.output()).isZero();
        assertThat(Files.readAllLines(dir.resolve("list")))
                .as("the packages to upload")
                .containsExactly(RPM_LINE.formatted("releases"));
        assertThat(Files.readAllLines(dir.resolve("asked")))
                .as("the question, each file with the folder it is uploaded to")
                .endsWith(
                        "artifactory",
                        "left",
                        "github.deb",
                        "porelo-dist-deb/pool/main/p/porelo-adapter-github/",
                        "github.rpm",
                        "porelo-dist-rpm/releases/");
    }

    @Test
    void aRefusalOfTheReleaseEndsTheStepWithoutAList() throws Exception {
        final Result run = left("releases", "", 2);

        assertThat(run.exit()).as("exit after a refusal:%n%s", run.output()).isEqualTo(2);
        assertThat(dir.resolve("list")).as("the packages to upload").doesNotExist();
    }

    @Test
    void anAnswerThatNamesNothingAskedEndsTheStep() throws Exception {
        final Result other = left("releases", "other.deb\\n", 0);
        final Result nothing = left("releases", "", 0);

        assertThat(other.exit()).as("exit for a stranger:%n%s", other.output()).isNotZero();
        assertThat(nothing.exit()).as("exit for no name:%n%s", nothing.output()).isNotZero();
    }

    private Result left(final String channel, final String left, final int code) throws Exception {
        final Path script =
                Path.of("../../.github/scripts/packages-left.sh").toAbsolutePath().normalize();
        final Path out = dir.resolve("out");
        final ProcessBuilder builder =
                new ProcessBuilder(
                        "bash", script.toString(), channel, "list", "github.deb", "github.rpm");
        builder.directory(dir.toFile()).redirectErrorStream(true).redirectOutput(out.toFile());
        builder.environment().clear();
        builder.environment().put("PATH", dir.resolve("bin") + ":/usr/bin:/bin");
        builder.environment().put("HOME", dir.toString());
        builder.environment().put("JAVA_HOME", dir.toString());
        builder.environment().put("RELEASE_TOOL", "classpath");
        builder.environment().put("LEFT", left);
        builder.environment().put("CODE", Integer.toString(code));
        final Process process = builder.start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("the script still runs: " + Files.readString(out));
        }
        return new Result(process.exitValue(), Files.readString(out));
    }

    private record Result(int exit, String output) {}
}
