package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** A refusal that repeats a deploy key, from the forge's answer over HTTP to the adapter's log. */
class GitHubDeployKeyWordsTest {

    private static final String TOKEN = "lent-token-0123456789";

    private static final String BLOB = "AAAAC3NzaC1lZDI1NTE5AAAAIFixtureFixtureFixture1234";

    private static final String KEY = "ssh-ed25519 " + BLOB + " host";

    @Test
    void neitherTheAnswerNorTheRecordHoldsTheKeyOrTheToken() throws IOException {
        // Harm: a person's key and the lent token in an answer or a log.
        final ByteArrayOutputStream printed = new ByteArrayOutputStream();
        final TelemetryInMemory telemetry =
                TelemetryInMemory.service(
                        "test",
                        "1",
                        Map.of(),
                        new PrintStream(printed, true, StandardCharsets.UTF_8));
        final HttpServer forge =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        forge.createContext(
                "/",
                exchange -> {
                    exchange.getRequestBody().readAllBytes();
                    final boolean adds = exchange.getRequestMethod().equals("POST");
                    final byte[] body =
                            (adds ? "{\"message\":\"in use: " + KEY + " by " + TOKEN + "\"}" : "[]")
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(adds ? 422 : 200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        forge.start();
        final Throwable refused;
        try {
            final String web = "http://127.0.0.1:" + forge.getAddress().getPort() + "/";
            final GitHubReader reader =
                    new GitHubReader(
                            limits ->
                                    new LoopbackClients(
                                            GitHubClients.overNetwork(limits, HttpObserver.NONE),
                                            web),
                            Clock.systemUTC(),
                            LimitFactors.DEFAULT,
                            telemetry);
            refused =
                    catchThrowable(
                            () ->
                                    reader.addDeployKey(
                                            new ForgeAccess("https://ghe.example/", TOKEN),
                                            "https://ghe.example/acme/app",
                                            "host",
                                            KEY,
                                            true));
        } finally {
            forge.stop(0);
        }

        final String record = printed.toString(StandardCharsets.UTF_8);
        assertThat(refused.getMessage())
                .as("the answer")
                .contains("HTTP 422", "in use")
                .doesNotContain(BLOB, TOKEN);
        assertThat(record)
                .as("the record Porelo keeps")
                .contains("AddDeployKey failed", "in use")
                .doesNotContain(BLOB, TOKEN);
        assertThat(telemetry.lines().toString()).as("what is exported").doesNotContain("in use");
    }
}
