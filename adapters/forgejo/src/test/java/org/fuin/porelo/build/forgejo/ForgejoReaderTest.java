package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.forgejo.FakeForgejo.branch;
import static org.fuin.porelo.build.forgejo.FakeForgejo.job;
import static org.fuin.porelo.build.forgejo.FakeForgejo.repository;
import static org.fuin.porelo.build.forgejo.FakeForgejo.run;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.model.ActionRun;
import org.fuin.porelo.forge.forgejo.model.ActionRunJob;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The build service on a fake Forgejo client: what it asks and what it makes of the answers. */
class ForgejoReaderTest {
    private static final String API = "https://forge.example/api/v1";
    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String TOKEN = "lent-token-0123456789";
    private static final Target TARGET = new Target("git@forge.example:core/probe.git", API, TOKEN);
    private static final Instant NOW = Instant.parse("2026-11-23T08:00:00Z");

    private final FakeForgejo forge = new FakeForgejo("https://forge.example/").token(TOKEN);
    private ForgejoReader reader = reader(LimitFactors.DEFAULT);

    private ForgejoReader reader(final LimitFactors limits) {
        return new ForgejoReader(
                given -> forge.clients(API), Clock.fixed(NOW, ZoneOffset.UTC), limits);
    }

    private void runs(final String... statuses) {
        final List<ActionRun> runs = new ArrayList<>();
        for (int i = 0; i < statuses.length; i++) runs.add(run(i + 1, "check.yml", statuses[i]));
        forge.runs(SHA, runs);
    }

    private Build build(final Build.Logs logs) {
        return reader.build(TARGET, SHA, logs);
    }

