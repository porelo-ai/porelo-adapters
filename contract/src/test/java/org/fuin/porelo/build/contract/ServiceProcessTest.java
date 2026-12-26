package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.fuin.porelo.contracts.http.HttpClient.Header;
import org.fuin.porelo.contracts.http.HttpClient.PlainAnswer;
import org.fuin.porelo.contracts.http.HttpClient.PlainEvent;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class ServiceProcessTest {

    private static final String TOKEN = "lent-only-in-memory";

    /** Harm: the lent token stands in a build's log because an adapter echoed it in a header. */
    @Test
    void theTokenInAResponseHeaderIsRefusedAndNotPrinted() {
        assertRefusedUnprinted(
                new PlainAnswer(200, List.of(new Header("X-Echo", "token " + TOKEN)), bytes("{}")),
                List.of());
    }

    /** Harm: the lent token stands in a build's log because a parser quotes what it cannot read. */
    @Test
    void theTokenInABodyThatIsNoJsonIsRefusedAndNotPrinted() {
        assertRefusedUnprinted(
                new PlainAnswer(500, List.of(), bytes("<p>refused " + TOKEN + "</p>")), List.of());
    }

    /** Harm: the lent token stands in a build's log because an adapter streamed it. */
    @Test
    void theTokenInAnEventIsRefusedAndNotPrinted() {
        assertRefusedUnprinted(null, List.of(new PlainEvent("last", "{\"a\":\"" + TOKEN + "\"}")));
    }

    /** Harm: a caller that asked for one answer waits on a stream it cannot read. */
    @Test
    void aStreamNoCaseAskedForFails() {
        assertThatThrownBy(
                        () ->
                                ServiceProcess.tokenFree(
                                        "/Review/Comments",
                                        null,
                                        List.of(new PlainEvent("last", "{}")),
                                        TOKEN))
                .as("a call without an Accept header is answered once")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("[last]");
    }

    private static void assertRefusedUnprinted(
            final @Nullable PlainAnswer answer, final List<PlainEvent> events) {
        assertThatThrownBy(
                        () -> ServiceProcess.tokenFree("/Review/Comments", answer, events, TOKEN))
                .as("a leak fails before anything that came is parsed or printed")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("the lent token never appears")
                .hasMessageNotContaining(TOKEN);
    }

    private static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * A write line the adapter printed before it was stopped is still read when its reader comes
     * late: a lost line turns a case's write guard red for nothing, or lets an unexpected write
     * pass a case that lists none.
     */
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "starts its stand-in by a shell")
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

    /** Harm: a token written to a cache outlives the call it was lent for. */
    @Test
    void theTokenInAFileOrItsNameIsRefusedAndNotPrinted(@TempDir final Path scratch)
            throws Exception {
        final Path cache = Files.createDirectories(scratch.resolve("cache/boards"));
        Files.writeString(cache.resolve("board"), "{\"title\":\"a board\"}");
        ServiceProcess.filesFree(scratch, TOKEN);

        final Path content =
                Files.writeString(cache.resolve("other"), "{\"by\":\"" + TOKEN + "\"}");
        assertLeft(scratch);
        Files.delete(content);
        Files.writeString(cache.resolve("board-" + TOKEN), "{}");
        assertLeft(scratch);
    }

    private static void assertLeft(final Path scratch) {
        assertThatThrownBy(() -> ServiceProcess.filesFree(scratch, TOKEN))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("the lent token never")
                .hasMessageNotContaining(TOKEN);
    }
}
