package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

class ReadsAgainTest {

    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service(
                    "test", "1", Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8));

    private final List<Integer> told = new ArrayList<>();

    private final List<Duration> waits = new ArrayList<>();

    @Test
    void eachFailedTryBeforeTheLastIsOneLineThatLeavesTheMachineWithoutTheForgesWords() {
        // Harm: a failure that quotes an issue is exported with the log.
        assertThatThrownBy(() -> failing(LimitFactors.DEFAULT))
                .as("the last failure, thrown on")
                .hasMessage("planted\ntitle");

        assertThat(told).as("the tries another followed").containsExactly(1, 2, 3);
        assertThat(waits)
                .as("the growing waits")
                .containsExactly(
                        Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));
        assertThat(printed.toString(StandardCharsets.UTF_8).lines())
                .as("the lines for this machine")
                .hasSize(3)
                .first()
                .asString()
                .contains("try 1 of a read of Fixture", "planted title", "asked again in 1000 ms");
        assertThat(telemetry.lines())
                .as("the lines that may leave it")
                .extracting(TelemetryInMemory.ExportedLine::text)
                .hasSize(3)
                .allSatisfy(
                        line -> assertThat(line).contains("status 502").doesNotContain("planted"));
    }

    @Test
    void theFactorRetriesScalesTheWaits() {
        // Harm: a slow network's setting that changes nothing.
        assertThatThrownBy(() -> failing(LimitFactors.parse("retries=0.5")))
                .hasMessage("planted\ntitle");

        assertThat(waits).first().isEqualTo(Duration.ofMillis(500));
    }

    private void failing(final LimitFactors limits) {
        ReadsAgain.of(
                        limits,
                        telemetry,
                        "Fixture",
                        failure -> "UNAVAILABLE, status 502",
                        failed -> told.add(failed.attempt()))
                .pausing(waits::add)
                .call(
                        null,
                        failure -> Retry.Again.YES,
                        () -> {
                            throw new IllegalStateException("planted\ntitle");
                        });
    }
}
