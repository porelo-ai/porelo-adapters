package org.fuin.porelo.simulated.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Harm: a test of a real agent program passes although an answer was missing, takes another course
 * in each run, hangs, or shows a key.
 */
class SimulatedModelTest {

    private static final String REFUSED_KEY = "invented-key-that-is-refused";

    private static final String ANSWERS =
            """
            conversations:
              - name: greeting
                first: Add a greeting
                answers:
                  - name: read it
                    newest: Add a greeting
                    text: I read it first.
                    calls:
                      - tool: Bash
                        input:
                          command: |
                            cd src
                            echo "a \\ b"
                  - name: done
                    newest: class Main
                    text: The greeting is there.
              - name: farewell
                first: Add a farewell
                answers:
                  - name: read it
                    newest: Add a farewell
                    calls: [{tool: Bash, input: {command: cat Farewell.java}}]
                  - name: done
                    newest: class Farewell
                    text: The farewell is there.
              - name: waiting
                first: Wait for the build
                answers:
                  - name: wait
                    newest: ""
                    calls: [{tool: Bash, input: {command: sleep 1}}]
                    repeat: true
              - name: moving
                first: Move the file
                answers:
                  - name: create it
                    newest: Move the file
                    values:
                      - {name: file, find: 'the file (\\S+)'}
                    text: I move {{file}} and leave {{other}}.
                    calls:
                      - tool: create
                        input: {files: ["old/{{file}}"], note: "{{file}}: {{file}}"}
                  - name: start it
                    newest: created
                    values:
                      - {name: id, find: '"id":"([^"]*)"'}
                    calls: [{tool: start, input: {id: "{{id}}"}}]
              - name: deep
                first: Find it deep down
                answers:
                  - name: too deep
                    newest: ""
                    values:
                      - {name: all, find: '((?:a|b)*)c'}
                    text: "{{all}}"
            requests:
              - name: title
                method: POST
                path: /v1/messages
                holds: Write the title
                text: A greeting
              - name: hello
                method: HEAD
                path: /api/hello
                repeat: true
              - name: models
                method: GET
                path: /v1/models
                json: {data: []}
            refused:
              - name: wrong key
                key: invented-key-that-is-refused
              - name: not allowed
                first: Do what is refused
            """;

    @TempDir private static Path shared;

    private static TestCertificate tls;

    @TempDir private Path folder;

    @BeforeAll
    static void makeCertificate() throws Exception {
        tls = TestCertificate.in(shared);
    }

    @ParameterizedTest(name = "streamed: {0}")
    @ValueSource(booleans = {true, false})
    void playsAConversationWithACallOfATool(final boolean stream) throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent agent = agent(model, "a-key", stream);

            final Agent.Reply first = agent.says("Add a greeting, please").asks();
            final Agent.Reply second = agent.returns("class Main {}").asks();

