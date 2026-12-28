package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.junit.jupiter.api.Test;

/** What an adapter's log holds of a failed forge call. */
class FailureLogTest {

    private static final String TOKEN = "lent-token-marker";

    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.process(
                    "test", "1", Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8));

    private final FailureLog log = new FailureLog(telemetry);

    private void failing(final RuntimeException failure) {
        assertThatThrownBy(
                        () ->
                                log.answering(
                                        "account",
                                        TOKEN,
                                        () -> {
                                            throw failure;
                                        }))
                .as("the same failure thrown on")
                .isSameAs(failure);
    }

    private String printed() {
        return printed.toString(StandardCharsets.UTF_8);
    }

    @Test
    void everyLinkOfTheChainIsWrittenOnceWithItsClassAndWords() {
        // Harm: a failed call nobody can explain, since the contract's error has no words.
        failing(
                new IllegalStateException(
                        "GitHub did not answer",
                        new IllegalArgumentException(
                                "request failed", new ConnectException("Connection refused"))));

        assertThat(printed().lines())
                .as("one record")
                .containsExactly(
                        "account failed: GitHub did not answer",
                        "caused by java.lang.IllegalArgumentException: request failed",
                        "caused by java.net.ConnectException: Connection refused");
    }

    @Test
    void whatLeavesTheMachineHoldsNoWordOfTheForge() {
        // Harm: a forge's words, which may name a private repository, sent to a collector.
        failing(new IllegalStateException("own", new IllegalArgumentException("private words")));

        assertThat(telemetry.lines()).as("one line exported").hasSize(1);
        assertThat(telemetry.lines().toString())
                .as("the method and the class alone")
                .contains("account failed", "java.lang.IllegalArgumentException")
                .doesNotContain("private words");
    }

    @Test
    void aRecordThatHoldsTheTokenIsWithheld() {
        // Harm: the lent token in a log.
        failing(
                new IllegalStateException(
                        "own", new IllegalArgumentException("Bearer " + TOKEN + " refused")));

        assertThat(printed())
                .as("the call named, its chain left out")
                .contains("account failed", "withheld")
                .doesNotContain(TOKEN);
    }

    @Test
    void theAdaptersOwnRefusalIsNotWritten() {
        // Harm: a log full of refusals no forge had a part in, among which a real one is lost.
        failing(new IllegalStateException("outside the profile"));

        assertThat(printed()).as("nothing").isEmpty();
    }

    @Test
    void aCopyThatNamesItsOriginalIsWrittenUnderThatName() {
        // Harm: every link named as a cleaned copy, so a refused connection reads as any other.
        failing(
                new IllegalStateException(
                        "own",
                        new Exception("Connection refused") {
                            private static final long serialVersionUID = 1L;

                            @Override
                            public String toString() {
                                return "java.net.ConnectException: Connection refused";
                            }
                        }));

        assertThat(printed())
                .as("the original's name")
                .contains("caused by java.net.ConnectException: Connection refused");
    }

    @Test
    void aForgesLineBreakStartsNoLineOfItsOwnAndACycleEnds() {
        // Harm: a forge's answer forging a line of the log; a chain written without end.
        final IllegalArgumentException first = new IllegalArgumentException("one\nforged line");
        final IllegalStateException second = new IllegalStateException("two", first);
        first.initCause(second);

        failing(second);

        assertThat(printed().lines())
                .as("two lines")
                .containsExactly(
                        "account failed: two",
                        "caused by java.lang.IllegalArgumentException: one forged line");
    }
}
