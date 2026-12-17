package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.forge.github.Exchange;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** The reads of one call run side by side within bounds, and one after another once GitHub asks. */
class ParallelReadsTest {

    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");

    private static final String WEB = "https://github.com/";

    /** A clock the waits move, safe to read from the workers. */
    private static final class MovingClock extends Clock {

        private final AtomicReference<Instant> now = new AtomicReference<>(NOW);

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
            return now.get();
        }

        void pass(final Duration wait) {
            now.updateAndGet(then -> then.plus(wait));
        }
    }

    private final MovingClock clock = new MovingClock();

    private final List<Duration> waits = Collections.synchronizedList(new ArrayList<>());

    private final Pace pace =
            new Pace(
                    clock,
                    LimitFactors.DEFAULT,
                    wait -> {
                        waits.add(wait);
                        clock.pass(wait);
                    });

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final IssueCall call =
            new IssueCall(
                    WEB,
                    "token-a",
                    rest,
                    new FakeGitHubProjects(rest.guard),
                    NOW.plus(Duration.ofDays(1)));

    private final ParallelReads reads = new ParallelReads(pace);

    private static final Instant FAR = NOW.plus(Duration.ofHours(1));

    private static void nap() {
        try {
            Thread.sleep(40);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void atMostFourTasksRunAtOnce() throws InterruptedException {
        // Harm: a board of many repositories opening as many requests at once as it has parts,
        // which GitHub answers with its secondary rate limit.
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();
        final CountDownLatch four = new CountDownLatch(4);
        final List<Runnable> tasks = new ArrayList<>();
        for (int task = 0; task < 12; task++) {
            tasks.add(
                    () -> {
                        most.accumulateAndGet(running.incrementAndGet(), Math::max);
                        four.countDown();
                        try {
                            four.await(5, TimeUnit.SECONDS);
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        nap();
                        running.decrementAndGet();
                    });
        }

        final boolean complete = reads.run(call, tasks, FAR);

        assertThat(complete).as("every task ran").isTrue();
        assertThat(most.get()).as("four ran together, never a fifth").isEqualTo(4);
    }

    @Test
    void aSecondaryLimitFailsTheRunWithGitHubsWaitAndNoTaskWaitsOrIsRunAgain() {
        // Harm: a second gate beside the pace that sleeps out GitHub's wait and asks again, so a
        // call is held for minutes and the pace's one hold is bypassed.
        final Duration named = Duration.ofSeconds(30);
        final List<Integer> begun = Collections.synchronizedList(new ArrayList<>());
        final List<Runnable> tasks = new ArrayList<>();
        for (int task = 0; task < 10; task++) {
            final int number = task;
            tasks.add(
                    () -> {
                        begun.add(number);
                        if (number == 0) {
                            pace.read(
                                    call,
                                    () -> {
                                        throw GitHubException.of(
                                                FailureKind.RATE_LIMITED,
                                                "You have exceeded a secondary rate limit",
                                                named);
                                    });
                        }
                    });
        }

        assertThatThrownBy(() -> reads.run(call, tasks, FAR))
                .as("the limit fails the run with GitHub's wait")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).isEqualTo(30);
                        });
        assertThat(waits).as("nothing waited for").isEmpty();
        assertThat(begun.stream().filter(task -> task == 0).count())
                .as("the refused task was not run again")
                .isEqualTo(1);
    }

    @Test
    void aPrimaryLimitFailsTheRunAndNoTaskIsRunAgain() {
        // Harm: a spent hourly limit waited out by retrying, which holds the call for up to an
        // hour.
        final AtomicInteger runs = new AtomicInteger();
        final List<Runnable> tasks = new ArrayList<>();
        for (int task = 0; task < 6; task++) {
            tasks.add(
                    () -> {
                        runs.incrementAndGet();
                        pace.read(
                                call,
                                () -> {
                                    throw GitHubException.of(
                                            FailureKind.RATE_LIMITED,
                                            "API rate limit exceeded",
                                            Duration.ofMinutes(20));
                                });
                    });
        }

        assertThatThrownBy(() -> reads.run(call, tasks, FAR))
                .as("the read fails as it does today")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED));
        assertThat(waits).as("nothing waited for").isEmpty();
        assertThat(runs.get()).as("no task ran twice").isLessThanOrEqualTo(6);
    }

    @Test
    void theFirstExceptionOfTheTasksIsThrownAndTheOthersAreSuppressed() {
        // Harm: a failure of one part swallowed, so a copy missing a repository looks whole.
        final CountDownLatch both = new CountDownLatch(2);
        final List<Runnable> tasks = new ArrayList<>();
        for (int task = 0; task < 2; task++) {
            final int number = task;
            tasks.add(
                    () -> {
                        both.countDown();
                        try {
                            both.await(5, TimeUnit.SECONDS);
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        throw new IllegalStateException("task " + number);
                    });
        }

        assertThatThrownBy(() -> reads.run(call, tasks, FAR))
                .as("the first failure, the other one added")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("task ")
                .satisfies(
                        thrown ->
                                assertThat(thrown.getSuppressed())
                                        .as("the second failure")
                                        .hasSize(1)
                                        .allSatisfy(
                                                other ->
                                                        assertThat(other)
                                                                .isInstanceOf(
                                                                        IllegalStateException
                                                                                .class)));
    }

    @Test
    void noTaskIsBegunOnceTheTimeIsSpent() {
        // Harm: a read going on past the call's time, to be cut off by the deadline mid-request.
        final AtomicInteger runs = new AtomicInteger();
        final List<Runnable> tasks = List.of(runs::incrementAndGet, runs::incrementAndGet);

        final boolean complete = reads.run(call, tasks, NOW);

        assertThat(complete).as("not every task ran").isFalse();
        assertThat(runs.get()).as("none was begun").isZero();
    }

    @Test
    void everyRequestOfTheWorkersIsCountedWithItsBytesForTheCall() {
        // Harm: a call's cost read as nothing for what its worker threads asked, so the log of a
        // board read lies.
        final List<Runnable> tasks = new ArrayList<>();
        for (int task = 0; task < 8; task++) {
            tasks.add(
                    () -> {
                        pace.read(
                                call,
                                () -> {
                                    CallMeter.heard(
                                            new Exchange(
                                                    "POST", "/graphql", 200, 100, Duration.ZERO));
                                    return "answered";
                                });
                    });
        }

        reads.run(call, tasks, FAR);

        assertThat(call.meter().requests()).as("every request counted").isEqualTo(8);
        assertThat(call.meter().bytes()).as("every answer's bytes counted").isEqualTo(800);
    }

    @Test
    void lanesBeginAReadAddedWhileTheCallerStillReadsAndKeepOneLaneForIt()
            throws InterruptedException {
        // Harm: the lists wait for the caller's own reads to end, or the lanes and the caller
        // together open more requests at once than GitHub advises.
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();
        final CountDownLatch begun = new CountDownLatch(1);
        final boolean complete;
        try (ParallelReads.Lanes lanes = reads.open(call, FAR)) {
            for (int read = 0; read < 9; read++) {
                lanes.add(
                        () -> {
                            most.accumulateAndGet(running.incrementAndGet(), Math::max);
                            begun.countDown();
                            nap();
                            running.decrementAndGet();
                        });
            }
            assertThat(begun.await(5, TimeUnit.SECONDS))
                    .as("a read begun while the caller still reads")
                    .isTrue();
            complete = lanes.finish();
        }

        assertThat(complete).as("every read ran").isTrue();
        assertThat(most.get()).as("three lanes, the caller's own reads the fourth").isEqualTo(3);
    }

    @Test
    void aFailedLaneFailsTheFinishAndBeginsNoFurtherRead() {
        // Harm: a list that failed leaves the cache filled from part of the board.
        final AtomicInteger ran = new AtomicInteger();
        try (ParallelReads.Lanes lanes = reads.open(call, FAR)) {
            lanes.add(
                    () -> {
                        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
                    });
            final long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (!lanes.failed() && System.nanoTime() < until) {
                Thread.onSpinWait();
            }
            assertThat(lanes.failed()).as("the failed read seen").isTrue();
            lanes.add(ran::incrementAndGet);
            assertThatThrownBy(lanes::finish).isInstanceOf(ForgeIssuesRefused.class);
        }

        assertThat(ran.get()).as("no read begun after the failure").isZero();
    }

    @Test
    void aReadQueuedByARunningReadEndsBeforeTheFinishReturns() {
        // Harm: a repository's list queued by an item page after the lanes began to finish is
        // refused or never read, and the cache is filled without that repository's issues.
        final AtomicInteger ran = new AtomicInteger();
        final boolean complete;
        try (ParallelReads.Lanes lanes = reads.open(call, FAR, 6, 3)) {
            lanes.addGraphQl(
                    () -> {
                        nap();
                        lanes.add(
                                () -> {
                                    nap();
                                    ran.incrementAndGet();
                                });
                    });
            complete = lanes.finish();
        }

        assertThat(complete).as("every read ran").isTrue();
        assertThat(ran.get()).as("the read the running read queued").isEqualTo(1);
    }

    @Test
    void noMoreGraphQlReadsRunAtOnceThanTheLanesAllowWhileOtherReadsRunBeside() {
        // Harm: GraphQL reads take every lane at once, beyond what the hard refresh lets GitHub's
        // GraphQL limits see, and the repositories' lists wait behind them.
        final AtomicInteger graphQl = new AtomicInteger();
        final AtomicInteger mostGraphQl = new AtomicInteger();
        final AtomicInteger mostBeside = new AtomicInteger();
        final AtomicInteger beside = new AtomicInteger();
        final AtomicInteger all = new AtomicInteger();
        final AtomicInteger mostAll = new AtomicInteger();
        final boolean complete;
        try (ParallelReads.Lanes lanes = reads.open(call, FAR, 4, 2)) {
            for (int read = 0; read < 8; read++) {
                lanes.addGraphQl(
                        () -> {
                            mostAll.accumulateAndGet(all.incrementAndGet(), Math::max);
                            mostGraphQl.accumulateAndGet(graphQl.incrementAndGet(), Math::max);
                            nap();
                            graphQl.decrementAndGet();
                            all.decrementAndGet();
                        });
            }
            for (int read = 0; read < 8; read++) {
                lanes.add(
                        () -> {
                            mostAll.accumulateAndGet(all.incrementAndGet(), Math::max);
                            mostBeside.accumulateAndGet(beside.incrementAndGet(), Math::max);
                            nap();
                            beside.decrementAndGet();
                            all.decrementAndGet();
                        });
            }
            complete = lanes.finish();
        }

        assertThat(complete).as("every read ran").isTrue();
        assertThat(mostGraphQl.get()).as("GraphQL reads at once").isEqualTo(2);
        assertThat(mostBeside.get())
                .as("other reads beside them, while GraphQL reads wait")
                .isGreaterThanOrEqualTo(2);
        assertThat(mostAll.get()).as("reads at once, the lanes'").isEqualTo(4);
    }
}
