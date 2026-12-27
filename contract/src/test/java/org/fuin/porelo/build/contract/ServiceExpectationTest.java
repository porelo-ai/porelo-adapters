package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.HttpClient.PlainAnswer;
import org.junit.jupiter.api.Test;

class ServiceExpectationTest {

    private static final ServiceValues PULLS = ServiceValues.of(Map.of("pulls", "pull"));

    @Test
    void everyPublishedPagePassesProfileTwoAndTheCompleteJsonComparison() throws Exception {
        int pages = 0;
        for (final ServiceCase published : ServiceCase.all()) {
            for (final Map.Entry<String, ServiceExpectation> outcome :
                    published.outcomes().entrySet()) {
                if (!outcome.getValue().fields().containsKey("document")) {
                    continue;
                }
                pages++;
                final ServiceCase test =
                        published.with(
                                outcome.getKey().equals(ServiceCase.ONLY)
                                        ? PULLS
                                        : PULLS.outcome(outcome.getKey()));
                test.expected()
                        .compareAnswer(
                                test.name(),
                                page(test),
                                "test-token",
                                ServiceExpectationTest::origin);
            }
        }
        assertThat(pages)
                .as("every conversation case supplies a checked expected page")
                .isEqualTo(11);
    }

    @Test
    void anotherAnchorOrAccountCannotPassAsTheRecordedPage() throws Exception {
        final ServiceCase test = test("comments-lines").with(PULLS);
        for (final String changed : new String[] {"startLine", "porelo/forgeAccountId"}) {
            final Map<String, Object> page = page(test);
            final String document = (String) page.get("document");
            page.put(
                    "document",
                    changed.equals("startLine")
                            ? document.replace("\"startLine\":12", "\"startLine\":11")
                            : document.replace(
                                    "\"porelo/forgeAccountId\":\"583231\"",
                                    "\"porelo/forgeAccountId\":\"999\""));
            assertThatThrownBy(
                            () ->
                                    test.expected()
                                            .compareAnswer(
                                                    test.name(),
                                                    page,
                                                    "test-token",
                                                    ServiceExpectationTest::origin))
                    .as("a fabricated %s changes the meaning of the conversation", changed)
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("complete wire answer");
        }
    }

    @Test
    void aCompleteClaimCannotConcealAHeldComment() throws Exception {
        final ServiceCase test = test("comments-held-bidi").with(PULLS);
        final Map<String, Object> page = page(test);
        page.put(
                "document", ((String) page.get("document")).replace("\"partial\"", "\"complete\""));
        assertThatThrownBy(
                        () ->
                                test.expected()
                                        .compareAnswer(
                                                test.name(),
                                                page,
                                                "test-token",
                                                ServiceExpectationTest::origin))
                .as("an incomplete conversation must not release a review as complete")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("complete wire answer");
    }

    @Test
    void aLeakedTokenIsRejectedWithoutPrintingIt() {
        final String token = "lent-only-in-memory";
        final ServiceExpectation expected =
                new ServiceExpectation("Failed", Map.of("message", "{{message}}"));
        assertThatThrownBy(
                        () ->
                                expected.compareError(
                                        "leak",
                                        "Failed",
                                        Map.of("message", "forge echoed " + token),
                                        token))
                .as("a token leak must fail without copying the token into the test report")
                .isInstanceOf(AssertionError.class)
                .hasMessageNotContaining(token);
        assertThatThrownBy(
                        () ->
                                new ServiceExpectation(null, Map.of("thread", "101"))
                                        .compareAnswer(
                                                "leak",
                                                Map.of("thread", token),
                                                token,
                                                UnaryOperator.identity()))
                .as("a successful reply is checked before an assertion can print it")
                .isInstanceOf(AssertionError.class)
                .hasMessageNotContaining(token);
    }

    /** Harm: a caller that reads the status takes a refused write as done. */
    @Test
    void anExpectedErrorThatComesWithStatus200Fails() throws Exception {
        final ServiceExpectation expected = new ServiceExpectation("NoSuchThread", Map.of());
        final String body = "{\"error\":\"NoSuchThread\",\"parameters\":{}}";
        expected.compare("refusal", answer(404, body), "test-token", UnaryOperator.identity());
        assertThatThrownBy(
                        () ->
                                expected.compare(
                                        "refusal",
                                        answer(200, body),
                                        "test-token",
                                        UnaryOperator.identity()))
                .as("the right error name does not excuse a status of success")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("refusal comes with status 200");
    }

