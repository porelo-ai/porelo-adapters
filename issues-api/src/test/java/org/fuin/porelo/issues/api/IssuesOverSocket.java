package org.fuin.porelo.issues.api;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.contracts.adapter.issues.Operation;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpClient.Header;
import org.fuin.porelo.contracts.http.HttpClient.PlainAnswer;
import org.fuin.porelo.contracts.http.HttpClient.PlainEvent;
import org.fuin.porelo.contracts.http.HttpClient.PlainRequest;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/** Serves the issues service as an adapter does, and asks it for the bytes it sends. */
final class IssuesOverSocket {

    private static final Limits LIMITS = Limits.within(Duration.ofSeconds(20));

    private IssuesOverSocket() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** What came back for a call, as it was sent: one answer, or the events of a stream. */
    record Sent(@Nullable PlainAnswer answer, List<PlainEvent> events) {

        /** The one answer, of a call that got no stream. */
        PlainAnswer once() {
            if (answer == null) {
                throw new AssertionError("A stream came where one answer was asked: " + events);
            }
            return answer;
        }

        /** The document of the one answer. */
        Map<String, Object> document() {
            return IssuesOverSocket.document(new String(once().body(), StandardCharsets.UTF_8));
        }

        /** Everything that came, headers included, as one text. */
        String text() {
            final StringBuilder text = new StringBuilder();
            if (answer != null) {
                text.append(answer.status());
                for (final Header each : answer.headers()) {
                    text.append('\n').append(each.name()).append(": ").append(each.value());
                }
                text.append('\n').append(new String(answer.body(), StandardCharsets.UTF_8));
            }
            for (final PlainEvent each : events) {
                text.append('\n').append(each.name()).append(": ").append(each.data());
            }
            return text.toString();
        }
    }

    /** The describe of an adapter that serves the functions given of the issues service alone. */
    static AdapterDescription description(final String... functions) {
        return AdapterDescription.of(
                "tracker",
                List.of(),
                AdapterDescription.Service.of(
                        IssuesContract.CONTRACT, List.of("token"), functions));
    }

    /** Serves the service at a socket from now on, through the server every adapter has. */
    static BuildServer served(
            final Path socket, final IssuesService service, final String... functions) {
        final BuildServer server =
                new BuildServer(new Described(description(functions)), socket, List.of(service));
        Thread.ofPlatform().daemon().start(server::serve);
        return server;
    }

    /** A client that connects at its first call. */
    static HttpClient client(final Path socket) {
        return client(socket, new AtomicInteger());
    }

    /** A client that counts the connections it opens. */
    static HttpClient client(final Path socket, final AtomicInteger connections) {
        return HttpClient.of(
                new HttpClient.Settings(
                        socket, Duration.ofSeconds(5), channel -> connections.incrementAndGet()));
    }

    /** The parameters every call has. */
    static Map<String, Object> parameters(final Access access, final String board) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("access", IssuesWire.access(access).toDocument());
        parameters.put("board", board);
        return parameters;
    }

    /** Asks for one answer. */
    static Sent asked(
            final HttpClient client,
            final Operation operation,
            final Map<String, Object> parameters)
            throws CallFailedException {
        return new Sent(
                client.plain(request(operation, parameters, "application/json"), LIMITS),
                List.of());
    }

    /** Asks for a stream and takes every event of it. */
    static Sent streamed(
            final HttpClient client,
            final Operation operation,
            final Map<String, Object> parameters)
            throws CallFailedException {
        final List<PlainEvent> events = new ArrayList<>();
        final @Nullable PlainAnswer answer =
                client.plainStream(
                        request(operation, parameters, "text/event-stream"), LIMITS, events::add);
        return new Sent(answer, events);
    }

    /** Reads a JSON object. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> document(final String json) {
        return (Map<String, Object>) Json.parseExact(json);
    }

    private static PlainRequest request(
            final Operation operation, final Map<String, Object> parameters, final String accept) {
        return new PlainRequest(
                "POST",
                operation.path(),
                List.of(
                        new Header("Content-Type", "application/json"),
                        new Header("Accept", accept)),
                Json.write(parameters).getBytes(StandardCharsets.UTF_8));
    }

    /** An adapter with a describe and no service of Porelo's own. */
    private record Described(AdapterDescription describe) implements BuildReader {

        @Override
        public String head(final Target target, final String branch) {
            throw new UnsupportedOperationException("no build service is described");
        }

        @Override
        public Build build(final Target target, final String commit, final Build.Logs logs) {
            throw new UnsupportedOperationException("no build service is described");
        }
    }
}
