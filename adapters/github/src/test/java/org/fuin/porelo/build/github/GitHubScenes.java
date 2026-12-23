package org.fuin.porelo.build.github;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Job;
import org.fuin.porelo.forge.github.model.PrivateUser;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullRequestBase;
import org.fuin.porelo.forge.github.model.PullRequestReview;
import org.fuin.porelo.forge.github.model.PullRequestSimple;
import org.fuin.porelo.forge.github.model.PullRequestSimpleHead;
import org.fuin.porelo.forge.github.model.Repository;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.forge.github.model.WorkflowRun;
import org.jspecify.annotations.Nullable;

/**
 * What the forge client answers in each published contract case, as fakes, and for a build case the
 * answer the adapter must give on them. The data follows what GitHub answered when the cases were
 * first recorded, cut to what the adapter reads.
 */
public final class GitHubScenes {

    /** The head of {@code main} in the {@code head} case. */
    static final String MAIN = "068ad307633718a7b9fdaf5381f9b8d53c3b87ec";

    /** The commit most build cases ask about. */
    static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    /** The commit whose build failed. */
    static final String RED = "e95e5cc23d1b979120b3ca160c40a32514f1bd8b";

    /** The commit whose build passed. */
    static final String GREEN = "3b29f5c2cb4f99760a92de863391ed1964e7f179";

    /** The commit of the {@code triggers} case. */
    static final String TRIGGERED = "997951a163827581d3e30bc8319584a65d4603cc";

    /** The commit of the {@code action-required} case. */
    static final String WAITING = "7759386cb7f4df607556bc6bf73713181a45c3d0";

    /** The commit of the {@code failed-tests} case. */
    static final String TESTED = "2665984cb97ee201e778d0bb91d5191ec0256be4";

    /** The review cases' pull request's head. */
    static final String HEAD = "ddb2cdaa1ee183a0c5a021a6a9145a3b8a53a7cf";

    /** The review cases' pull request's base, which is also its merge base. */
    static final String BASE = "80816f1cded6167373c9b41b162b5319de20eb20";

    /** The seven tests the {@code failed-tests} case's log names. */
    static final List<String> FAILED =
            List.of(
                    "StandInReplayTest.aCommentSentToGitHubAndAReadAtOnceBothFinish",
                    "StandInReplayTest.aCommentSentToGitHubIsOneResultThatGitHubsReplyJoins",
                    "StandInReplayTest.aCommentWhoseLineDiffersFromItsThreadIsHeldAndTheRunPartial",
                    "StandInReplayTest.aForgedReplyToIsRefusedAndNothingIsWritten",
                    "StandInReplayTest.aReplyToASentReplyGoesToItsRootOnGitHub",
                    "StandInReplayTest.aSentCommentThatGitHubReadsBackOddlyIsNotHeld",
                    "StandInReplayTest.pendingReadsGitHubAgainAfterItsPullRequestsWereStacked");

    private static final String FRONTEND = "porelo-ai/porelo-frontend";

    private static final String ADAPTERS = "porelo-ai/porelo-adapters";

    /**
     * One case's fakes and, for a build case, the answer expected on them.
     *
     * @param clients The fakes.
     * @param expected The head, {@code null} for an absent branch, the {@link Build} or the {@link
     *     BuildRefused}; {@code null} for a review case too, whose answer the case names.
     */
    public record Scene(FakeClients clients, @Nullable Object expected) {}

    private GitHubScenes() {}

    /**
     * Returns a case's scene.
     *
     * @param name The case's name.
     * @param token The token the case lends, or {@code null} when it names none to the adapter; the
     *     fakes then hold every call to the token the first one carries.
     * @return The scene.
     * @throws IllegalArgumentException For a case no scene is written for.
     */
    public static Scene scene(final String name, final @Nullable String token) {
        final FakeClients clients = new FakeClients(FakedCase.WEB, FakedCase.API);
        clients.rest.guard.token = token;
        final FakeGitHub rest = clients.rest;
        final @Nullable Object expected = build(name, rest);
        if (expected != NONE) {
            return new Scene(clients, expected);
        }
        if (name.startsWith("issues-")) {
            // Its board is set up by the scenes beside the tracker.
            rest.guard.repository = null;
        } else if (!GitHubServiceScenes.apply(name, clients)) {
            review(name, clients, token == null ? "" : token);
        }
        return new Scene(clients, null);
    }

