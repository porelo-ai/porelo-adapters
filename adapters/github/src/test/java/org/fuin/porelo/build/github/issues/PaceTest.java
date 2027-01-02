package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GraphQlCost;
import org.fuin.porelo.forge.github.RateLimit;
import org.fuin.porelo.forge.http.Before;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests the pace of GitHub's rate limit the issues service keeps between calls. */
class PaceTest {

    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");

    private static final String WEB = "https://github.com/";

    /** A clock a test's waits move on. */
    private static final class MovingClock extends Clock {

        private Instant now = NOW;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void pass(final Duration wait) {
            now = now.plus(wait);
        }
    }

    private final MovingClock clock = new MovingClock();

    private final List<Instant> sent = new ArrayList<>();

    private final Pace pace = new Pace(clock, LimitFactors.DEFAULT, clock::pass);

    /** A call of one token at github.com whose deadline lies far beyond every wait. */
    private final IssueCall call = call(WEB, "token-a", NOW.plus(Duration.ofDays(1)));

    private static IssueCall call(final String web, final String token, final Instant deadline) {
        final FakeGitHub rest = new FakeGitHub(web);
        return new IssueCall(web, token, rest, new FakeGitHubProjects(rest.guard), deadline);
    }

    /** {@return the call of the same token and instance with another deadline} */
    private static IssueCall until(final Instant deadline) {
        return call(WEB, "token-a", deadline);
    }

    private final Supplier<String> sending =
            () -> {
                sent.add(clock.instant());
                return "answered";
            };

    private static GitHubException rateLimited(final @Nullable Duration wait) {
        return GitHubException.of(FailureKind.RATE_LIMITED, "slow down", wait);
    }

    private static Supplier<String> failing(final GitHubException failure) {
        return () -> {
            throw failure;
        };
    }

