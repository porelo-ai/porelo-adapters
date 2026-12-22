package org.fuin.porelo.agent.wire;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * Reads one provider answer's generation metadata in one of four wire formats. The caller frames
 * the answer and bounds its size; this class only reads what it is given and never throws.
 */
final class WireReading {
    static final int TOOL_LIMIT = 256;

    /** The latest reset that is written: ISO-8601 without a year sign. */
    private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59Z");

    private final String format;
    private final @Nullable String modelAsked;
    private final boolean stream;
    private final boolean count;
    private final Map<String, String> calls = new LinkedHashMap<>();
    private final Map<String, String> cost = new LinkedHashMap<>();
    private @Nullable String model;
    private @Nullable String finishReason;
    private @Nullable Long input;
    private @Nullable Long cacheRead;
    private @Nullable Long cacheWrite;
    private @Nullable Long output;
    private @Nullable Long reasoning;
    private @Nullable Long rawInput;
    private @Nullable Long rawOutput;
    private boolean failed;
    private boolean complete;
    private boolean error;
    private int geminiCalls;
    private final int status;
    private final Map<String, String> headers;
    private final Instant now;
    private @Nullable Map<?, ?> errorSeen;

    private WireReading(
            String format,
            String target,
            String request,
            boolean stream,
            int status,
            Map<String, String> headers,
            Instant now) {
        this.format = format;
        this.stream = stream;
        this.status = status;
        this.headers = headers;
        this.now = now;
        @Nullable Map<?, ?> asked = null;
        try {
            asked = object(Json.parseDecimals(request));
        } catch (RuntimeException | StackOverflowError ex) {
            // Request metadata is optional.
        }
        String requested = asked == null ? null : name(asked.get("model"));
        if (requested == null && format.equals("gemini")) {
            final String clean = target.split("\\?", 2)[0];
            final int models = clean.lastIndexOf("/models/");
            final int colon = clean.lastIndexOf(':');
            if (models >= 0 && colon > models) requested = name(clean.substring(models + 8, colon));
        }
        modelAsked = requested;
        // A streamed Chat Completions answer counts only when the request asked for its usage
        // chunk.
        count =
                !stream
                        || !format.equals("chat_completions")
                        || asked != null
                                && asked.get("stream_options") instanceof Map<?, ?> options
                                && Boolean.TRUE.equals(options.get("include_usage"));
    }

    /**
     * Reads an answer.
     *
     * @param target The request's path and query.
     * @param request The request body as sent upstream.
     * @param stream Whether the answer came as server-sent events.
     * @param events Each event block as received, or the whole body as one element.
     * @param status The answer's HTTP status.
     * @param headers The declared response headers, by lower-case name.
     * @param clock The clock a reset given as a delay counts from.
     * @return What it shows, or {@code null} for a target that is no generation.
     */
    static @Nullable AnswerUsage read(
            String target,
            String request,
            boolean stream,
            List<String> events,
            int status,
            Map<String, String> headers,
            Clock clock) {
        final String format = UsageReaders.format(target);
        if (format == null) return null;
        final WireReading reading =
                new WireReading(
                        format,
                        target,
                        request,
                        stream,
                        status,
                        headers,
                        clock.instant().truncatedTo(ChronoUnit.SECONDS));
        try {
            if (stream) {
                for (final String block : events) {
                    if (reading.failed) break;
                    reading.event(block);
                }
            } else {
                reading.complete = true;
                reading.read(object(Json.parseDecimals(String.join("", events))), "");
            }
        } catch (RuntimeException | StackOverflowError ex) {
            reading.failed = true;
        }
        return reading.finish(events);
    }

