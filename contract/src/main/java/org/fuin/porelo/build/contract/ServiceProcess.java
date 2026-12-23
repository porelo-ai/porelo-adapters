package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpClient.Header;
import org.fuin.porelo.contracts.http.HttpClient.PlainAnswer;
import org.fuin.porelo.contracts.http.HttpClient.PlainEvent;
import org.fuin.porelo.contracts.http.HttpClient.PlainRequest;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/** Keeps raw replies observable while starting the same installed executable as Porelo. */
final class ServiceProcess {

    /** The most bytes of one answer, as Porelo bounds a message of an adapter. */
    private static final int LARGEST_ANSWER = 4 * 1024 * 1024;

    private ServiceProcess() {}

    /** What a test does with the adapter's socket while it serves. */
    interface Session {

        /**
         * Asks the serving adapter.
         *
         * @param client Calls its socket.
         * @throws Exception When a question or its comparison fails.
         */
        void ask(HttpClient client) throws Exception;
    }

    static void run(
            final Path executable,
            final String forge,
            final Path scratch,
            final ServiceCase test,
            final FakedInstance instance)
            throws Exception {
        final String errors =
                serve(
                        executable,
                        scratch,
                        instance.token(),
                        client -> {
                            final AdapterDescription described =
                                    described(client, forge, instance.token());
                            assertThat(described.service(test.service()))
                                    .as(
                                            "the installed executable serves this forge's %s"
                                                    + " service",
                                            test.service())
                                    .isPresent();
                            test.expected().compare(test, client, instance);
                        });
        if (test.writes() != null) {
            assertThat(
                            errors.lines()
                                    .filter(line -> line.startsWith(FakedCase.WRITE_LINE))
                                    .map(line -> line.substring(FakedCase.WRITE_LINE.length()))
                                    .toList())
                    .as("%s: the writes the forge client received", test.name())
                    .isEqualTo(test.writes());
        }
    }

    /**
     * Reads the adapter's describe over its socket, as Porelo does before any call.
     *
     * @param client Calls its socket.
     * @param forge The adapter's name.
     * @param token The token no answer may carry.
     * @return The describe, checked against the contracts Porelo speaks.
     * @throws Exception When it cannot be asked.
     */
    static AdapterDescription described(
            final HttpClient client, final String forge, final String token) throws Exception {
        final AdapterDescription described =
                AdapterDescription.parse(
                                ServiceExpectation.answered(
                                        "describe",
                                        ask(client, "/Adapter/Describe", Map.of(), token),
                                        token),
                                forge)
                        .checked(HeldContracts.ALL);
        assertThat(described.adapter()).as("the describe names the adapter").isEqualTo(forge);
        return described;
    }

    /**
     * Sends one call as it stands and reads its answer, whatever its status.
     *
     * @param client Calls the adapter's socket.
     * @param route The call's route.
     * @param parameters Its parameters.
     * @param token The token no answer may carry.
     * @return The answer, free of the token.
     * @throws CallFailedException When no whole answer came.
     */
    static PlainAnswer ask(
            final HttpClient client,
            final String route,
            final Map<String, Object> parameters,
            final String token)
            throws CallFailedException {
        final PlainRequest request =
                new PlainRequest(
                        "POST",
                        route,
                        List.of(new Header("Content-Type", "application/json")),
                        Json.write(parameters).getBytes(StandardCharsets.UTF_8));
        final List<PlainEvent> events = new ArrayList<>();
        final PlainAnswer answer;
        try {
            answer =
                    client.plainStream(
                            request,
                            new Limits(null, callLimit(), null, LARGEST_ANSWER),
                            events::add);
        } catch (CallFailedException ex) {
            final StringWriter printed = new StringWriter();
            ex.printStackTrace(new PrintWriter(printed, true));
            ServiceExpectation.secretFree(printed.toString(), token);
            throw ex;
        }
        return tokenFree(route, answer, events, token);
    }

    /**
     * Holds everything that came free of the token before anything of it is parsed or printed, and
     * returns the answer. No case asks for a stream, so one that came is a failure.
     */
    static PlainAnswer tokenFree(
            final String route,
            final @Nullable PlainAnswer answer,
            final List<PlainEvent> events,
            final String token) {
        for (final PlainEvent event : events) {
            ServiceExpectation.secretFree(event.name(), token);
            ServiceExpectation.secretFree(event.data(), token);
        }
        if (answer == null) {
            throw new AssertionError(
                    route
                            + " answers a stream nobody asked for, with the events "
                            + events.stream().map(PlainEvent::name).toList());
        }
        for (final Header header : answer.headers()) {
            ServiceExpectation.secretFree(header.name(), token);
            ServiceExpectation.secretFree(header.value(), token);
        }
        ServiceExpectation.secretFree(new String(answer.body(), StandardCharsets.UTF_8), token);
        return answer;
    }

