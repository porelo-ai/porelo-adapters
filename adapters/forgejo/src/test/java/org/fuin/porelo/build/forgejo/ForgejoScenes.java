package org.fuin.porelo.build.forgejo;

import static org.fuin.porelo.build.forgejo.FakeForgejo.branch;
import static org.fuin.porelo.build.forgejo.FakeForgejo.job;
import static org.fuin.porelo.build.forgejo.FakeForgejo.numbered;
import static org.fuin.porelo.build.forgejo.FakeForgejo.pullRequest;
import static org.fuin.porelo.build.forgejo.FakeForgejo.repository;
import static org.fuin.porelo.build.forgejo.FakeForgejo.run;
import static org.fuin.porelo.build.forgejo.FakeForgejo.user;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.ActionRun;
import org.fuin.porelo.forge.forgejo.model.ActionRunJob;
import org.jspecify.annotations.Nullable;

/**
 * What Forgejo holds for each published contract case this adapter answers, and for each build case
 * the answer the adapter must give. The data are those the cases' former captures of a Forgejo 17
 * held; the cases that cross a limit (jobs, runs, a log's tail, the logs' budget) are made to cross
 * it.
 */
final class ForgejoScenes {

    static final String FRONTEND = "porelo-ai/porelo-frontend";
    static final String ADAPTERS = "porelo-ai/porelo-adapters";
    static final String BUILDTOOLS = "porelo-ai/porelo-buildtools";
    static final String MISSING = "porelo-ai/no-such-repository-for-the-suite";
    static final String REPOSITORY = "fixture-org/fixture-repo";

    static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    static final String RED = "e95e5cc23d1b979120b3ca160c40a32514f1bd8b";
    static final String GREEN = "3b29f5c2cb4f99760a92de863391ed1964e7f179";
    static final String HEAD = "ce370b8f8b4224fcbcaaf3ce10502d66b9ce2bd6";
    static final String TRIGGERS = "997951a163827581d3e30bc8319584a65d4603cc";
    static final String ACTION_REQUIRED = "7759386cb7f4df607556bc6bf73713181a45c3d0";
    static final String FAILED_TESTS = "2665984cb97ee201e778d0bb91d5191ec0256be4";
    static final String BRANCH_HEAD = "891f1996c1d5fe4f16ee42fd560386699550d60c";

    /** The tests the failed Maven job's log names. */
    static final List<String> TESTS =
            List.of(
                    "StandInReplayTest.aCommentSentToGitHubAndAReadAtOnceBothFinish",
                    "StandInReplayTest.aCommentSentToGitHubIsOneResultThatGitHubsReplyJoins",
                    "StandInReplayTest.aCommentWhoseLineDiffersFromItsThreadIsHeldAndTheRunPartial",
                    "StandInReplayTest.aForgedReplyToIsRefusedAndNothingIsWritten",
                    "StandInReplayTest.aReplyToASentReplyGoesToItsRootOnGitHub",
                    "StandInReplayTest.aSentCommentThatGitHubReadsBackOddlyIsNotHeld",
                    "StandInReplayTest.pendingReadsGitHubAgainAfterItsPullRequestsWereStacked");

    private ForgejoScenes() {}