    /** Marks a case that is no build case. */
    private static final Object NONE = new Object();

    private static @Nullable Object build(final String name, final FakeGitHub rest) {
        rest.guard.repository = FRONTEND;
        return switch (name) {
            case "head" -> {
                rest.refs.put(FRONTEND + "/heads/main", MAIN);
                yield MAIN;
            }
            case "absent-branch" -> {
                rest.repositories.put(FRONTEND, "main");
                yield null;
            }
            case "no-repository" -> {
                rest.guard.repository = "porelo-ai/no-such-repository-for-the-suite";
                yield new BuildRefused(BuildRefused.Reason.NO_SUCH_REPOSITORY, "");
            }
            case "credential-refused" -> {
                rest.failing.put("ref", failure(FailureKind.CREDENTIAL_REFUSED, null));
                yield new BuildRefused(BuildRefused.Reason.CREDENTIAL_REFUSED, "");
            }
            case "rate-limited" -> {
                rest.failing.put(
                        "runsUpTo", failure(FailureKind.RATE_LIMITED, Duration.ofSeconds(30)));
                yield new BuildRefused(BuildRefused.Reason.RATE_LIMITED, "", 30);
            }
            case "primary-rate-limited" -> {
                // GitHub naming no time to wait: a minute.
                rest.failing.put("runsUpTo", failure(FailureKind.RATE_LIMITED, null));
                yield new BuildRefused(BuildRefused.Reason.RATE_LIMITED, "", 60);
            }
            case "unreachable" -> {
                rest.failing.put("runsUpTo", failure(FailureKind.UNAVAILABLE, null));
                yield new BuildRefused(BuildRefused.Reason.UNREACHABLE, "");
            }
            case "no-build" -> Build.unknown("no build");
            case "queued" -> {
                rest.runs.put(
                        COMMIT,
                        List.of(
                                FakeGitHub.run(2, "Build", "queued", null, "push"),
                                FakeGitHub.run(3, "Build", "queued", null, "pull_request")));
                yield new Build(
                        Build.QUEUED,
                        List.of(),
                        "",
                        List.of(
                                new Build.Run("Build", "queued", "push", "2"),
                                new Build.Run("Build", "queued", "pull_request", "3")));
            }
            case "running" -> {
                rest.runs.put(
                        COMMIT, List.of(FakeGitHub.run(2, "Build", "in_progress", null, "push")));
                yield new Build(
                        Build.RUNNING,
                        List.of(),
                        "",
                        List.of(new Build.Run("Build", "in_progress", "push", "2")));
            }
            case "cancelled" -> {
                rest.runs.put(
                        COMMIT,
                        List.of(FakeGitHub.run(1, "Build", "completed", "cancelled", "push")));
                rest.jobs.put(
                        1L,
                        List.of(FakeGitHub.job(10, 1, "Linux", "completed", "cancelled", null)));
                yield new Build(
                        Build.CANCELLED,
                        List.of(new Build.Job("Build / Linux", "cancelled", null, "1", null, null)),
                        "",
                        List.of(new Build.Run("Build", "cancelled", "push", "1")));
            }
            case "failed", "logs-failure" -> red(rest, true);
            case "logs-none" -> red(rest, false);
            case "passed" -> green(rest, false);
            case "logs-all" -> green(rest, true);
            case "log-tail" -> logTail(rest);
            case "many-jobs" -> manyJobs(rest);
            case "shared-logs" -> sharedLogs(rest);
            case "many-runs" -> manyRuns(rest);
            case "triggers" -> triggers(rest);
            case "action-required" -> {
                rest.guard.repository = "porelo-ai/porelo-buildtools";
                rest.runs.put(
                        WAITING,
                        List.of(
                                FakeGitHub.run(
                                        42582942495L,
                                        "Build",
                                        "completed",
                                        "action_required",
                                        "pull_request"),
                                FakeGitHub.run(
                                        42582942345L,
                                        "Shared rules check",
                                        "completed",
                                        "action_required",
                                        "pull_request")));
                // A run waiting for someone to let it run is no verdict.
                yield Build.unknown("action required");
            }
            case "failed-tests" -> failedTests(rest);
            default -> NONE;
        };
    }

