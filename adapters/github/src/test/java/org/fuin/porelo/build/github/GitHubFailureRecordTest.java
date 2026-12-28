package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * What the log holds of a review call GitHub failed. Harm: a failure nobody can explain, since the
 * contract's error has no words, or the lent token in a log.
 */
class GitHubFailureRecordTest {

    private static final String WEB = "https://host-1.example.org/";

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    private static final ForgeAccess ACCESS = new ForgeAccess(WEB, TOKEN);

    private static final String UPSTREAM = WEB + "fixture-org/fixture-repo";

    private static final String PULL = UPSTREAM + "/pull/11";

    private static final String CLIENT = "caused by " + GitHubException.class.getName() + ": ";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final FakeClients clients = new FakeClients(WEB, "https://host-1.example.org/api/v3/");

    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.process(
                    "test", "1", Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8));

    private GitHubReader reader() {
        GitHubScenes.pullRequest(WEB, clients.rest, clients.threads, Conversations.sample());
        clients.rest.repositories.put("fixture-org/fixture-repo", "main");
        return new GitHubReader(
                any -> clients,
                Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC),
                LimitFactors.DEFAULT,
                telemetry);
    }

    private List<String> printed() {
        return printed.toString(StandardCharsets.UTF_8).lines().toList();
    }

    static Stream<Arguments> calls() {
        return Stream.of(
                call("PullRequest", "pull", r -> r.pullRequest(ACCESS, PULL)),
                call("Account", "user", r -> r.account(ACCESS)),
                call(
                        "PullRequestOf",
                        "pullsOfHead",
                        r -> r.pullRequestOf(ACCESS, UPSTREAM, "porelo/t", null)),
                call(
                        "OpenPullRequest",
                        "createPull",
                        r -> r.open(ACCESS, UPSTREAM, "porelo/t", "Title", null, null)),
                call("Comments", "pull", r -> r.comments(ACCESS, PULL, null)),
                call(
                        "Post",
                        "createReviewComment",
                        r -> r.post(ACCESS, PULL, submission(PULL), true)),
                call("Resolve", "reviewThreads", r -> r.resolve(ACCESS, PULL, "4467633645")),
                call(
                        "PullRequests",
                        "pulls",
                        r -> r.pullRequests(ACCESS, UPSTREAM, ReviewFacts.State.OPEN, null, null)),
                call("Close", "closePull", r -> r.close(ACCESS, PULL, null)),
                call("Fork", "user", r -> r.fork(ACCESS, UPSTREAM)));
    }

    private static Arguments call(
            final String method, final String failing, final Consumer<GitHubReader> call) {
        return Arguments.of(method, failing, call);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("calls")
    void aRefusedTokenIsOneRecordOfTheCall(
            final String method, final String failing, final Consumer<GitHubReader> call) {
        holdsOneRecord(
                method,
                failing,
                call,
                GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "Bad credentials", null),
                "Bad credentials");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("calls")
    void aFailureTheContractHasNoErrorForIsOneRecordOfTheCall(
            final String method, final String failing, final Consumer<GitHubReader> call) {
        holdsOneRecord(
                method,
                failing,
                call,
                GitHubException.refused(422, "Validation Failed"),
                "Validation Failed");
    }

    private void holdsOneRecord(
            final String method,
            final String failing,
            final Consumer<GitHubReader> call,
            final GitHubException failure,
            final String words) {
        final GitHubReader reader = reader();
        if (failing.equals("reviewThreads")) {
            clients.threads.failing.put(failing, failure);
        } else {
            clients.rest.failing.put(failing, failure);
        }

        assertThatThrownBy(() -> call.accept(reader))
                .as("the answer has none of GitHub's words")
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
                .as("what GitHub said, once")
                .singleElement()
                .asString()
                .contains(words);
        assertThat(telemetry.lines().toString())
                .as("what leaves the machine has none of GitHub's words")
                .doesNotContain(words);
    }

    @Test
    void aNamedErrorOfTheDirectoryIsOneRecordAndItsAnswerHasNoWords() {
        final GitHubReader reader = reader();
        final GitHubException failure =
                GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "Bad credentials", null);
        clients.rest.failing.put("userRepositories", failure);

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
        final GitHubReader reader = reader();
        final GitHubException failure =
                GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "Bad credentials", null);
        clients.rest.failing.put("deployKeys", failure);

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
        final GitHubReader reader = reader();
        clients.rest.failing.put(
                "pull", GitHubException.of(FailureKind.REFUSED, "sent with " + TOKEN, null));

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
        final GitHubReader reader = reader();
        final String elsewhere = submission(UPSTREAM + "/pull/12");

        assertThatThrownBy(() -> reader.post(ACCESS, PULL, elsewhere, true))
                .as("a submission for another pull request")
                .isInstanceOf(ForgeReviewRefused.class);

        assertThat(printed()).as("no forge failed").isEmpty();
    }

    private static String submission(final String pull) {
        final String path =
                "/org/fuin/porelo/build/api/review/fixtures/submitted-comment.sarif.json";
        try (InputStream in = GitHubFailureRecordTest.class.getResourceAsStream(path)) {
            final ObjectNode document =
                    (ObjectNode) JSON.readTree(Objects.requireNonNull(in, path));
            final ObjectNode run = (ObjectNode) document.at("/runs/0");
            ((ObjectNode) run.get("properties")).put("porelo/pullRequest", pull);
            ((ObjectNode) run.at("/versionControlProvenance/0"))
                    .put("repositoryUri", UPSTREAM)
                    .put("revisionId", GitHubScenes.HEAD);
            return JSON.writeValueAsString(document);
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