    private void event(String text) {
        final StringBuilder data = new StringBuilder();
        String event = "";
        for (final String line : text.split("\r\n|\r|\n")) {
            if (line.startsWith("data:")) {
                if (!data.isEmpty()) data.append('\n');
                data.append(line.substring(5).stripLeading());
            } else if (line.startsWith("event:")) event = line.substring(6).strip();
        }
        if (event.equals("error")) error = true;
        if (data.toString().equals("[DONE]")) {
            complete = true;
            return;
        }
        if (!data.isEmpty()) read(object(Json.parseDecimals(data.toString())), event);
    }

    private void read(Map<?, ?> root, String event) {
        final String type = root.get("type") instanceof String s ? s : event;
        if (type.equals("error") || type.equals("response.failed") || root.get("error") != null)
            error = true;
        if (errorSeen == null) errorSeen = failure(root);
        switch (format) {
            case "chat_completions" -> chat(root);
            case "responses" -> responses(root, type);
            case "messages" -> messages(root, type);
            case "gemini" -> gemini(root);
            default -> {}
        }
    }

    private void chat(Map<?, ?> root) {
        model = last(model, name(root.get("model")));
        final Map<?, ?> usage = object(root.get("usage"));
        rawInput = last(rawInput, number(usage.get("prompt_tokens")));
        cacheRead =
                last(
                        cacheRead,
                        number(object(usage.get("prompt_tokens_details")).get("cached_tokens")));
        input = uncached(rawInput, cacheRead);
        output = last(output, number(usage.get("completion_tokens")));
        reasoning =
                last(
                        reasoning,
                        number(
                                object(usage.get("completion_tokens_details"))
                                        .get("reasoning_tokens")));
        costs(usage);
        final List<?> choices = array(root.get("choices"));
        for (final Object each : choices) {
            final Map<?, ?> choice = object(each);
            finishReason = last(finishReason, name(choice.get("finish_reason")));
            final Map<?, ?> message = object(choice.get(stream ? "delta" : "message"));
            int at = 0;
            for (final Object call : array(message.get("tool_calls"))) {
                final Map<?, ?> tool = object(call);
                final String key =
                        "chat/"
                                + index(choice.get("index"))
                                + "/"
                                + (stream ? index(tool.get("index")) : at++);
                tool(key, object(tool.get("function")).get("name"), stream);
            }
        }
        // Some providers repeat the count in content chunks, so that alone does not end an answer.
        if (!usage.isEmpty() && (choices.isEmpty() || finishReason != null)) complete = true;
    }

    private void responses(Map<?, ?> root, String type) {
        final Map<?, ?> response = root.get("response") instanceof Map<?, ?> nested ? nested : root;
        model = last(model, name(response.get("model")));
        finishReason = last(finishReason, name(response.get("status")));
        final Map<?, ?> usage = object(response.get("usage"));
        rawInput = last(rawInput, number(usage.get("input_tokens")));
        cacheRead =
                last(
                        cacheRead,
                        number(object(usage.get("input_tokens_details")).get("cached_tokens")));
        input = uncached(rawInput, cacheRead);
        output = last(output, number(usage.get("output_tokens")));
        reasoning =
                last(
                        reasoning,
                        number(object(usage.get("output_tokens_details")).get("reasoning_tokens")));
        costs(usage);
        if (type.equals("response.completed") || type.equals("response.incomplete"))
            complete = true;
        if (type.equals("response.output_item.added") || type.equals("response.output_item.done")) {
            final Map<?, ?> item = object(root.get("item"));
            if ("function_call".equals(item.get("type")))
                tool("responses/" + index(root.get("output_index")), item.get("name"), false);
        }
        int at = 0;
        for (final Object each : array(response.get("output"))) {
            final Map<?, ?> item = object(each);
            if ("function_call".equals(item.get("type")))
                tool("responses/" + at, item.get("name"), false);
            at++;
        }
    }