    private static void assertRateLimited(final Runnable request, final long seconds) {
        assertThatThrownBy(request::run)
                .as("answered RateLimited")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("the contract's error")
                                    .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds())
                                    .as("the wait left")
                                    .isEqualTo(seconds);
                        });
    }

    private static void assertUnreachable(final Runnable request) {
        assertThatThrownBy(request::run)
                .as("answered Unreachable")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("the call's own time is spent, nothing was sent")
                                        .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE));
    }

    @Test
    void theCostOfAPageOfItemStampsIsTakenAsGitHubNamedIt() {
        // Harm: a walk of a board's stamps paced as if it cost nothing, so it runs into the limit.
        final GraphQlCost cost = new GraphQlCost(2, 4321, Instant.EPOCH);
        final GitHubGraphQl.ItemStamps stamps =
                new GitHubGraphQl.ItemStamps(
                        List.of(), new GitHubGraphQl.PageInfo(false, null), cost, 0);

        assertThat(Pace.cost(stamps))
                .as("the points and what is left, as the answer says")
                .isEqualTo(cost);
    }

    @Test
    void theCostOfAPageOfItemValuesAndOfALookIsTakenAsGitHubNamedIt() {
        // Harm: the ranges a hard refresh reads side by side paced as if they cost nothing, so
        // together they run into the limit.
        final GraphQlCost cost = new GraphQlCost(3, 1234, Instant.EPOCH);
        final GitHubGraphQl.ProjectItemValues values =
                new GitHubGraphQl.ProjectItemValues(
                        List.of(), new GitHubGraphQl.PageInfo(false, null), cost, 0);
        final GitHubGraphQl.Look look =
                new GitHubGraphQl.Look(
                        Instant.EPOCH, 0, List.of(), false, Map.of(), Map.of(), cost, null);

        assertThat(Pace.cost(values)).as("a page of item values").isEqualTo(cost);
        assertThat(Pace.cost(look)).as("a look").isEqualTo(cost);
    }

    @Test
    void aSpentLimitIsAnsweredWithItsWaitAndNoRequestUntilItEnds() {
        // Harm: requests sent into a spent limit, which GitHub counts against the token and may
        // answer by blocking it longer.
        final GitHubException refusal = rateLimited(Duration.ofSeconds(120));
        assertThatThrownBy(() -> pace.read(call, failing(refusal)))
                .as("GitHub's refusal, its own failure kept as the cause")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused ->
                                assertThat(refused.detail())
                                        .as("GitHub's own words passed on")
                                        .contains("slow down"))
                .hasCause(refusal);

        clock.pass(Duration.ofSeconds(20));
        assertRateLimited(() -> pace.read(call, sending), 100);
        assertRateLimited(() -> pace.write(call, sending, 0), 100);
        assertThat(sent).as("no request while the limit is spent").isEmpty();

        clock.pass(Duration.ofSeconds(100));
        assertThat(pace.read(call, sending)).as("the wait ended").isEqualTo("answered");
    }

    @Test
    void aWaitGitHubDidNotNameFollowsTheRetriesFactor() {
        // Harm: a refusal without a wait answered with none, so Porelo asks again at once, or a
        // slow setup's longer pauses ignored.
        final Pace slow = new Pace(clock, LimitFactors.parse("retries=2.0"), clock::pass);

        assertRateLimited(() -> slow.read(call, failing(rateLimited(Duration.ZERO))), 120);
    }

    @Test
    void aRefusalWithoutAWaitRepeatedRightAfterItsHoldDoublesTheHold() {
        // Harm: GitHub's secondary limit renewed every minute by the burst that waits it out, so
        // the
        // adapter never leaves it.
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 60);
        clock.pass(Duration.ofSeconds(60));
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 120);
        clock.pass(Duration.ofSeconds(120));
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 240);
        clock.pass(Duration.ofSeconds(240));

        assertThat(pace.read(call, sending)).as("an answer after the hold").isEqualTo("answered");
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 60);
    }

    @Test
    void afterAHoldOneRequestGoesAloneUntilGitHubAnswersIt() {
        // Harm: every waiting read sent at once the moment a hold ends, the burst that renews it.
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 60);
        clock.pass(Duration.ofSeconds(60));
        final List<String> during = new ArrayList<>();

        pace.read(
                call,
                () -> {
                    assertRateLimited(() -> during.add(pace.read(call, sending)), 1);
                    return "first";
                });

        assertThat(during).as("nothing sent beside the first").isEmpty();
        assertThat(pace.read(call, sending)).as("all go once it answered").isEqualTo("answered");
    }

    @Test
    void afterAHoldALookGoesAsOneUnitNeverTrickledRequestByRequest() {
        // Harm: the lists of a poll after a hold refused one by one but the first, so the poll
        // fails again and the caller waits once more for nothing.
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 60);
        clock.pass(Duration.ofSeconds(60));
        final List<String> during = new ArrayList<>();

        Pace.oneLook(
                () ->
                        pace.read(
                                call,
                                () -> {
                                    during.add(pace.read(call, sending));
                                    return "first";
                                }));

        assertThat(during).as("the look's other request went with the first").hasSize(1);
    }

    @Test
    void theRefusalsOfOneBurstAfterAHoldDoubleTheHoldOnceNeverPerRequest() {
        // Harm: a look of many requests sent together after a hold, each refused with no wait,
        // doubles the hold once per request, so one burst holds the token for an hour.
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 60);
        clock.pass(Duration.ofSeconds(60));

        Pace.oneLook(
                () ->
                        pace.read(
                                call,
                                () -> {
                                    assertRateLimited(
                                            () ->
                                                    pace.read(
                                                            call,
                                                            () -> {
                                                                // Begun together, refused after.
                                                                assertRateLimited(
                                                                        () ->
                                                                                pace.read(
                                                                                        call,
                                                                                        failing(
                                                                                                rateLimited(
                                                                                                        Duration
                                                                                                                .ZERO))),
                                                                        120);
                                                                throw rateLimited(Duration.ZERO);
                                                            }),
                                            120);
                                    return "first";
                                }));
    }

    @Test
    void theThreadsALookStartsGoWithItAfterAHold() {
        // Harm: the requests a look sends from its worker threads refused one by one after a
        // hold, as if each were a look of its own, so the poll fails again for nothing.
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 60);
        clock.pass(Duration.ofSeconds(60));
        final List<String> during = new java.util.concurrent.CopyOnWriteArrayList<>();

        Pace.oneLook(
                () ->
                        pace.read(
                                call,
                                () -> {
                                    try (var workers =
                                            java.util.concurrent.Executors
                                                    .newVirtualThreadPerTaskExecutor()) {
                                        workers.submit(() -> during.add(pace.read(call, sending)));
                                    }
                                    return "first";
                                }));

        assertThat(during).as("the worker's request went with the look").hasSize(1);
    }

    @Test
    void aThreadThatOutlivesItsLookSendsAsItselfNeverAsThatEndedLook() throws Exception {
        // Harm: two threads a look started and that live on after it still pass as one look, so
        // after a hold both go where only one request may.
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch inFirst =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        final java.util.concurrent.atomic.AtomicReference<Object> second =
                new java.util.concurrent.atomic.AtomicReference<>();
        try {
            final java.util.concurrent.Future<?>[] tasks = new java.util.concurrent.Future<?>[2];
            Pace.oneLook(
                    () -> {
                        tasks[0] =
                                pool.submit(
                                        () -> {
                                            go.await();
                                            return pace.read(
                                                    call,
                                                    () -> {
                                                        inFirst.countDown();
                                                        try {
                                                            release.await();
                                                        } catch (final InterruptedException e) {
                                                            Thread.currentThread().interrupt();
                                                        }
                                                        return "first";
                                                    });
                                        });
                        tasks[1] =
                                pool.submit(
                                        () -> {
                                            try {
                                                inFirst.await();
                                                second.set(pace.read(call, sending));
                                            } catch (final RuntimeException e) {
                                                second.set(e);
                                            } finally {
                                                release.countDown();
                                            }
                                            return null;
                                        });
                        return null;
                    });
            assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 60);
            clock.pass(Duration.ofSeconds(60));
            go.countDown();
            tasks[0].get(5, java.util.concurrent.TimeUnit.SECONDS);
            tasks[1].get(5, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(second.get())
                .as("the second thread waits its turn after the hold")
                .isInstanceOf(ForgeIssuesRefused.class);
    }

    @Test
    void aWaitLongerThanAnHourHoldsAnHour() {
        // Harm: a malformed wait holding the adapter for days, or overflowing the clock.
        assertRateLimited(
                () -> pace.read(call, failing(rateLimited(Duration.ofSeconds(Long.MAX_VALUE)))),
                Pace.MOST_HOLD.toSeconds());
    }

    @Test
    void anAnswerWithNoRequestsLeftHoldsUntilGitHubsWindowStartsAnew() {
        // Harm: the next request sent into a limit GitHub already said is spent.
        final Conditional<String> last =
                new Conditional<>(
                        "page",
                        "\"t\"",
                        true,
                        new RateLimit(5000L, 0L, NOW.plusSeconds(600), null),
                        null);
        pace.read(call, () -> last);

        assertThat(pace.remaining(call)).as("the requests GitHub said are left").isZero();
        assertRateLimited(() -> pace.read(call, sending), 600);
        assertThat(sent).as("no request sent").isEmpty();
    }

    @Test
    void anAnswerToARequestBegunBeforeARefusalDoesNotEndTheHold() {
        // Harm: a slow answer from before the refusal lifts the hold, and requests go into the
        // spent limit again.
        final Conditional<String> older =
                new Conditional<>(
                        "page", "\"t\"", true, new RateLimit(5000L, 4999L, null, null), null);

        pace.read(
                call,
                () -> {
                    assertRateLimited(
                            () -> pace.read(call, failing(rateLimited(Duration.ofSeconds(60)))),
                            60);
                    return older;
                });

        assertRateLimited(() -> pace.read(call, sending), 60);
    }

    @Test
    void theFirstFiveWritesGoAtOnceAndEachLaterOneASecondApart() {
        // Harm: writes sent faster than GitHub's secondary limit takes, refused as sent too
        // quickly, or a single move kept waiting.
        for (int write = 0; write < 8; write++) {
            pace.write(call, sending, 0);
        }

        assertThat(sent)
                .as("a burst of five, then one a second")
                .containsExactly(
                        NOW,
                        NOW,
                        NOW,
                        NOW,
                        NOW,
                        NOW.plusSeconds(1),
                        NOW.plusSeconds(2),
                        NOW.plusSeconds(3));
        assertThat(call.meter().paced())
                .as("the three waits for a turn, told apart from GitHub's own time")
                .isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void theWritesOfTwoBoardsUnderOneTokenShareOneBurstAndOneSecondBetween() {
        // Harm: two boards written side by side send twice what GitHub allows, which then refuses
        // both.
        final IssueCall other = call(WEB, "token-a", NOW.plus(Duration.ofDays(1)));
        for (int write = 0; write < 5; write++) {
            pace.write(call, sending, 0);
            pace.withLimits(LimitFactors.DEFAULT).write(other, sending, 0);
        }

        assertThat(sent.stream().filter(NOW::equals).count())
                .as("writes of both that went at once")
                .isEqualTo(Pace.BURST);
        assertThat(sent.getLast())
                .as("the tenth of both, a second after each one before it")
                .isEqualTo(NOW.plusSeconds(5));
    }

    @Test
    void theBurstFillsAgainWhileThePaceStandsIdle() {
        // Harm: a pace that never forgets its last writes, keeping every later move waiting.
        for (int write = 0; write < 8; write++) {
            pace.write(call, sending, 0);
        }
        clock.pass(Duration.ofMinutes(1));
        final Instant idle = clock.instant();
        sent.clear();

        for (int write = 0; write < 5; write++) {
            pace.write(call, sending, 0);
        }

        assertThat(sent).as("five at once again").containsOnly(idle);
    }

    @Test
    void contentCreatedStaysAtMostEightyInAnyMinute() {
        // Harm: issues or comments created past GitHub's 80 a minute, which it refuses. The
        // writes stand no spacing apart here, so only the window holds them.
        final Pace unspaced = new Pace(clock, LimitFactors.DEFAULT, clock::pass, Duration.ZERO);

        for (int write = 0; write < 200; write++) {
            unspaced.write(call, sending, 1);
        }

        assertThat(sent).as("every create sent").hasSize(200);
        for (final Instant end : sent) {
            assertThat(
                            sent.stream()
                                    .filter(
                                            at ->
                                                    at.isAfter(end.minus(Pace.CREATE_WINDOW))
                                                            && !at.isAfter(end)))
                    .as("the creates in the minute up to " + end)
                    .hasSizeLessThanOrEqualTo(Pace.CREATES);
        }
        assertThat(sent.get(Pace.CREATES))
                .as("the 81st waits until the first leaves the window")
                .isEqualTo(NOW.plus(Pace.CREATE_WINDOW));
    }

    /** Creates contents one by one, far enough apart that the minute's window never holds one. */
    private void createSpaced(final Pace paced, final int contents) {
        for (int one = 0; one < contents; one++) {
            paced.write(call, sending, 1);
            clock.pass(Duration.ofSeconds(1));
        }
    }

    /** {@return a call of the same token with the time a real issues call has} */
    private IssueCall soon() {
        return until(clock.instant().plus(Duration.ofSeconds(300)));
    }

    @Test
    void contentPastFiveHundredInAnHourIsAnsweredRateLimitedWithItsWaitAndTheLimitsName() {
        // Harm: content created past GitHub's 500 an hour, for which it may block the account; or
        // a turn an hour away told as an unreachable GitHub, which is asked again at once.
        createSpaced(pace, 500);
        sent.clear();

        assertRateLimited(() -> pace.write(soon(), sending, 1), 3100);
        assertThatThrownBy(() -> pace.write(soon(), sending, 1))
                .as("the limit that holds it")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused -> assertThat(refused.detail()).as("the words").contains("500"));
        assertThat(sent).as("nothing sent").isEmpty();

        pace.read(call, sending);
        pace.write(soon(), sending, 0);
        pace.write(call(WEB, "token-b", soon().deadline()), sending, 1);
        assertThat(sent).as("a read, another write and another token go on").hasSize(3);
    }

    @Test
    void contentCreatedMoreThanAnHourAgoCountsNoMore() {
        // Harm: a token held for content GitHub has long forgotten.
        createSpaced(pace, 500);
        clock.pass(Duration.between(clock.instant(), NOW.plus(Duration.ofMinutes(61))));
        sent.clear();

        pace.write(soon(), sending, 1);

        assertThat(sent).as("sent at once").containsExactly(NOW.plus(Duration.ofMinutes(61)));
    }

    @Test
    void aRequestWithSeveralCommentsTakesAPlaceForEachOfThem() {
        // Harm: eight comments of one request counted as one, so an hour takes far over 500.
        createSpaced(pace, 493);
        sent.clear();

        assertRateLimited(() -> pace.write(soon(), sending, 8), 3107);
        assertThat(sent).as("the request with eight is not sent").isEmpty();

        pace.write(soon(), sending, 1);
        assertThat(sent).as("a single one still has room").hasSize(1);
    }

    @Test
    void aRequestStoppedWhileItWaitedGivesItsPlacesBack() {
        // Harm: comments never sent counted for an hour, so content is held while GitHub has room.
        final AtomicInteger waits = new AtomicInteger();
        final Pace stopped =
                new Pace(
                        clock,
                        LimitFactors.DEFAULT,
                        wait -> {
                            waits.incrementAndGet();
                            throw new InterruptedException("stopped");
                        });
        createSpaced(stopped, 493);
        clock.pass(Duration.between(clock.instant(), NOW.plusSeconds(3540)));
        sent.clear();

        assertUnreachable(() -> stopped.write(soon(), sending, 8));
        assertThat(Thread.interrupted()).as("the interrupt is told on").isTrue();
        assertThat(waits).as("it was stopped in its wait").hasValue(1);
        for (int one = 0; one < 5; one++) {
            stopped.write(soon(), sending, 1);
            clock.pass(Duration.ofSeconds(1));
        }

        assertThat(sent).as("the places it took are free again").hasSize(5);
    }

    @Test
    void aTurnAtOrAfterTheCallsDeadlineIsAnsweredUnreachableUnsent() {
        // Harm: a write sent after the call gave up, which Porelo then sends again: twice.
        for (int write = 0; write < 5; write++) {
            pace.write(call, sending, 0);
        }
        sent.clear();

        assertUnreachable(() -> pace.write(until(NOW.plusMillis(500)), sending, 0));
        assertThat(sent).as("the write never sent").isEmpty();
        assertThat(clock.instant()).as("no wait taken for it").isEqualTo(NOW);

        pace.write(call, sending, 0);
        assertThat(sent).as("the refused turn was not taken").containsExactly(NOW.plusSeconds(1));
    }

    @Test
    void aTurnLongerThanTheFactoredMostWaitIsAnsweredRateLimited() {
        // Harm: a write kept waiting far past what the factor retries allows.
        final Pace quick =
                new Pace(clock, LimitFactors.parse("retries=0.5"), clock::pass, Duration.ZERO);
        for (int write = 0; write < Pace.CREATES; write++) {
            quick.write(call, sending, 1);
        }

        assertRateLimited(() -> quick.write(call, sending, 1), 60);
        assertThatThrownBy(() -> quick.write(call, sending, 1))
                .as("the limit that holds it")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused -> assertThat(refused.detail()).as("the words").contains("80"));
        assertThat(sent).as("only the first eighty sent").hasSize(Pace.CREATES);
    }

    /** Harm: a call that asked nothing for an hour's hold shows no reason why. */
    @Test
    void aRequestHeldBackIsToldOnTheSpanOfItsCallWithTheTimeLeft() {
        final TelemetryInMemory telemetry =
                TelemetryInMemory.service("test", "1", Map.of(), System.err);
        final Pace telling = new Pace(clock, LimitFactors.DEFAULT, clock::pass, telemetry);
        assertRateLimited(
                () -> telling.read(call, failing(rateLimited(Duration.ofSeconds(30)))), 30);
        clock.pass(Duration.ofSeconds(10));

        try (Span ofTheCall = telemetry.span("call").start()) {
            assertRateLimited(() -> telling.read(call, sending), 20);
            assertRateLimited(() -> telling.write(call, sending, 0), 20);
        }

        assertThat(sent).as("requests sent while the hold runs").isEmpty();
        assertThat(telemetry.spans())
                .as("the call's span")
                .singleElement()
                .extracting(TelemetryInMemory.FinishedSpan::events)
                .asInstanceOf(InstanceOfAssertFactories.list(TelemetryInMemory.Happened.class))
                .as("one event for each request held back")
                .extracting(TelemetryInMemory.Happened::attributes)
                .containsExactly(
                        Map.of("porelo.http.retry_after_seconds", 20L),
                        Map.of("porelo.http.retry_after_seconds", 20L));
    }

    @Test
    void aReadGitHubGivesNoAnswerToIsSentOnce() {
        // Harm: the client repeats a read already, so a second loop here multiplies its tries.
        final AtomicInteger tries = new AtomicInteger();

        assertThatThrownBy(
                        () ->
                                pace.read(
                                        call,
                                        () -> {
                                            tries.incrementAndGet();
                                            throw GitHubException.of(
                                                    FailureKind.UNAVAILABLE, "no answer", null);
                                        }))
                .isInstanceOf(GitHubException.class);

        assertThat(tries).as("the reads the pace sent").hasValue(1);
    }

    /** Harm: a write that waited for its turn reads as one GitHub was slow to answer. */
    @Test
    void aWriteIsToldTheWaitForItsTurn() {
        final List<Before> told = new ArrayList<>();
        for (int write = 0; write <= Pace.BURST; write++) {
            pace.write(
                    call,
                    () -> {
                        told.add(Http.BEFORE.get());
                        return "answered";
                    },
                    0);
        }

        assertThat(told.subList(0, Pace.BURST))
                .as("the writes of the burst")
                .allMatch(before -> before.queued().isZero());
        assertThat(told.getLast())
                .as("the write after the burst")
                .isEqualTo(new Before(1, Pace.SPACING, Duration.ZERO, "its turn"));
    }

    @Test
    void aWriteIsSentOnceThoughGitHubFails() {
        // Harm: a write sent again after a failure, creating a second issue or comment.
        final AtomicInteger tries = new AtomicInteger();
        final GitHubException failure =
                GitHubException.of(FailureKind.UNAVAILABLE, "GitHub failed", null);

        assertThatThrownBy(
                        () ->
                                pace.write(
                                        call,
                                        () -> {
                                            tries.incrementAndGet();
                                            throw failure;
                                        },
                                        1))
                .as("GitHub's failure, as the client threw it")
                .isSameAs(failure);
        assertThat(tries).as("sent once").hasValue(1);
    }

    @Test
    void aCreateRefusedForTheRateHoldsEveryRequestAndCreatesAWholeWindow() {
        // Harm: content sent again into GitHub's count of content the pace never saw.
        assertRateLimited(
                () -> pace.write(call, failing(rateLimited(Duration.ofSeconds(30))), 1), 30);
        assertRateLimited(() -> pace.read(call, sending), 30);

        clock.pass(Duration.ofSeconds(30));
        pace.write(call, sending, 1);

        assertThat(sent)
                .as("the create waits a whole window from the refusal")
                .containsExactly(NOW.plus(Pace.CREATE_WINDOW));
    }

    @Test
    void aHoldSetWhileAWriteWaitsForItsTurnStopsItUnsent() {
        // Harm: a write that slept through another request's refusal sent into the spent limit.
        final AtomicReference<Pace> held = new AtomicReference<>();
        final Pace waiting =
                new Pace(
                        clock,
                        LimitFactors.DEFAULT,
                        wait -> {
                            try {
                                held.get().read(call, failing(rateLimited(Duration.ofSeconds(30))));
                            } catch (final ForgeIssuesRefused e) {
                                // The hold this test sets while the write waits.
                            }
                            clock.pass(wait);
                        });
        held.set(waiting);
        for (int write = 0; write < Pace.BURST; write++) {
            waiting.write(call, sending, 0);
        }
        sent.clear();

        assertRateLimited(() -> waiting.write(call, sending, 0), 29);
        assertThat(sent).as("the write that waited is never sent").isEmpty();
    }

    @Test
    void aBatchWithAPartRefusedForTheRateHoldsEveryRequestItsSecondsRoundedUp() {
        // Harm: the next request sent at once into the limit a batch's part was refused for.
        final Batch<String> refused =
                new Batch<>(
                        List.of(Batch.Outcome.<String>rateLimited("API rate limit exceeded")),
                        new RateLimit(null, null, null, Duration.ofMillis(1500)),
                        Duration.ofMinutes(1));

        assertThat(pace.write(call, () -> refused, 0))
                .as("the batch answered as GitHub gave it")
                .isSameAs(refused);
        assertRateLimited(() -> pace.read(call, sending), 2);
        assertThat(sent).as("no request while the batch's wait lasts").isEmpty();
    }

    @Test
    void aBatchAnsweredWithNoRequestsLeftHoldsUntilGitHubsWindowStartsAnew() {
        // Harm: the next request sent into a limit a mutation's answer already said is spent.
        final Batch<String> last =
                new Batch<>(
                        List.of(Batch.Outcome.of("made")),
                        new RateLimit(5000L, 0L, NOW.plusSeconds(600), null),
                        Duration.ofSeconds(1));
        pace.write(call, () -> last, 0);

        assertRateLimited(() -> pace.read(call, sending), 600);
        assertThat(sent).as("no request sent").isEmpty();
    }

    @Test
    void aReadBackBatchWithAPartRefusedForTheRateHoldsEveryRequestItsSecondsRoundedUp() {
        // Harm: the next request sent at once into the limit a write that reads back was refused
        // for, which lengthens GitHub's own hold.
        final GitHubGraphQl.Written refused =
                new GitHubGraphQl.Written(
                        new Batch<>(
                                List.of(
                                        Batch.Outcome.<GitHubGraphQl.ProjectItem>rateLimited(
                                                "API rate limit exceeded")),
                                new RateLimit(null, null, null, Duration.ofMillis(1500)),
                                Duration.ofMinutes(1)),
                        null);

        assertThat(pace.write(call, () -> refused, 0))
                .as("the batch answered as GitHub gave it")
                .isSameAs(refused);
        assertRateLimited(() -> pace.read(call, sending), 2);
        assertThat(sent).as("no request while the batch's wait lasts").isEmpty();
    }

    @Test
    void aReadBackBatchAnsweredWithNoRequestsLeftHoldsUntilGitHubsWindowStartsAnew() {
        // Harm: the next request sent into a limit a write's answer already said is spent.
        final GitHubGraphQl.Written last =
                new GitHubGraphQl.Written(
                        new Batch<>(
                                List.of(Batch.Outcome.savedWithout()),
                                new RateLimit(5000L, 0L, NOW.plusSeconds(600), null),
                                Duration.ofSeconds(1)),
                        null);
        pace.write(call, () -> last, 0);

        assertRateLimited(() -> pace.read(call, sending), 600);
        assertThat(sent).as("no request sent").isEmpty();
    }

    /** A batch whose parts are those given, its answer naming no wait. */
    @SafeVarargs
    private static Supplier<Batch<String>> batch(final Batch.Outcome<String>... parts) {
        return () -> new Batch<>(List.of(parts), null, Duration.ofMinutes(1));
    }

    private static Batch.Outcome<String> refusedPart() {
        return Batch.Outcome.rateLimited("API rate limit exceeded");
    }

    @Test
    void writesSentSideBySideAndRefusedTogetherLengthenTheirWaitOnce() {
        // Harm: one burst of writes, each refused with no wait, holds the writes for an hour.
        pace.write(
                call,
                () -> {
                    pace.write(
                            call,
                            () -> {
                                assertRateLimited(
                                        () -> pace.write(call, failing(rateLimited(null)), 0), 60);
                                return batch(refusedPart()).get();
                            },
                            0);
                    return batch(refusedPart()).get();
                },
                0);

        assertRateLimited(() -> pace.write(call, sending, 0), 60);
        clock.pass(Duration.ofSeconds(60));
        assertRateLimited(() -> pace.write(call, failing(rateLimited(null)), 0), 120);
    }

    @Test
    void aBatchSavedInPartStartsTheWaitOfTheWritesAnewAndOneSavedInNoPartDoesNot() {
        // Harm: writes GitHub takes again wait ever longer, or a refused one ends the doubling.
        assertRateLimited(() -> pace.write(call, failing(rateLimited(null)), 0), 60);
        clock.pass(Duration.ofSeconds(60));
        pace.write(call, batch(Batch.Outcome.refused("no"), Batch.Outcome.unknown("lost")), 0);
        pace.write(call, batch(refusedPart()), 0);
        assertRateLimited(() -> pace.write(call, sending, 0), 120);
        clock.pass(Duration.ofSeconds(120));

        pace.write(call, batch(Batch.Outcome.of("made"), refusedPart()), 0);

        assertRateLimited(() -> pace.write(call, sending, 0), 60);
    }

    @Test
    void afterAHoldOfTheWritesOneWriteGoesAloneWhileReadsGo() {
        // Harm: every waiting write sent at once the moment the hold ends, the burst that renews
        // it, or the reads stopped for it.
        assertRateLimited(() -> pace.write(call, failing(rateLimited(null)), 0), 60);
        clock.pass(Duration.ofSeconds(60));
        pace.read(call, sending);
        sent.clear();

        pace.write(
                call,
                () -> {
                    assertRateLimited(() -> pace.write(call, sending, 0), 1);
                    return batch(Batch.Outcome.of("made")).get();
                },
                0);

        assertThat(sent).as("no write beside the first").isEmpty();
        assertThat(pace.write(call, sending, 0)).as("all go once it is taken").isNotNull();
    }

    @Test
    void aReadsRefusalLengthensTheWaitOfReadsAloneAndAnAnswerEndsIt() {
        // Harm: the writes' wait lengthened by reads, or the reads' by writes.
        assertRateLimited(() -> pace.write(call, failing(rateLimited(null)), 0), 60);
        clock.pass(Duration.ofSeconds(60));

        assertRateLimited(() -> pace.read(call, failing(rateLimited(null))), 60);
        clock.pass(Duration.ofSeconds(60));
        assertRateLimited(() -> pace.read(call, failing(rateLimited(null))), 120);
        clock.pass(Duration.ofSeconds(120));
        pace.read(call, sending);
        assertRateLimited(() -> pace.read(call, failing(rateLimited(null))), 60);
        clock.pass(Duration.ofSeconds(60));

        assertRateLimited(() -> pace.write(call, failing(rateLimited(null)), 0), 120);
    }

    @Test
    void aWriteTakenThatBeganBeforeANamedHoldKeepsTheWaitOfTheWrites() {
        // Harm: an answer older than GitHub's latest refusal ends the doubling.
        assertRateLimited(() -> pace.write(call, failing(rateLimited(null)), 0), 60);
        clock.pass(Duration.ofSeconds(60));
        pace.write(call, batch(Batch.Outcome.refused("no")), 0);
        pace.write(
                call,
                () -> {
                    assertRateLimited(
                            () -> pace.write(call, failing(rateLimited(Duration.ofSeconds(30))), 0),
                            30);
                    return batch(Batch.Outcome.of("made")).get();
                },
                0);
        clock.pass(Duration.ofSeconds(30));

        assertRateLimited(() -> pace.write(call, failing(rateLimited(null)), 0), 120);
    }

    @Test
    void aSpentLimitOfOneTokenHoldsNeitherAnotherTokenNorAnotherInstance() {
        // Harm: one person's spent limit refusing every other token, and every other GitHub.
        assertRateLimited(
                () -> pace.read(call, failing(rateLimited(Duration.ofSeconds(120)))), 120);

        assertThat(pace.read(call(WEB, "token-b", NOW.plusSeconds(60)), sending))
                .as("another token at the same instance is not held")
                .isEqualTo("answered");
        assertThat(pace.read(call("https://ghe.example/", "token-a", NOW.plusSeconds(60)), sending))
                .as("the same token at another instance is not held")
                .isEqualTo("answered");
        assertRateLimited(() -> pace.read(call, sending), 120);
    }

    @Test
    void aGraphQlCostWithNothingLeftHoldsUntilItsReset() {
        // Harm: GraphQL reads sent on into a point budget GitHub already said is spent.
        pace.read(
                call,
                () ->
                        new GitHubGraphQl.ListPage<>(
                                List.of("bug"),
                                new GitHubGraphQl.PageInfo(false, null),
                                new GraphQlCost(10, 0, NOW.plusSeconds(300))));

        assertRateLimited(() -> pace.read(call, sending), 300);
        assertThat(sent).as("no request sent").isEmpty();
    }

    @Test
    void anAnswerWithNothingLeftAndNoResetHoldsForTheWaitWithoutAWord() {
        // Harm: a spent limit ignored because the answer did not say when it ends.
        pace.read(
                call,
                () ->
                        new Conditional<>(
                                "page", "\"t\"", true, new RateLimit(5000L, 0L, null, null), null));

        assertRateLimited(() -> pace.read(call, sending), 60);
    }

    @Test
    void aCreateHeldByItsWindowDoesNotDelayAnOrdinaryWrite() {
        // Harm: a board field write stalled, or refused, for the create window alone.
        final List<Duration> waits = new ArrayList<>();
        final Pace waiting = new Pace(clock, LimitFactors.DEFAULT, waits::add);
        assertRateLimited(
                () -> waiting.write(call, failing(rateLimited(Duration.ofSeconds(30))), 1), 30);
        clock.pass(Duration.ofSeconds(30));
        waiting.write(call, sending, 1);
        assertThat(waits)
                .as("the create waits for the end of its window")
                .containsExactly(Duration.ofSeconds(30));
        waits.clear();

        waiting.write(call, sending, 0);

        assertThat(waits).as("the ordinary write goes at once").isEmpty();
    }

    @Test
    void aDeadlinePassedWhileAWriteWaitedStopsItUnreachableUnsent() {
        // Harm: a write sent after the call gave up, answered as of unknown outcome.
        final Pace oversleeping =
                new Pace(clock, LimitFactors.DEFAULT, wait -> clock.pass(wait.plusSeconds(1)));
        final IssueCall brief = until(NOW.plusMillis(1500));
        for (int write = 0; write < Pace.BURST; write++) {
            oversleeping.write(brief, sending, 0);
        }
        sent.clear();

        assertUnreachable(() -> oversleeping.write(brief, sending, 0));
        assertThat(sent).as("the write that overslept is never sent").isEmpty();
    }

    @Test
    void aWriteOfACallWhoseDeadlinePassedIsUnreachableUnsent() {
        // Harm: a write sent for a call nobody waits for any more.
        assertUnreachable(() -> pace.write(until(NOW), sending, 0));
        assertThat(sent).as("never sent").isEmpty();
    }

    @Test
    void aPaceWithOtherFactorsKeepsItsHoldsAndWaitsByTheNewFactors() {
        // Harm: configured retries ignored after a change of limits, or a spent limit forgotten.
        assertRateLimited(() -> pace.read(call, failing(rateLimited(Duration.ZERO))), 60);

        final Pace slow = pace.withLimits(LimitFactors.parse("retries=2.0"));

        assertRateLimited(() -> slow.read(call, sending), 60);
        clock.pass(Duration.ofSeconds(60));
        assertThat(slow.read(call, sending)).as("answered after the hold").isEqualTo("answered");
        assertRateLimited(() -> slow.read(call, failing(rateLimited(Duration.ZERO))), 120);
    }
}
