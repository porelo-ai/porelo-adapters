package org.fuin.porelo.agent.wire;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.fuin.porelo.agent.api.UsageDeclaration;
import org.fuin.porelo.agent.api.UsageRewrite;
import org.jspecify.annotations.Nullable;

/**
 * Reads the usage a provider's answer shows, in Porelo's own format, for the four wire formats
 * agent adapters speak: Chat Completions, Responses, Messages and generateContent. An agent adapter
 * serves Porelo's ReadUsage with {@link #read} and fills its definition's usage section from {@link
 * #declaration}.
 *
 * <p>An answer that says the provider's usage limit is reached answers {@code limitReached} true,
 * with {@code limitResets} when the answer names the reset; that is read from the status, the
 * declared headers and the error object's structured fields, never from message text.
 */
public final class UsageReaders {

    /** Anthropic's header that says whether the unified usage limit rejected the request. */
    static final String UNIFIED_STATUS = "anthropic-ratelimit-unified-status";

    /** Anthropic's header that names when the unified usage limit resets, in epoch seconds. */
    static final String UNIFIED_RESET = "anthropic-ratelimit-unified-reset";

    private static final List<String> PATHS =
            List.of(
                    "/chat/completions",
                    "/responses",
                    "/v1/messages",
                    ":generateContent",
                    ":streamGenerateContent");

    private UsageReaders() {}

    /**
     * Reads one answer.
     *
     * @param target The request's path and query.
     * @param request The request body as sent upstream, after any rewrite.
     * @param stream Whether the answer came as server-sent events.
     * @param events Each event block as received, with its {@code event:} and {@code data:} lines,
     *     or for an answer that is not streamed one element with the whole body.
     * @param status The answer's HTTP status as the provider sent it.
     * @param headers The response headers {@link #declaration} names, by lower-case name.
     * @return What it shows, or {@code null} for a target that is no generation.
     */
    public static @Nullable AnswerUsage read(
            final String target,
            final String request,
            final boolean stream,
            final List<String> events,
            final int status,
            final Map<String, String> headers) {
        return read(target, request, stream, events, status, headers, Clock.systemUTC());
    }

    /**
     * Reads one answer, counting a reset the answer gives as a delay from the clock's time: for an
     * adapter's test, which fixes the clock.
     *
     * @param target The request's path and query.
     * @param request The request body as sent upstream, after any rewrite.
     * @param stream Whether the answer came as server-sent events.
     * @param events Each event block as received, or the whole body as one element.
     * @param status The answer's HTTP status as the provider sent it.
     * @param headers The response headers {@link #declaration} names, by lower-case name.
     * @param clock The time of the reading.
     * @return What it shows, or {@code null} for a target that is no generation.
     */
    public static @Nullable AnswerUsage read(
            final String target,
            final String request,
            final boolean stream,
            final List<String> events,
            final int status,
            final Map<String, String> headers,
            final Clock clock) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(headers, "headers");
        Objects.requireNonNull(clock, "clock");
        return WireReading.read(target, request, stream, events, status, headers, clock);
    }

    /**
     * Returns which requests Porelo observes, which it rewrites to ask for a count, and which
     * response headers it hands to {@link #read}.
     *
     * @return The declaration for an agent definition's usage section.
     */
    public static UsageDeclaration declaration() {
        return new UsageDeclaration(
                PATHS,
                List.of(
                        new UsageRewrite(
                                "/chat/completions",
                                true,
                                Map.of("stream_options.include_usage", true))),
                List.of(UNIFIED_STATUS, UNIFIED_RESET));
    }

    static @Nullable String format(final String target) {
        final String path = target.split("\\?", 2)[0];
        if (path.endsWith("/chat/completions")) return "chat_completions";
        if (path.endsWith("/responses")) return "responses";
        if (path.endsWith("/v1/messages")) return "messages";
        if (path.endsWith(":generateContent") || path.endsWith(":streamGenerateContent"))
            return "gemini";
        return null;
    }

    static List<String> reported(final String format) {
        return switch (format) {
            case "messages" -> List.of("input", "cacheRead", "cacheWrite", "output");
            default -> List.of("input", "cacheRead", "output", "reasoning");
        };
    }
}