    private void messages(Map<?, ?> root, String type) {
        final Map<?, ?> message = type.equals("message_start") ? object(root.get("message")) : root;
        model = last(model, name(message.get("model")));
        final Map<?, ?> usage = object(message.get("usage"));
        input = last(input, number(usage.get("input_tokens")));
        cacheRead = last(cacheRead, number(usage.get("cache_read_input_tokens")));
        cacheWrite = last(cacheWrite, number(usage.get("cache_creation_input_tokens")));
        // The opening count is a placeholder, not what was generated.
        if (!type.equals("message_start"))
            output = last(output, number(usage.get("output_tokens")));
        finishReason = last(finishReason, name(message.get("stop_reason")));
        finishReason = last(finishReason, name(object(root.get("delta")).get("stop_reason")));
        if (type.equals("message_stop")) complete = true;
        if (type.equals("content_block_start")) {
            final Map<?, ?> block = object(root.get("content_block"));
            if ("tool_use".equals(block.get("type")))
                tool("messages/" + index(root.get("index")), block.get("name"), false);
        }
        int at = 0;
        for (final Object each : array(message.get("content"))) {
            final Map<?, ?> block = object(each);
            if ("tool_use".equals(block.get("type")))
                tool("messages/" + at, block.get("name"), false);
            at++;
        }
    }

    private void gemini(Map<?, ?> outer) {
        // Code Assist's methods wrap the same answer.
        final Map<?, ?> root = outer.get("response") instanceof Map<?, ?> inner ? inner : outer;
        model = last(model, name(root.get("modelVersion")));
        final Map<?, ?> usage = object(root.get("usageMetadata"));
        rawInput = last(rawInput, number(usage.get("promptTokenCount")));
        cacheRead = last(cacheRead, number(usage.get("cachedContentTokenCount")));
        input = uncached(rawInput, cacheRead);
        rawOutput = last(rawOutput, number(usage.get("candidatesTokenCount")));
        reasoning = last(reasoning, number(usage.get("thoughtsTokenCount")));
        output =
                rawOutput == null && reasoning == null
                        ? null
                        : Math.addExact(
                                rawOutput == null ? 0 : rawOutput,
                                reasoning == null ? 0 : reasoning);
        for (final Object each : array(root.get("candidates"))) {
            final Map<?, ?> candidate = object(each);
            final String reason = name(candidate.get("finishReason"));
            finishReason = last(finishReason, reason);
            if (reason != null) complete = true;
            for (final Object part : array(object(candidate.get("content")).get("parts"))) {
                final Map<?, ?> function = object(object(part).get("functionCall"));
                if (!function.isEmpty()) {
                    tool("gemini/" + geminiCalls++, function.get("name"), false);
                }
            }
        }
    }

    private void costs(Map<?, ?> usage) {
        for (final String key : List.of("cost", "cost_in_usd_ticks")) {
            final Object value = usage.get(key);
            if (value instanceof BigDecimal n && n.signum() >= 0) {
                if (n.precision() > 64 || Math.abs((long) n.scale()) > 64)
                    throw new IllegalArgumentException("Invalid reported cost");
                cost.put(key, n.stripTrailingZeros().toPlainString());
            } else if (value instanceof String text
                    && text.matches("[0-9]{1,18}(\\.[0-9]{1,18})?")) {
                cost.put(key, text);
            }
        }
    }

    private void tool(String key, @Nullable Object value, boolean fragment) {
        final String next = name(value);
        if (next == null) return;
        final String previous = calls.get(key);
        if (previous == null && calls.size() >= TOOL_LIMIT) {
            failed = true;
            return;
        }
        final String joined = fragment && previous != null ? name(previous + next) : next;
        if (joined == null) {
            failed = true;
            return;
        }
        calls.put(key, joined);
    }

