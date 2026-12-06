package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServiceProcessTest {

    /**
     * A write line the adapter printed before it was stopped is still read when its reader comes
     * late: a lost line turns a case's write guard red for nothing, or lets an unexpected write
     * pass a case that lists none.
     */
    @Test
    void whatTheAdapterPrintedBeforeItsStopIsStillReadByALateReader(@TempDir final Path scratch)
            throws Exception {
        final Path printed = scratch.resolve("printed");
        final Process process =
                new ProcessBuilder(
                                "/bin/sh",
                                "-c",
                                "printf '"
                                        + FakedCase.WRITE_LINE
                                        + "marker\\n' >&2;"
                                        + " : > \"$0\"; exec sleep 30",
                                printed.toString())
                        .start();
        final Instant until = Instant.now().plus(Duration.ofSeconds(10));
        while (!Files.exists(printed) && Instant.now().isBefore(until)) {
            Thread.sleep(10);
        }
        assertThat(printed).as("the adapter stand-in printed its line").exists();

        ServiceProcess.stop(process);

        try (InputStream errors = process.getErrorStream()) {
            assertThat(new String(errors.readAllBytes(), StandardCharsets.UTF_8))
                    .as("the line printed before the stop, read only after it")
                    .isEqualTo(FakedCase.WRITE_LINE + "marker\n");
        }
    }
}