    /** The red commit's one run, whose Windows leg failed. */
    private static Build red(final FakeGitHub rest, final boolean logs) {
        final long run = 40105516390L;
        rest.runs.put(RED, List.of(FakeGitHub.run(run, "Build", "completed", "failure", "push")));
        final String failing = "Windows: the build failed\n[ERROR] BUILD FAILURE\n";
        final List<Object[]> legs =
                List.of(
                        new Object[] {120906272787L, "Linux", "success"},
                        new Object[] {120906272964L, "Whether the leased leg is proven", "success"},
                        new Object[] {120906273007L, "Windows", "failure"},
                        new Object[] {120906394590L, "Test against a leased machine", "skipped"},
                        new Object[] {
                            120908845473L,
                            "Prove the packages install (ubuntu:26.04,"
                                    + " ubuntu:26.04@sha256:f144425ff09be612d6d9ad965196e9cdc23"
                        },
                        new Object[] {
                            120908845482L,
                            "Prove the packages install (debian:13,"
                                    + " debian:13@sha256:913f6706df59a68922d1dd08f78c2476560a8d367"
                        },
                        new Object[] {
                            120908845495L,
                            "Prove the packages install (fedora:43,"
                                    + " fedora:43@sha256:a651ddf48ea28a06ed4e1e6519f51c9f47e7a5a13"
                        },
                        new Object[] {
                            120908845497L,
                            "Prove the packages install (fedora:44,"
                                    + " fedora:44@sha256:43b29f65a41eb9c35e1cd5323e3bdf3b655c2357a"
                        },
                        new Object[] {120910287412L, "Publish to Artifactory", "skipped"});
        final List<Job> jobs = new ArrayList<>();
        final List<Build.Job> expected = new ArrayList<>();
        for (final Object[] leg : legs) {
            final long id = (Long) leg[0];
            final String result = leg.length > 2 ? (String) leg[2] : "success";
            jobs.add(FakeGitHub.job(id, run, (String) leg[1], "completed", result, null));
            final boolean failed = "failure".equals(result);
            if (failed) {
                rest.logs.put(id, failing);
            }
            expected.add(
                    new Build.Job(
                            "Build / " + leg[1],
                            result,
                            failed && logs ? bytes(failing) : null,
                            Long.toString(run),
                            null,
                            null));
        }
        rest.jobs.put(run, jobs);
        return new Build(
                Build.FAILURE,
                expected,
                "",
                List.of(new Build.Run("Build", "failure", "push", Long.toString(run))));
    }

