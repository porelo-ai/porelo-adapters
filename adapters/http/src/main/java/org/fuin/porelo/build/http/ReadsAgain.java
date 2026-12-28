package org.fuin.porelo.build.http;

import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.telemetry.Log;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;

/**
 * How often a forge client sends a read again that got no answer or a server error, and the log
 * line of each failed try that is followed by another.
 *
 * <p>The line Porelo keeps has the forge's words; the one that is exported has the failure's kind
 * and status only.
 */
public final class ReadsAgain {

    private static final String LOGGER = "forge reads";

    /** The most tries of one read, the first included. */
    static final int MOST_TRIES = 4;

    /** The wait after the first try, doubled after each, before the factor {@code retries}. */
    static final Duration FIRST_WAIT = Duration.ofSeconds(1);

    /** The longest wait between two tries, before the factor {@code retries}. */
    static final Duration LONGEST_WAIT = Duration.ofSeconds(60);

    private static final Pattern BREAKS = Pattern.compile("[\\p{Cntrl}\\u2028\\u2029]+");

    private ReadsAgain() {}

    /**
     * Returns what a forge's client is made with.
     *
     * @param limits The factors, whose {@code retries} scales the waits.
     * @param telemetry What the adapter records with.
     * @param forge The forge's name.
     * @param kind Names a failure by its kind and status, without a word of the forge's.
     * @param also Told of each failed try after its line is written.
     * @return The retry.
     */
    public static Retry of(
            final LimitFactors limits,
            final Telemetry telemetry,
            final String forge,
            final Function<Exception, String> kind,
            final Consumer<Retry.FailedTry> also) {
        final Log log = telemetry.logger(LOGGER);
        return new Retry(MOST_TRIES, limits.retryPause(FIRST_WAIT), limits.retryPause(LONGEST_WAIT))
                .telling(
                        failed -> {
                            final String what =
                                    "try "
                                            + failed.attempt()
                                            + " of a read of "
                                            + forge
                                            + " failed ("
                                            + kind.apply(failed.failure())
                                            + ")";
                            final String next =
                                    ", asked again in " + failed.delay().toMillis() + " ms";
                            final String said =
                                    BREAKS.matcher(String.valueOf(failed.failure().getMessage()))
                                            .replaceAll(" ");
                            log.line(what + ": " + said + next, what + next);
                            also.accept(failed);
                        });
    }
}
