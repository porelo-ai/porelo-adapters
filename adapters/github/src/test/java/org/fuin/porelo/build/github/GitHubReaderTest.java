package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.Job;
import org.fuin.porelo.forge.github.model.WorkflowRun;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.junit.jupiter.api.Test;

/** The build side of GitHub's adapter, on a fake of the forge client. */
class GitHubReaderTest {

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    private static final String API = "https://api.github.com/";

    private static final String WEB = "https://github.com/";

    private static final Target TARGET =
            new Target("https://github.com/example-org/example-repo.git", API, TOKEN);

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");

    private final FakeClients clients = new FakeClients(WEB, API);

    private final FakeGitHub github = clients.rest;

    {
        github.guard.token = TOKEN;
        github.guard.repository = "example-org/example-repo";
    }

    private GitHubReader reader() {
        return reader(LimitFactors.DEFAULT);
    }

    private GitHubReader reader(final LimitFactors limits) {
        return new GitHubReader(any -> clients, Clock.fixed(NOW, ZoneOffset.UTC), limits);
    }

    @Test
    void githubComIsNamedBesideAnyHostSoItsAddressesAreGitHubsAlone() {
        // Porelo gives an address to the adapter that names its host over one that covers any
        // host, and refuses a tie: the Forgejo adapter also covers https://<host>/.
        assertThat(reader().describe().gitAddresses())
                .containsExactly(
                        "https://<host>/",
                        "ssh://git@<host>/",
                        "https://github.com/",
                        "ssh://git@github.com/");
    }

    @Test
    void theDescribeDeclaresGitHubsForgeFactsAndTheWireAnswerCarriesThemChecked() {
        final AdapterDescription answered =
                AdapterDescription.parse(reader().describe().asMap(), "github").checked(List.of());

        assertThat(answered.facts().ciPaths())
                .containsExactly(".github/workflows/", ".github/actions/");
        assertThat(answered.facts().apiAliases())
                .containsExactly(new ForgeFacts.ApiAlias("github.com", "api.github.com"));
        assertThat(answered.facts().revocationHints().byClientPrefix())
                .containsOnlyKeys("Iv", "Ov");
        assertThat(answered.facts().revocationHints().phrase("Iv1.abc"))
                .contains(
                        "on GitHub under Settings \u2192 Applications \u2192 Authorized GitHub Apps");
        assertThat(answered.facts().revocationHints().phrase("Ov23x"))
                .contains(
                        "on GitHub under Settings \u2192 Applications \u2192 Authorized OAuth Apps");
        assertThat(answered.facts().revocationHints().phrase("other"))
                .contains(
                        "on GitHub under Settings \u2192 Applications \u2192 Authorized GitHub Apps, or Authorized OAuth Apps");
        assertThat(answered.facts().keySettingsPage()).isEqualTo("settings/keys");
        assertThat(answered.facts().knownHosts())
                .containsExactly(new ForgeFacts.KnownHost("githubusercontent.com", "GitHub"));
        assertThat(answered.facts().accountKeysPage("ann")).contains("ann.keys");
        assertThat(answered.facts().deployKeysPage("acme", "app"))
                .contains("acme/app/settings/keys");
        assertThat(answered.facts().pullRequestRef(7)).contains("refs/pull/7/head");
        assertThat(answered.facts().gitUserName()).isEqualTo("x-access-token");
        assertThat(answered.facts().displayName()).isEqualTo("GitHub");
        assertThat(answered.facts()).isEqualTo(reader().describe().facts());
    }

