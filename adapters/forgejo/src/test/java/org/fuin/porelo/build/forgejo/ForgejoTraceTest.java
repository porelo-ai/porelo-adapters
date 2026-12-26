package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The trace of a caller goes on through the served Forgejo adapter to its request at Forgejo. */
class ForgejoTraceTest {

    private static final String TOKEN = "planted-token-0123456789";

    private static final String TRACE = "0af7651916cd43dd8448eb211c80319c";

    private static final String CALLER = "b7ad6b7169203331";

    @TempDir Path directory;

    /** Harm: a slow or refused request at Forgejo cannot be found from the call that made it. */
    @Test
    void theRequestOfACallStandsUnderItInTheCallersTraceWithoutTheTokenOrForgejosWords()
            throws IOException {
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

        final List<TelemetryInMemory.FinishedSpan> spans = telemetry.spans();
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

    private static void ask(final Path socket, final String body) throws IOException {
        final String request =
                "POST /Review/Account HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                        + "Content-Type: application/json\r\nAccept: application/json\r\n"
                        + ("traceparent: 00-" + TRACE + "-" + CALLER + "-01\r\n")
                        + ("Content-Length: " + body.length() + "\r\n\r\n" + body);
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(socket));
            final ByteBuffer bytes = ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            final byte[] answer = Channels.newInputStream(channel).readAllBytes();
            assertThat(new String(answer, StandardCharsets.UTF_8))
                    .as("the adapter's answer")
                    .startsWith("HTTP/1.1 ");
        }
    }
}