    /**
     * Harm: a caller that reads the status takes a write that was done as failed, and repeats it.
     */
    @Test
    void anExpectedAnswerThatComesWithStatus500Fails() throws Exception {
        final ServiceExpectation expected = new ServiceExpectation(null, Map.of("thread", "101"));
        final String body = "{\"thread\":\"101\"}";
        expected.compare("answer", answer(200, body), "test-token", UnaryOperator.identity());
        assertThatThrownBy(
                        () ->
                                expected.compare(
                                        "answer",
                                        answer(500, body),
                                        "test-token",
                                        UnaryOperator.identity()))
                .as("the right body does not excuse a status of failure")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("answer status");
    }

    /** Harm: the lent token stands in a build's log because an adapter escaped it. */
    @Test
    void aTokenEscapedInAnErrorBodyIsNotPrinted() {
        final String token = "lent-only-in-memory";
        assertThatThrownBy(
                        () ->
                                new ServiceExpectation(null, Map.of())
                                        .compare(
                                                "leak",
                                                answer(
                                                        500,
                                                        "{\"error\":\"\\u006c"
                                                                + token.substring(1)
                                                                + "\",\"parameters\":{}}"),
                                                token,
                                                UnaryOperator.identity()))
                .as("the body is searched again once its escapes are read")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("the lent token never appears")
                .hasMessageNotContaining(token);
    }

    @Test
    void aBoardsChangeTokenIsHeldToItsShapeAlone() throws Exception {
        final ServiceExpectation expected =
                new ServiceExpectation(null, Map.of("changes", "{{changes}}"));
        expected.compareAnswer(
                "changes",
                Map.of("changes", "uQoJlQ_mrST7EqLHEZs9xg"),
                "test-token",
                UnaryOperator.identity());
        assertThatThrownBy(
                        () ->
                                expected.compareAnswer(
                                        "changes",
                                        Map.of("changes", "not|a token"),
                                        "test-token",
                                        UnaryOperator.identity()))
                .as("a change token that would break a cursor is no change token")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void anUnexpectedErrorFieldCannotBeSilentlyDiscarded() throws Exception {
        final ServiceCase test = test("post-lost-answer");
        assertThatThrownBy(
                        () ->
                                test.expected()
                                        .compareError(
                                                test.name(),
                                                "WriteOutcomeUnknown",
                                                Map.of("retry", true),
                                                "test-token"))
                .as("a named error carries exactly the fields its contract declares")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("error fields");
    }

    @Test
    void aTokenEncodedInsideAProfileDocumentIsRejectedBeforeAnyDiffCanPrintIt() throws Exception {
        final ServiceCase test = test("comments-lines").with(PULLS);
        final Map<String, Object> page = page(test);
        final String token = "lent-only-in-memory";
        page.put(
                "document",
                ((String) page.get("document"))
                        .replace("example-reviewer", "\\u006c" + token.substring(1)));
        assertThatThrownBy(
                        () ->
                                test.expected()
                                        .compareAnswer(
                                                test.name(),
                                                page,
                                                token,
                                                ServiceExpectationTest::origin))
                .as("nested JSON escapes cannot bypass the token guard or reveal it in a diff")
                .isInstanceOf(AssertionError.class)
                .hasMessageNotContaining(token);
    }

    private static PlainAnswer answer(final int status, final String body) {
        return new PlainAnswer(status, List.of(), body.getBytes(StandardCharsets.UTF_8));
    }

    private static ServiceCase test(final String name) throws Exception {
        return ServiceCase.all().stream()
                .filter(test -> test.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static Map<String, Object> page(final ServiceCase test) {
        String document = origin(Json.write(test.expected().fields().get("document")));
        int id = 0;
        while (document.contains("{{uuid}}")) {
            document =
                    document.replaceFirst(
                            Pattern.quote("{{uuid}}"),
                            "00000000-0000-4000-8000-%012d".formatted(++id));
        }
        return new java.util.LinkedHashMap<>(Map.of("document", document));
    }

    private static String origin(final String text) {
        return text.replace("{{web}}", "https://127.0.0.1:12345");
    }
}