    private AnswerUsage finish(List<String> events) {
        final Map<String, Long> tools = new LinkedHashMap<>();
        calls.values().forEach(value -> tools.merge(value, 1L, Long::sum));
        final boolean known = count && !failed;
        @Nullable Limit limit = null;
        try {
            limit = limit(events);
        } catch (RuntimeException | StackOverflowError ex) {
            // An answer that cannot be classified says nothing about a limit.
        }
        final @Nullable Instant resets = limit == null ? null : limit.resets();
        return new AnswerUsage(
                format,
                modelAsked,
                model,
                known ? input : null,
                known ? cacheRead : null,
                known ? cacheWrite : null,
                known ? output : null,
                known ? reasoning : null,
                UsageReaders.reported(format),
                tools,
                known ? cost : Map.of(),
                finishReason,
                complete,
                error,
                limit == null ? null : Boolean.TRUE,
                resets == null ? null : resets.toString());
    }

    /** A usage limit the answer says is reached, and when it resets if the answer says so. */
    private record Limit(@Nullable Instant resets) {}

    /**
     * Classifies the answer as a usage limit reached, by its status, its declared headers and its
     * error object's structured fields; never by message text.
     */
    private @Nullable Limit limit(List<String> events) {
        if (status < 400) return null;
        return switch (format) {
            case "messages" -> messagesLimit();
            case "chat_completions", "responses" -> openAiLimit(events);
            case "gemini" -> status == 429 ? geminiLimit(errorObject(events)) : null;
            default -> null;
        };
    }

    /** Anthropic says its unified limit rejected the request in a header beside a 429. */
    private @Nullable Limit messagesLimit() {
        if (status != 429 || !"rejected".equals(headers.get(UsageReaders.UNIFIED_STATUS)))
            return null;
        return new Limit(epoch(headers.get(UsageReaders.UNIFIED_RESET)));
    }

    /** A spent balance on either OpenAI format, or the ChatGPT backend's usage limit. */
    private @Nullable Limit openAiLimit(List<String> events) {
        if (status == 402) return new Limit(null);
        if (status != 429) return null;
        final Map<?, ?> failure = errorObject(events);
        if (named(failure, "insufficient_quota")) return new Limit(null);
        if (!format.equals("responses") || !named(failure, "usage_limit_reached")) return null;
        final @Nullable Instant at = epoch(numeric(failure.get("resets_at")));
        return new Limit(at != null ? at : later(numeric(failure.get("resets_in_seconds"))));
    }

    /** Google's exhausted quota, its reset by time stamp first, then by delay. */
    private @Nullable Limit geminiLimit(Map<?, ?> failure) {
        if (!"RESOURCE_EXHAUSTED".equals(failure.get("status"))) return null;
        @Nullable Map<?, ?> quota = null;
        @Nullable Instant retry = null;
        for (final Object each : array(failure.get("details"))) {
            final Map<?, ?> detail = object(each);
            final Object kind = detail.get("@type");
            if ("type.googleapis.com/google.rpc.ErrorInfo".equals(kind)
                    && "QUOTA_EXHAUSTED".equals(detail.get("reason"))
                    && quota == null) quota = object(detail.get("metadata"));
            if ("type.googleapis.com/google.rpc.RetryInfo".equals(kind) && retry == null)
                retry = later(delay(detail.get("retryDelay")));
        }
        if (quota == null) return null;
        @Nullable Instant resets = timestamp(quota.get("quotaResetTimeStamp"));
        if (resets == null) resets = retry;
        if (resets == null) resets = later(delay(quota.get("quotaResetDelay")));
        return new Limit(resets);
    }

    /**
     * Returns the answer's error object: from the whole body, which may be a one-element array or
     * Code Assist's wrapper, else from the first event that carried one.
     */
    private Map<?, ?> errorObject(List<String> events) {
        try {
            Object root = Json.parseDecimals(String.join("", events));
            if (root instanceof List<?> list && list.size() == 1) root = list.get(0);
            final @Nullable Map<?, ?> found = failure(object(root));
            if (found != null) return found;
        } catch (RuntimeException | StackOverflowError ex) {
            // A streamed body is no JSON document; its events were read already.
        }
        return errorSeen == null ? Map.of() : errorSeen;
    }

