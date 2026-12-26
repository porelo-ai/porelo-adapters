package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.assertj.core.groups.Tuple;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The one name each issue has in every answer of the tracker and in every call to it. */
class BoardNamesTest {

    private static final IssueRef ONE = new IssueRef("app#1");

    private static final IssueRef OUTSIDE = new IssueRef("other/repo#12");

    @TempDir Path copies;

    /** Issue 1 of a repository written in mixed case, waiting on another owner's issue 12. */
    private TrackerScene scene() {
        final TrackerScene scene = new TrackerScene(copies);
        final Built one = new Built(1);
        one.repository = "porelo-ai/App";
        one.blockedBy = List.of(new GitHubGraphQl.IssueRef("I_12", 12, 12, "Other/Repo"));
        scene.onBoard(one, TrackerScene.option("F_status", "Todo"));
        final Built two = new Built(2);
        two.repository = "porelo-ai/App";
        scene.offBoard(two);
        final Built twelve = new Built(12);
        twelve.repository = "Other/Repo";
        final GitHubGraphQl.IssueOnBoard outside =
                new GitHubGraphQl.IssueOnBoard(
                        twelve.issue(), null, List.of(), TrackerScene.END, 0, false);
        scene.projects.byNumber.put("Other/Repo#12", outside);
        scene.projects.byNumber.put("other/repo#12", outside);
        scene.projects.onBoard.put(TrackerScene.PROJECT_ID + " I_12", outside);
        return scene;
    }

    private static List<BatchResult> execute(final TrackerScene scene, final Command... each) {
        return scene.tracker.execute(
                java.util.Arrays.stream(each)
                        .map(one -> new Batch(new BatchId(one.id().value()), List.of(one)))
                        .toList(),
                Duration.ofMinutes(5));
    }

    @Test
    void everyViewGivesAnIssueTheSameFourNames() {
        // Harm: an issue under two names is two issues to a caller, or none it can write to.
        final TrackerScene scene = scene();

        final List<Issue> whole = scene.tracker.read(new View.WholeBoard()).issues();

        assertThat(whole)
                .as("the item, the open issue that is none, and the blocker outside")
                .extracting(Issue::ref, Issue::sortKey, Issue::shortName, Issue::mention)
                .containsExactlyInAnyOrder(
                        Tuple.tuple(ONE, "app#0000000001", "#1", "porelo-ai/app#1"),
                        Tuple.tuple(
                                new IssueRef("app#2"), "app#0000000002", "#2", "porelo-ai/app#2"),
                        Tuple.tuple(OUTSIDE, "other/repo#0000000012", "#12", "other/repo#12"));
        final Issue one = whole.stream().filter(i -> i.ref().equals(ONE)).findFirst().orElseThrow();
        assertThat(one.blockedBy()).as("another owner's issue").containsExactly(OUTSIDE);
        assertThat(scene.tracker.read(new View.Issues(ONE)).issue(ONE))
                .as("read by the name it was answered with")
                .contains(one);
        assertThat(scene.tracker.read(new View.Unlisted()).issues())
                .as("off the board")
                .extracting(Issue::ref)
                .containsExactly(new IssueRef("app#2"));
        assertThat(scene.tracker.read(new View.Reload()).issues())
                .as("a reload")
                .containsExactlyInAnyOrderElementsOf(whole);
    }

    @Test
    void anIssueUnchangedIsAnsweredAsTheSameObject() {
        // Harm: the service maps and measures every issue of a large board anew on each read.
        final TrackerScene scene = scene();
        final Issue first = scene.tracker.read(new View.WholeBoard()).issues().getFirst();

        final Issue again = scene.tracker.read(new View.WholeBoard()).issues().getFirst();

        assertThat(again).as("the issue answered again").isSameAs(first);
    }

    @Test
    void aNameInAnotherFormIsMissingAndTheOthersAreAnswered() {
        // Harm: GitHub's full name reaches the issue too, so one issue has two names.
        final TrackerScene scene = scene();
        scene.tracker.read(new View.WholeBoard());
        final IssueRef full = new IssueRef("porelo-ai/app#1");
        final IssueRef upper = new IssueRef("App#1");
        final IssueRef padded = new IssueRef("app#0000000001");

        final IssueSet set = scene.tracker.read(new View.Issues(ONE, full, upper, padded));

        assertThat(set.issues().keySet()).as("the one name").containsExactly(ONE);
        assertThat(set.missing())
                .as("the other forms")
                .containsExactlyInAnyOrder(full, upper, padded);
    }

