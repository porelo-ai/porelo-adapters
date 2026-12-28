package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The trace of a caller goes on through the served Forgejo adapter to its request at Forgejo. */
@Timeout(120)
class ForgejoTraceTest {

    private static final String TOKEN = "planted-token-0123456789";

    private static final String TRACE = "0af7651916cd43dd8448eb211c80319c";

    private static final String CALLER = "b7ad6b7169203331";

    @TempDir Path directory;

    /** Harm: a slow or refused request at Forgejo cannot be found from the call that made it. */
    @Test
    void theRequestOfACallStandsUnderItInTheCallersTraceWithoutTheTokenOrForgejosWords()
            throws IOException, CallFailedException {
        final TelemetryInMemory telemetry =
                TelemetryInMemory.service("porelo-adapter-forgejo", "1", Map.of(), System.err);
        final HttpServer forgejo =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        forgejo.createContext(
                "/",
                exchange -> {
                    final byte[] words =
                            "{\"message\":\"planted-words\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(403, words.length);
                    exchange.getResponseBody().write(words);
                    exchange.close();
                });
        forgejo.start();
        final String web = "http://127.0.0.1:" + forgejo.getAddress().getPort() + "/";
        try (BuildServer server =
                new BuildServer(
                        new ForgejoReader(
                                limits ->
                                        ForgejoReader.Clients.overNetwork(
                                                limits, telemetry.observer()),
                                Clock.systemUTC(),
                                LimitFactors.DEFAULT),
                        directory.resolve("s").resolve("f.sock"),
                        List.of(),
                        routes -> telemetry.served(routes, true))) {
            Thread.ofPlatform().daemon().start(server::serve);
            ask(server.socketPath(), "{\"api\":\"" + web + "\",\"token\":\"" + TOKEN + "\"}");
        } finally {
            forgejo.stop(0);
        }

        final List<TelemetryInMemory.FinishedSpan> spans = spansOf(telemetry);
        assertThat(spans)
                .as("the request, which ends first, and the call")
                .extracting(
                        TelemetryInMemory.FinishedSpan::kind,
                        TelemetryInMemory.FinishedSpan::traceId,
                        TelemetryInMemory.FinishedSpan::parentId)
                .containsExactly(
                        tuple(TelemetryInMemory.Kind.CLIENT, TRACE, spans.getLast().spanId()),
                        tuple(TelemetryInMemory.Kind.SERVER, TRACE, CALLER));
        assertThat(spans.getFirst().attributes())
                .as("what Forgejo answered")
                .containsEntry("http.response.status_code", 403L);
        assertThat(spans + "\n" + telemetry.measures() + "\n" + telemetry.lines())
                .as("all that is exported")
                .doesNotContain("planted");
    }

    /**
     * Calls through the client Porelo itself uses: it takes the answer by its length. A read that
     * waits for the connection's end may wait for ever on Windows.
     */
    private static void ask(final Path socket, final String body) throws CallFailedException {
        try (HttpClient client =
                HttpClient.of(new HttpClient.Settings(socket, Duration.ofSeconds(20), null))) {
            final HttpClient.PlainAnswer answer =
                    client.plain(
                            new HttpClient.PlainRequest(
                                    "POST",
                                    "/Review/Account",
                                    List.of(
                                            new HttpClient.Header(
                                                    "Content-Type", "application/json"),
                                            new HttpClient.Header("Accept", "application/json"),
                                            new HttpClient.Header(
                                                    "traceparent",
                                                    "00-" + TRACE + "-" + CALLER + "-01")),
                                    body.getBytes(StandardCharsets.UTF_8)),
                            Limits.within(Duration.ofSeconds(20)));
            assertThat(answer.status()).as("the adapter's answer, an error").isNotEqualTo(200);
        }
    }

    /**
     * {@return the spans, once the call's own has ended, which is only after its answer went out}
     */
    private static List<TelemetryInMemory.FinishedSpan> spansOf(final TelemetryInMemory telemetry) {
        final long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (true) {
            final List<TelemetryInMemory.FinishedSpan> spans = telemetry.spans();
            if (spans.stream().anyMatch(each -> each.kind() == TelemetryInMemory.Kind.SERVER)) {
                return spans;
            }
            assertThat(System.nanoTime()).as("time to wait for the call's end").isLessThan(until);
            LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
        }
    }
}