    /** The green commit's one run, every leg passed. */
    private static Build green(final FakeGitHub rest, final boolean logs) {
        final long run = 40096309364L;
        rest.runs.put(GREEN, List.of(FakeGitHub.run(run, "Build", "completed", "success", "push")));
        final List<Object[]> legs =
                List.of(
                        new Object[] {120879192410L, "Whether the leased leg is proven"},
                        new Object[] {120879192548L, "Linux"},
                        new Object[] {120879192632L, "Windows"},
                        new Object[] {120879288863L, "Test against a leased machine"},
                        new Object[] {120881677996L, "Prove the packages install (fedora:44)"},
                        new Object[] {120881677998L, "Prove the packages install (fedora:43)"},
                        new Object[] {120881678014L, "Prove the packages install (debian:13)"},
                        new Object[] {120881678049L, "Prove the packages install (ubuntu:26.04)"},
                        new Object[] {120883125415L, "Publish to Artifactory"});
        final List<Job> jobs = new ArrayList<>();
        final List<Build.Job> expected = new ArrayList<>();
        for (final Object[] leg : legs) {
            final long id = (Long) leg[0];
            final String log = "generated green job " + id + "\n";
            rest.logs.put(id, log);
            jobs.add(FakeGitHub.job(id, run, (String) leg[1], "completed", "success", null));
            expected.add(
                    new Build.Job(
                            "Build / " + leg[1],
                            "success",
                            logs ? bytes(log) : null,
                            Long.toString(run),
                            null,
                            null));
        }
        rest.jobs.put(run, jobs);
        return new Build(
                Build.SUCCESS,
                expected,
                "",
                List.of(new Build.Run("Build", "success", "push", Long.toString(run))));
    }

    /** One failed job whose log is four times the tail. */
    private static Build logTail(final FakeGitHub rest) {
        rest.runs.put(COMMIT, List.of(FakeGitHub.run(1, "Build", "completed", "failure", "push")));
        rest.jobs.put(1L, List.of(FakeGitHub.job(10, 1, "unit", "completed", "failure", null)));
        final StringBuilder log = new StringBuilder();
        for (int line = 0; log.length() < 4 * Build.TAIL; line++) {
            log.append("line ").append(line).append(" of the unit leg\n");
        }
        log.append("the unit leg failed\n");
        rest.logs.put(10L, log.toString());
        final byte[] whole = bytes(log.toString());
        return new Build(
                Build.FAILURE,
                List.of(
                        new Build.Job(
                                "Build / unit",
                                "failure",
                                Arrays.copyOfRange(whole, whole.length - Build.TAIL, whole.length),
                                "1",
                                null,
                                null)),
                "",
                List.of(new Build.Run("Build", "failure", "push", "1")));
    }

    /** More jobs than a build names; the last one failed and is kept before the others. */
    private static Build manyJobs(final FakeGitHub rest) {
        final int legs = Build.MOST_JOBS + 10;
        rest.runs.put(COMMIT, List.of(FakeGitHub.run(1, "Matrix", "completed", "failure", "push")));
        final List<Job> jobs = new ArrayList<>();
        final List<Build.Job> expected = new ArrayList<>();
        for (int leg = 1; leg <= legs; leg++) {
            final boolean last = leg == legs;
            jobs.add(
                    FakeGitHub.job(
                            leg, 1, "leg " + leg, "completed", last ? "failure" : "success", null));
            if (last) {
                rest.logs.put((long) leg, "the last leg failed\n");
                expected.add(
                        new Build.Job(
                                "Matrix / leg " + leg,
                                "failure",
                                bytes("the last leg failed\n"),
                                "1",
                                null,
                                null));
            } else if (leg < Build.MOST_JOBS) {
                expected.add(
                        new Build.Job("Matrix / leg " + leg, "success", null, "1", null, null));
            }
        }
        rest.jobs.put(1L, jobs);
        return new Build(
                Build.FAILURE,
                expected,
                "",
                List.of(new Build.Run("Matrix", "failure", "push", "1")));
    }

    /** Fifty legs whose tails together are more than a build carries. */
    private static Build sharedLogs(final FakeGitHub rest) {
        final int legs = Math.min(50, Build.MOST_JOBS);
        rest.runs.put(COMMIT, List.of(FakeGitHub.run(1, "Matrix", "completed", "success", "push")));
        final List<Job> jobs = new ArrayList<>();
        final List<Build.Job> expected = new ArrayList<>();
        for (int leg = 1; leg <= legs; leg++) {
            final String log = ("leg " + leg + " ").repeat(1).concat("x".repeat(65555 - 8)) + "\n";
            rest.logs.put((long) leg, log);
            jobs.add(FakeGitHub.job(leg, 1, "leg " + leg, "completed", "success", null));
            final byte[] whole = bytes(log);
            expected.add(
                    new Build.Job(
                            "Matrix / leg " + leg,
                            "success",
                            Arrays.copyOfRange(
                                    whole, Math.max(0, whole.length - Build.TAIL), whole.length),
                            "1",
                            null,
                            null));
        }
        rest.jobs.put(1L, jobs);
        // The build's own constructor shares the budget among the tails.
        return new Build(
                Build.SUCCESS,
                expected,
                "",
                List.of(new Build.Run("Matrix", "success", "push", "1")));
    }

