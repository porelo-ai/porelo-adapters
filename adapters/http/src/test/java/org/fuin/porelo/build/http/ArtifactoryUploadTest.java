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

/** The Build's upload with the Artifactory token, run against a curl that only records. */
@EnabledOnOs(value = OS.LINUX, disabledReason = "the Build publishes on Linux alone")
class ArtifactoryUploadTest {
    private static final String TOKEN = "not-a-real-token";

    private static final String CURL =
            """
            #!/bin/bash
            printf '%s\\n' "$*" >> "$HOME/calls"
            cat >> "$HOME/stdin"
            n=$(wc -l < "$HOME/calls")
            if [ "$n" = 1 ] && [ -n "$FIRST_HANGS" ]; then sleep 20; fi
            echo "$CODE"
            [ "$CODE" -lt 400 ] || exit 22
            """;

    private static final String UPLOAD =
            """
            set -euo pipefail
            . "$SCRIPT"
            pinned_pause() { [ "$1" -lt 3 ] && echo 0; }
            artifactory_put package.deb porelo-dist-deb/pool/ deb.component=main
            echo went-on
            """;

    private static final String UPLOAD_LIST =
            """
            set -euo pipefail
            . "$SCRIPT"
            pinned_pause() { return 1; }
            printf 'package.deb\\tdeb/pool/\\tdeb.component=main\\npackage.rpm\\trpm/releases/\\t\\n' > list
            artifactory_put_all list
            echo went-on
            """;

    @TempDir Path dir;

    @BeforeEach
    void setUp() throws Exception {
        final Path curl = Files.createDirectories(dir.resolve("bin")).resolve("curl");
        Files.writeString(curl, CURL);
        Files.setPosixFilePermissions(curl, PosixFilePermissions.fromString("rwx------"));
        Files.writeString(dir.resolve("package.deb"), "bytes");
        Files.writeString(dir.resolve("package.rpm"), "bytes");
    }

    @Test
    void anUploadThatHangsIsTriedAgainWithTheToken() throws Exception {
        final Result run = upload("201", "yes");

        assertThat(run.exit()).as("exit of the upload:%n%s", run.output()).isZero();
        assertThat(lines("stdin"))
                .as("the header on standard input of both attempts")
                .hasSize(2)
                .allMatch(line -> line.equals("header = \"Authorization: Bearer " + TOKEN + "\""));
    }

    @Test
    void theTokenIsOnNoCommandLineAndInNoOutput() throws Exception {
        final Result run = upload("201", "");

        assertThat(run.exit()).as("exit of the upload:%n%s", run.output()).isZero();
        assertThat(lines("calls")).as("curl's arguments").hasSize(1);
        assertThat(lines("calls").getFirst())
                .as("curl's arguments, without the token and without following a redirect")
                .contains("/artifactory/porelo-dist-deb/pool/package.deb;deb.component=main")
                .doesNotContain(TOKEN, " -L", "--location");
        assertThat(run.output()).as("the step's output").doesNotContain(TOKEN);
    }

    @Test
    void aRedirectIsNoUpload() throws Exception {
        final Result run = upload("302", "");

        assertThat(run.exit()).as("exit after a redirect:%n%s", run.output()).isNotZero();
        assertThat(run.output()).as("the step's output").contains("302").doesNotContain("went-on");
    }

    @Test
    void anUploadRefusedOnEveryAttemptEndsTheStep() throws Exception {
        final Result run = upload("503", "");

        assertThat(run.exit()).as("exit after refusals:%n%s", run.output()).isNotZero();
        assertThat(run.output()).as("the step's output").doesNotContain("went-on", TOKEN);
        assertThat(lines("calls")).as("attempts").hasSize(3);
    }

    @Test
    void everyPackageOfTheListIsUploadedToItsFolder() throws Exception {
        final Result run = upload(UPLOAD_LIST, "201", "");

        assertThat(run.exit()).as("exit of the uploads:%n%s", run.output()).isZero();
        assertThat(lines("calls")).as("curl's arguments").hasSize(2);
        assertThat(lines("calls").getFirst())
                .as("the first upload")
                .endsWith("/artifactory/deb/pool/package.deb;deb.component=main");
        assertThat(lines("calls").getLast())
                .as("the second upload, without properties")
                .endsWith("/artifactory/rpm/releases/package.rpm");
    }

    @Test
    void aRefusedUploadEndsTheList() throws Exception {
        final Result run = upload(UPLOAD_LIST, "503", "");

        assertThat(run.exit()).as("exit after a refusal:%n%s", run.output()).isNotZero();
        assertThat(run.output()).as("the step's output").doesNotContain("went-on");
        assertThat(lines("calls")).as("uploads tried").hasSize(1);
    }

    @Test
    void anEmptyListIsAFault() throws Exception {
        final Result run =
                upload(
                        """
                        set -euo pipefail
                        . "$SCRIPT"
                        : > list
                        artifactory_put_all list
                        echo went-on
                        """,
                        "201",
                        "");

        assertThat(run.exit()).as("exit for an empty list:%n%s", run.output()).isNotZero();
        assertThat(run.output()).as("the step's output").doesNotContain("went-on");
    }

    private List<String> lines(final String file) throws Exception {
        return Files.readAllLines(dir.resolve(file));
    }

    private Result upload(final String code, final String firstHangs) throws Exception {
        return upload(UPLOAD, code, firstHangs);
    }

    private Result upload(final String script, final String code, final String firstHangs)
            throws Exception {
        final Path out = dir.resolve("out");
        final ProcessBuilder builder = new ProcessBuilder("bash", "-c", script);
        builder.directory(dir.toFile()).redirectErrorStream(true).redirectOutput(out.toFile());
        builder.environment().clear();
        builder.environment().put("PATH", dir.resolve("bin") + ":/usr/bin:/bin");
        builder.environment().put("HOME", dir.toString());
        builder.environment().put("CODE", code);
        builder.environment().put("FIRST_HANGS", firstHangs);
        builder.environment().put("ARTIFACTORY_ATTEMPT", "1");
        builder.environment().put("JF_URL", "https://artifactory.example.org");
        builder.environment().put("JF_ACCESS_TOKEN", TOKEN);
        builder.environment()
                .put(
                        "SCRIPT",
                        Path.of("../../.github/scripts/artifactory.sh")
                                .toAbsolutePath()
                                .normalize()
                                .toString());
        final Process process = builder.start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("the upload still runs: " + Files.readString(out));
        }
        return new Result(process.exitValue(), Files.readString(out));
    }

    private record Result(int exit, String output) {}
}
