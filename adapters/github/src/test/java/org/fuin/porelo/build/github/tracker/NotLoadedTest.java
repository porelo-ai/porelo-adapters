package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.fuin.porelo.build.github.tracker.TrackerScene.REPOSITORY;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

/**
 * Only a whole read fills an empty cache: every other call on it is refused as not loaded and asks
 * GitHub nothing, so a poll, a schema or a write never starts the board's whole read unasked.
 */
class NotLoadedTest {

    @TempDir Path copies;

    private static TrackerScene board(final Path copies) {
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        scene.openList(REPOSITORY);
        return scene;
    }

    private static void refusedAsNotLoaded(final TrackerScene scene, final Executable call) {
        final TrackerException thrown =
                catchThrowableOfType(TrackerException.class, () -> call.execute());
        assertThat(thrown).as("the call is refused").isNotNull();
        assertThat(thrown.failure()).as("the case").isInstanceOf(Failure.NotLoaded.class);
        assertThat(thrown.failure().message())
                .as("the words name the board")
                .contains(TrackerScene.BOARD.value());
        assertThat(scene.requests()).as("GitHub is asked nothing").isZero();
    }

    @Test
    void aPollOnAnEmptyCacheIsRefusedAsNotLoadedAskingGitHubNothing() {
        // Harm: a poll reads the whole board unasked and holds the caller for a minute.
        final TrackerScene scene = board(copies);
        refusedAsNotLoaded(
                scene,
                () ->
                        scene.tracker.read(
                                new View.ChangedSince(new ChangeToken("0")), Progress.NONE));
    }

    @Test
    void theSchemaIssuesAndUnlistedOnAnEmptyCacheAreRefusedAsNotLoaded() {
        // Harm: a read answers from a board the adapter never read, or reads it whole unasked.
        final TrackerScene scene = board(copies);
        refusedAsNotLoaded(scene, () -> scene.tracker.read(new View.BoardSchema()));
        refusedAsNotLoaded(
                scene, () -> scene.tracker.read(new View.Issues(new IssueRef(REPOSITORY + "#1"))));
        refusedAsNotLoaded(scene, () -> scene.tracker.read(new View.Unlisted()));
    }

    @Test
    void aWriteOnAnEmptyCacheIsNotWrittenAsNotLoadedAndSendsNothing() {
        // Harm: a save checked against no board at all, or written blind.
        final TrackerScene scene = board(copies);

        final List<BatchResult> results =
                scene.tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("b"),
                                        List.of(
                                                new Command.MoveTo(
                                                        new CommandId("c"),
                                                        new IssueRef(REPOSITORY + "#1"),
                                                        "Done")))),
                        java.time.Duration.ofMinutes(5));

        assertThat(results).as("one answer").hasSize(1);
        assertThat(results.getFirst()).as("not written").isInstanceOf(BatchResult.NotWritten.class);
        assertThat(((BatchResult.NotWritten) results.getFirst()).why())
                .as("the case")
                .isInstanceOf(Failure.NotLoaded.class);
        assertThat(scene.requests()).as("GitHub is asked nothing").isZero();
    }

    @Test
    void theWholeBoardFillsAnEmptyCacheAndThenThePollIsAnswered() {
        // Harm: the caller's recovery, a whole read and the call again, fails a second time.
        final TrackerScene scene = board(copies);

        final ChangeToken token = scene.tracker.read(new View.WholeBoard()).token();
        scene.quiet();

        assertThat(scene.tracker.read(new View.BoardSchema()).columns())
                .as("the schema from the filled cache")
                .contains("Todo");
        assertThat(scene.tracker.read(new View.ChangedSince(token), Progress.NONE))
                .as("the poll is answered")
                .isNotNull();
    }
}
