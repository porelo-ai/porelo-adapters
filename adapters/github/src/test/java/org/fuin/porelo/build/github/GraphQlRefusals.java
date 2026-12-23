package org.fuin.porelo.build.github;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The failure GitHub's GraphQL client throws for a query GitHub refuses with 200 and errors of its
 * own, made by that client from a loopback server's answer, so a fake can throw what the real
 * client would.
 */
final class GraphQlRefusals {

    private GraphQlRefusals() {}

    /**
     * The client's failure for an answer of 200 with one error per type, in the order given.
     *
     * @param token The token the query is sent with.
     * @param types The errors' types, such as {@code FORBIDDEN}.
     * @return The failure.
     */
    static GitHubException of(final String token, final String... types) {
        final String errors =
                Arrays.stream(types)
                        .map(
                                type ->
                                        "{\"type\":\""
                                                + type
                                                + "\",\"path\":[\"repository\"],"
                                                + "\"message\":\"Refused by the fixture\"}")
                        .collect(Collectors.joining(","));
        final byte[] answer =
                ("{\"data\":{\"repository\":null},\"errors\":[" + errors + "]}")
                        .getBytes(StandardCharsets.UTF_8);
        final HttpServer server;
        try {
            server =
                    HttpServer.create(
                            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        server.createContext(
                "/",
                exchange -> {
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, answer.length);
                    try (OutputStream body = exchange.getResponseBody()) {
                        body.write(answer);
                    }
                });
        server.start();
        try {
            new NetworkClients(LimitFactors.DEFAULT, HttpObserver.NONE)
                    .threadsForWeb("http://127.0.0.1:" + server.getAddress().getPort() + "/")
                    .reviewThreads(token, "fixture-org", "fixture-repo", 11, null);
        } catch (GitHubException refused) {
            return refused;
        } finally {
            server.stop(0);
        }
        throw new IllegalStateException("the client took an answer of errors alone");
    }
}
