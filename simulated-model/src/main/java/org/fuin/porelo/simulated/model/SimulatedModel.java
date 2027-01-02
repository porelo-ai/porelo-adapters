package org.fuin.porelo.simulated.model;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLContext;

/** The https server on 127.0.0.1 in front of the {@link Model}. */
final class SimulatedModel implements AutoCloseable {

    private final HttpsServer server;
    private final ExecutorService threads;
    private final String address;

    private SimulatedModel(final HttpsServer server, final Model model) {
        this.server = server;
        this.threads = Executors.newVirtualThreadPerTaskExecutor();
        this.address = "https://127.0.0.1:" + server.getAddress().getPort();
        server.setExecutor(threads);
        server.createContext("/", exchange -> answer(exchange, model));
        server.start();
    }

    /** Starts answering; the address is in the results folder once this returns. */
    static SimulatedModel start(
            final List<Path> answerFiles,
            final Path certificate,
            final Path key,
            final Path resultsFolder,
            final int port)
            throws UnusableInput {
        final Answers answers = AnswerFiles.read(answerFiles);
        final SSLContext tls = PemFiles.read(certificate, key);
        final HttpsServer server;
        try {
            server =
                    HttpsServer.create(
                            new InetSocketAddress(
                                    InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port),
                            0);
        } catch (final IOException refused) {
            throw new UnusableInput(
                    "port " + port + " on 127.0.0.1 cannot be used: " + refused.getMessage());
        }
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        final Results results;
        try {
            results = Results.in(resultsFolder);
        } catch (final UnusableInput refused) {
            server.stop(0);
            throw refused;
        }
        final SimulatedModel started = new SimulatedModel(server, new Model(answers, results));
        try {
            results.address(started.address);
        } catch (final IOException refused) {
            started.close();
            throw new UnusableInput(resultsFolder + ": the address cannot be written");
        }
        return started;
    }

    String address() {
        return address;
    }

    @Override
    public void close() {
        server.stop(0);
        threads.close();
    }

    private static void answer(final HttpExchange exchange, final Model model) throws IOException {
        try (exchange) {
            final String body =
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Wire.Reply reply;
            try {
                reply =
                        model.answer(
                                new Request(
                                        exchange.getRequestMethod(),
                                        exchange.getRequestURI().getPath(),
                                        exchange.getRequestHeaders().getFirst("x-api-key"),
                                        body));
            } catch (final RuntimeException failed) {
                // Only the kind: its message could quote the request.
                final String told =
                        "The simulated model failed: " + failed.getClass().getSimpleName();
                System.err.println(told);
                reply = Wire.error(400, "invalid_request_error", told);
            }
            send(exchange, reply);
        }
    }

    private static void send(final HttpExchange exchange, final Wire.Reply reply)
            throws IOException {
        final byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", reply.type());
        // A connection the server drops while it is idle can fail the request a client sends on it.
        exchange.getResponseHeaders().set("Connection", "close");
        if (exchange.getRequestMethod().equals("HEAD") || bytes.length == 0) {
            exchange.sendResponseHeaders(reply.status(), -1);
            return;
        }
        exchange.sendResponseHeaders(reply.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
