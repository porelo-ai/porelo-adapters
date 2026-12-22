package org.fuin.porelo.agent.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.fuin.porelo.agent.api.UsageRewrite;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Reads each of the four wire formats the way Porelo counts usage. All answers are written from
 * provider documentation, with synthetic values; none is a live answer.
 */
class UsageReadersTest {

    private static final String STREAMED = "{\"stream\":true}";

    /** Splits a stream into the event blocks Porelo's framing hands over: a cut last one is not. */
    private static List<String> blocks(final String stream) {
        final List<String> blocks = new ArrayList<>();
        final StringBuilder block = new StringBuilder();
        for (final String line : stream.split("\r\n|\r|\n", -1)) {
            if (line.isEmpty()) {
                if (!block.isEmpty()) blocks.add(block.toString());
                block.setLength(0);
            } else {
                if (!block.isEmpty()) block.append('\n');
                block.append(line);
            }
        }
        return blocks;
    }

    private static AnswerUsage streamed(final String target, final String stream) {
        return Objects.requireNonNull(
                UsageReaders.read(target, STREAMED, true, blocks(stream), 200, Map.of()));
    }

    private static AnswerUsage whole(final String target, final String body) {
        return Objects.requireNonNull(
                UsageReaders.read(target, "{}", false, List.of(body), 200, Map.of()));
    }