    @Test
    void theDescribeDeclaresForgejosForgeFactsAndTheWireAnswerCarriesThemChecked() {
        final AdapterDescription answered =
                AdapterDescription.parse(reader.describe().asMap(), "forgejo").checked(List.of());

        assertThat(answered.facts().ciPaths())
                .containsExactly(
                        ".forgejo/workflows/",
                        ".gitea/workflows/",
                        ".github/workflows/",
                        ".github/actions/");
        assertThat(answered.facts().apiAliases()).isEmpty();
        assertThat(answered.facts().revocationHints().byClientPrefix()).isEmpty();
        assertThat(answered.facts().revocationHints().fallback())
                .isEqualTo(
                        "in the instance's settings under Applications \u2192 Authorized OAuth2 Applications");
        assertThat(answered.facts().keySettingsPage()).isEqualTo("user/settings/keys");
        assertThat(answered.facts().knownHosts())
                .containsExactly(new ForgeFacts.KnownHost("codeberg.org", "Codeberg"));
        assertThat(answered.facts().accountKeysPage("ann")).contains("ann.keys");
        assertThat(answered.facts().deployKeysPage("acme", "app"))
                .contains("acme/app/settings/keys");
        assertThat(answered.facts().pullRequestRef(7)).contains("refs/pull/7/head");
        assertThat(answered.facts().gitUserName()).isEqualTo("x-access-token");
        assertThat(answered.facts().displayName()).isEqualTo("Forgejo");
        assertThat(answered.facts()).isEqualTo(reader.describe().facts());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://forge.example/api/v1",
                "http://127.0.0.2/api/v1",
                "http://localhost.example/api/v1",
                "HTTP://forge.example/api/v1",
                "http://127.0.0.1@forge.example/api/v1",
                "http://localhost.:80/api/v1",
                "http://[0:0:0:0:0:0:0:1]/api/v1",
                "http://%6c%6fcalhost/api/v1",
                "http://forge.example\\@127.0.0.1/api/v1",
                " http://forge.example/api/v1"
            })
    void anApiOverHttpAtAnyOtherHostThanTheLoopbackIsRefusedBeforeAnyRequest(final String api) {
        assertThatThrownBy(() -> reader.head(new Target(TARGET.upstream(), api, TOKEN), "main"))
                .as("the token never travels in the clear to another host")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("loopback")
                .hasMessageNotContaining(TOKEN);
        assertThat(forge.addresses()).as("no client is made for it").isEmpty();
        assertThat(forge.calls()).as("nothing is asked").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://127.0.0.1:3000/api/v1",
                "http://[::1]:3000/api/v1",
                "http://LocalHost:3000/api/v1",
                "https://forge.example/api/v1"
            })
    void anApiOverHttpOnTheLoopbackOrOverHttpsAnywhereIsRead(final String api) {
        final ForgejoReader any =
                new ForgejoReader(
                        given -> forge.clients(api),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        LimitFactors.DEFAULT);
        forge.branch("main", branch(SHA, "Fix"));

        assertThat(any.head(new Target(TARGET.upstream(), api, TOKEN), "main"))
                .as("the loopback interface and https take the token as before")
                .isEqualTo(SHA);
    }

    @Test
    void theHeadComesFromTheBranchCommitIdAndTheBranchIsAskedAsNamed() {
        // Using Actions to find a head would miss a push without a workflow.
        forge.branch("topic/fix", branch(SHA, "Fix"));
        assertThat(reader.head(TARGET, "topic/fix"))
                .as("the branch's current commit")
                .isEqualTo(SHA);
        assertThat(forge.calls())
                .as("one call, for the upstream's repository, with the lent token")
                .containsExactly(
                        new FakeForgejo.Call(
                                "branch",
                                TOKEN,
                                "core",
                                "probe",
                                "topic/fix",
                                NOW.plus(ForgejoReader.CALL)));
    }

    @Test
    void aBranchWithoutACommitIdIsNoAnswer() {
        forge.branch("main", branch("not-a-sha", "Fix"));
        assertThatThrownBy(() -> reader.head(TARGET, "main"))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        e -> assertThat(e.reason()).isEqualTo(BuildRefused.Reason.UNREACHABLE));
    }

    @Test
    void anAbsentBranchIsConfirmedAgainstTheRepository() {
        // A branch and an invisible repository are both not found but need different answers.
        forge.branch("absent", new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                .repository(repository("core/probe", "main"));
        assertThat(reader.head(TARGET, "absent"))
                .as("the repository exists but its branch does not")
                .isEmpty();
        assertThat(forge.asked())
                .as("the ambiguity was resolved")
                .containsExactly("branch absent", "repository");
    }

    @Test
    void aMissingRepositoryIsNoSuchRepository() {
        forge.branch("main", new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                .repository(new FakeForgejo.Failure(FailureKind.NOT_FOUND));
        assertThatThrownBy(() -> reader.head(TARGET, "main"))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        e ->
                                assertThat(e.reason())
                                        .isEqualTo(BuildRefused.Reason.NO_SUCH_REPOSITORY));
    }

    @Test
    void anEmptyApiIsAWrongCallBeforeAnyClientIsMade() {
        // Choosing an implicit forge would send a credential to the wrong server.
        final Target empty = new Target(TARGET.upstream(), "", TOKEN);
        assertThatThrownBy(() -> reader.head(empty, "main"))
                .as("Forgejo has no public default API")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Forgejo has no public default");
        assertThatThrownBy(() -> reader.build(empty, SHA, Build.Logs.NONE))
                .as("build calls require the API too")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Forgejo has no public default");
        assertThat(forge.addresses()).as("no client was made").isEmpty();
        assertThat(forge.calls()).as("no credential was sent").isEmpty();
    }

    @Test
    void anApiTheClientRefusesIsAWrongCallWithoutAnyCall() {
        final Target elsewhere = new Target(TARGET.upstream(), "https://elsewhere.example/", TOKEN);
        assertThatThrownBy(() -> reader.head(elsewhere, "main"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Target.api");
        assertThat(forge.calls()).as("nothing was asked of any instance").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", "a..b", "with space", "semi;colon"})
    void aBranchPoreloWouldNotNameIsRefusedBeforeAnyCall(final String name) {
        assertThatThrownBy(() -> reader.head(TARGET, name))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void anUpstreamWithoutOwnerAndNameIsRefusedBeforeAnyCall() {
        final Target none = new Target("https://forge.example/", API, TOKEN);
        assertThatThrownBy(() -> reader.build(none, SHA, Build.Logs.NONE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void aShortCommitHasNoBuildAndAsksNothing() {
        assertThat(reader.build(TARGET, "0123456", Build.Logs.NONE).verdict())
                .isEqualTo(Build.UNKNOWN);
        assertThat(forge.calls()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "waiting,queued",
        "blocked,queued",
        "running,running",
        "success,success",
        "skipped,success",
        "cancelled,cancelled",
        "failure,failure"
    })
    void eachSupportedStatusHasItsVerdict(final String status, final String verdict) {
        // Misclassified states can release or strand a task.
        runs(status);
        forge.jobs(1, List.of(job(1L, "test", status)));
        assertThat(build(Build.Logs.NONE).verdict())
                .as("Forgejo's single status %s", status)
                .isEqualTo(verdict);
    }

    @ParameterizedTest
    @CsvSource({
        "waiting,running,running",
        "cancelled,waiting,queued",
        "cancelled,running,running",
        "failure,waiting,failure",
        "failure,cancelled,failure",
        "failure,future_state,failure",
        "future_state,failure,failure"
    })
    void failurePrecedesOutstandingAndUnknownAndOutstandingPrecedesCancellation(
            final String first, final String second, final String verdict) {
        // A pending or unfamiliar sibling cannot conceal an already failed workflow.
        runs(first, second);
        forge.jobs(1, List.of(job(1L, "test", first))).jobs(2, List.of(job(2L, "other", second)));
        assertThat(build(Build.Logs.NONE).verdict()).as("aggregate precedence").isEqualTo(verdict);
    }

    @Test
    void unknownStatesCannotBecomeSuccess() {
        // Future Forgejo statuses must not silently grant a successful verdict.
        runs("future_state");
        final Build unknown = build(Build.Logs.NONE);
        assertThat(unknown.verdict())
                .as("an unfamiliar status cannot grant success")
                .isEqualTo(Build.UNKNOWN);
        assertThat(unknown.detail())
                .as("the caller can identify the unfamiliar value")
                .contains("future_state");
        assertThat(unknown.runs())
                .as("no run is named beside a verdict Porelo cannot judge")
                .isEmpty();
    }

    @Test
    void noRunsCannotInheritAnotherCommitsBuild() {
        // A commit with no workflows must remain unknown.
        runs();
        assertThat(build(Build.Logs.ALL).verdict())
                .as("no build means no verdict")
                .isEqualTo(Build.UNKNOWN);
    }

    @Test
    void logsNoneRequestsNoLogAndFailureRequestsOnlyFailedLogs() {
        // Unrequested logs expose output and waste bandwidth.
        runs("failure");
        forge.jobs(1, List.of(job(2L, "green", "success"), job(1L, "red", "failure")))
                .log(1, "failure end\n")
                .log(2, "unused");
        assertThat(build(Build.Logs.NONE).jobs())
                .as("both jobs, neither log")
                .containsExactly(
                        new Build.Job("check.yml / green", "success", null, "1", null, null),
                        new Build.Job("check.yml / red", "failure", null, "1", null, null));
        assertThat(forge.asked()).as("NONE listed runs and jobs only").hasSize(2);
        final Build failure = build(Build.Logs.FAILURE);
        assertThat(failure.jobs().get(1).logText())
                .as("only the failed log")
                .isEqualTo("failure end\n");
        assertThat(forge.asked())
                .as("one log asked, at most its tail")
                .endsWith("jobLogs 1 last " + Build.TAIL)
                .hasSize(5);
    }

    @Test
    void allLogsWaitsForTheFinalVerdict() {
        // Pending runs cannot expose successful logs before the policy permits them.
        runs("failure", "running");
        forge.jobs(1, List.of(job(1L, "test", "failure")))
                .jobs(2, List.of(job(2L, "green", "success")))
                .log(1, "*")
                .log(2, "not yet");
        assertThat(build(Build.Logs.ALL).jobs())
                .as("only failure logs while another run is outstanding")
                .containsExactly(
                        new Build.Job(
                                "check.yml / test", "failure", new byte[] {42}, "1", null, null),
                        new Build.Job("check.yml / green", "success", null, "2", null, null));
    }

    @Test
    void aJobThatNeverRanHasNoLog() {
        // A missing log must not stop polling a visible repository as if it were absent.
        runs("cancelled");
        forge.jobs(1, List.of(job(1L, "test", "cancelled")))
                .log(1, new FakeForgejo.Failure(FailureKind.NOT_FOUND));
        assertThat(build(Build.Logs.ALL))
                .as("unexecuted jobs retain their result without a log")
                .isEqualTo(
                        new Build(
                                Build.CANCELLED,
                                List.of(
                                        new Build.Job(
                                                "check.yml / test",
                                                "cancelled",
                                                null,
                                                "1",
                                                null,
                                                null)),
                                "",
                                List.of(new Build.Run("check.yml", "cancelled", null, "1"))));
    }

    @Test
    void aFailedLogNamesItsFailedTests() {
        runs("failure");
        forge.jobs(1, List.of(job(1L, "test", "failure"))).log(1, ForgejoScenes.MAVEN_LOG);
        assertThat(build(Build.Logs.FAILURE).jobs().getFirst().failedTests())
                .as("the tests the Maven summary names")
                .isEqualTo(ForgejoScenes.TESTS);
    }

    @Test
    void aLogLongerThanTheTailKeepsItsEnd() {
        runs("failure");
        forge.jobs(1, List.of(job(1L, "test", "failure")))
                .log(1, "x".repeat(3 * Build.TAIL) + "the end\n");
        final byte[] log = build(Build.Logs.FAILURE).jobs().getFirst().log();
        assertThat(log).as("the tail").hasSize(Build.TAIL);
        assertThat(new String(log, java.nio.charset.StandardCharsets.UTF_8)).endsWith("the end\n");
    }

    @Test
    void aFailureBeyondFiftyJobsIsKeptAndLogsShareTheirBudget() {
        // Truncation cannot discard the only failure or overflow the socket message.
        runs("failure");
        final List<ActionRunJob> many = new ArrayList<>();
        for (long i = 1; i <= 60; i++) {
            many.add(job(i, "leg " + i, i == 60 ? "failure" : "success"));
            forge.log(i, "x".repeat(3 * 1024 * 1024) + "!");
        }
        forge.jobs(1, many);
        final Build result = build(Build.Logs.ALL);
        assertThat(result.jobs()).as("fifty jobs retain the last failure in order").hasSize(50);
        assertThat(result.jobs().getLast().name())
                .as("the failure survives")
                .isEqualTo("check.yml / leg 60");
        for (final Build.Job job : result.jobs()) {
            assertThat(job.log())
                    .as("equal share of the total log budget")
                    .hasSize(Build.MOST_LOG_BYTES / 50)
                    .endsWith((byte) '!');
        }
        assertThat(forge.asked().stream().filter(asked -> asked.startsWith("jobLogs")))
                .as("no log of a job left out is asked")
                .hasSize(50);
    }

    @Test
    void theRunsAreReadUpToTheirMostAndTheLastReadDecides() {
        // A failed run at the end of the list must still decide the verdict.
        final List<ActionRun> runs = new ArrayList<>();
        for (long id = 1; id <= ForgejoBuilds.MOST_RUNS_READ; id++) {
            runs.add(
                    run(
                            id,
                            "check.yml",
                            id == ForgejoBuilds.MOST_RUNS_READ ? "failure" : "success"));
        }
        forge.runs(SHA, runs)
                .jobs(ForgejoBuilds.MOST_RUNS_READ, List.of(job(1L, "test", "failure")));
        for (long id = 1; id < ForgejoBuilds.MOST_RUNS_READ; id++) {
            forge.jobs(id, List.of(job(id + 1, "test", "success")));
        }
        assertThat(build(Build.Logs.NONE).verdict())
                .as("the failed run is the last of %s", ForgejoBuilds.MOST_RUNS_READ)
                .isEqualTo(Build.FAILURE);
    }

    @Test
    void moreRunsThanAreReadHaveNoVerdict() {
        // A run left unread can be the one that failed.
        final List<ActionRun> runs = new ArrayList<>();
        for (long id = 1; id <= ForgejoBuilds.MOST_RUNS_READ + 1; id++) {
            runs.add(run(id, "check.yml", "success"));
        }
        forge.runs(SHA, runs);
        final Build build = build(Build.Logs.NONE);
        assertThat(build.verdict()).isEqualTo(Build.UNKNOWN);
        assertThat(build.detail())
                .isEqualTo("more runs of 0123456789ab at core/probe than the forge lists");
        assertThat(forge.asked())
                .as("no job of a run is asked")
                .allMatch(asked -> asked.startsWith("runs"));
    }

    @Test
    void everyQueuedRunIsNamedBeforeAnyJobIsAsked() {
        forge.runs(
                SHA,
                List.of(
                        run(10, "wait.yml", "waiting", "push", null),
                        run(3, "wait.yml", "waiting", "pull_request", null)));
        assertThat(build(Build.Logs.ALL))
                .isEqualTo(
                        new Build(
                                Build.QUEUED,
                                List.of(),
                                "",
                                List.of(
                                        new Build.Run("wait.yml", "waiting", "push", "10"),
                                        new Build.Run(
                                                "wait.yml", "waiting", "pull_request", "3"))));
        assertThat(forge.asked()).as("only the runs").hasSize(1);
    }

    @Test
    void aRunListedTwiceIsNamedAndAskedForItsJobsOnce() {
        forge.runs(SHA, List.of(run(1, "check.yml", "success"), run(1, "check.yml", "success")))
                .jobs(1, List.of(job(1L, "test", "success")));
        final Build build = build(Build.Logs.NONE);
        assertThat(build.runs()).hasSize(1);
        assertThat(build.jobs()).hasSize(1);
        assertThat(forge.asked()).containsExactly("runs " + SHA + " page 1", "jobs 1");
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void aRunWithoutAValidIdIsNeitherAskedForJobsNorNamedByAnId(final long id) {
        forge.runs(SHA, List.of(run(id, "check.yml", "success")));
        final Build build = build(Build.Logs.NONE);
        assertThat(build.verdict()).isEqualTo(Build.SUCCESS);
        assertThat(build.runs()).containsExactly(new Build.Run("check.yml", "success", null, null));
        assertThat(forge.asked()).as("no jobs of an unnamed run").hasSize(1);
    }

    @Test
    void failedRunsBeyondTheReplyLimitStillHaveTheirJobsReadWithinTheLimit() {
        // Failed runs first: a run past the fiftieth may hold the failure.
        final List<ActionRun> runs = new ArrayList<>();
        for (long id = 1; id <= 60; id++) {
            runs.add(run(id, "check.yml", id > 55 ? "failure" : "success"));
            forge.jobs(id, List.of(job(id, "test", id > 55 ? "failure" : "success")));
        }
        forge.runs(SHA, runs);
        build(Build.Logs.NONE);
        final List<String> jobs =
                forge.asked().stream().filter(asked -> asked.startsWith("jobs")).toList();
        assertThat(jobs).as("at most one run's jobs per run named").hasSize(Build.MOST_RUNS);
        assertThat(jobs.subList(0, 5))
                .as("the failed ones first")
                .containsExactly("jobs 56", "jobs 57", "jobs 58", "jobs 59", "jobs 60");
    }

    @Test
    void everyJobKeepsItsRunAndItsOwnPage() {
        forge.runs(
                        SHA,
                        List.of(
                                run(
                                        2,
                                        "check.yml",
                                        "success",
                                        "push",
                                        "https://forge.example/core/probe/actions/runs/7")))
                .jobs(2, List.of(job(3L, "build", "success"), job(4L, "lint", "success")));
        assertThat(build(Build.Logs.NONE).jobs())
                .extracting(Build.Job::run, Build.Job::url)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "2", "https://forge.example/core/probe/actions/runs/7/jobs/0"),
                        org.assertj.core.groups.Tuple.tuple(
                                "2", "https://forge.example/core/probe/actions/runs/7/jobs/1"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://forge.example/core/probe/actions/runs/7",
                "https://elsewhere.example/core/probe/actions/runs/7",
                "https://forge.example/core/probe/actions/runs/7?x=1",
                "https://user@forge.example/core/probe/actions/runs/7",
                "not a page"
            })
    void aMalformedOrForeignPageNeverBecomesAJobLink(final String page) {
        forge.runs(SHA, List.of(run(2, "check.yml", "success", "push", page)))
                .jobs(2, List.of(job(3L, "build", "success")));
        assertThat(build(Build.Logs.NONE).jobs().getFirst().url()).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "pu\u0000sh",
                "push‮",
                "a-trigger-name-far-longer-than-any-forge-would-give-for-an-event-of-its-own"
            })
    void onlyOnePrintableShortTextNamesATrigger(final String event) {
        forge.runs(SHA, List.of(run(2, "check.yml", "waiting", event, null)));
        assertThat(build(Build.Logs.NONE).runs().getFirst().event()).isNull();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void aJobWithoutAValidIdHasNoLogAsked(final long id) {
        runs("failure");
        forge.jobs(1, List.of(job(id, "test", "failure")));
        assertThat(build(Build.Logs.FAILURE).jobs().getFirst().log()).isNull();
        assertThat(forge.asked()).noneMatch(asked -> asked.startsWith("jobLogs"));
    }

    @Test
    void aRunWithoutAStatusIsNoAnswer() {
        forge.runs(
                SHA, List.of(FakeForgejo.make(ActionRun.class, "id", 1L, "workflowId", "x.yml")));
        assertThatThrownBy(() -> build(Build.Logs.NONE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        e -> assertThat(e.reason()).isEqualTo(BuildRefused.Reason.UNREACHABLE));
    }

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED,CREDENTIAL_REFUSED",
        "NOT_FOUND,NO_SUCH_REPOSITORY",
        "UNAVAILABLE,UNREACHABLE",
        "MALFORMED,UNREACHABLE",
        "REFUSED,UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN,UNREACHABLE"
    })
    void eachFailureKindKeepsItsMeaningAndCarriesForgejosAnswer(
            final FailureKind kind, final BuildRefused.Reason reason) {
        // Wrong refusal types make Porelo retry or replace credentials incorrectly.
        forge.runs(SHA, new FakeForgejo.Failure(kind));
        assertThatThrownBy(() -> build(Build.Logs.NONE))
                .as("a failure of kind %s", kind)
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        e -> {
                            assertThat(e.reason()).as("the refusal type").isEqualTo(reason);
                            if (kind == FailureKind.WRITE_OUTCOME_UNKNOWN) {
                                assertThat(e.getMessage())
                                        .as("no answer came: the adapter's words alone")
                                        .isEqualTo("Forgejo did not answer");
                            } else {
                                assertThat(e.getMessage())
                                        .as("the status and Forgejo's words")
                                        .containsPattern(
                                                ": HTTP \\d{3} \\(Forgejo refused the call made with"
                                                        + " \\*{3}\\)");
                            }
                        });
    }

    @ParameterizedTest
    @EnumSource(
            value = FailureKind.class,
            names = {"CREDENTIAL_REFUSED", "UNAVAILABLE"})
    void aFailedLogFailsTheBuildLikeAnyCall(final FailureKind kind) {
        runs("failure");
        forge.jobs(1, List.of(job(1L, "test", "failure"))).log(1, new FakeForgejo.Failure(kind));
        assertThatThrownBy(() -> build(Build.Logs.FAILURE)).isInstanceOf(BuildRefused.class);
    }

    @ParameterizedTest
    @CsvSource({"30000,30", "1500,2", "0,0"})
    void aRateLimitWaitsWhatTheClientSaysRoundedUp(final long millis, final long seconds) {
        // A rate limit must delay the next poll rather than revoke the credential.
        forge.runs(
                SHA, new FakeForgejo.Failure(FailureKind.RATE_LIMITED, Duration.ofMillis(millis)));
        assertThatThrownBy(() -> build(Build.Logs.NONE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        e -> {
                            assertThat(e.reason()).isEqualTo(BuildRefused.Reason.RATE_LIMITED);
                            assertThat(e.retryAfterSeconds()).isEqualTo(seconds);
                        });
    }

    @Test
    void aRateLimitNamingNoWaitWaitsTheClientsMinute() {
        forge.runs(SHA, new FakeForgejo.Failure(FailureKind.RATE_LIMITED));
        assertThatThrownBy(() -> build(Build.Logs.NONE))
                .isInstanceOfSatisfying(
                        BuildRefused.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(60));
    }

    @Test
    void everyCallOfOneReadingEndsByOneDeadlineTheLimitsScale() {
        // One budget for the whole call: runs, jobs and logs together.
        reader =
                reader(LimitFactors.DEFAULT)
                        .withLimits(
                                new LimitFactors(
                                        new BigDecimal("2"),
                                        BigDecimal.ONE,
                                        BigDecimal.ONE,
                                        BigDecimal.ONE));
        runs("failure");
        forge.jobs(1, List.of(job(1L, "test", "failure"))).log(1, "end\n");
        build(Build.Logs.FAILURE);
        assertThat(forge.calls())
                .hasSize(3)
                .allSatisfy(
                        call -> {
                            assertThat(call.deadline())
                                    .as("the call's length, scaled by the services factor")
                                    .isEqualTo(NOW.plus(ForgejoReader.CALL.multipliedBy(2)));
                            assertThat(call.token()).as("the lent token").isEqualTo(TOKEN);
                            assertThat(call.owner() + "/" + call.repo()).isEqualTo("core/probe");
                        });
        assertThat(forge.addresses()).as("only the target's API").containsOnly(API);
    }
}