    /**
     * Returns the fake that answers a case; an unknown case gets one that answers nothing.
     *
     * @param name The case's name.
     * @return Its fake, before any token is set.
     */
    static FakeForgejo forge(final String name) {
        final FakeForgejo forge = new FakeForgejo(FakedCase.WEB);
        switch (name) {
            case "head" -> forge.only(FRONTEND).branch("main", branch(HEAD, "Merge"));
            case "absent-branch" ->
                    forge.only(FRONTEND)
                            .branch(
                                    "no-such-branch-for-the-suite",
                                    new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .repository(repository(FRONTEND, "main"));
            case "no-build" -> forge.only(FRONTEND).runs(zeros(), List.of());
            case "queued" ->
                    forge.only(FRONTEND)
                            .runs(
                                    COMMIT,
                                    List.of(
                                            run(10, "wait.yml", "waiting", "push", null),
                                            run(3, "wait.yml", "waiting", "pull_request", null)));
            case "running" ->
                    forge.only(FRONTEND).runs(COMMIT, List.of(run(10, "long.yml", "running")));
            case "passed" ->
                    forge.only(FRONTEND)
                            .runs(GREEN, List.of(run(1, "wait.yml", "success")))
                            .jobs(1, List.of(job(1L, "first", "success")));
            case "failed", "logs-none", "logs-failure" -> threeRuns(forge);
            case "cancelled" ->
                    forge.only(FRONTEND)
                            .runs(
                                    COMMIT,
                                    List.of(
                                            run(3, "wait.yml", "cancelled"),
                                            run(2, "ok.yml", "cancelled")))
                            .jobs(3, List.of(job(4L, "first", "cancelled")))
                            .jobs(
                                    2,
                                    List.of(
                                            job(2L, "build", "cancelled"),
                                            job(3L, "lint", "cancelled")));
            case "logs-all" ->
                    forge.only(FRONTEND)
                            .runs(GREEN, List.of(run(1, "wait.yml", "success")))
                            .jobs(1, List.of(job(1L, "first", "success")))
                            .log(1, SUCCESSFUL_LOG);
            case "log-tail" ->
                    forge.only(FRONTEND)
                            .runs(COMMIT, List.of(run(1, "tail.yml", "failure")))
                            .jobs(1, List.of(job(1L, "unit", "failure")))
                            .log(1, generated(3 * 1024 * 1024));
            case "many-jobs" ->
                    forge.only(FRONTEND)
                            .runs(COMMIT, List.of(run(1, "matrix.yml", "failure")))
                            .jobs(1, legs(60, 60))
                            .log(60, "the last leg failed\n");
            case "shared-logs" -> {
                forge.only(FRONTEND)
                        .runs(COMMIT, List.of(run(1, "matrix.yml", "success")))
                        .jobs(1, legs(50, 0));
                for (long leg = 1; leg <= 50; leg++) {
                    forge.log(leg, generated(Build.TAIL));
                }
            }
            case "many-runs" -> {
                final List<ActionRun> runs = new ArrayList<>();
                for (long id = 1; id <= 60; id++) {
                    runs.add(run(id, "workflow-" + id + ".yml", "waiting"));
                }
                forge.only(FRONTEND).runs(COMMIT, runs);
            }
            case "triggers" ->
                    forge.only(ADAPTERS)
                            .runs(
                                    TRIGGERS,
                                    List.of(
                                            run(
                                                    10,
                                                    "check.yml",
                                                    "success",
                                                    "pull_request",
                                                    "https://forge.example/core/triggers/actions/runs/4"),
                                            run(
                                                    9,
                                                    "check.yml",
                                                    "success",
                                                    "push",
                                                    "https://forge.example/core/triggers/actions/runs/3")))
                            .jobs(
                                    10,
                                    List.of(
                                            job(15L, "build", "success"),
                                            job(16L, "lint", "success")))
                            .jobs(
                                    9,
                                    List.of(
                                            job(13L, "build", "success"),
                                            job(14L, "lint", "success")));
            case "action-required" ->
                    forge.only(BUILDTOOLS)
                            .runs(
                                    ACTION_REQUIRED,
                                    List.of(
                                            run(
                                                    1,
                                                    "check.yml",
                                                    "action_required",
                                                    "push",
                                                    "https://forge.example/core/probe/actions/runs/1")));
            case "failed-tests" ->
                    forge.only(ADAPTERS)
                            .runs(
                                    FAILED_TESTS,
                                    List.of(
                                            run(
                                                    11,
                                                    "test.yml",
                                                    "failure",
                                                    "push",
                                                    "https://forge.example/core/maven-failure/actions/runs/1")))
                            .jobs(11, List.of(job(17L, "test", "failure")))
                            .log(17, MAVEN_LOG);
            case "rate-limited" ->
                    forge.only(FRONTEND)
                            .runs(
                                    COMMIT,
                                    new FakeForgejo.Failure(
                                            FailureKind.RATE_LIMITED, Duration.ofSeconds(30)));
            case "primary-rate-limited" ->
                    // Forgejo named no wait: the client's own minute.
                    forge.only(FRONTEND)
                            .runs(COMMIT, new FakeForgejo.Failure(FailureKind.RATE_LIMITED));
            case "credential-refused" ->
                    forge.only(FRONTEND)
                            .branch(
                                    "main",
                                    new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "no-repository" ->
                    forge.only(MISSING)
                            .branch("main", new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .repository(new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "unreachable" ->
                    forge.only(FRONTEND)
                            .runs(COMMIT, new FakeForgejo.Failure(FailureKind.UNAVAILABLE));
            case "account" -> forge.user(user(3, "fixture-reviewer"));
            case "account-refused" ->
                    forge.user(new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "account-no-account" ->
                    forge.user(
                            ForgejoException.refused(
                                    403,
                                    "token does not have at least one of required scope(s):"
                                            + " [read:user]"));
            case "pull-request-opened" -> opening(forge).pulls(List.of()).created(numbered(1L));
            case "pull-request-open" ->
                    forge.only(REPOSITORY)
                            .repository(repository(REPOSITORY, "main"))
                            .pulls(List.of(pullRequest(4, "porelo/t", REPOSITORY, "main")));
            case "pull-request-refused" ->
                    opening(forge)
                            .pulls(List.of())
                            .created(new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            default -> {
                // The sign-in cases ask the instance nothing.
                if (!ForgejoServiceScenes.apply(name, forge)) {
                    ForgejoConversation.apply(name, forge);
                }
            }
        }
        return forge;
    }

    /**
     * Returns the answer the adapter must give to a build case: the head commit, {@code null} for
     * an absent branch, the {@link Build}, or the {@link BuildRefused}.
     *
     * @param name The build case's name.
     * @return The answer.
     */
    static @Nullable Object expected(final String name) {
        return switch (name) {
            case "head" -> HEAD;
            case "absent-branch" -> "";
            case "no-build" -> Build.unknown("no build of 000000000000 at " + FRONTEND + " yet");
            case "queued" ->
                    new Build(
                            Build.QUEUED,
                            List.of(),
                            "",
                            List.of(
                                    new Build.Run("wait.yml", "waiting", "push", "10"),
                                    new Build.Run("wait.yml", "waiting", "pull_request", "3")));
            case "running" ->
                    new Build(
                            Build.RUNNING,
                            List.of(),
                            "",
                            List.of(new Build.Run("long.yml", "running", null, "10")));
            case "passed" ->
                    new Build(
                            Build.SUCCESS,
                            List.of(
                                    new Build.Job(
                                            "wait.yml / first", "success", null, "1", null, null)),
                            "",
                            List.of(new Build.Run("wait.yml", "success", null, "1")));
            case "failed", "logs-failure" -> threeRunsBuilt(bytes(FAILED_LOG));
            case "logs-none" -> threeRunsBuilt(null);
            case "cancelled" ->
                    new Build(
                            Build.CANCELLED,
                            List.of(
                                    new Build.Job(
                                            "wait.yml / first", "cancelled", null, "3", null, null),
                                    new Build.Job(
                                            "ok.yml / build", "cancelled", null, "2", null, null),
                                    new Build.Job(
                                            "ok.yml / lint", "cancelled", null, "2", null, null)),
                            "",
                            List.of(
                                    new Build.Run("wait.yml", "cancelled", null, "3"),
                                    new Build.Run("ok.yml", "cancelled", null, "2")));
            case "logs-all" ->
                    new Build(
                            Build.SUCCESS,
                            List.of(
                                    new Build.Job(
                                            "wait.yml / first",
                                            "success",
                                            bytes(SUCCESSFUL_LOG),
                                            "1",
                                            null,
                                            null)),
                            "",
                            List.of(new Build.Run("wait.yml", "success", null, "1")));
            case "log-tail" ->
                    new Build(
                            Build.FAILURE,
                            List.of(
                                    new Build.Job(
                                            "tail.yml / unit",
                                            "failure",
                                            last(bytes(generated(3 * 1024 * 1024)), Build.TAIL),
                                            "1",
                                            null,
                                            null)),
                            "",
                            List.of(new Build.Run("tail.yml", "failure", null, "1")));
            case "many-jobs" -> {
                final List<Build.Job> jobs = new ArrayList<>();
                for (int leg = 1; leg < Build.MOST_JOBS; leg++) {
                    jobs.add(
                            new Build.Job(
                                    "matrix.yml / leg " + leg, "success", null, "1", null, null));
                }
                jobs.add(
                        new Build.Job(
                                "matrix.yml / leg 60",
                                "failure",
                                bytes("the last leg failed\n"),
                                "1",
                                null,
                                null));
                yield new Build(
                        Build.FAILURE,
                        jobs,
                        "",
                        List.of(new Build.Run("matrix.yml", "failure", null, "1")));
            }
            case "shared-logs" -> {
                final int share = Build.MOST_LOG_BYTES / 50;
                final List<Build.Job> jobs = new ArrayList<>();
                for (int leg = 1; leg <= 50; leg++) {
                    jobs.add(
                            new Build.Job(
                                    "matrix.yml / leg " + leg,
                                    "success",
                                    last(bytes(generated(Build.TAIL)), share),
                                    "1",
                                    null,
                                    null));
                }
                yield new Build(
                        Build.SUCCESS,
                        jobs,
                        "",
                        List.of(new Build.Run("matrix.yml", "success", null, "1")));
            }
            case "many-runs" -> {
                final List<Build.Run> runs = new ArrayList<>();
                for (int id = 1; id <= Build.MOST_RUNS; id++) {
                    runs.add(
                            new Build.Run(
                                    "workflow-" + id + ".yml",
                                    "waiting",
                                    null,
                                    Integer.toString(id)));
                }
                yield new Build(Build.QUEUED, List.of(), "", runs);
            }
            case "triggers" -> {
                final String pages = "https://forge.example/core/triggers/actions/runs/";
                yield new Build(
                        Build.SUCCESS,
                        List.of(
                                new Build.Job(
                                        "check.yml / build",
                                        "success",
                                        null,
                                        "10",
                                        null,
                                        pages + "4/jobs/0"),
                                new Build.Job(
                                        "check.yml / lint",
                                        "success",
                                        null,
                                        "10",
                                        null,
                                        pages + "4/jobs/1"),
                                new Build.Job(
                                        "check.yml / build",
                                        "success",
                                        null,
                                        "9",
                                        null,
                                        pages + "3/jobs/0"),
                                new Build.Job(
                                        "check.yml / lint",
                                        "success",
                                        null,
                                        "9",
                                        null,
                                        pages + "3/jobs/1")),
                        "",
                        List.of(
                                new Build.Run("check.yml", "success", "pull_request", "10"),
                                new Build.Run("check.yml", "success", "push", "9")));
            }
            case "action-required" -> Build.unknown("unknown Forgejo status: action_required");
            case "failed-tests" ->
                    new Build(
                            Build.FAILURE,
                            List.of(
                                    new Build.Job(
                                            "test.yml / test",
                                            "failure",
                                            bytes(MAVEN_LOG),
                                            "11",
                                            TESTS,
                                            "https://forge.example/core/maven-failure/actions/runs/1/jobs/0")),
                            "",
                            List.of(new Build.Run("test.yml", "failure", "push", "11")));
            case "rate-limited" ->
                    new BuildRefused(
                            BuildRefused.Reason.RATE_LIMITED, "Forgejo asks to slow down", 30);
            case "primary-rate-limited" ->
                    new BuildRefused(
                            BuildRefused.Reason.RATE_LIMITED, "Forgejo asks to slow down", 60);
            case "credential-refused" ->
                    new BuildRefused(
                            BuildRefused.Reason.CREDENTIAL_REFUSED,
                            "Forgejo refused this credential");
            case "no-repository" ->
                    new BuildRefused(
                            BuildRefused.Reason.NO_SUCH_REPOSITORY,
                            "Forgejo shows no repository at this address");
            case "unreachable" ->
                    new BuildRefused(BuildRefused.Reason.UNREACHABLE, "Forgejo did not answer");
            default -> throw new IllegalArgumentException("no build case " + name);
        };
    }

    /** Three workflows of a red commit, one of whose job failed with a log above the tail. */
    private static void threeRuns(final FakeForgejo forge) {
        forge.only(FRONTEND)
                .runs(
                        RED,
                        List.of(
                                run(6, "wait.yml", "success"),
                                run(5, "ok.yml", "success"),
                                run(4, "fail.yml", "failure")))
                .jobs(4, List.of(job(5L, "test", "failure")))
                .jobs(6, List.of(job(8L, "first", "success")))
                .jobs(5, List.of(job(6L, "build", "success"), job(7L, "lint", "success")))
                .log(5, FAILED_LOG);
    }

    private static Build threeRunsBuilt(final byte @Nullable [] log) {
        return new Build(
                Build.FAILURE,
                List.of(
                        new Build.Job("wait.yml / first", "success", null, "6", null, null),
                        new Build.Job("ok.yml / build", "success", null, "5", null, null),
                        new Build.Job("ok.yml / lint", "success", null, "5", null, null),
                        new Build.Job(
                                "fail.yml / test",
                                "failure",
                                log == null ? null : last(log, Build.TAIL),
                                "4",
                                null,
                                null)),
                "",
                List.of(
                        new Build.Run("wait.yml", "success", null, "6"),
                        new Build.Run("ok.yml", "success", null, "5"),
                        new Build.Run("fail.yml", "failure", null, "4")));
    }

    /** The one repository and its branch porelo/t, from which a pull request is opened. */
    private static FakeForgejo opening(final FakeForgejo forge) {
        return forge.only(REPOSITORY)
                .repository(repository(REPOSITORY, "main"))
                .branch("porelo/t", branch(BRANCH_HEAD, "Fix the login\n"))
                .expect("createPull", "porelo/t into main titled Fix the login");
    }

    /** Jobs leg 1 to leg n of a matrix, the one numbered failed (0 for none) failed. */
    private static List<ActionRunJob> legs(final int count, final int failed) {
        final List<ActionRunJob> jobs = new ArrayList<>();
        for (long leg = 1; leg <= count; leg++) {
            jobs.add(job(leg, "leg " + leg, leg == failed ? "failure" : "success"));
        }
        return jobs;
    }

    private static String zeros() {
        return "0".repeat(40);
    }

    /** A log of this many bytes, its last line the end. */
    static String generated(final int bytes) {
        final char[] body = new char[bytes];
        Arrays.fill(body, 'x');
        "END\n".getChars(0, 4, body, bytes - 4);
        return new String(body);
    }

    static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    static byte[] last(final byte[] all, final int most) {
        return all.length <= most ? all : Arrays.copyOfRange(all, all.length - most, all.length);
    }

    /** A successful job's log. */
    static final String SUCCESSFUL_LOG = "2026-10-24T18:19:50Z generated successful log\n";

    /** A failed job's log, longer than the tail, without a Maven summary. */
    static final String FAILED_LOG = failedLog();

    private static String failedLog() {
        final StringBuilder log = new StringBuilder();
        for (int line = 1; log.length() < 69_632; line++) {
            log.append("2026-10-24T18:20:00Z step ").append(line).append(" of the failing test\n");
        }
        return log.append("2026-10-24T18:20:01Z Job 'test' failed\n").toString();
    }

    /** A failed Maven job's log, its summary naming seven tests in error. */
    static final String MAVEN_LOG = mavenLog();

    private static String mavenLog() {
        final StringBuilder log = new StringBuilder();
        log.append("2026-11-09T23:09:49.4544785Z Runner received task 13 of job test\n")
                .append("2026-11-09T23:09:49.4630971Z [INFO] Results:\n")
                .append("2026-11-09T23:09:49.4632067Z [INFO] \n")
                .append("2026-11-09T23:09:49.4632423Z [ERROR] Errors: \n");
        for (final String test : TESTS) {
            log.append("2026-11-09T23:09:49.4632760Z [ERROR]   ")
                    .append(test)
                    .append(":209->call:87 » Varlink org.fuin.porelo.Tasks1.Failed\n");
        }
        return log.append("2026-11-09T23:09:49.4635004Z [INFO] \n")
                .append("2026-11-09T23:09:49.4635270Z [ERROR] Tests run: 52, ")
                .append("Failures: 0, Errors: 7, Skipped: 0\n")
                .append("2026-11-09T23:09:49.4644085Z Job 'test' failed\n")
                .toString();
    }
}
