package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a write leaves unsure in the project's cache is read again at the next refresh: a change
 * GitHub moves no time for (an item answered without its issue, a link) is found by no other read,
 * so a cache that forgets it answers the board wrong until the next whole read.
 */
class WriteMarksTest {

    @TempDir Path copies;

    private TrackerScene scene;

    private BoardContent whole;

    private void board() {
        scene = new TrackerScene(copies);
        for (final int number : new int[] {7, 8, 9}) {
            scene.onBoard(new TrackerScene.Built(number), TrackerScene.option("F_status", "Todo"));
        }
        whole = scene.tracker.read(new View.WholeBoard(), Progress.NONE);
    }

    @Test
    void aMoveAnsweredWithoutItsItemStaysMarkedThoughALabelWriteOfTheIssueFollows() {
        // Harm: the label's lay takes the move's mark away, and the cache answers the old column
        // until the next whole read, since a move moves no time of the issue.
        board();
        answering(changes -> saved(changes, change -> Batch.Outcome.savedWithout()));

        scene.tracker.execute(
                List.of(
                        batch(
                                new Command.MoveTo(new CommandId("m"), ref(7), "Done"),
                                new Command.SetLabels(
                                        new CommandId("l"),
                                        ref(7),
                                        new Members.Exactly<>(List.of("bug"))))),
                Duration.ofMinutes(5));

        assertThat(readAgainAtTheNextPoll()).as("issues the next poll reads again").contains("I_7");
    }

    @Test
    void aListOfChildrenSavedInPartIsReadAgain() {
        // Harm: one child linked and one refused leaves the cache without the linked one, and a
        // link moves no time GitHub shows, so no later poll finds it.
        board();
        answering(
                changes -> {
                    final List<Batch.Outcome<GitHubGraphQl.ProjectItem>> outcomes =
                            new ArrayList<>();
                    outcomes.add(Batch.Outcome.savedWithout());
                    for (int at = 1; at < changes.size(); at++) {
                        outcomes.add(Batch.Outcome.refused("refused by the test"));
                    }
                    return outcomes;
                });

        scene.tracker.execute(
                List.of(
                        batch(
                                new Command.SetChildren(
                                        new CommandId("c"),
                                        ref(7),
                                        new Members.Changed<IssueId>(
                                                List.of(ref(8), ref(9)), List.of())))),
                Duration.ofMinutes(5));

        assertThat(readAgainAtTheNextPoll())
                .as("issues the next poll reads again")
                .containsAnyOf("I_7", "I_8", "I_9");
    }

    @Test
    void aFailureOfTheAdapterAfterAWriteReadsEveryIssueNamedAgain() {
        // Harm: the move stands on GitHub, the call answers unknown, and the cache keeps the old
        // column as current until the next whole read.
        board();
        // An item whose further values GitHub names no cursor for: the adapter's lay fails.
        answering(
                changes ->
                        saved(
                                changes,
                                change ->
                                        Batch.Outcome.of(
                                                new GitHubGraphQl.ProjectItem(
                                                        "ITEM_I_7",
                                                        false,
                                                        TrackerScene.UPDATED,
                                                        new TrackerScene.Built(7).issue(),
                                                        List.of(),
                                                        new GitHubGraphQl.PageInfo(true, null),
                                                        9))));

        scene.tracker.execute(
                List.of(batch(new Command.MoveTo(new CommandId("m"), ref(7), "Done"))),
                Duration.ofMinutes(5));

        assertThat(readAgainAtTheNextPoll()).as("issues the next poll reads again").contains("I_7");
    }

    /** Answers the next write that reads its items back with the outcomes given. */
    private void answering(
            final Function<
                            List<GitHubGraphQl.ItemChange>,
                            List<Batch.Outcome<GitHubGraphQl.ProjectItem>>>
                    outcomes) {
        scene.projects.readBackAnswers.add(
                changes ->
                        new GitHubGraphQl.Written(
                                new Batch<>(outcomes.apply(changes), null, Duration.ofSeconds(1)),
                                null));
    }

    private static List<Batch.Outcome<GitHubGraphQl.ProjectItem>> saved(
            final List<GitHubGraphQl.ItemChange> changes,
            final Function<GitHubGraphQl.ItemChange, Batch.Outcome<GitHubGraphQl.ProjectItem>>
                    each) {
        return changes.stream().map(each).toList();
    }

    /** {@return the node ids the next poll reads by id} */
    private List<String> readAgainAtTheNextPoll() {
        final int before = scene.projects.calls.size();
        scene.tracker.read(new View.ChangedSince(whole.token()), Progress.NONE);
        final List<String> read = new ArrayList<>();
        for (final FakeGitHub.Call call :
                scene.projects.calls.subList(before, scene.projects.calls.size())) {
            if (call.method().equals("issueBoard")) {
                for (final Object arg : call.arguments()) {
                    if (arg instanceof List<?> ids) {
                        ids.forEach(id -> read.add(String.valueOf(id)));
                    }
                }
            }
        }
        return read;
    }

    private static IssueRef ref(final int number) {
        return new IssueRef(TrackerScene.REPOSITORY + "#" + number);
    }

    private static org.fuin.porelo.issues.api.command.Batch batch(final Command... commands) {
        return new org.fuin.porelo.issues.api.command.Batch(new BatchId("b"), List.of(commands));
    }
}
