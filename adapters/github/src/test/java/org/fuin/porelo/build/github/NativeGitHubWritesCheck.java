package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * The stand-in's reads and writes through the native program, as what a native image lacks shows
 * there alone. Run by the native profile after the image is built and by nothing else: without the
 * program it fails, and it never takes the JVM's.
 */
// Named again, since JUnit does not take it from the class extended.
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "the adapter keeps no copy of a board there, which needs file modes")
class NativeGitHubWritesCheck extends GitHubStandInTest {

    @Override
    Path executable() {
        final Path program = Path.of(System.getProperty("porelo.adapter.native", ""));
        assertThat(program.isAbsolute() && Files.isExecutable(program))
                .as("the native program '%s' is built", program)
                .isTrue();
        return program;
    }
}