    private static String fixture(final String name) throws IOException {
        try (InputStream in = UsageReadersTest.class.getResourceAsStream("usage/" + name)) {
            return new String(
                    Objects.requireNonNull(in, name).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String answer(final String name) throws IOException {
        return (String) ((Map<?, ?>) Json.parseDecimals(fixture(name))).get("answer");
    }

    @ParameterizedTest
    @CsvSource({
        "/v1/chat/completions, chat",
        "/v1/responses, responses",
        "/v1/messages, messages",
        "/v1beta/models/m:generateContent, gemini"
    })
    void eachWholeFixtureGivesItsCountsModelAndTool(final String target, final String name)
            throws IOException {
        final var usage = whole(target, answer(name + ".json"));
        assertThat(usage.modelAnswered())
                .as("the model the answer names")
                .isEqualTo("answered-model");
        assertThat(usage.complete()).as("a whole body is complete").isTrue();
        assertThat(usage.error()).as("no error in the answer").isFalse();
        assertThat(usage.tools()).as("one call of one tool").isEqualTo(Map.of("lookup", 1L));
        assertThat(usage.input()).as("input without the cached part").isEqualTo(70L);
        assertThat(usage.cacheRead()).as("cached input").isEqualTo(30L);
        assertThat(usage.output()).as("output, reasoning among it").isEqualTo(20L);
        assertThat(usage.toString()).as("no answer or tool text is kept").doesNotContain("PRIVATE");
    }

    @ParameterizedTest
    @CsvSource({
        "/v1/chat/completions, chat",
        "/v1/responses, responses",
        "/v1/messages, messages",
        "/v1beta/models/m:streamGenerateContent, gemini"
    })
    void eachStreamedFixtureGivesItsCountsModelAndTool(final String target, final String name)
            throws IOException {
        final var usage =
                UsageReaders.read(
                        target,
                        "{\"stream\":true,\"stream_options\":{\"include_usage\":true}}",
                        true,
                        blocks(fixture(name + ".sse")),
                        200,
                        Map.of());
        assertThat(usage).as("a generating target is read").isNotNull();
        assertThat(usage.modelAnswered())
                .as("the model the answer names")
                .isEqualTo("answered-model");
        assertThat(usage.complete()).as("the format's end mark was seen").isTrue();
        assertThat(usage.tools()).as("fragmented names are joined").isEqualTo(Map.of("lookup", 1L));
        assertThat(usage.input()).as("input without the cached part").isEqualTo(70L);
        assertThat(usage.output()).as("the closing count").isEqualTo(20L);
        assertThat(usage.toString()).as("no answer or tool text is kept").doesNotContain("PRIVATE");
    }

    @Test
    void aMessagesAnswerCountsTheTokensWrittenToTheCache() throws IOException {
        assertThat(whole("/v1/messages", answer("messages.json")).cacheWrite())
                .as("whole")
                .isEqualTo(10L);
        assertThat(streamed("/v1/messages", fixture("messages.sse")).cacheWrite())
                .as("streamed")
                .isEqualTo(10L);
    }

    @Test
    void aCutMessagesStreamKeepsItsInputAndIsNotComplete() throws IOException {
        final var usage = streamed("/v1/messages", fixture("messages-aborted.sse"));
        assertThat(usage.complete()).as("no end mark was seen").isFalse();
        assertThat(usage.input()).as("partial input is already billable").isEqualTo(70L);
        assertThat(usage.output()).as("the opening output is a placeholder").isNull();
    }

    @Test
    void aStreamedChatAnswerCountsOnlyWhenItsRequestAskedForTheCount() throws IOException {
        final var unasked =
                UsageReaders.read(
                        "/v1/chat/completions",
                        STREAMED,
                        true,
                        blocks(fixture("chat.sse")),
                        200,
                        Map.of());
        assertThat(unasked).as("a generating target is read").isNotNull();
        assertThat(unasked.input()).as("a count the request did not ask for is unknown").isNull();
        assertThat(unasked.reportedCost()).as("so is its cost").isEmpty();
        assertThat(unasked.complete()).as("the end mark still counts").isTrue();
    }

    @Test
    void aTargetThatGeneratesNothingIsNotRead() {
        assertThat(UsageReaders.read("/v1/models", "{}", false, List.of("{}"), 200, Map.of()))
                .as("a model listing is no generation")
                .isNull();
    }

    @Test
    void theDeclarationNamesEveryPathReadAndTheChatRewrite() {
        final var declaration = UsageReaders.declaration();
        assertThat(declaration.paths())
                .as("Porelo observes exactly the requests the readers read")
                .containsExactly(
                        "/chat/completions",
                        "/responses",
                        "/v1/messages",
                        ":generateContent",
                        ":streamGenerateContent");
        for (final String path : declaration.paths())
            assertThat(UsageReaders.format("/x" + path)).as("a reader for %s", path).isNotNull();
        assertThat(declaration.rewrite())
                .as("only a streamed Chat Completions request is asked for its count")
                .containsExactly(
                        new UsageRewrite(
                                "/chat/completions",
                                true,
                                Map.of("stream_options.include_usage", true)));
    }

    @Test
    void theReportedKindsFollowTheFormat() {
        assertThat(whole("/v1/messages", "{}").reported())
                .as("Messages report no reasoning")
                .containsExactly("input", "cacheRead", "cacheWrite", "output");
        assertThat(whole("/v1/responses", "{}").reported())
                .as("the others report no cache writes")
                .containsExactly("input", "cacheRead", "output", "reasoning");
    }

    @Test
    void aMalformedUsageEventDoesNotLeaveEarlierCountsLookingComplete() {
        final var usage =
                streamed(
                        "/responses",
                        "data: {\"usage\":{\"input_tokens\":9}}\n\ndata: {invalid}\n\n");
        assertThat(usage.input()).as("a failed parse records unknown counts").isNull();
    }

    @Test
    @Timeout(10)
    void aNumberTooLargeToReadMakesUsageUnknownWithoutHanging() {
        final var usage =
                streamed(
                        "/responses",
                        "data: {\"type\":\"response.output_item.added\",\"output_index\":1e500000000,"
                                + "\"item\":{\"type\":\"function_call\",\"name\":\"lookup\"}}\n\n"
                                + "data: {\"type\":\"response.completed\",\"response\":"
                                + "{\"usage\":{\"input_tokens\":8}}}\n\n");
        assertThat(usage.input()).as("an answer that cannot be read is not counted").isNull();
    }

    @Test
    void repeatedCumulativeCountsAreReplacedAndNullDoesNotEraseThem() {
        final StringBuilder stream = new StringBuilder();
        for (int i = 0; i < 2000; i++)
            stream.append(
                    "data: {\"usageMetadata\":{\"promptTokenCount\":100,\"cachedContentTokenCount\":30,"
                            + "\"candidatesTokenCount\":15,\"thoughtsTokenCount\":5}}\r\n\r\n");
        stream.append(
                "data: {\"candidates\":[{\"finishReason\":\"STOP\"}],"
                        + "\"usageMetadata\":{\"promptTokenCount\":null}}\n\n");
        final var usage = streamed("/models/m:streamGenerateContent", stream.toString());
        assertThat(usage.input()).as("cumulative chunks are never added").isEqualTo(70L);
        assertThat(usage.output()).as("reasoning belongs in output").isEqualTo(20L);
        assertThat(usage.cacheWrite()).as("an unreported field stays null").isNull();
    }

    @Test
    void anErrorEventOrErrorBodyIsAnError() {
        final var event =
                streamed(
                        "/responses",
                        "event: error\ndata: {\"type\":\"error\",\"message\":\"PRIVATE_ERROR\"}\n\n");
        assertThat(event.error()).as("an error event").isTrue();
        final var body =
                whole(
                        "/v1/messages",
                        "{\"type\":\"error\",\"error\":{\"message\":\"PRIVATE_ERROR\"}}");
        assertThat(body.error()).as("an error body").isTrue();
        assertThat(body.modelAnswered()).as("no answering model is invented").isNull();
        assertThat(event + " " + body)
                .as("error text is discarded")
                .doesNotContain("PRIVATE_ERROR");
    }

    @Test
    void twoCallsOfTheSameToolAreCountedAsTwoCalls() {
        final var usage =
                whole(
                        "/chat/completions",
                        "{\"choices\":[{\"message\":{\"tool_calls\":["
                                + "{\"function\":{\"name\":\"lookup\",\"arguments\":\"PRIVATE_ONE\"}},"
                                + "{\"function\":{\"name\":\"lookup\",\"arguments\":\"PRIVATE_TWO\"}}]}}]}");
        assertThat(usage.tools())
                .as("tool names do not collapse distinct calls")
                .isEqualTo(Map.of("lookup", 2L));
    }

    @Test
    void invalidNumbersAndTooManyToolCallsMakeUsageUnknown() {
        assertThat(
                        whole("/responses", "{\"usage\":{\"input_tokens\":-1,\"output_tokens\":3}}")
                                .output())
                .as("a bad usage member invalidates the reading")
                .isNull();
        final StringBuilder stream = new StringBuilder();
        for (int i = 0; i < 300; i++)
            stream.append("data: {\"type\":\"response.output_item.added\",\"output_index\":")
                    .append(i)
                    .append(",\"item\":{\"type\":\"function_call\",\"name\":\"lookup\"}}\n\n");
        stream.append(
                "data: {\"type\":\"response.completed\",\"response\":"
                        + "{\"usage\":{\"input_tokens\":8}}}\n\n");
        assertThat(streamed("/responses", stream.toString()).input())
                .as("tool bookkeeping is bounded")
                .isNull();
    }

    @Test
    void reportedCostAndLargeCountsKeepTheirExactValues() {
        final var usage =
                whole(
                        "/chat/completions",
                        "{\"usage\":{\"prompt_tokens\":9007199254740993,"
                                + "\"cost\":0.123456789012345678901,"
                                + "\"cost_in_usd_ticks\":9007199254740993}}");
        assertThat(usage.input())
                .as("integer counts never pass through a double")
                .isEqualTo(9007199254740993L);
        assertThat(usage.reportedCost())
                .as("each cost remains a decimal string in its own unit")
                .isEqualTo(
                        Map.of(
                                "cost", "0.123456789012345678901",
                                "cost_in_usd_ticks", "9007199254740993"));
    }

    @Test
    void geminiCountsEachFunctionCallAcrossSeparateChunks() {
        final var usage =
                streamed(
                        "/models/m:streamGenerateContent",
                        "data: {\"candidates\":[{\"index\":0,\"content\":{\"parts\":"
                                + "[{\"functionCall\":{\"name\":\"lookup\",\"args\":{}}}]}}]}\n\n"
                                + "data: {\"candidates\":[{\"index\":0,\"content\":{\"parts\":"
                                + "[{\"functionCall\":{\"name\":\"lookup\",\"args\":{}}},"
                                + "{\"functionCall\":{\"name\":\"save\",\"args\":{}}}]},"
                                + "\"finishReason\":\"STOP\"}]}\n\n");
        assertThat(usage.tools())
                .as("chunk-local part indices cannot overwrite earlier calls")
                .isEqualTo(Map.of("lookup", 2L, "save", 1L));
    }

    @Test
    void aCodeAssistAnswerIsReadThroughItsWrapper() {
        final var usage =
                streamed(
                        "/v1internal:streamGenerateContent?alt=sse",
                        "data: {\"response\":{\"modelVersion\":\"m\",\"candidates\":"
                                + "[{\"finishReason\":\"STOP\"}],\"usageMetadata\":"
                                + "{\"promptTokenCount\":9,\"candidatesTokenCount\":2}},"
                                + "\"traceId\":\"t\"}\n\n");
        assertThat(usage.input()).as("input inside the wrapper").isEqualTo(9L);
        assertThat(usage.complete()).as("the finish reason ends it").isTrue();
    }

    @Test
    void aCountInAContentChunkDoesNotMakeACutStreamComplete() {
        final var usage =
                UsageReaders.read(
                        "/v1/chat/completions",
                        "{\"stream\":true,\"stream_options\":{\"include_usage\":true}}",
                        true,
                        blocks(
                                "data: {\"choices\":[{\"index\":0,\"delta\":{}}],"
                                        + "\"usage\":{\"prompt_tokens\":9}}\n\n"),
                        200,
                        Map.of());
        assertThat(usage).as("a generating target is read").isNotNull();
        assertThat(usage.complete())
                .as("a count repeated in a content chunk does not end the answer")
                .isFalse();
    }

    @Test
    void aCountInTheLastChoiceCompletesAStreamWithoutAClosingEvent() {
        final var usage =
                streamed(
                        "/v1/chat/completions",
                        "data: {\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"delta\":{}}],"
                                + "\"usage\":{\"prompt_tokens\":9}}\n\n");
        assertThat(usage.complete()).as("a count with a finish reason ends it").isTrue();
    }

    @Test
    void aGeminiAnswerOfOnlyThoughtsCountsThemAsOutput() {
        final var usage =
                whole(
                        "/v1beta/models/m:generateContent",
                        "{\"usageMetadata\":{\"thoughtsTokenCount\":5}}");
        assertThat(usage.reasoning()).as("reasoning").isEqualTo(5L);
        assertThat(usage.output()).as("output holds the reasoning").isEqualTo(5L);
    }

    @Test
    void aChatCompletionsOutputAlreadyHoldsItsReasoning() {
        final var usage =
                whole(
                        "/v1/chat/completions",
                        "{\"choices\":[{\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10,"
                                + "\"completion_tokens\":100,"
                                + "\"completion_tokens_details\":{\"reasoning_tokens\":40}}}");
        assertThat(usage.output()).as("reasoning is not added twice").isEqualTo(100L);
        assertThat(usage.reasoning()).as("reasoning").isEqualTo(40L);
    }

    @Test
    void aModelNameWithATildeIsKeptAndAGeminiModelIsReadFromThePath() {
        final var tilde =
                UsageReaders.read(
                        "/v1/chat/completions",
                        "{\"model\":\"~vendor/model-latest\"}",
                        false,
                        List.of("{\"model\":\"~vendor/model-latest\"}"),
                        200,
                        Map.of());
        assertThat(tilde).as("a generating target is read").isNotNull();
        assertThat(tilde.modelAsked()).as("asked").isEqualTo("~vendor/model-latest");
        assertThat(tilde.modelAnswered()).as("answered").isEqualTo("~vendor/model-latest");
        assertThat(whole("/v1beta/models/flash-x:generateContent", "{}").modelAsked())
                .as("a generateContent request names its model in the path")
                .isEqualTo("flash-x");
    }

    @Test
    void moreToolsThanTheRecordHoldsOrAnOverlongToolNameStillAnswerAUsage() {
        final StringBuilder stream = new StringBuilder();
        for (int at = 0; at < 301; at++) {
            stream.append("data: {\"type\":\"response.output_item.added\",\"output_index\":")
                    .append(at)
                    .append(",\"item\":{\"type\":\"function_call\",\"name\":\"tool")
                    .append(at)
                    .append("\"}}\n\n");
        }
        stream.append("data: {\"type\":\"response.output_item.added\",\"output_index\":301,")
                .append("\"item\":{\"type\":\"function_call\",\"name\":\"")
                .append("x".repeat(201))
                .append("\"}}\n\n")
                .append("data: {\"type\":\"response.completed\",\"response\":")
                .append("{\"usage\":{\"input_tokens\":8}}}\n\n");
        final var usage = streamed("/responses", stream.toString());
        assertThat(usage).as("a hostile answer still yields a usage record").isNotNull();
        assertThat(usage.tools().size())
                .as("the record holds no more tool names than its bound")
                .isLessThanOrEqualTo(256);
        assertThat(usage.tools().keySet())
                .as("no tool name is longer than the record allows")
                .allMatch(name -> name.length() <= 256);
    }

    private static final Clock NOW =
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    /** Reads one answer of {@code usage/limits.json} as Porelo's broker hands it over. */
    private static AnswerUsage limitCase(final String name) throws IOException {
        final Map<?, ?> cases =
                (Map<?, ?>) ((Map<?, ?>) Json.parse(fixture("limits.json"))).get("cases");
        final Map<?, ?> each = (Map<?, ?>) Objects.requireNonNull(cases.get(name), name);
        final Map<String, String> headers = new LinkedHashMap<>();
        ((Map<?, ?>) each.get("headers"))
                .forEach((key, value) -> headers.put((String) key, (String) value));
        final boolean stream = Boolean.TRUE.equals(each.get("stream"));
        final String answer = (String) each.get("answer");
        return Objects.requireNonNull(
                UsageReaders.read(
                        (String) each.get("target"),
                        "{}",
                        stream,
                        stream ? blocks(answer) : List.of(answer),
                        ((Number) each.get("status")).intValue(),
                        headers,
                        NOW));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "anthropic-rejected, 2026-01-01T01:00:00Z",
        "anthropic-rejected-no-reset, ''",
        "chatgpt-usage-limit, 2026-01-01T02:00:00Z",
        "chatgpt-usage-limit-by-code, 2026-01-01T01:30:00Z",
        "chatgpt-usage-limit-no-reset, ''",
        "gemini-quota-exhausted, 2026-01-01T01:00:00Z",
        "gemini-code-assist, 2026-01-01T00:00:02Z",
        "gemini-array, 2026-01-01T01:00:00Z",
        "gemini-reset-timestamp, 2026-01-01T03:00:00Z",
        "gemini-reset-timestamp-not-iso, 2026-01-01T01:00:00Z",
        "gemini-reset-delay-in-metadata, 2026-01-01T02:00:00Z",
        "gemini-code-assist-streamed, 2026-01-01T01:00:00Z",
        "gemini-streamed, 2026-01-01T01:00:00Z",
        "anthropic-reset-at-year-9999, 9999-12-31T23:59:59Z",
        "gemini-reset-timestamp-with-offset, 2026-01-01T03:00:00Z",
        "gemini-reset-whole-delay-with-fraction, 2026-01-01T00:00:02Z",
        "gemini-error-info-without-metadata, ''",
        "openrouter-spent-balance, ''",
        "openrouter-responses-spent-balance, ''",
        "openai-chat-insufficient-quota, ''",
        "openai-responses-insufficient-quota, ''"
    })
    void aProvidersUsageLimitAnswerIsALimitReachedWithItsReset(
            final String name, final String resets) throws IOException {
        final var usage = limitCase(name);
        assertThat(usage.limitReached()).as("the limit is reached").isTrue();
        assertThat(usage.limitResets())
                .as("the reset the answer names, in UTC")
                .isEqualTo(resets.isEmpty() ? null : resets);
        assertThat(usage.toString()).as("no answer text is kept").doesNotContain("PRIVATE");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "anthropic-short-rate-limit",
                "anthropic-no-headers",
                "anthropic-overloaded",
                "anthropic-success-with-rejected",
                "chatgpt-rate-limit-exceeded",
                "chatgpt-usage-not-included",
                "chatgpt-usage-limit-as-server-error",
                "message-text-only",
                "gemini-rate-limit-exceeded",
                "gemini-without-error-info",
                "gemini-body-not-json",
                "openai-chat-rate-limit",
                "chat-forbidden",
                "anthropic-rejected-forbidden",
                "anthropic-other-case",
                "anthropic-payment-required",
                "gemini-payment-required",
                "chat-usage-limit-reached",
                "gemini-server-error",
                "gemini-quota-as-bad-request",
                "gemini-details-wrong-type"
            })
    void anyOtherAnswerSaysNothingAboutALimit(final String name) throws IOException {
        final var usage = limitCase(name);
        assertThat(usage.limitReached()).as("absent, never false").isNull();
        assertThat(usage.limitResets()).as("no reset without a limit").isNull();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "anthropic-negative-reset",
                "anthropic-exponent-reset",
                "anthropic-reset-past-year-9999",
                "anthropic-reset-beyond-instant",
                "chatgpt-reset-as-text",
                "chatgpt-reset-huge",
                "gemini-delay-not-seconds",
                "anthropic-zero-reset",
                "anthropic-padded-reset",
                "chatgpt-fractional-reset",
                "gemini-timestamp-past-year-9999",
                "gemini-timestamp-before-1970",
                "gemini-timestamp-overlong",
                "gemini-zero-delay",
                "gemini-delay-too-many-digits"
            })
    void aResetOutOfShapeLeavesTheLimitWithoutAReset(final String name) throws IOException {
        final var usage = limitCase(name);
        assertThat(usage.limitReached()).as("the limit is still reached").isTrue();
        assertThat(usage.limitResets()).as("a reset out of shape is absent").isNull();
    }