    /** More runs than a build names, all queued. */
    private static Build manyRuns(final FakeGitHub rest) {
        final List<WorkflowRun> runs = new ArrayList<>();
        final List<Build.Run> expected = new ArrayList<>();
        for (int run = 1; run <= Build.MOST_RUNS + 10; run++) {
            runs.add(FakeGitHub.run(run, "workflow " + run, "queued", null, "push"));
            if (run <= Build.MOST_RUNS) {
                expected.add(
                        new Build.Run("workflow " + run, "queued", "push", Integer.toString(run)));
            }
        }
        rest.runs.put(COMMIT, runs);
        return new Build(Build.QUEUED, List.of(), "", expected);
    }

    /** A scheduled run and a pushed one, each with its trigger and its job's page. */
    private static Build triggers(final FakeGitHub rest) {
        rest.guard.repository = ADAPTERS;
        final long scheduled = 41298055478L;
        final long pushed = 41289974631L;
        final String check = page(ADAPTERS, 124822991272L);
        final String build = page(ADAPTERS, 124799004216L);
        rest.runs.put(
                TRIGGERED,
                List.of(
                        FakeGitHub.run(
                                scheduled,
                                "Shared rules check",
                                "completed",
                                "success",
                                "schedule"),
                        FakeGitHub.run(pushed, "Build", "completed", "success", "push")));
        rest.jobs.put(
                scheduled,
                List.of(
                        FakeGitHub.job(
                                124822991272L, scheduled, "check", "completed", "success", check)));
        rest.jobs.put(
                pushed,
                List.of(
                        FakeGitHub.job(
                                124799004216L,
                                pushed,
                                "Build, packages and publish",
                                "completed",
                                "success",
                                build)));
        return new Build(
                Build.SUCCESS,
                List.of(
                        new Build.Job(
                                "Shared rules check / check",
                                "success",
                                null,
                                Long.toString(scheduled),
                                null,
                                check),
                        new Build.Job(
                                "Build / Build, packages and publish",
                                "success",
                                null,
                                Long.toString(pushed),
                                null,
                                build)),
                "",
                List.of(
                        new Build.Run(
                                "Shared rules check",
                                "success",
                                "schedule",
                                Long.toString(scheduled)),
                        new Build.Run("Build", "success", "push", Long.toString(pushed))));
    }

    /** A failed Maven build whose log names the tests that failed. */
    private static Build failedTests(final FakeGitHub rest) {
        rest.guard.repository = ADAPTERS;
        final long run = 41221215415L;
        final long job = 124796177250L;
        final String page = page(ADAPTERS, job);
        rest.runs.put(
                TESTED, List.of(FakeGitHub.run(run, "Build", "completed", "failure", "push")));
        rest.jobs.put(
                run,
                List.of(
                        FakeGitHub.job(
                                job,
                                run,
                                "Build, packages and publish",
                                "completed",
                                "failure",
                                page)));
        final StringBuilder log = new StringBuilder();
        log.append("2026-11-20T10:00:00.0000000Z [INFO] Running StandInReplayTest\n");
        log.append("2026-11-20T10:00:01.0000000Z [INFO] \n");
        log.append("2026-11-20T10:00:01.0000000Z [INFO] Results:\n");
        log.append("2026-11-20T10:00:01.0000000Z [INFO] \n");
        log.append("2026-11-20T10:00:01.0000000Z [ERROR] Errors: \n");
        int line = 209;
        for (final String test : FAILED) {
            log.append("2026-11-20T10:00:01.0000000Z [ERROR]   ")
                    .append(test)
                    .append(':')
                    .append(line++)
                    .append("->StandInReplayTest.read:90 » IllegalState stand-in\n");
        }
        log.append("2026-11-20T10:00:01.0000000Z [INFO] \n");
        log.append(
                "2026-11-20T10:00:01.0000000Z [ERROR] Tests run: 52, Failures: 0, Errors: 7,"
                        + " Skipped: 0\n");
        log.append("2026-11-20T10:00:02.0000000Z [INFO] BUILD FAILURE\n");
        rest.logs.put(job, log.toString());
        return new Build(
                Build.FAILURE,
                List.of(
                        new Build.Job(
                                "Build / Build, packages and publish",
                                "failure",
                                bytes(log.toString()),
                                Long.toString(run),
                                FAILED,
                                page)),
                "",
                List.of(new Build.Run("Build", "failure", "push", Long.toString(run))));
    }

