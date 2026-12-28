package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.forgejo.FakeForgejo.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * What the log holds of a review call Forgejo failed. Harm: a failure nobody can explain, since the
 * contract's error has no words, or the lent token in a log.
 */
class ForgejoFailureRecordTest {

    private static final String WEB = "https://forgejo.example.org/";

    private static final String TOKEN = "0123456789abcdef0123456789abcdef01234567";

    private static final ForgeAccess ACCESS = new ForgeAccess(WEB, TOKEN);

    private static final String UPSTREAM = WEB + "core/probe";

    private static final String PULL = UPSTREAM + "/pulls/1";

    private static final String CLIENT = "caused by " + ForgejoException.class.getName() + ": ";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final FakeForgejo forge = new FakeForgejo(WEB).token(TOKEN);

    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.process(
                    "test", "1", Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8));

    private ForgejoReader reader() {
        return new ForgejoReader(
                any -> forge.clients("unused"),
                Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC),
                LimitFactors.DEFAULT,
                telemetry);
    }

    private List<String> printed() {
        return printed.toString(StandardCharsets.UTF_8).lines().toList();
    }

    static Stream<Arguments> calls() {
        return Stream.of(
                call("PullRequest", (f, e) -> f.pull(1, e), r -> r.pullRequest(ACCESS, PULL)),
                call("Account", FakeForgejo::user, r -> r.account(ACCESS)),
                call(
                        "PullRequestOf",
                        (f, e) -> f.repository(repository("core/probe", "trunk")).pulls(e),
                        r -> r.pullRequestOf(ACCESS, UPSTREAM, "porelo/t", null)),
                call(
                        "OpenPullRequest",
                        (f, e) ->
                                f.repository(repository("core/probe", "trunk"))
                                        .pulls(List.of())
                                        .created(e),
                        r -> r.open(ACCESS, UPSTREAM, "porelo/t", "Title", null, null)),
                call("Comments", (f, e) -> f.pull(1, e), r -> r.comments(ACCESS, PULL, null)),
                call(
                        "Post",
                        FakeForgejo::createdReview,
                        r -> r.post(ACCESS, PULL, submission(PULL), true)),
                call(
                        "PullRequests",
                        FakeForgejo::pulls,
                        r -> r.pullRequests(ACCESS, UPSTREAM, ReviewFacts.State.OPEN, null, null)),
                call("Close", (f, e) -> f.pull(1, e).closed(e), r -> r.close(ACCESS, PULL, null)),
                call("Fork", FakeForgejo::user, r -> r.fork(ACCESS, UPSTREAM)));
    }

    private static Arguments call(
            final String method,
            final BiConsumer<FakeForgejo, Object> failing,
            final Consumer<ForgejoReader> call) {
        return Arguments.of(method, failing, call);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("calls")
    void aRefusedTokenIsOneRecordOfTheCall(
            final String method,
            final BiConsumer<FakeForgejo, Object> failing,
            final Consumer<ForgejoReader> call) {
        holdsOneRecord(
                method,
                failing,
                call,
                ForgejoException.of(FailureKind.CREDENTIAL_REFUSED, "Bad credentials", null),
                "Bad credentials");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("calls")
    void aFailureTheContractHasNoErrorForIsOneRecordOfTheCall(
            final String method,
            final BiConsumer<FakeForgejo, Object> failing,
            final Consumer<ForgejoReader> call) {
        holdsOneRecord(
                method,
                failing,
                call,
                ForgejoException.refused(422, "Validation Failed"),
                "Validation Failed");
    }

    private void holdsOneRecord(
            final String method,
            final BiConsumer<FakeForgejo, Object> failing,
            final Consumer<ForgejoReader> call,
            final ForgejoException failure,
            final String words) {
        final ForgejoReader reader = reader();
        failing.accept(forge, failure);

        assertThatThrownBy(() -> call.accept(reader))
                .as("the answer has none of Forgejo's words")
                .satisfies(
                        thrown ->
                                assertThat(String.valueOf(thrown.getMessage()))
                                        .doesNotContain(words));

        assertThat(printed().stream().filter(line -> line.contains(" failed: ")))
                .as("one record, with the contract's method")
                .singleElement()
                .asString()
                .startsWith(method + " failed: ");
        assertThat(printed().stream().filter(line -> line.startsWith(CLIENT)))
                .as("what Forgejo said, once")
                .singleElement()
                .asString()
                .contains(words);
        assertThat(telemetry.lines().toString())
                .as("what leaves the machine has none of Forgejo's words")
                .doesNotContain(words);
    }

    @Test
    void aNamedErrorOfTheDirectoryIsOneRecordAndItsAnswerHasNoWords() {
        final ForgejoReader reader = reader();
        final ForgejoException failure =
                ForgejoException.of(FailureKind.CREDENTIAL_REFUSED, "Bad credentials", null);
        forge.answer("reachable", failure);

        assertThatThrownBy(() -> reader.reachable(ACCESS, null, null))
                .isInstanceOf(ForgeDirectoryRefused.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("Bad credentials"));

        assertThat(printed()).as("the call").first().asString().startsWith("Reachable failed: ");
        assertThat(printed())
                .as("what stood behind it")
                .last()
                .asString()
                .contains("Bad credentials");
    }

    @Test
    void aNamedErrorOfTheAdministrationIsOneRecordAndItsAnswerHasNoWords() {
        final ForgejoReader reader = reader();
        final ForgejoException failure =
                ForgejoException.of(FailureKind.CREDENTIAL_REFUSED, "Bad credentials", null);
        forge.deployKeyPages(page -> failure);

        assertThatThrownBy(() -> reader.deployKeys(ACCESS, UPSTREAM))
                .isInstanceOf(ForgeAdminRefused.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("Bad credentials"));

        assertThat(printed()).as("the call").first().asString().startsWith("DeployKeys failed: ");
        assertThat(printed())
                .as("what stood behind it")
                .last()
                .asString()
                .contains("Bad credentials");
    }

    @Test
    void aRecordThatWouldHoldTheLentTokenIsWithheld() {
        final ForgejoReader reader = reader();
        forge.pull(1, ForgejoException.of(FailureKind.REFUSED, "sent with " + TOKEN, null));

        assertThatThrownBy(() -> reader.pullRequest(ACCESS, PULL))
                .satisfies(
                        thrown ->
                                assertThat(String.valueOf(thrown.getMessage()))
                                        .doesNotContain(TOKEN));

        assertThat(printed()).as("one line without the words").hasSize(1);
        assertThat(printed.toString(StandardCharsets.UTF_8)).doesNotContain(TOKEN);
    }

    @Test
    void aRefusalOfTheAdaptersOwnIsNoRecord() {
        final ForgejoReader reader = reader();
        final String elsewhere = submission(UPSTREAM + "/pulls/2");

        assertThatThrownBy(() -> reader.post(ACCESS, PULL, elsewhere, true))
                .as("a submission for another pull request")
                .isInstanceOf(ForgeReviewRefused.class);

        assertThat(printed()).as("no forge failed").isEmpty();
    }

    private static String submission(final String pull) {
        final String path =
                "/org/fuin/porelo/build/api/review/fixtures/submitted-comment.sarif.json";
        try (InputStream in = ForgejoFailureRecordTest.class.getResourceAsStream(path)) {
            final ObjectNode document =
                    (ObjectNode) JSON.readTree(Objects.requireNonNull(in, path));
            final ObjectNode run = (ObjectNode) document.at("/runs/0");
            ((ObjectNode) run.get("properties")).put("porelo/pullRequest", pull);
            ((ObjectNode) run.at("/versionControlProvenance/0"))
                    .put("repositoryUri", UPSTREAM)
                    .put("revisionId", "9f4b530e5ed93571ea9c468722a4d8189acd5c20");
            final ObjectNode result = (ObjectNode) run.at("/results/0");
            result.remove("fixes");
            ((ObjectNode) result.at("/locations/0/physicalLocation/region")).put("endLine", 27);
            return JSON.writeValueAsString(document);
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