    @Test
    void aStreamedSuccessKeepsItsCountsAndSaysNothingAboutALimit() throws IOException {
        final var usage = streamed("/v1/messages", fixture("messages.sse"));
        assertThat(usage.input()).as("counts read as before").isEqualTo(70L);
        assertThat(usage.limitReached()).as("no limit").isNull();
    }

    @Test
    @Timeout(10)
    void aLimitAnswerNestedTooDeepNeverThrows() {
        final String deep = "[".repeat(100_000) + "]".repeat(100_000);
        final var usage =
                UsageReaders.read(
                        "/v1beta/models/m:generateContent",
                        "{}",
                        false,
                        List.of(deep),
                        429,
                        Map.of(),
                        NOW);
        assertThat(usage).as("a generating target is read").isNotNull();
        assertThat(usage.limitReached()).as("nothing readable says a limit").isNull();
    }

    @Test
    void theDeclarationHandsOverOnlyAnthropicsLimitHeaders() {
        assertThat(UsageReaders.declaration().headers())
                .as("the unified status and reset, and nothing that can carry a credential")
                .containsExactly(
                        "anthropic-ratelimit-unified-status", "anthropic-ratelimit-unified-reset");
    }

    @Test
    void aLimitAnswerThatCarriesCountsKeepsThem() {
        final var usage =
                UsageReaders.read(
                        "/v1/responses",
                        "{}",
                        false,
                        List.of(
                                "{\"usage\":{\"input_tokens\":9,\"output_tokens\":0},"
                                        + "\"error\":{\"code\":\"insufficient_quota\"}}"),
                        429,
                        Map.of(),
                        NOW);
        assertThat(usage).as("a generating target is read").isNotNull();
        assertThat(usage.limitReached()).as("a spent balance").isTrue();
        assertThat(usage.input()).as("counts read as before").isEqualTo(9L);
        assertThat(usage.error()).as("an error body").isTrue();
    }
}
