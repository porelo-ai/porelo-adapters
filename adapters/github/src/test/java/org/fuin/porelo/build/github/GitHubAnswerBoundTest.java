package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.build.http.Transport;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The clients as the adapter ships them refuse a successful answer over the adapter's bound before
 * parsing it: a loopback server answers every request with 200 and more whitespace than the bound,
 * then a JSON value a client built without the bound would read.
 */
class GitHubAnswerBoundTest {

    private static final String TOKEN = "lent-token-0123456789";

    private static final String EXCEEDS = "exceeds " + Transport.MOST_ANSWER_BYTES + " bytes";

    private final AtomicLong sent = new AtomicLong();

    private @Nullable HttpServer server;

    private String root = "";

    @BeforeEach
    void startServer() throws Exception {
        final HttpServer started =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        started.createContext(
                "/",
                exchange -> {
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, 0);
                    final byte[] blanks = new byte[1024 * 1024];
                    Arrays.fill(blanks, (byte) ' ');
                    try (OutputStream body = exchange.getResponseBody()) {
                        for (int each = 0;
                                each <= Transport.MOST_ANSWER_BYTES / blanks.length;
                                each++) {
                            // Counted before the write: the client sees a byte past the bound only
                            // once this
                            // write has begun, and whether it completes depends on the socket's
                            // buffers.
                            sent.addAndGet(blanks.length);
                            body.write(blanks);
                        }
                        body.write("{}".getBytes(StandardCharsets.US_ASCII));
                    } catch (java.io.IOException closedByTheClient) {
                        // The client stops reading at its bound and closes the connection.
                    }
                });
        started.start();
        server = started;
        root = "http://127.0.0.1:" + started.getAddress().getPort() + "/";
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private final NetworkClients clients =
            new NetworkClients(LimitFactors.DEFAULT, HttpObserver.NONE);

    @Test
    void theApiClientRefusesAnAnswerOverTheBound() {
        assertThatThrownBy(() -> clients.forApi(root + "api/v3").user(TOKEN))
                .as("a successful answer over 32 MiB is refused, not parsed")
                .hasMessageContaining(EXCEEDS)
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void theWebClientRefusesAnAnswerOverTheBound() {
        assertThatThrownBy(() -> clients.forWeb(root).user(TOKEN))
                .as("a successful answer over 32 MiB is refused, not parsed")
                .hasMessageContaining(EXCEEDS);
    }

    @Test
    void theGraphQlClientRefusesAnAnswerOverTheBound() {
        assertThatThrownBy(() -> clients.threadsForWeb(root).mergeCommit(TOKEN, "acme", "app", 1))
                .as("a GraphQL answer over 32 MiB is refused, not parsed")
                .hasMessageContaining(EXCEEDS);
        assertThat(sent.get())
                .as(
                        "the server began writing past the bound, so the bound is what stopped the read")
                .isGreaterThan(Transport.MOST_ANSWER_BYTES);
    }
}