    @Test
    void anotherOwnersIssueIsReachedByTheNameItIsAnsweredWith() {
        // Harm: a blocker of another owner is shown and can neither be read nor taken off.
        final TrackerScene scene = scene();
        scene.tracker.read(new View.WholeBoard());

        assertThat(scene.tracker.read(new View.Issues(OUTSIDE)).issue(OUTSIDE))
                .as("read by name")
                .map(Issue::mention)
                .contains("other/repo#12");
        final List<GitHubGraphQl.ItemChange> sent = new java.util.ArrayList<>();
        scene.projects.readBackAnswers.add(
                changes -> {
                    sent.addAll(changes);
                    return new GitHubGraphQl.Written(
                            new org.fuin.porelo.forge.github.Batch<>(
                                    changes.stream()
                                            .map(
                                                    change ->
                                                            org.fuin.porelo.forge.github.Batch
                                                                    .Outcome
                                                                    .<GitHubGraphQl.ProjectItem>
                                                                            savedWithout())
                                            .toList(),
                                    null,
                                    Duration.ofSeconds(1)),
                            null);
                });
        assertThat(
                        execute(
                                scene,
                                new Command.SetBlockers(
                                        new CommandId("free"),
                                        ONE,
                                        new Members.Changed<IssueId>(List.of(), List.of(OUTSIDE)))))
                .as("taken off as a blocker")
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.Written.class,
                        done ->
                                assertThat(done.commands())
                                        .singleElement()
                                        .isInstanceOf(CommandResult.Done.class));
        assertThat(sent)
                .as("what GitHub was asked to change")
                .singleElement()
                .isInstanceOfSatisfying(
                        GitHubGraphQl.ItemChange.RemoveBlocker.class,
                        remove -> assertThat(remove.toString()).contains("I_1", "I_12"));
    }

    @Test
    void aRepositoryWhoseNameIsNoIdOfTheBoardCostsNoReadAndIsReachedByItsName() {
        // Harm: one issue of .github or a..b fails every read of the whole board, or is shown
        // under a name no call takes.
        final TrackerScene scene = scene();
        final Built dotted = new Built(3);
        dotted.repository = "porelo-ai/a..b";
        scene.onBoard(dotted, TrackerScene.option("F_status", "Todo"));
        final Built hidden = new Built(4);
        hidden.repository = "porelo-ai/.github";
        scene.onBoard(hidden, TrackerScene.option("F_status", "Todo"));
        final IssueRef three = new IssueRef("porelo-ai/a..b#3");
        final IssueRef four = new IssueRef("porelo-ai/.github#4");

        final List<Issue> whole = scene.tracker.read(new View.WholeBoard()).issues();

        assertThat(whole).as("the whole board").extracting(Issue::ref).contains(ONE, three, four);
        assertThat(scene.tracker.read(new View.Issues(three, four)).issues().keySet())
                .as("read by the names they were answered with")
                .containsExactlyInAnyOrder(three, four);
    }

    @Test
    void aBlockerTakenOffByANameInAnotherFormIsRefused() {
        // Harm: the caller is told the blocker is gone, and it stays.
        final TrackerScene scene = scene();
        scene.tracker.read(new View.WholeBoard());
        final String wrong = "porelo-ai/app#2";

        assertThat(
                        execute(
                                scene,
                                new Command.SetBlockers(
                                        new CommandId("free"),
                                        ONE,
                                        new Members.Changed<IssueId>(
                                                List.of(), List.of(new IssueRef(wrong))))))
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.NotWritten.class,
                        none ->
                                assertThat(none.why())
                                        .isInstanceOfSatisfying(
                                                Failure.NotFound.class,
                                                why -> assertThat(why.what()).isEqualTo(wrong)));
    }

    @Test
    void aCommentOnAnIssueGitHubNoLongerShowsIsRefusedUnderTheNameOfTheCall() {
        // Harm: the issue was moved to another repository, and the person reads "Not Found" of
        // nothing.
        final TrackerScene scene = scene();
        scene.tracker.read(new View.WholeBoard());
        scene.rest.failing.put(
                "createIssueComment", GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null));
        final CommandId id = new CommandId("said");

        assertThat(execute(scene, new Command.AddComment(id, new IssueRef("app#99"), "Built.")))
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.Written.class,
                        answer ->
                                assertThat(answer.commands())
                                        .containsExactly(
                                                new CommandResult.Failed(
                                                        id,
                                                        new Failure.NotFound(
                                                                "app#99",
                                                                "GitHub shows no issue app#99."))));
    }

    @Test
    void anIssueGitHubDoesNotShowIsRefusedUnderTheNameOfTheCall() {
        // Harm: a person reads of an issue by a name the board never shows.
        final TrackerScene scene = scene();
        scene.tracker.read(new View.WholeBoard());

        assertThat(
                        execute(
                                scene,
                                new Command.MoveTo(
                                        new CommandId("m"), new IssueRef("app#99"), "Done")))
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.NotWritten.class,
                        none ->
                                assertThat(none.why())
                                        .isEqualTo(
                                                new Failure.NotFound(
                                                        "app#99",
                                                        "GitHub shows no issue app#99.")));
    }

    @Test
    void aBatchThatNamesNoIssueIsRefusedInItsPlaceAndTheOthersAreWritten() {
        // Harm: one wrong name stops every write of the call, or the answers stand at the
        // batches of others.
        final TrackerScene scene = scene();
        scene.tracker.read(new View.WholeBoard());
        final String wrong = "porelo-ai/app#1";

        final List<BatchResult> written =
                execute(
                        scene,
                        new Command.MoveTo(new CommandId("w1"), new IssueRef(wrong), "Done"),
                        new Command.MoveTo(new CommandId("w2"), ONE, "Done"));

        assertThat(written)
                .extracting(BatchResult::batch)
                .extracting(BatchId::value)
                .as("the answers in the order of the batches")
                .containsExactly("w1", "w2");
        assertThat(written.getFirst())
                .as("the wrong name")
                .isInstanceOfSatisfying(
                        BatchResult.NotWritten.class,
                        none -> {
                            assertThat(none.command()).isEqualTo(new CommandId("w1"));
                            assertThat(none.why())
                                    .isInstanceOfSatisfying(
                                            Failure.NotFound.class,
                                            why -> assertThat(why.what()).isEqualTo(wrong));
                        });
        assertThat(written.getLast()).as("the other").isInstanceOf(BatchResult.Written.class);
    }
}
