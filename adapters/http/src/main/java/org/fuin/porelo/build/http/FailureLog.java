package org.fuin.porelo.build.http;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.telemetry.Log;
import org.fuin.porelo.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

/**
 * Writes what stood behind a call's failure to the adapter's log, once for each call: the contract
 * answers most failures by a name alone, and this is the one place that has the forge's words.
 *
 * <p>What is exported names the method and the classes only; the forge's words stay in the log
 * Porelo keeps.
 */
public final class FailureLog {

    private static final String LOGGER = "forge calls";

    /** A class name at the start of a failure's text: a cleaned copy names its original there. */
    private static final Pattern CLASS_NAME =
            Pattern.compile("^((?:[\\p{Alpha}_$][\\w$]*\\.)+[\\p{Alpha}_$][\\w$]*)(?::|$)");

    private static final Pattern BREAKS = Pattern.compile("[\\p{Cntrl}\\u2028\\u2029]+");

    private final Log log;

    /**
     * Constructor.
     *
     * @param telemetry What the adapter records with.
     */
    public FailureLog(final Telemetry telemetry) {
        this.log = telemetry.logger(LOGGER);
    }

    /**
     * Runs a call. A failure with a cause is written and thrown on as it is; one without a cause is
     * the adapter's own refusal, and nothing is written of it.
     *
     * @param method The contract's method.
     * @param token The token lent for the call, or null when none was.
     * @param call The call.
     * @param <T> What it answers.
     * @return Its answer.
     */
    public <T> T answering(
            final String method, final @Nullable String token, final Supplier<T> call) {
        try {
            return call.get();
        } catch (final RuntimeException e) {
            write(method, token, e);
            throw e;
        }
    }

    private void write(final String method, final @Nullable String token, final Throwable failure) {
        final List<Throwable> causes = causes(failure);
        if (causes.isEmpty()) {
            return;
        }
        final StringBuilder printed =
                new StringBuilder(method + " failed: " + oneLine(failure.getMessage()));
        final StringBuilder exported = new StringBuilder(method + " failed");
        for (final Throwable cause : causes) {
            printed.append("\ncaused by ").append(className(cause));
            if (cause.getMessage() != null) {
                printed.append(": ").append(oneLine(cause.getMessage()));
            }
            exported.append(", caused by ").append(className(cause));
        }
        final boolean holdsToken =
                token != null && !token.isBlank() && printed.indexOf(token.strip()) >= 0;
        log.line(
                holdsToken
                        ? method + " failed; what stood behind it is withheld, it held the token"
                        : printed.toString(),
                exported.toString());
    }

    private static List<Throwable> causes(final Throwable failure) {
        final Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(failure);
        final List<Throwable> causes = new ArrayList<>();
        for (Throwable cause = failure.getCause();
                cause != null && seen.add(cause);
                cause = cause.getCause()) {
            causes.add(cause);
        }
        return causes;
    }

    private static String className(final Throwable cause) {
        final Matcher named = CLASS_NAME.matcher(String.valueOf(cause));
        return named.find() ? named.group(1) : cause.getClass().getName();
    }

    /** A word of the forge's that breaks the line could pass for a line of the adapter's. */
    private static String oneLine(final @Nullable String text) {
        return text == null ? "" : BREAKS.matcher(text).replaceAll(" ").strip();
    }
}
