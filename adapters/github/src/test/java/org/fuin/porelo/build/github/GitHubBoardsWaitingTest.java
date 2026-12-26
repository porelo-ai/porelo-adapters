package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.build.github.standin.GitHubStandIn;
import org.fuin.porelo.build.github.standin.GitHubStandIn.Asked;
import org.fuin.porelo.build.github.standin.GitHubStandIn.Gate;
import org.fuin.porelo.build.github.standin.GitHubStandIn.Then;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.InstalledIssueTrackers;
import org.fuin.porelo.issues.api.IssueTracker;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * What waits while the shipped adapter, reached as Porelo reaches it, has a write out at GitHub:
 * the write of one board is held at the request that changes GitHub, and the calls beside it are
 * looked at.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "starts the adapter by a shell script; the native check asks the program")
class GitHubBoardsWaitingTest {

    private static final Duration PATIENCE = Duration.ofSeconds(40);

    @TempDir Path scratch;

    /** One board at a GitHub of its own, read whole, with two issues to move. */
    private record Scene(
            GitHubStandIn gitHub, IssueTracker board, BoardContent whole, List<Issue> issues) {

        static Scene of(final GitHubStandIn gitHub, final InstalledIssueTrackers trackers) {
            final IssueTracker board =
                    trackers.open(
                            new Access(URI.create(gitHub.web()), "stand-in-token"),
                            new BoardRef(gitHub.board()));
            final BoardContent whole = board.read(new View.WholeBoard());
            return new Scene(
                    gitHub,
                    board,
                    whole,
                    whole.issues().stream()
                            .filter(each -> each.open() && each.column() != null)
                            .limit(2)
                            .toList());
        }

        /** Moves an issue to a column it does not stand in. */
        List<BatchResult> move(final int which) {
            final Issue issue = issues.get(which);
            final String column =
                    whole.issues().stream()
                            .map(Issue::column)
                            .filter(each -> each != null && !each.equals(issue.column()))
                            .findFirst()
                            .orElseThrow();
            return board.execute(
                    List.of(
                            new Batch(
                                    new BatchId("move" + which),
                                    List.of(
                                            new Command.MoveTo(
                                                    new CommandId("m" + which),
                                                    issue.ref(),
                                                    column)))),
                    Duration.ofMinutes(5));
        }
    }

    /** A call on a thread of its own. */
    private static final class Call<T> {

        private final FutureTask<T> task;

        private final Thread thread;

        Call(final String name, final Supplier<T> asked) {
            task = new FutureTask<>(asked::get);
            thread = Thread.ofPlatform().daemon().name(name).start(task);
        }

        /** Waits until the call stands in the installed adapter's queue, nothing of it sent. */
        void awaitWaiting() throws InterruptedException {
            final long end = System.nanoTime() + PATIENCE.toNanos();
            while (!waits()) {
                assertThat(task.isDone()).as("%s ended instead of waiting", thread).isFalse();
                assertThat(System.nanoTime()).as("%s waits for its turn", thread).isLessThan(end);
                Thread.sleep(10);
            }
        }

        private boolean waits() {
            final Thread.State state = thread.getState();
            return (state == Thread.State.BLOCKED
                            || state == Thread.State.WAITING
                            || state == Thread.State.TIMED_WAITING)
                    && List.of(thread.getStackTrace()).stream()
                            .filter(each -> !each.getClassName().startsWith("java."))
                            .filter(each -> !each.getClassName().startsWith("jdk."))
                            .findFirst()
                            .map(StackTraceElement::getClassName)
                            .filter(
                                    each ->
                                            each.startsWith("org.fuin.porelo.issues.api.Installed")
                                                    || each.startsWith(
                                                            "org.fuin.porelo.build.api."))
                            .isPresent();
        }

