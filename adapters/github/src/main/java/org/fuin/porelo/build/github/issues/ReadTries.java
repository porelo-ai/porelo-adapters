package org.fuin.porelo.build.github.issues;

import org.fuin.porelo.build.http.ReadsAgain;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;

/** How GitHub's clients send a read again, each failed try logged and counted on its call. */
public final class ReadTries {

    private ReadTries() {}

    /**
     * Returns what GitHub's clients are made with.
     *
     * @param limits The factors, whose {@code retries} scales the waits.
     * @param telemetry What the adapter records with.
     * @return The retry.
     */
    public static Retry of(final LimitFactors limits, final Telemetry telemetry) {
        return ReadsAgain.of(limits, telemetry, "GitHub", ReadTries::kind, CallMeter::failedTry);
    }

    private static String kind(final Exception failure) {
        return failure instanceof GitHubException e
                ? e.kind() + ", status " + e.status()
                : failure.getClass().getName();
    }
}
