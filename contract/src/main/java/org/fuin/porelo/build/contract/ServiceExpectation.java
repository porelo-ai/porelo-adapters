package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.fuin.porelo.build.api.review.ProfileCheck;
import org.fuin.porelo.build.api.review.SarifReading;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpClient.PlainAnswer;
import org.jspecify.annotations.Nullable;

/** Compares the actual wire reply before any installed reader can scrub or reshape it. */
record ServiceExpectation(@Nullable String error, Map<String, Object> fields) {

    static ServiceExpectation read(final Map<String, Object> definition) throws IOException {
        if (definition.keySet().equals(Set.of("answer"))) {
            return new ServiceExpectation(null, ServiceCase.object(definition.get("answer")));
        }
        if (definition.keySet().equals(Set.of("error", "fields"))
                && definition.get("error") instanceof String name) {
            return new ServiceExpectation(name, ServiceCase.object(definition.get("fields")));
        }
        throw new IOException("Expected either a service answer or an error with fields");
    }

    void compare(final ServiceCase test, final HttpClient client, final FakedInstance forge)
            throws Exception {
        final PlainAnswer answer =
                ServiceProcess.ask(client, test.route(), test.call(forge), forge.token());
        compare(test.name(), answer, forge.token(), forge::substitute);
    }

    /** Holds an answer as it came to the case: its status first, then its body. */
    void compare(
            final String name,
            final PlainAnswer answer,
            final String token,
            final UnaryOperator<String> substitute)
            throws Exception {
        if (error == null) {
            compareAnswer(
                    name, ServiceCase.object(answered(name, answer, token)), token, substitute);
            return;
        }
        final Map<?, ?> body = document(name, answer, token);
        // Neither the library nor a contract's value tells an error's kind by its name, so only a
        // status of success is refused.
        assertThat(answer.status() / 100)
                .as("%s refusal comes with status %s, body %s", name, answer.status(), body)
                .isNotEqualTo(2);
        assertThat(body.keySet())
                .as("%s error body with status %s", name, answer.status())
                .isEqualTo(Set.of("error", "parameters"));
        compareError(
                name,
                body.get("error") instanceof String actual ? actual : null,
                ServiceCase.object(body.get("parameters")),
                token);
    }

    /** Reads the body of a call that must have been answered, with status 200. */
    static Map<?, ?> answered(final String name, final PlainAnswer answer, final String token) {
        final Map<?, ?> body = document(name, answer, token);
        assertThat(answer.status()).as("%s answer status, body %s", name, body).isEqualTo(200);
        return body;
    }

    private static Map<?, ?> document(
            final String name, final PlainAnswer answer, final String token) {
        final Object parsed;
        try {
            parsed = Json.parseExact(new String(answer.body(), StandardCharsets.UTF_8));
        } catch (JsonException ex) {
            secretFree(String.valueOf(ex.getMessage()), token);
            throw new AssertionError(
                    name + " answers status " + answer.status() + " with a body that is no JSON",
                    ex);
        }
        // Once more after parsing: an escape in the raw body hides the token from a plain search.
        secretFree(Json.write(parsed), token);
        if (!(parsed instanceof Map<?, ?> body)) {
            throw new AssertionError(
                    name + " answers status " + answer.status() + " with a body that is no object");
        }
        return body;
    }

    void compareError(
            final String name,
            final @Nullable String actualError,
            final @Nullable Map<String, Object> parameters,
            final String token) {
        secretFree(String.valueOf(actualError), token);
        secretFree(Json.write(parameters), token);
        assertThat(actualError).as("%s answers a named service error", name).isNotNull();
        assertThat(actualError)
                .as("%s error name, parameters %s", name, parameters)
                .isEqualTo(error);
        assertThat(normalized(parameters, fields, new HashSet<>()))
                .as("%s error fields", name)
                .isEqualTo(fields);
    }

    void compareAnswer(
            final String name,
            final Map<String, Object> actual,
            final String token,
            final UnaryOperator<String> substitute)
            throws Exception {
        secretFree(Json.write(actual), token);
        assertThat(error).as("%s must answer its expected refusal", name).isNull();
        final Map<String, Object> answer = new LinkedHashMap<>(actual);
        if (answer.get("document") instanceof String document) {
            final Map<String, Object> parsed = ServiceCase.object(Json.parseExact(document));
            secretFree(Json.write(parsed), token);
            ProfileCheck.check(
                    ProfileCheck.Channel.ADAPTER,
                    SarifReading.read(document.getBytes(StandardCharsets.UTF_8)));
            answer.put("document", parsed);
        }
        final Map<String, Object> expected =
                ServiceCase.object(Json.parseExact(substitute.apply(Json.write(fields))));
        assertThat(normalized(answer, expected, new HashSet<>()))
                .as("%s complete wire answer and profile document", name)
                .isEqualTo(expected);
    }

    static void secretFree(final String text, final String token) {
        // Asserting the boolean prevents a broken adapter's token from entering assertion output.
        assertThat(text.contains(token))
                .as("the lent token never appears in an answer or error")
                .isFalse();
    }

    private static @Nullable Object normalized(
            final @Nullable Object actual,
            final @Nullable Object expected,
            final Set<String> guids) {
        if (expected instanceof Map<?, ?> wanted && actual instanceof Map<?, ?> got) {
            final Map<String, @Nullable Object> result = new LinkedHashMap<>();
            got.forEach(
                    (key, value) ->
                            result.put((String) key, normalized(value, wanted.get(key), guids)));
            return result;
        }
        if (expected instanceof List<?> wanted && actual instanceof List<?> got) {
            final List<@Nullable Object> result = new ArrayList<>();
            for (int index = 0; index < got.size(); index++) {
                result.add(
                        normalized(
                                got.get(index),
                                index < wanted.size() ? wanted.get(index) : null,
                                guids));
            }
            return result;
        }
        if ("{{uuid}}".equals(expected) && actual instanceof String guid) {
            assertThat(guid)
                    .as("each comment has a profile UUIDv4")
                    .matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
            assertThat(guids.add(guid)).as("different comments have different identities").isTrue();
            // The profile requires an identity, not one way to make it.
            return expected;
        }
        if ("{{changes}}".equals(expected) && actual instanceof String token) {
            // A board's change token is the adapter's own random choice; only its shape is
            // promised.
            assertThat(token)
                    .as("a board's change token is short, opaque and fits a cursor")
                    .matches("[A-Za-z0-9_-]{1,64}");
            return expected;
        }
        if ("{{opaque}}".equals(expected) && actual instanceof String opaque) {
            // A caller only sends a version or token back; what it is made of is the adapter's own.
            assertThat(opaque).as("the version or token is there").isNotBlank();
            return expected;
        }
        if ("{{message}}".equals(expected) && actual instanceof String text) {
            assertThat(text).as("Failed explains why the adapter could not answer").isNotBlank();
            return expected;
        }
        return actual;
    }
}
