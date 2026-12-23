package org.fuin.porelo.build.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.adapter.AdapterTelemetry;

/** How the main of a forge adapter records what it does, the same for each of them. */
public final class AdapterRecording {

    private static final String VERSION = "/porelo-adapters-version.properties";

    private AdapterRecording() {}

    /**
     * Returns what opens an adapter's telemetry from the settings in its environment, once it
     * serves, and ends it.
     *
     * @param service The name its spans, measures and log lines carry.
     * @return The telemetry of its main.
     */
    public static AdapterTelemetry<Telemetry> of(final String service) {
        return new AdapterTelemetry<>(
                Telemetry.off(),
                () -> Telemetry.service(service, version(), System.getenv()),
                // Only the account's own programs reach the socket, never a task, so the trace a
                // call names is taken as it is.
                (telemetry, routes) -> telemetry.served(routes, true),
                Telemetry::close);
    }

    /** {@return the version the adapters were built as} */
    static String version() {
        try (InputStream in = AdapterRecording.class.getResourceAsStream(VERSION)) {
            if (in == null) {
                throw new IllegalStateException("The adapter was built without " + VERSION);
            }
            final Properties read = new Properties();
            read.load(in);
            return read.getProperty("version");
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