            assertThat(first.type())
                    .as("the type of the answer")
                    .isEqualTo(stream ? "text/event-stream" : "application/json");
            final JsonNode message = first.message();
            assertThat(message.at("/content/0/text").asText())
                    .as("the text before the call")
                    .isEqualTo("I read it first.");
            assertThat(message.at("/content/1/name").asText()).as("the tool").isEqualTo("Bash");
            assertThat(message.at("/content/1/input/command").asText())
                    .as("the command, with its lines and signs as written")
                    .isEqualTo("cd src\necho \"a \\ b\"\n");
            assertThat(message.path("stop_reason").asText()).as("the stop").isEqualTo("tool_use");
            assertThat(second.message().at("/content/0/text").asText())
                    .as("the answer to the tool's result")
                    .isEqualTo("The greeting is there.");
            assertThat(second.message().path("stop_reason").asText())
                    .as("the stop of the last answer")
                    .isEqualTo("end_turn");
            for (final Agent.Reply reply : List.of(first, second)) {
                assertThat(reply.message().path("usage"))
                        .as("all four counts a reader of the usage adds up")
                        .isEqualTo(
                                Agent.JSON.readTree(
                                        """
                                        {"input_tokens":10,"cache_creation_input_tokens":0,
                                        "cache_read_input_tokens":0,"output_tokens":5}
                                        """));
            }
        }
    }

    /**
     * Harm: a reader of an agent program's transcript finds the model only where the provider has
     * it.
     */
    @ParameterizedTest(name = "streamed: {0}")
    @ValueSource(booleans = {true, false})
    void givesTheFieldsOfAMessageInTheProvidersOrder(final boolean stream) throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent.Reply reply = agent(model, "a-key", stream).says("Add a greeting").asks();

            assertThat(reply.body())
                    .as("the message as it is written")
                    .contains(
                            "{\"model\":\"a-model\",\"id\":\"msg_1\",\"type\":\"message\","
                                    + "\"role\":\"assistant\",\"content\":[")
                    .containsPattern(
                            "],\"stop_reason\":[^,]+,\"stop_sequence\":null,\"usage\":\\{");
        }
    }

    @Test
    void refusesTheFirstRequestWithoutAnAnswerAndEveryLaterOne() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent agent = agent(model, "a-key", true);
            agent.says("Add a greeting").asks();

            final Agent.Reply missing = agent.returns("no such file").asks();
            final Agent.Reply known = agent(model, "a-key", true).says("Add a farewell").asks();
            final Agent.Reply refusedKey = agent(model, REFUSED_KEY, true).says("Hello").asks();

            assertThat(missing.status()).as("the missing answer").isEqualTo(400);
            assertThat(missing.error())
                    .as("the message of the missing answer")
                    .contains("POST /v1/messages", "greeting", "request 2", "class Main", "done");
            assertThat(known.status()).as("a later request with an answer").isEqualTo(400);
            assertThat(refusedKey.status()).as("a later request with a refused key").isEqualTo(400);
            assertThat(requests("run"))
                    .as("the list, which ends with the missing answer")
                    .containsExactly(
                            line("greeting", 1, "read it"),
                            "{\"conversation\":\"greeting\",\"number\":2,\"answer\":null}");
            final JsonNode file =
                    Agent.JSON.readTree(Files.readString(folder.resolve("run/missing.json")));
            assertThat(file.path("method").asText()).as("the method").isEqualTo("POST");
            assertThat(file.path("path").asText()).as("the path").isEqualTo("/v1/messages");
            assertThat(file.path("conversation").asText()).as("where").isEqualTo("greeting");
            assertThat(file.path("number").asInt()).as("the request's number").isEqualTo(2);
            assertThat(file.path("newest").asText()).as("the newest").isEqualTo("no such file");
            assertThat(file.path("message").asText())
                    .as("the message, as the agent program got it")
                    .isEqualTo(missing.error());
        }
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
        "GET, /v1/unknown",
        "HEAD, /unknown",
        "POST, /v1/messages/count_tokens",
        "POST, /v1/messages"
    })
    void refusesWhatNoFileNames(final String method, final String path) throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent.Reply reply = agent(model, "a-key", false).sends(method, path, "{}");

            assertThat(reply.status()).as("%s %s", method, path).isEqualTo(400);
            assertThat(folder.resolve("run/missing.json")).as("the missing answer").exists();
        }
    }

    @Test
    void usesAnAnswerOnceUnlessItIsMarked() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent waiting = agent(model, "a-key", true).says("Wait for the build");
            for (int i = 0; i < 3; i++) {
                assertThat(waiting.asks().status())
                        .as("the marked answer, use %s", i)
                        .isEqualTo(200);
                waiting.returns("");
                assertThat(waiting.sends("HEAD", "/api/hello", "").status())
                        .as("the marked request, use %s", i)
                        .isEqualTo(200);
            }
            agent(model, "a-key", true).says("Add a greeting").asks();

            final Agent.Reply again = agent(model, "a-key", true).says("Add a greeting").asks();

            assertThat(again.status()).as("the second use").isEqualTo(400);
            assertThat(again.error())
                    .as("the message of the second use")
                    .contains("\"read it\" was used already");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"a-1.txt", "$1\\\\{{file}}.txt"})
    void copiesAWordOfAMessageIntoTheAnswer(final String word) throws Exception {
        try (SimulatedModel model = started("run")) {
            final JsonNode message =
                    agent(model, "a-key", true)
                            .says("Move the file " + word + " now, the file " + word + " alone")
                            .asks()
                            .message();

            assertThat(message.at("/content/0/text").asText())
                    .as("the text, with a mark the answer names no value for left as written")
                    .isEqualTo("I move " + word + " and leave {{other}}.");
            assertThat(message.at("/content/1/input"))
                    .as("the call's fields, lists included")
                    .isEqualTo(
                            Agent.JSON
                                    .createObjectNode()
                                    .put("note", word + ": " + word)
                                    .set("files", Agent.JSON.createArrayNode().add("old/" + word)));
        }
    }

    @Test
    void takesAnIdFromTheNewestResultIntoTheNextCall() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent agent = agent(model, "a-key", true);
            agent.says("Move the file a.txt, not \"id\":\"old\"").asks();

            final JsonNode message = agent.returns("created {\"id\":\"i-42\"}").asks().message();

            assertThat(message.at("/content/0/input/id").asText())
                    .as("the id of the result, not the one of an earlier message")
                    .isEqualTo("i-42");
        }
    }

    @ParameterizedTest
    @CsvSource({
        "created nothing, is not in the newest message",
        "'created \"id\":\"one\" \"id\":\"two\"', with 2 different texts"
    })
    void answersNothingWithoutExactlyOneTextForAValue(final String result, final String reason)
            throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent agent = agent(model, "a-key", true);
            agent.says("Move the file a.txt").asks();

            final Agent.Reply reply = agent.returns(result).asks();

            assertThat(reply.status()).as("the request without its value").isEqualTo(400);
            assertThat(reply.error())
                    .as("the message names the request and the value")
                    .contains("moving", "request 2", "\"id\"", "\"start it\"", reason);
            assertThat(agent(model, "a-key", true).says("Add a greeting").asks().status())
                    .as("a later request")
                    .isEqualTo(400);
        }
        assertThat(folder.resolve("run/missing.json")).as("the missing answer").exists();
        assertThat(requests("run").getLast())
                .as("the last line of the list")
                .isEqualTo("{\"conversation\":\"moving\",\"number\":2,\"answer\":null}");
    }

    @Test
    void recordsAMissingAnswerWhenAnExpressionIsTooDeep() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent.Reply reply =
                    agent(model, "a-key", true)
                            .says("Find it deep down " + "ab".repeat(500_000))
                            .asks();

            assertThat(reply.status()).as("the request").isEqualTo(400);
            assertThat(reply.error()).as("its message").contains("deep", "\"all\"");
        }
        assertThat(folder.resolve("run/missing.json")).as("the missing answer").exists();
    }

    @Test
    void givesEqualListsForTheSameConversationInTwoRuns() throws Exception {
        for (final String run : List.of("one", "two")) {
            try (SimulatedModel model = started(run)) {
                final Agent agent = agent(model, "a-key", true);
                agent.says("Add a greeting").asks();
                agent.sends(
                        "POST",
                        "/v1/messages",
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"Add a greeting. Write the title\"}]}");
                agent.sends("GET", "/v1/models", "");
                agent.returns("class Main {}").asks();
            }
        }

        assertThat(requests("one"))
                .as("the list of the first run")
                .containsExactly(
                        line("greeting", 1, "read it"),
                        line(null, null, "title"),
                        line(null, null, "models"),
                        line("greeting", 2, "done"));
        assertThat(requests("two")).as("the list of the second run").isEqualTo(requests("one"));
    }

    @Test
    void keepsConversationsSideBySideApart() throws Exception {
        try (SimulatedModel model = started("run");
                ExecutorService both = Executors.newFixedThreadPool(2)) {
            final CyclicBarrier together = new CyclicBarrier(2);
            final Future<String> greeting =
                    both.submit(() -> played(model, together, "Add a greeting", "class Main"));
            final Future<String> farewell =
                    both.submit(() -> played(model, together, "Add a farewell", "class Farewell"));

            assertThat(greeting.get(60, TimeUnit.SECONDS))
                    .as("the end of the one")
                    .isEqualTo("The greeting is there.");
            assertThat(farewell.get(60, TimeUnit.SECONDS))
                    .as("the end of the other")
                    .isEqualTo("The farewell is there.");
        }
        for (final String conversation : List.of("greeting", "farewell")) {
            assertThat(requests("run").stream().filter(line -> line.contains(conversation)))
                    .as("the lines of %s", conversation)
                    .containsExactly(
                            line(conversation, 1, "read it"), line(conversation, 2, "done"));
        }
    }

    private String played(
            final SimulatedModel model,
            final CyclicBarrier together,
            final String words,
            final String result)
            throws Exception {
        final Agent agent = agent(model, "a-key", true).says(words);
        together.await(20, TimeUnit.SECONDS);
        agent.asks();
        together.await(20, TimeUnit.SECONDS);
        return agent.returns(result).asks().message().at("/content/0/text").asText();
    }

    @Test
    void turnsARefusedKeyAwayAndGoesOnForAnother() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent other = agent(model, "a-key", true);
            other.says("Add a greeting").asks();

            for (int i = 0; i < 2; i++) {
                assertTurnedAway(
                        agent(model, REFUSED_KEY, true).sends("POST", "/v1/messages", "{}"));
            }

            assertThat(other.returns("class Main").asks().status()).as("the other").isEqualTo(200);
        }
        assertGoneOn("wrong key");
    }

    @Test
    void turnsARefusedConversationAwayAndGoesOnForAnother() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent other = agent(model, "a-key", true);
            other.says("Add a greeting").asks();

            for (int i = 0; i < 2; i++) {
                assertTurnedAway(agent(model, "a-key", true).says("Do what is refused").asks());
            }

            assertThat(other.returns("class Main").asks().status()).as("the other").isEqualTo(200);
        }
        assertGoneOn("not allowed");
    }

    private static void assertTurnedAway(final Agent.Reply reply) {
        assertThat(reply.status()).as("the refused request").isEqualTo(401);
        assertThat(reply.type()).as("its type").isEqualTo("application/json");
        assertThat(reply.body())
                .as("the provider's body")
                .isEqualTo(
                        "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\","
                                + "\"message\":\"invalid x-api-key\"}}");
    }

    private void assertGoneOn(final String refusal) throws Exception {
        assertThat(requests("run"))
                .as("the list")
                .containsExactly(
                        line("greeting", 1, "read it"),
                        line(null, null, refusal),
                        line(null, null, refusal),
                        line("greeting", 2, "done"));
        assertThat(folder.resolve("run/missing.json")).as("a missing answer").doesNotExist();
        assertNothingHolds("run", REFUSED_KEY, "a-key");
    }

    @Test
    void keepsNoHeaderAndNoKeyOfAMissingAnswer() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent.Reply reply =
                    agent(model, "the-real-key", true)
                            .says("My key is the-real-key and not " + REFUSED_KEY)
                            .asks();

            assertThat(reply.status()).as("the missing answer").isEqualTo(400);
            assertThat(reply.body()).as("its message").doesNotContain("the-real-key", REFUSED_KEY);
        }
        assertThat(Files.readString(folder.resolve("run/missing.json")))
                .as("the newest message, which is told")
                .contains("My key is <key> and not <key>");
        assertNothingHolds("run", "the-real-key", REFUSED_KEY, "a-header-of-the-agent", "x-marker");
    }

    @Test
    void answersNothingWhenMoreFollowsTheBody() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent.Reply reply =
                    agent(model, "a-key", false)
                            .sends(
                                    "POST",
                                    "/v1/messages",
                                    "{\"messages\":[{\"role\":\"user\",\"content\":\"Add a greeting\"}]} {}");

            assertThat(reply.status()).as("a body that is not one JSON object").isEqualTo(400);
        }
    }

    @Test
    void refusesAKeyThatIsNotTheCertificates() throws Exception {
        final TestCertificate other =
                TestCertificate.in(Files.createDirectory(folder.resolve("other")));
        final Path file = Files.writeString(folder.resolve("answers.yml"), ANSWERS);

        assertThatThrownBy(
                        () ->
                                SimulatedModel.start(
                                                List.of(file),
                                                tls.certificate(),
                                                other.key(),
                                                folder.resolve("run"),
                                                0)
                                        .close())
                .as("the start with the key of another certificate")
                .isInstanceOf(UnusableInput.class)
                .hasMessageContaining("no key for the certificate");
        assertThat(folder.resolve("run/address")).as("an address nobody can use").doesNotExist();
    }

    @Test
    void answersNothingWhenTwoConversationsFit() throws Exception {
        try (SimulatedModel model = started("run")) {
            final Agent.Reply reply =
                    agent(model, "a-key", true).says("Add a greeting. Add a farewell").asks();

            assertThat(reply.status()).as("the request that fits two").isEqualTo(400);
            assertThat(reply.error()).as("its message").contains("greeting, farewell");
        }
    }

    @Test
    void answersNothingMoreOnceItCannotWriteItsResults() throws Exception {
        try (SimulatedModel model = started("run")) {
            Files.delete(folder.resolve("run/requests.jsonl"));
            final Agent agent = agent(model, "a-key", true).says("Add a greeting");

            assertThat(agent.asks().status()).as("the request not written down").isEqualTo(400);
            Files.createFile(folder.resolve("run/requests.jsonl"));
            assertThat(agent.sends("GET", "/v1/models", "").status())
                    .as("a later request")
                    .isEqualTo(400);
        }
    }

    @Test
    void refusesAFolderWithTheResultsOfAnEarlierRun() throws Exception {
        started("run").close();

        assertThatThrownBy(() -> started("run"))
                .as("a second run in the same folder")
                .isInstanceOf(UnusableInput.class)
                .hasMessageContaining("already holds results");
    }

    private SimulatedModel started(final String run) throws Exception {
        final Path file = folder.resolve("answers.yml");
        Files.writeString(file, ANSWERS);
        return SimulatedModel.start(
                List.of(file), tls.certificate(), tls.key(), folder.resolve(run), 0);
    }

    private static Agent agent(final SimulatedModel model, final String key, final boolean stream) {
        return new Agent(tls.trusting(), model.address(), key, stream);
    }

    private List<String> requests(final String run) throws Exception {
        return Files.readAllLines(folder.resolve(run).resolve("requests.jsonl"));
    }

    private static String line(
            final String conversation, final Integer number, final String answer) {
        return "{\"conversation\":"
                + (conversation == null ? "null" : "\"" + conversation + "\"")
                + ",\"number\":"
                + number
                + ",\"answer\":\""
                + answer
                + "\"}";
    }

    private void assertNothingHolds(final String run, final String... secrets) throws Exception {
        try (Stream<Path> files = Files.list(folder.resolve(run))) {
            final List<Path> all = files.toList();
            assertThat(all).as("the files of the run").hasSizeGreaterThanOrEqualTo(2);
            for (final Path file : all) {
                assertThat(Files.readString(file)).as("%s", file).doesNotContain(secrets);
            }
        }
    }
}
