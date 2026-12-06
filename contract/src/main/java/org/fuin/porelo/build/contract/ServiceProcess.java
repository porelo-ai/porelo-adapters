package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.jspecify.annotations.Nullable;

/** Keeps raw replies observable while starting the same installed executable as Porelo. */
final class ServiceProcess {

    private ServiceProcess() {}

    /** What a test does with the adapter's socket while it serves. */
    interface Session {

        /**
         * Asks the serving adapter.
         *
         * @param client Connected to its socket.
         * @throws Exception When a question or its comparison fails.
         */
        void ask(VarlinkClient client) throws Exception;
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
                            final AdapterDescription described = described(client, forge);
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
     * @param client Connected to its socket.
     * @param forge The adapter's name.
     * @return The describe, checked against the contracts Porelo speaks.
     * @throws Exception When it cannot be asked.
     */
    static AdapterDescription described(final VarlinkClient client, final String forge)
            throws Exception {
        final AdapterDescription described =
                AdapterDescription.parse(client.call(AdapterProtocol.DESCRIBE, Map.of()), forge)
                        .checked(ForgeContracts.KNOWN);
        assertThat(described.adapter()).as("the describe names the adapter").isEqualTo(forge);
        return described;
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
            try (VarlinkClient client = new VarlinkClient(socket)) {
                session.ask(client);
            }
        } finally {
            stopping.set(true);
            stop(process);
            ServiceExpectation.secretFree(
                    output.get(machineMillis(), TimeUnit.MILLISECONDS), token);
            said = errors.get(machineMillis(), TimeUnit.MILLISECONDS);
            ServiceExpectation.secretFree(said, token);
        }
        // Returned after the finally, never in it: a return there would swallow a failed check.
        return said;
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