        T answer() throws Exception {
            return task.get(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    @Test
    void aWriteHeldAtGitHubHoldsItsOwnBoardAlone() throws Exception {
        // Harm: one hanging save stops every board of the planner, and nothing shows it.
        final Path first = scratch.resolve("a.pem");
        final Path second = scratch.resolve("b.pem");
        try (GitHubStandIn a = GitHubStandIn.start("board-a", 120, 7, 0, first);
                GitHubStandIn b = GitHubStandIn.start("board-b", 120, 8, 0, second);
                InstalledIssueTrackers trackers = trackers(first, second)) {
            final Scene one = Scene.of(a, trackers);
            final int before = a.asked().size();

            final Gate gate = a.holdNextWrite();
            final Call<List<BatchResult>> held = new Call<>("held write", () -> one.move(0));
            final Asked write = gate.arrived(PATIENCE);
            final int atGate = a.asked().size();
            // Its line opens now, so the adapter answers its describe while the write waits.
            final Scene other =
                    new Call<>("first read of another board", () -> Scene.of(b, trackers)).answer();
            final Call<List<BatchResult>> next =
                    new Call<>("write of another issue", () -> one.move(1));
            final List<Call<?>> waiting =
                    List.of(
                            next,
                            new Call<>(
                                    "poll",
                                    () ->
                                            one.board()
                                                    .read(
                                                            new View.ChangedSince(
                                                                    one.whole().token()))));
            final List<Call<?>> going =
                    List.of(
                            new Call<>(
                                    "reload of another board",
                                    () -> other.board().read(new View.Reload())),
                            new Call<>("write of another board", () -> other.move(0)));
            for (final Call<?> each : going) {
                each.answer();
            }
            assertThat(write.answered().get()).as("the write still held").isZero();
            for (final Call<?> each : waiting) {
                each.awaitWaiting();
            }
            gate.release(Then.ANSWERED);
            for (final Call<?> each : waiting) {
                each.answer();
            }
            for (final BatchResult moved :
                    List.of(held.answer().getFirst(), next.answer().getFirst())) {
                assertThat(((BatchResult.Written) moved).commands())
                        .as("a write that waited is done")
                        .allMatch(each -> each instanceof CommandResult.Done);
            }

            assertThat(atGate).as("the write looked before it wrote").isGreaterThan(before + 1);
            assertThat(a.asked().subList(atGate, a.asked().size()))
                    .as("what the same board's other calls asked, each after the write's answer")
                    .isNotEmpty()
                    .allMatch(each -> each.arrived() > write.answered().get());
        }
    }

    @Test
    void aWriteThatReachesItsLimitAnswersWhatBecameOfEachCommand() throws Exception {
        // Harm: a write GitHub never answers holds its caller without end, or is told as lost
        // whole, and the caller writes again what stands.
        final Path certificate = scratch.resolve("a.pem");
        try (GitHubStandIn a = GitHubStandIn.start("board-a", 120, 7, 0, certificate);
                InstalledIssueTrackers trackers = trackers(certificate)) {
            final Scene scene = Scene.of(a, trackers);
            final Issue issue = scene.issues().getFirst();
            final Gate gate = a.holdNextWrite();
            final Duration limit = Duration.ofSeconds(5);
            final Call<BatchResult> write =
                    new Call<>(
                            "write past its limit",
                            () ->
                                    scene.board()
                                            .execute(
                                                    new Batch(
                                                            new BatchId("b"),
                                                            List.of(
                                                                    new Command.Close(
                                                                            new CommandId("close"),
                                                                            issue.ref(),
                                                                            CloseReason.COMPLETED),
                                                                    new Command.SetTitle(
                                                                            new CommandId("title"),
                                                                            issue.ref(),
                                                                            "Later"))),
                                                    limit));
            gate.arrived(PATIENCE);

            final BatchResult result = write.answer();

            assertThat(result)
                    .as("the write answered while GitHub still holds it")
                    .isInstanceOfSatisfying(
                            BatchResult.Written.class,
                            written ->
                                    assertThat(written.commands())
                                            .as("the one sent unknown, the other not sent")
                                            .satisfiesExactly(
                                                    sent ->
                                                            assertThat(sent)
                                                                    .isInstanceOfSatisfying(
                                                                            CommandResult.Unknown
                                                                                    .class,
                                                                            unknown ->
                                                                                    assertThat(
                                                                                                    unknown
                                                                                                            .lookedUp())
                                                                                            .as(
                                                                                                    "the lookup had no time left")
                                                                                            .isFalse()),
                                                    other ->
                                                            assertThat(other)
                                                                    .isInstanceOf(
                                                                            CommandResult.NotSent
                                                                                    .class)));
        }
    }

    /** The adapter installed in a catalog of its own, trusting both stand-ins' certificates. */
    private InstalledIssueTrackers trackers(final Path... certificates) throws Exception {
        final Path config = scratch.resolve("config");
        final Path trusted = config.resolve("porelo/ca-certificates.pem");
        Files.createDirectories(trusted.getParent());
        final StringBuilder all = new StringBuilder();
        for (final Path each : certificates) {
            all.append(Files.readString(each)).append('\n');
        }
        Files.writeString(trusted, all);
        final Path adapter = JavaExecutable.write(scratch, GitHubReader.class);
        final Path launcher = scratch.resolve("launcher");
        Files.writeString(
                launcher,
                "#!/bin/sh\nexport HOME='"
                        + scratch
                        + "' XDG_CONFIG_HOME='"
                        + config
                        + "' XDG_CACHE_HOME='"
                        + scratch.resolve("cache")
                        + "'\nexec '"
                        + adapter
                        + "' \"$@\"\n");
        return new InstalledIssueTrackers(
                "github",
                JavaExecutable.catalog(scratch, "github", launcher),
                scratch.resolve("t.sock"),
                LimitFactors.DEFAULT);
    }
}