    /**
     * Starts the executable as Porelo does, hands its socket to the session and stops it, holding
     * its output free of the token.
     */
    static String serve(
            final Path executable, final Path scratch, final String token, final Session session)
            throws Exception {
        final Path socket = scratch.resolve("s").toAbsolutePath();
        final ProcessBuilder builder =
                new ProcessBuilder(executable.toString(), "serve", socket.toString());
        builder.environment()
                .put("XDG_CONFIG_HOME", scratch.resolve("config").toAbsolutePath().toString());
        // An adapter that keeps a cache would else read and fill the one of whoever runs the tests.
        builder.environment()
                .put("XDG_CACHE_HOME", scratch.resolve("cache").toAbsolutePath().toString());
        // A faked executable checks every call against the case's token; a real one ignores it.
        builder.environment().put(FakedCase.TOKEN_VARIABLE, token);
        final Process process = builder.start();
        final AtomicBoolean stopping = new AtomicBoolean();
        final CompletableFuture<String> ready = new CompletableFuture<>();
        final FutureTask<String> output =
                new FutureTask<>(() -> output(process.getInputStream(), ready, stopping));
        final FutureTask<String> errors =
                new FutureTask<>(() -> output(process.getErrorStream(), null, stopping));
        Thread.ofVirtual().start(output);
        Thread.ofVirtual().start(errors);
        final String said;
        try {
            assertThat(ready.get(machineMillis(), TimeUnit.MILLISECONDS))
                    .as("the adapter announces its listening socket")
                    .isEqualTo("ready " + socket);
            try (HttpClient client =
                    HttpClient.of(new HttpClient.Settings(socket, callLimit(), null))) {
                session.ask(client);
            }
        } finally {
            stopping.set(true);
            stop(process);
            ServiceExpectation.secretFree(
                    output.get(machineMillis(), TimeUnit.MILLISECONDS), token);
            said = errors.get(machineMillis(), TimeUnit.MILLISECONDS);
            ServiceExpectation.secretFree(said, token);
            filesFree(scratch, token);
        }
        // Returned after the finally, never in it: a return there would swallow a failed check.
        return said;
    }

    /**
     * Holds what the adapter left on disk, its cache among it, free of the token.
     *
     * @param scratch The folder it was given for all of its files.
     * @param token The token.
     * @throws IOException When a file cannot be read, which proves nothing.
     */
    static void filesFree(final Path scratch, final String token) throws IOException {
        try (Stream<Path> paths = Files.walk(scratch)) {
            for (final Path path : paths.toList()) {
                // Neither the name nor the content is printed: either may be the token's.
                assertThat(scratch.relativize(path).toString().contains(token))
                        .as("the lent token never names a file")
                        .isFalse();
                if (Files.isRegularFile(path)) {
                    assertThat(
                                    new String(
                                                    Files.readAllBytes(path),
                                                    StandardCharsets.ISO_8859_1)
                                            .contains(token))
                            .as("the lent token never lies in a file")
                            .isFalse();
                }
            }
        }
    }

    /**
     * Stops a serving adapter and waits for its end, leaving its output to be read to the end.
     *
     * @param process The adapter.
     * @throws InterruptedException When the wait is interrupted.
     */
    static void stop(final Process process) throws InterruptedException {
        // Through its handle: Process.destroy also closes the pipes and drops what no reader took.
        process.toHandle().destroy();
        if (!process.waitFor(machineMillis(), TimeUnit.MILLISECONDS)) {
            process.toHandle().destroyForcibly();
            process.waitFor();
        }
    }

    private static Duration callLimit() {
        return LimitFactors.DEFAULT.services(LimitFactors.CALL);
    }

    private static long machineMillis() {
        return LimitFactors.DEFAULT.machines(Duration.ofSeconds(30)).toMillis();
    }

    private static String output(
            final InputStream stream,
            final @Nullable CompletableFuture<String> ready,
            final AtomicBoolean stopping)
            throws IOException {
        final StringBuilder text = new StringBuilder();
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            if (ready != null) {
                final String first = reader.readLine();
                ready.complete(first == null ? "" : first);
                text.append(first == null ? "" : first);
            }
            String line;
            while ((line = reader.readLine()) != null) {
                text.append('\n').append(line);
            }
            return text.toString();
        } catch (IOException ex) {
            if (stopping.get()) {
                return text.toString();
            }
            if (ready != null) {
                ready.completeExceptionally(ex);
            }
            throw ex;
        }
    }
}
