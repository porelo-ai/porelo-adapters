package org.fuin.porelo.adapters.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which stub agent the Build's Forgejo scenario takes. Harm: a release that is held back because no
 * stub agent is found for its Porelo.
 */
@EnabledOnOs(value = OS.LINUX, disabledReason = "the Build runs the scenario on Linux alone")
class StubVersionTest {
    private static final String KEPT =
            """
            {
              "children" : [ {
                "uri" : "/0.5.2~snapshot.99",
                "folder" : true
              }, {
                "uri" : "/0.5.2~snapshot.100",
                "folder" : true
              }, {
                "uri" : "/0.5.2~snapshot.101",
                "folder" : true
              } ],
              "uri" : "https://artifactory.example/api/storage/tests/stub"
            }
            """;

    @TempDir Path dir;

    @Test
    void aSnapshotTakesItsOwn() throws Exception {
        assertThat(chosen("0.5.2~snapshot.100", KEPT)).isEqualTo("0 0.5.2~snapshot.100");
    }

    @Test
    void aReleaseTakesTheNewestSnapshotBeforeIt() throws Exception {
        assertThat(chosen("0.5.2", KEPT)).isEqualTo("0 0.5.2~snapshot.101");
    }

    @Test
    void aReleaseOlderThanEveryOneKeptTakesTheOldest() throws Exception {
        assertThat(chosen("0.5.1", KEPT)).isEqualTo("0 0.5.2~snapshot.99");
    }

    @Test
    void aFolderWithoutAnyIsAnError() throws Exception {
        assertThat(chosen("0.5.2", "{\"children\" : [ ]}")).startsWith("1 ::error::");
    }

    private String chosen(final String version, final String listing) throws Exception {
        final Path out = dir.resolve("out");
        final Process process =
                new ProcessBuilder(
                                "bash",
                                Path.of("../.github/scripts/stub-version.sh")
                                        .toAbsolutePath()
                                        .normalize()
                                        .toString(),
                                version)
                        .redirectInput(Files.writeString(dir.resolve("in"), listing).toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile())
                        .start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("the script still runs: " + Files.readString(out));
        }
        return process.exitValue() + " " + Files.readString(out).strip();
    }
}