    /** A job's page on the faked forge's web host. */
    private static String page(final String repository, final long job) {
        return FakedCase.WEB + repository + "/job/" + job;
    }

    private static void review(final String name, final FakeClients clients, final String token) {
        final FakeGitHub rest = clients.rest;
        final FakeGitHubThreads threads = clients.threads;
        rest.guard.repository = "fixture-org/fixture-repo";
        final Conversations conversation = Conversations.sample();
        if (!name.equals("comments-span")) {
            // On one line, which every forge can show; a thread over several has its own case.
            onOneLine(conversation.note(101));
            onOneLine(conversation.note(102));
        }
        switch (name) {
            case "comments-pending" -> {
                final Conversations.Note mine =
                        Conversations.note(901, "src/main/java/Gate.java", null, 12, "RIGHT", 101L);
                mine.pending = true;
                mine.listed = false;
                conversation.strand("PRRT_1").notes.add(mine);
                final Conversations.Note draft =
                        Conversations.note(902, "src/main/java/Gate.java", null, 20, "RIGHT", null);
                draft.pending = true;
                draft.listed = false;
                conversation.strands.add(
                        Conversations.strand(
                                "PRRT_pending", false, "src/main/java/Gate.java", "RIGHT", draft));
            }
            case "comments-held-bidi" -> conversation.note(202).body = "Agreed‮.";
            case "comments-held-zero-width" -> conversation.note(202).body = "Agreed​.";
            case "comments-cut-off" -> conversation.strand("PRRT_1").more = true;
            case "comments-outside-profile" -> {
                final Conversations.Note file =
                        Conversations.note(301, "README.md", null, null, "RIGHT", null);
                file.file = true;
                conversation.notes.add(file);
                conversation.strands.add(
                        Conversations.strand("PRRT_file", false, "README.md", "RIGHT", file));
            }
            case "post-lost-answer" ->
                    rest.failing.put(
                            "createReviewComment",
                            failure(FailureKind.WRITE_OUTCOME_UNKNOWN, null));
            case "reply" ->
                    rest.beforeAnswer =
                            call -> {
                                if (call.method().equals("replyReviewComment")
                                        && !call.arguments().contains(101L)) {
                                    throw failure(FailureKind.NOT_FOUND, null);
                                }
                            };
            case "post-lines" ->
                    rest.beforeAnswer =
                            call -> {
                                if (call.method().equals("createReviewComment")
                                        && !call.arguments().containsAll(List.of(10, 12))) {
                                    throw failure(FailureKind.REFUSED, null);
                                }
                            };
            case "reply-unknown-thread" ->
                    rest.failing.put("replyReviewComment", failure(FailureKind.NOT_FOUND, null));
            case "reply-lost-answer" ->
                    rest.failing.put(
                            "replyReviewComment", failure(FailureKind.WRITE_OUTCOME_UNKNOWN, null));
            case "resolve-open" -> conversation.strand("PRRT_2").resolved = false;
            case "resolve-lost-answer" -> {
                conversation.strand("PRRT_2").resolved = false;
                threads.failing.put(
                        "resolveReviewThread", failure(FailureKind.WRITE_OUTCOME_UNKNOWN, null));
            }
            case "resolve-unknown-partial" -> conversation.strand("PRRT_1").noIds = true;
            case "token-error" ->
                    // The client's words may carry what was sent; the answer never does.
                    rest.failing.put(
                            "pull",
                            GitHubException.of(
                                    FailureKind.REFUSED,
                                    "GitHub refused the request sent with " + token,
                                    null));
            case "token-refused" ->
                    rest.failing.put("pull", failure(FailureKind.CREDENTIAL_REFUSED, null));
            case "account-refused" ->
                    rest.failing.put("user", failure(FailureKind.CREDENTIAL_REFUSED, null));
            case "account-no-account" ->
                    rest.failing.put(
                            "user",
                            GitHubException.refused(403, "Resource not accessible by integration"));
            case "pull-request-opened", "pull-request-refused" -> {
                opening(rest);
                if (name.equals("pull-request-refused")) {
                    rest.failing.put("createPull", failure(FailureKind.CREDENTIAL_REFUSED, null));
                }
            }
            case "pull-request-open" -> {
                opening(rest);
                rest.openFrom.put(
                        "fixture-org:porelo/t",
                        List.of(Models.of(PullRequestSimple.class, "number", 1, "state", "open")));
            }
            default -> {
                // The conversation as it is.
            }
        }
        pullRequest(FakedCase.WEB, rest, threads, conversation);
    }