    /** Returns a body's error object, also inside Code Assist's wrapper, else null. */
    private static @Nullable Map<?, ?> failure(Map<?, ?> body) {
        if (body.get("error") instanceof Map<?, ?> found) return found;
        if (object(body.get("response")).get("error") instanceof Map<?, ?> found) return found;
        return null;
    }

    private static boolean named(Map<?, ?> failure, String name) {
        return name.equals(failure.get("code")) || name.equals(failure.get("type"));
    }

    /** Reads an ISO-8601 time with its offset, to the second, else null. */
    private static @Nullable Instant timestamp(@Nullable Object value) {
        if (!(value instanceof String text) || text.length() > 64) return null;
        try {
            final Instant at = Instant.parse(text).truncatedTo(ChronoUnit.SECONDS);
            return at.isAfter(LATEST) || at.getEpochSecond() <= 0 ? null : at;
        } catch (DateTimeException ex) {
            return null;
        }
    }

    /** Keeps a JSON number, so that a field of another type reads as absent. */
    private static @Nullable Object numeric(@Nullable Object value) {
        return value instanceof BigDecimal ? value : null;
    }

    /** Returns a positive whole number of seconds, as header text or a JSON number, else null. */
    private static @Nullable Long seconds(@Nullable Object value) {
        try {
            if (value instanceof String text && text.matches("[0-9]{1,18}")) {
                final long n = Long.parseLong(text);
                return n > 0 ? n : null;
            }
            if (value instanceof BigDecimal n && n.signum() > 0) {
                return n.longValueExact();
            }
        } catch (ArithmeticException ex) {
            // Not a whole number, or beyond a long.
        }
        return null;
    }

    private static @Nullable Instant epoch(@Nullable Object value) {
        final Long n = seconds(value);
        if (n == null) return null;
        try {
            final Instant at = Instant.ofEpochSecond(n);
            return at.isAfter(LATEST) ? null : at;
        } catch (DateTimeException ex) {
            return null;
        }
    }

    private @Nullable Instant later(@Nullable Object value) {
        final Long n = seconds(value);
        if (n == null) return null;
        try {
            final Instant at = now.plusSeconds(n);
            return at.isAfter(LATEST) ? null : at;
        } catch (DateTimeException | ArithmeticException ex) {
            return null;
        }
    }

    /**
     * Reads a protobuf Duration in seconds, such as {@code 3600s} or {@code 1.5s}, rounded up to a
     * whole second, else null.
     */
    private static @Nullable String delay(@Nullable Object value) {
        if (!(value instanceof String text) || !text.matches("[0-9]{1,17}(\\.[0-9]{1,9})?s"))
            return null;
        final String[] parts = text.substring(0, text.length() - 1).split("\\.", 2);
        final long whole = Long.parseLong(parts[0]);
        final boolean fraction = parts.length == 2 && !parts[1].matches("0+");
        return Long.toString(fraction ? whole + 1 : whole);
    }

    private static Map<?, ?> object(@Nullable Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static List<?> array(@Nullable Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static long index(@Nullable Object value) {
        return value instanceof Number n ? n.longValue() : 0;
    }

    private static @Nullable String name(@Nullable Object value) {
        return value instanceof String text && text.matches("[A-Za-z0-9_./:@+~\\-]{1,200}")
                ? text
                : null;
    }

    private static @Nullable Long number(@Nullable Object value) {
        if (value == null) return null;
        if (!(value instanceof BigDecimal n) || n.signum() < 0)
            throw new IllegalArgumentException("Invalid usage count");
        return n.longValueExact();
    }

    private static @Nullable Long uncached(@Nullable Long total, @Nullable Long cached) {
        if (total == null) return null;
        if (cached != null && cached > total)
            throw new IllegalArgumentException("Invalid cached count");
        return total - (cached == null ? 0 : cached);
    }

    private static <T> @Nullable T last(@Nullable T before, @Nullable T next) {
        return next == null ? before : next;
    }
}