    @Test
    void porelosShapeCheckRefusesAKnownHostInUpperCaseOrACiPathWithDotDot() {
        final Map<String, Object> upper = new LinkedHashMap<>(reader().describe().asMap());
        upper.put(
                "knownHosts", List.of(Map.of("label", "GitHub", "host", "GitHubUserContent.com")));
        final Map<String, Object> dotDot = new LinkedHashMap<>(reader().describe().asMap());
        dotDot.put("ciPaths", List.of(".github/workflows/", ".github/../x/"));

        assertThatThrownBy(() -> AdapterDescription.parse(upper, "github").checked(List.of()))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> AdapterDescription.parse(dotDot, "github").checked(List.of()))
                .isInstanceOf(RuntimeException.class);
        assertThat(
                        AdapterDescription.parse(reader().describe().asMap(), "github")
                                .checked(List.of())
                                .facts())
                .isEqualTo(reader().describe().facts());
    }

    @Test
    void aBranchsHeadIsTheCommitItsRefNames() {
        github.refs.put("example-org/example-repo/heads/porelo/t", COMMIT);

        assertThat(reader().head(TARGET, "porelo/t")).isEqualTo(COMMIT);
        assertThat(github.calls("ref"))
                .singleElement()
                .satisfies(call -> assertThat(call.arguments()).containsExactly("heads/porelo/t"));
    }

    @Test
    void aBranchTheRepositoryLacksIsAbsentAndAMissingRepositoryIsRefused() {
        github.repositories.put("example-org/example-repo", "main");

        assertThat(reader().head(TARGET, "gone")).as("absent, not refused").isEmpty();

        github.repositories.clear();
        assertThatThrownBy(() -> reader().head(TARGET, "gone"))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(BuildRefused.Reason.NO_SUCH_REPOSITORY));
    }

    @Test
    void aRefusedCredentialIsRefusedAsSuch() {
        github.failing.put("ref", failure(FailureKind.CREDENTIAL_REFUSED, null));

        assertThatThrownBy(() -> reader().head(TARGET, "main"))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(BuildRefused.Reason.CREDENTIAL_REFUSED));
    }

    @Test
    void aRateLimitSaysWhenToAskAgainAndAMinuteWhenGitHubSaysNothing() {
        github.failing.put(
                "runsUpTo", failure(FailureKind.RATE_LIMITED, Duration.ofMillis(29_001)));
        assertThatThrownBy(() -> reader().build(TARGET, COMMIT, Build.Logs.FAILURE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(BuildRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).as("rounded up").isEqualTo(30);
                        });

        github.failing.put("runsUpTo", failure(FailureKind.RATE_LIMITED, null));
        assertThatThrownBy(() -> reader().build(TARGET, COMMIT, Build.Logs.FAILURE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        refused -> assertThat(refused.retryAfterSeconds()).isEqualTo(60));
    }

    @Test
    void aForgeNotAnsweringOrAnsweringNothingReadableIsUnreachable() {
        for (final FailureKind kind :
                List.of(FailureKind.UNAVAILABLE, FailureKind.MALFORMED, FailureKind.REFUSED)) {
            github.failing.put("runsUpTo", failure(kind, null));
            assertThatThrownBy(() -> reader().build(TARGET, COMMIT, Build.Logs.FAILURE))
                    .as(kind.name())
                    .isInstanceOfSatisfying(
                            BuildRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(BuildRefused.Reason.UNREACHABLE));
        }
    }

    @Test
    void eachFailureCarriesGitHubsAnswerBehindTheAdaptersWords() {
        for (final FailureKind kind : FailureKind.values()) {
            github.failing.put("runsUpTo", GitHubException.of(kind, "said why", Duration.ZERO));
            assertThatThrownBy(() -> reader().build(TARGET, COMMIT, Build.Logs.FAILURE))
                    .as(kind.name())
                    .satisfies(
                            thrown -> {
                                if (kind == FailureKind.WRITE_OUTCOME_UNKNOWN) {
                                    assertThat(thrown).hasMessage("GitHub did not answer");
                                } else {
                                    assertThat(thrown)
                                            .hasMessageContaining(": HTTP ")
                                            .hasMessageContaining("(said why)");
                                }
                                assertThat(thrown.getCause())
                                        .as("no client failure chained")
                                        .isNull();
                            });
        }
    }

    @Test
    void everyCallCarriesTheLentTokenAndGoesToTheTargetsApiWithinOneDeadline() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "failure", "push")));
        github.jobs.put(1L, List.of(FakeGitHub.job(10, 1, "unit", "completed", "failure", null)));
        github.logs.put(10L, "failed\n");
        final LimitFactors doubled =
                new LimitFactors(new BigDecimal(2), BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);

        reader(doubled).build(TARGET, COMMIT, Build.Logs.FAILURE);

        assertThat(github.calls).extracting(FakeGitHub.Call::token).containsOnly(TOKEN);
        assertThat(clients.made).containsExactly("forApi " + API);
        assertThat(github.deadlines)
                .as("one deadline for the runs, jobs and logs together, scaled by services")
                .containsExactly(NOW.plus(doubled.services(GitHubReader.CALL)));
    }

    @Test
    void aTargetNamingNoApiReadsGithubCom() {
        github.runs.put(COMMIT, List.of());

        reader().build(
                        new Target("git@github.com:example-org/example-repo.git", "", TOKEN),
                        COMMIT,
                        Build.Logs.FAILURE);

        assertThat(clients.made).containsExactly("forWeb " + WEB);
    }

    @Test
    void anUpstreamNamingNoRepositoryOrADotSegmentIsRefusedBeforeAnyCall() {
        for (final String upstream :
                List.of("https://github.com/example-org", "https://github.com/example-org/..")) {
            assertThatThrownBy(
                            () ->
                                    reader().build(
                                                    new Target(upstream, API, TOKEN),
                                                    COMMIT,
                                                    Build.Logs.FAILURE))
                    .as(upstream)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(github.calls).isEmpty();
    }

    @Test
    void aFailedJobsLogIsItsTailAndItsFailedTestsAreRead() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "failure", "push")));
        github.jobs.put(1L, List.of(FakeGitHub.job(10, 1, "unit", "completed", "failure", null)));
        final String log =
                "x".repeat(2 * Build.TAIL)
                        + "\n[INFO] Results:\n[ERROR] Failures: \n"
                        + "[ERROR]   GateTest.opens:12 expected\n"
                        + "[ERROR] Tests run: 3, Failures: 1, Errors: 0, Skipped: 0\n";
        github.logs.put(10L, log);

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.FAILURE);

        final Build.Job job = build.jobs().get(0);
        assertThat(job.log()).hasSize(Build.TAIL);
        assertThat(new String(job.log(), StandardCharsets.UTF_8)).endsWith("Skipped: 0\n");
        assertThat(job.failedTests()).containsExactly("GateTest.opens");
        assertThat(github.calls("jobLogs"))
                .singleElement()
                .satisfies(call -> assertThat(call.arguments()).containsExactly(10L, Build.TAIL));
    }

    @Test
    void manyJobsKeepEveryFailedOneBeforeThoseThatPassed() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Matrix", "completed", "failure", "push")));
        final List<Job> jobs = new ArrayList<>();
        for (int leg = 1; leg <= Build.MOST_JOBS + 5; leg++) {
            jobs.add(
                    FakeGitHub.job(
                            leg,
                            1,
                            "leg " + leg,
                            "completed",
                            leg == Build.MOST_JOBS + 5 ? "failure" : "success",
                            null));
        }
        github.jobs.put(1L, jobs);

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.NONE);

        assertThat(build.jobs()).hasSize(Build.MOST_JOBS);
        assertThat(build.jobs().get(Build.MOST_JOBS - 1).name())
                .isEqualTo("Matrix / leg " + (Build.MOST_JOBS + 5));
    }

    @Test
    void runsGitHubDoesNotListWhollyLeaveTheVerdictUnknown() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "success", "push")));
        github.runsWhole = false;

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.FAILURE);

        assertThat(build.verdict()).isEqualTo(Build.UNKNOWN);
        assertThat(build.detail()).contains("than GitHub lists");
        assertThat(github.calls("runsUpTo"))
                .singleElement()
                .satisfies(
                        call ->
                                assertThat(call.arguments())
                                        .containsExactly(COMMIT, GitHubBuilds.MOST_LISTED));
    }

    @Test
    void moreRunsThanABuildNamesAreCutAndTheirVerdictKept() {
        final List<WorkflowRun> runs = new ArrayList<>();
        for (int run = 1; run <= Build.MOST_RUNS + 3; run++) {
            runs.add(FakeGitHub.run(run, "workflow " + run, "completed", "success", "push"));
        }
        runs.add(FakeGitHub.run(999, "late", "in_progress", null, "push"));
        github.runs.put(COMMIT, runs);

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.FAILURE);

        assertThat(build.verdict()).as("the run past the cut still runs").isEqualTo(Build.RUNNING);
        assertThat(build.runs()).hasSize(Build.MOST_RUNS);
    }

    @Test
    void logsOfManyJobsShareOneBudget() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Matrix", "completed", "success", "push")));
        final List<Job> jobs = new ArrayList<>();
        final int legs = Math.min(40, Build.MOST_JOBS);
        for (int leg = 1; leg <= legs; leg++) {
            jobs.add(FakeGitHub.job(leg, 1, "leg " + leg, "completed", "success", null));
            github.logs.put((long) leg, "y".repeat(Build.TAIL + 10));
        }
        github.jobs.put(1L, jobs);

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.ALL);

        assertThat(build.jobs().stream().mapToLong(job -> job.log().length).sum())
                .isLessThanOrEqualTo(Build.MOST_LOG_BYTES);
        assertThat(github.calls("jobLogs")).hasSize(legs);
    }

    @Test
    void eachRunNamesWhatStartedIt() {
        github.runs.put(
                COMMIT,
                List.of(
                        FakeGitHub.run(1, "Nightly", "completed", "success", "schedule"),
                        FakeGitHub.run(2, "Build", "completed", "success", "push")));

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.NONE);

        assertThat(build.runs())
                .containsExactly(
                        new Build.Run("Nightly", "success", "schedule", "1"),
                        new Build.Run("Build", "success", "push", "2"));
    }

    @Test
    void aRunWaitingForApprovalIsNoVerdict() {
        github.runs.put(
                COMMIT,
                List.of(
                        FakeGitHub.run(
                                1, "Build", "completed", "action_required", "pull_request")));

        assertThat(reader().build(TARGET, COMMIT, Build.Logs.FAILURE).verdict())
                .isEqualTo(Build.UNKNOWN);
    }

    @Test
    void aJobNamingAnotherRunIsNotAttributedNorItsLogRead() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "failure", "push")));
        github.jobs.put(
                1L,
                List.of(
                        FakeGitHub.job(10, 1, "unit", "completed", "failure", null),
                        FakeGitHub.job(20, 2, "stray", "completed", "failure", null)));
        github.logs.put(10L, "failed\n");

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.FAILURE);

        assertThat(build.jobs()).extracting(Build.Job::name).containsExactly("Build / unit");
        assertThat(github.calls("jobLogs")).hasSize(1);
    }

    @Test
    void aLogGitHubKeepsNoLongerLeavesTheJobWithoutOneButNoAnswerEndsTheCall() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "failure", "push")));
        github.jobs.put(1L, List.of(FakeGitHub.job(10, 1, "unit", "completed", "failure", null)));

        assertThat(reader().build(TARGET, COMMIT, Build.Logs.FAILURE).jobs().get(0).log())
                .as("GitHub found no log")
                .isNull();

        github.failing.put("jobLogs", failure(FailureKind.UNAVAILABLE, null));
        assertThatThrownBy(() -> reader().build(TARGET, COMMIT, Build.Logs.FAILURE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(BuildRefused.Reason.UNREACHABLE));
    }

    @Test
    void aJobWhoseLogGitHubRefusesIsNamedInTheDetailWithGitHubsAnswer() {
        // Harm: a failed job without a log, and nobody can tell why.
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "failure", "push")));
        github.jobs.put(1L, List.of(FakeGitHub.job(10, 1, "unit", "completed", "failure", null)));
        github.failing.put("jobLogs", GitHubException.refused(410, "Logs have expired"));

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.FAILURE);

        assertThat(build.verdict()).as("the verdict stays").isEqualTo(Build.FAILURE);
        assertThat(build.jobs().get(0).log()).isNull();
        assertThat(build.detail())
                .isEqualTo("GitHub gave no log of Build / unit: HTTP 410 (Logs have expired)");
    }

    @Test
    void aRateLimitOnTheFirstLogAsksForNoSecondOne() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "failure", "push")));
        github.jobs.put(
                1L,
                List.of(
                        FakeGitHub.job(10, 1, "unit", "completed", "failure", null),
                        FakeGitHub.job(11, 1, "native", "completed", "failure", null)));
        github.failing.put("jobLogs", failure(FailureKind.RATE_LIMITED, Duration.ofSeconds(30)));

        assertThatThrownBy(() -> reader().build(TARGET, COMMIT, Build.Logs.FAILURE))
                .isInstanceOf(BuildRefused.class);

        assertThat(github.calls("jobLogs")).as("a spent limit is not asked again").hasSize(1);
    }

    @Test
    void aRefusedCredentialOrRateLimitOnALogEndsTheCallLoudly() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "failure", "push")));
        github.jobs.put(1L, List.of(FakeGitHub.job(10, 1, "unit", "completed", "failure", null)));

        // A failed job's log left out without a word hides why the build failed.
        github.failing.put("jobLogs", failure(FailureKind.CREDENTIAL_REFUSED, null));
        assertThatThrownBy(() -> reader().build(TARGET, COMMIT, Build.Logs.FAILURE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(BuildRefused.Reason.CREDENTIAL_REFUSED));
        github.failing.put("jobLogs", failure(FailureKind.RATE_LIMITED, Duration.ofSeconds(30)));
        assertThatThrownBy(() -> reader().build(TARGET, COMMIT, Build.Logs.FAILURE))
                .isInstanceOfSatisfying(
                        BuildRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(BuildRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).isEqualTo(30);
                        });
    }

    @Test
    void aJobsPageIsKeptOnlyOnTheUpstreamsHost() {
        github.runs.put(
                COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "success", "push")));
        github.jobs.put(
                1L,
                List.of(
                        FakeGitHub.job(
                                10,
                                1,
                                "on",
                                "completed",
                                "success",
                                "https://github.com/example-org/example-repo/job/10"),
                        FakeGitHub.job(
                                11,
                                1,
                                "off",
                                "completed",
                                "success",
                                "https://elsewhere.example/job/11")));

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.NONE);

        assertThat(build.jobs())
                .extracting(Build.Job::url)
                .containsExactly("https://github.com/example-org/example-repo/job/10", null);
    }

    @Test
    void aRunListedTwiceIsNamedAndAskedForItsJobsOnlyOnce() {
        github.runs.put(
                COMMIT,
                List.of(
                        FakeGitHub.run(1, "Build", "completed", "success", "push"),
                        FakeGitHub.run(1, "Build", "completed", "success", "push")));
        github.jobs.put(1L, List.of(FakeGitHub.job(10, 1, "unit", "completed", "success", null)));

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.NONE);

        assertThat(build.runs()).as("the same run is named once").hasSize(1);
        assertThat(build.jobs()).as("the same run's jobs are listed once").hasSize(1);
        assertThat(github.calls("jobsUpTo")).as("one jobs read").hasSize(1);
    }

    @Test
    void aRunWithoutAPositiveIdIsNamedWithoutOneAndNoJobsAreAskedForIt() {
        for (final long id : List.of(0L, -1L)) {
            github.runs.put(
                    COMMIT, List.of(FakeGitHub.run(id, "Build", "completed", "success", "push")));
            final int before = github.calls("jobsUpTo").size();

            final Build build = reader().build(TARGET, COMMIT, Build.Logs.NONE);

            assertThat(build.runs().getFirst().id()).as("id %s names no run", id).isNull();
            assertThat(github.calls("jobsUpTo")).hasSize(before);
        }
    }

    @Test
    void aLargeIdKeepsAllItsDigitsAndItsJobsItsRun() {
        for (final long id : List.of(9007199254740993L, Long.MAX_VALUE)) {
            github.runs.put(
                    COMMIT, List.of(FakeGitHub.run(id, "Build", "completed", "success", "push")));
            github.jobs.put(
                    id, List.of(FakeGitHub.job(10, id, "unit", "completed", "success", null)));

            final Build build = reader().build(TARGET, COMMIT, Build.Logs.NONE);

            assertThat(build.runs().getFirst().id()).isEqualTo(Long.toString(id));
            assertThat(build.jobs().getFirst().run()).isEqualTo(Long.toString(id));
        }
    }

    @Test
    void onlyOnePrintableShortWordNamesATrigger() {
        for (final String event :
                List.of(
                        "",
                        "  ",
                        "push\nschedule",
                        "x".repeat(65),
                        "push\u2028schedule",
                        "push\u200bschedule")) {
            github.runs.put(COMMIT, List.of(FakeGitHub.run(1, "Build", "queued", null, event)));
            assertThat(reader().build(TARGET, COMMIT, Build.Logs.NONE).runs().getFirst().event())
                    .as("invalid event %s is absent", event)
                    .isNull();
        }
        github.runs.put(COMMIT, List.of(FakeGitHub.run(1, "Build", "queued", null, "PUSH")));
        assertThat(reader().build(TARGET, COMMIT, Build.Logs.NONE).runs().getFirst().event())
                .as("GitHub's trigger in lower case")
                .isEqualTo("push");
    }

    @Test
    void failedRunsPastTheNamedOnesHaveTheirJobsReadFirstWithinTheLimit() {
        final List<WorkflowRun> runs = new ArrayList<>();
        final int count = Build.MOST_RUNS + 10;
        for (int id = 1; id <= count; id++) {
            final String result = id == count ? "failure" : "success";
            runs.add(FakeGitHub.run(id, "Build", "completed", result, "push"));
            github.jobs.put(
                    (long) id,
                    List.of(FakeGitHub.job(id, id, "leg " + id, "completed", result, null)));
        }
        github.runs.put(COMMIT, runs);

        final Build build = reader().build(TARGET, COMMIT, Build.Logs.NONE);

        assertThat(github.calls("jobsUpTo"))
                .as("only so many runs fan out to job lists")
                .hasSize(Build.MOST_RUNS);
        assertThat(github.calls("jobsUpTo").getFirst().arguments().getFirst())
                .as("the failed run is asked first")
                .isEqualTo((long) count);
        assertThat(build.verdict()).isEqualTo(Build.FAILURE);
        final Build.Job failed =
                build.jobs().stream()
                        .filter(job -> job.result().equals("failure"))
                        .findFirst()
                        .orElseThrow();
        assertThat(failed.run()).as("its run is not among those named").isNull();
        assertThat(build.runs()).hasSize(Build.MOST_RUNS);
    }

    @Test
    void anUnfamiliarConclusionOrStatusIsUnknownAndHidesNoFailure() {
        for (final String conclusion : List.of("stale", "action_required")) {
            github.runs.put(
                    COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", conclusion, "push")));
            final Build build = reader().build(TARGET, COMMIT, Build.Logs.NONE);
            assertThat(build.verdict()).isEqualTo(Build.UNKNOWN);
            assertThat(build.detail()).contains(conclusion);
        }
        github.runs.put(COMMIT, List.of(FakeGitHub.run(1, "Build", "stale", null, "push")));
        assertThat(reader().build(TARGET, COMMIT, Build.Logs.NONE).verdict())
                .as("an unknown status is never running")
                .isEqualTo(Build.UNKNOWN);
        github.runs.put(
                COMMIT,
                List.of(
                        FakeGitHub.run(1, "Build", "stale", null, "push"),
                        FakeGitHub.run(2, "Build", "completed", "failure", "push")));
        assertThat(reader().build(TARGET, COMMIT, Build.Logs.NONE).verdict())
                .as("an unknown sibling cannot conceal a failed run")
                .isEqualTo(Build.FAILURE);
    }

    @Test
    void onlyTheKnownConclusionsReceiveTheirVerdicts() {
        for (final String result :
                List.of(
                        "success",
                        "skipped",
                        "neutral",
                        "cancelled",
                        "failure",
                        "timed_out",
                        "startup_failure")) {
            github.runs.put(
                    COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", result, "push")));
            final String expected =
                    List.of("success", "skipped", "neutral").contains(result)
                            ? Build.SUCCESS
                            : result.equals("cancelled") ? Build.CANCELLED : Build.FAILURE;
            assertThat(reader().build(TARGET, COMMIT, Build.Logs.NONE).verdict())
                    .as(result)
                    .isEqualTo(expected);
        }
    }

    private static GitHubException failure(final FailureKind kind, final Duration delay) {
        return GitHubException.of(kind, "the fake fails with " + kind, delay);
    }
}