    private static void onOneLine(final Conversations.Note note) {
        note.startLine = null;
        note.startSide = null;
    }

    /** The repository a pull request is opened in, whose branch's newest commit has a subject. */
    static void opening(final FakeGitHub rest) {
        rest.guard.repository = "fixture-org/fixture-repo";
        rest.repositories.put("fixture-org/fixture-repo", "main");
        rest.baseMessage = "Fix the login\n\nWith a body.";
    }

    /**
     * Sets up the review cases' open pull request 11 on an instance, its reviews, its conversation
     * and the account.
     *
     * @param web The instance's web root.
     * @param rest The REST fake.
     * @param threads The GraphQL fake.
     * @param conversation The conversation.
     */
    static void pullRequest(
            final String web,
            final FakeGitHub rest,
            final FakeGitHubThreads threads,
            final Conversations conversation) {
        final String repository = web + "fixture-org/fixture-repo";
        rest.pulls.put(
                11L,
                Models.of(
                        PullRequest.class,
                        "number",
                        11,
                        "state",
                        PullRequest.StateEnum.OPEN,
                        "merged",
                        false,
                        "head",
                        Models.of(
                                PullRequestSimpleHead.class,
                                "ref",
                                "forge-client-bbd1c0eb-61e9-4179-9ad5-8f01a3af1f5a",
                                "sha",
                                HEAD,
                                "repo",
                                Models.of(Repository.class, "htmlUrl", URI.create(repository))),
                        "base",
                        Models.of(PullRequestBase.class, "ref", "main", "sha", BASE)));
        rest.mergeBase = BASE;
        rest.reviews.add(
                new Page<>(
                        List.of(
                                review(5768488058L, 3, "APPROVED"),
                                review(5768488376L, 3, "COMMENTED"),
                                review(5768488731L, 1, "COMMENTED")),
                        false));
        rest.comments.add(new Page<>(conversation.rest(), false));
        threads.threads = new ArrayList<>(conversation.threads());
        rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
    }

    private static PullRequestReview review(final long id, final long user, final String state) {
        return Models.of(
                PullRequestReview.class,
                "id",
                id,
                "user",
                Models.of(SimpleUser.class, "id", user, "login", "user-" + user),
                "state",
                state,
                "commitId",
                HEAD);
    }

    private static GitHubException failure(final FailureKind kind, final @Nullable Duration delay) {
        return GitHubException.of(kind, "the fake fails with " + kind, delay);
    }

    private static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
