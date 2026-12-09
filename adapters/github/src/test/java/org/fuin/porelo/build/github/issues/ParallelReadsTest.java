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
    void aSecondaryLimitLetsTheRunningTasksEndAndRunsTheRestOneAfterAnotherAfterTheWait() {
        // Harm: going on with four requests at once after GitHub asked to slow down, or asking
        // again before the wait it named has passed.
        final Duration named = Duration.ofSeconds(30);
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger mostAfter = new AtomicInteger();
        final AtomicInteger runs = new AtomicInteger();
        final AtomicReference<Instant> refusedAt = new AtomicReference<>();
        final AtomicReference<Instant> again = new AtomicReference<>();
        final List<Runnable> tasks = new ArrayList<>();
        for (int task = 0; task < 10; task++) {
            final boolean refused = task == 0;
            final boolean early = task >= 1 && task < ParallelReads.AT_ONCE;
            tasks.add(
                    () -> {
                        runs.incrementAndGet();
                        if (refused && refusedAt.get() == null) {
                            refusedAt.set(clock.instant());
                            pace.read(
                                    call,
                                    () -> {
                                        throw GitHubException.of(
                                                FailureKind.RATE_LIMITED,
                                                "You have exceeded a secondary rate limit",
                                                named);
                                    });
                        }
                        if (refused) {
                            again.set(clock.instant());
                        }
                        if (early) {
                            // The first four run together; they end only once the refusal is known.
                            while (refusedAt.get() == null) {
                                nap();
                            }
                            nap();
                            nap();
                            return;
                        }
                        // Only tasks begun after the refusal count: those running then may end.
                        final boolean after = refusedAt.get() != null;
                        final int now = after ? running.incrementAndGet() : 0;
                        mostAfter.accumulateAndGet(now, Math::max);
                        nap();
                        if (after) {
                            running.decrementAndGet();
                        }
                    });
        }

        final boolean complete = reads.run(call, tasks, FAR);

        assertThat(complete).as("every task ran in the end").isTrue();
        assertThat(runs.get()).as("the refused task ran twice, the others once").isEqualTo(11);
        assertThat(waits).as("it waited what GitHub named").containsExactly(named);
        assertThat(Duration.between(refusedAt.get(), again.get()))
                .as("the refused task came again no sooner than the wait")
                .isGreaterThanOrEqualTo(named);
        assertThat(mostAfter.get()).as("one at a time after the limit").isEqualTo(1);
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
}
