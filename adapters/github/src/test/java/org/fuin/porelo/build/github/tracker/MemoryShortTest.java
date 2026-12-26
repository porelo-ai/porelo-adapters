package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a write is answered when the adapter's memory runs short in it. */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "boards are not served there: their copy needs file modes")
class MemoryShortTest {

    /** The calls of the fake that change GitHub for a move. */
    private static final Set<String> WRITES =
            Set.of("setFieldValues", "changeIssues", "changeIssuesReadBack");

    @TempDir Path copies;

    private final List<String> logged = new ArrayList<>();

    /** How many of the next writes of the cache's file run out of memory. */
    private final AtomicInteger runsShort = new AtomicInteger();

    /** Whether the file's writer tells it as the cause of a failure of its own, as Fory does. */
    private boolean wrapped;

    private TrackerScene scene;

    private GitHubIssueTracker tracker;

    @BeforeEach
    void board() {
        scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        scene.openList(TrackerScene.REPOSITORY);
        final CacheFile files =
                new CacheFile(copies.resolve("own")) {
                    @Override
                    synchronized void write(
                            final String web,
                            final String owner,
                            final int number,
                            final String token,
                            final Cached.State state)
                            throws IOException {
                        if (runsShort.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                            final OutOfMemoryError error = new OutOfMemoryError("made by the test");
                            if (wrapped) {
                                throw new IllegalStateException(error);
                            }
                            throw error;
                        }
                        super.write(web, owner, number, token, state);
                    }
                };
        tracker =
                scene.on(
                        new Caches(
                                files,
                                InstantSource.system(),
                                (whole, own) -> logged.add(whole),
                                (time, by) -> {}));
        tracker.read(new View.WholeBoard());
        final GitHubGraphQl.ProjectItem moved =
                TrackerScene.item(new Built(1), TrackerScene.option("F_status", "Done"));
        scene.projects.readBackAnswers.add(
                changes ->
                        new GitHubGraphQl.Written(
                                new org.fuin.porelo.forge.github.Batch<>(
                                        changes.stream()
                                                .map(
                                                        change ->
                                                                org.fuin.porelo.forge.github.Batch
                                                                        .Outcome.of(moved))
                                                .toList(),
                                        null,
                                        Duration.ofSeconds(1)),
                                null));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWriteGitHubTookIsAnsweredDoneWhenTheCacheFileFindsNoMemory(final boolean asCause) {
        // Harm: the planner is told the outcome of a move that stands is unknown.
        wrapped = asCause;
        runsShort.set(1);

        final List<BatchResult> results = move();

        assertThat(results)
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.Written.class,
                        each ->
                                assertThat(each.commands())
                                        .as("the move GitHub took")
                                        .singleElement()
                                        .isInstanceOf(CommandResult.Done.class));
        assertThat(logged)
                .as("the log says what ran short")
                .contains("github cache: file not written, the adapter's memory ran short");
    }

    @Test
    void theCacheFileIsWrittenAgainAfterItFoundNoMemory() {
        // Harm: a restart reads a state from before the move, for good.
        runsShort.set(1);
        move();
        final long tries = logged.stream().filter(each -> each.contains("not written")).count();

        tracker.read(new View.WholeBoard());

        assertThat(tries).as("the write that found no memory").isEqualTo(1);
        assertThat(
                        new CacheFile(copies.resolve("own"))
                                .read(
                                        TrackerScene.WEB,
                                        TrackerScene.ORG,
                                        1,
                                        TrackerScene.TOKEN,
                                        logged::add)
                                .items())
                .as("the file holds the move")
                .singleElement()
                .satisfies(item -> assertThat(item.toString()).contains("O_Done"));
    }

    @Test
    void aWriteCutByMissingMemoryAfterItWasSentIsUnknown() {
        // Harm: the call dies without a word on a write that may stand on GitHub.
        runShortAt(WRITES);

        assertThat(move())
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.Written.class,
                        each ->
                                assertThat(each.commands())
                                        .singleElement()
                                        .isInstanceOfSatisfying(
                                                CommandResult.Unknown.class,
                                                unknown ->
                                                        assertThat(unknown.why().message())
                                                                .contains("memory ran short")));
    }

    @Test
    void aWriteThatFoundNoMemoryBeforeItWasSentIsNotWritten() {
        // Harm: the caller looks for a write that was never sent.
        runShortAt(Set.of("look"));

        assertThat(move())
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.NotWritten.class,
                        each -> assertThat(each.why().message()).contains("memory ran short"));
        assertThat(scene.projects.calls)
                .as("nothing is sent")
                .noneMatch(call -> WRITES.contains(call.method()));
    }

    @Test
    void aBoardWhoseRefreshFoundNoMemoryIsReadAnewAndItsFileStays() {
        // Harm: a board left half refreshed is served, and stored, as the whole one.
        final ChangeToken token = tracker.read(new View.WholeBoard()).token();
        runShortAt(Set.of("look"));

        assertThatThrownBy(() -> poll(token)).hasMessageContaining("memory ran short");
        scene.projects.beforeAnswer = null;

        assertThatThrownBy(() -> poll(token))
                .isInstanceOfSatisfying(
                        TrackerException.class,
                        e -> assertThat(e.failure()).isInstanceOf(Failure.NotLoaded.class));
        assertThat(stored().items()).as("the file as it was").hasSize(1);
        final BoardContent anew = tracker.read(new View.WholeBoard());
        assertThat(anew.issues()).as("the board read anew").hasSize(1);
        assertThat(anew.token()).as("a token never handed out before").isNotEqualTo(token);
    }

    private void poll(final ChangeToken since) {
        try {
            tracker.read(new View.ChangedSince(since));
        } catch (final OutOfMemoryError e) {
            throw new AssertionError("The poll ended with no answer", e);
        }
    }

    private Cached.State stored() {
        return new CacheFile(copies.resolve("own"))
                .read(TrackerScene.WEB, TrackerScene.ORG, 1, TrackerScene.TOKEN, logged::add);
    }

    private void runShortAt(final Set<String> methods) {
        scene.projects.beforeAnswer =
                call -> {
                    if (methods.contains(call.method())) {
                        throw new OutOfMemoryError("made by the test");
                    }
                };
    }

    private List<BatchResult> move() {
        try {
            return tracker.execute(
                    List.of(
                            new Batch(
                                    new BatchId("b"),
                                    List.of(
                                            new Command.MoveTo(
                                                    new CommandId("c"),
                                                    new IssueRef("app#1"),
                                                    "Done")))),
                    Duration.ofMinutes(5));
        } catch (final OutOfMemoryError e) {
            // JUnit ends the whole run at this error, so it is a failure of the one test.
            throw new AssertionError("The write ended with no answer", e);
        }
    }
}
