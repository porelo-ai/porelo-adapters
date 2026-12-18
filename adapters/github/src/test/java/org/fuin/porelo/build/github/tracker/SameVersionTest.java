package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.tracker.TrackerScene.REPOSITORY;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.Version;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * One issue gets one version whichever view read it, so an expectation built on a whole board read
 * is judged as one built on a read by name.
 */
class SameVersionTest {

    @TempDir Path copies;

    private static IssueRef ref(final int number) {
        return new IssueRef(REPOSITORY + "#" + number);
    }

    private static Version versionOf(final List<Issue> issues, final int number) {
        return issues.stream()
                .filter(issue -> issue.ref().equals(ref(number)))
                .findFirst()
                .orElseThrow()
                .version();
    }

    @Test
    void anIssueOnTheBoardHasOneVersionFromTheWholeBoardAndFromAReadByName() {
        // Harm: a write over someone else's change, or a conflict where nothing changed, when an
        // expectation read in one view is checked against a read of another.
        final TrackerScene scene = new TrackerScene(copies);
        final Built story = new Built(1);
        story.labels = List.of("bug", "ui");
        story.parent = new GitHubGraphQl.IssueParent("I_9", 9, REPOSITORY);
        story.children = List.of(TrackerScene.ref(2), TrackerScene.ref(3));
        story.blockedBy = List.of(TrackerScene.ref(4));
        story.assignees = List.of("bob", "ann");
        scene.onBoard(
                story,
                TrackerScene.option("F_status", "Todo"),
                TrackerScene.number("F_estimate", 3));

        final Version whole = versionOf(scene.tracker.read(new View.WholeBoard()).issues(), 1);
        final Version named =
                scene.tracker.read(new View.Issues(ref(1))).issue(ref(1)).orElseThrow().version();

        assertThat(named).as("the read by name gives the board read's version").isEqualTo(whole);
        assertThat(whole.value()).as("a version made by the fingerprints").startsWith("g2:");
    }

    @Test
    void anIssueOffTheBoardHasOneVersionFromTheUnlistedListsAndFromAReadByName() {
        // Harm: an issue taken onto the board from the unlisted view conflicts at once, or a
        // change to it made meanwhile is written over.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        final Built loose = new Built(7);
        loose.labels = List.of("idea");
        scene.offBoard(loose);
        // Only a whole read fills the cache.
        scene.tracker.read(new View.WholeBoard());

        final Version unlisted = versionOf(scene.tracker.read(new View.Unlisted()).issues(), 7);
        final Version named =
                scene.tracker.read(new View.Issues(ref(7))).issue(ref(7)).orElseThrow().version();

        assertThat(named).as("the read by name gives the list's version").isEqualTo(unlisted);
    }

    @Test
    void aClosedIssueWithAnArchivedItemHasOneVersionFromAReadByNameAndFromALinksWritesCheck() {
        // Harm: every links save that names a closed issue whose item is archived is refused as
        // changed elsewhere, at every try, whatever version the caller sends.
        final TrackerScene scene = new TrackerScene(copies);
        final Built waiting = new Built(2);
        waiting.blockedBy = List.of(TrackerScene.ref(3));
        scene.onBoard(waiting, TrackerScene.option("F_status", "Todo"));
        scene.onBoard(new Built(4), TrackerScene.option("F_status", "Todo"));
        // GitHub's items list leaves an archived item out; a read of the issue by number or id
        // still names the item, archived, with its values.
        final Built done = new Built(3);
        done.state = "CLOSED";
        final GitHubGraphQl.IssueOnBoard archived =
                new GitHubGraphQl.IssueOnBoard(
                        done.issue(),
                        "ITEM_I_3",
                        List.of(TrackerScene.option("F_status", "Done")),
                        TrackerScene.END,
                        1,
                        true);
        scene.projects.byNumber.put(done.repository + "#" + done.number, archived);
        scene.projects.onBoard.put(TrackerScene.PROJECT_ID + " " + done.id, archived);
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final Issue answered =
                scene.tracker.read(new View.Issues(ref(3))).issue(ref(3)).orElseThrow();

        final List<BatchResult> written =
                scene.tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("b"),
                                        List.of(
                                                Expectation.unchanged(
                                                        ref(3),
                                                        answered.version(),
                                                        Part.Own.COLUMN)),
                                        List.of(
                                                new Command.SetBlockers(
                                                        new CommandId("s"),
                                                        ref(2),
                                                        new Members.Changed<IssueId>(
                                                                List.of(ref(4)),
                                                                List.of(ref(3))))))),
                        java.time.Duration.ofMinutes(5));

        assertThat(answered.onBoard()).as("an archived item counts as no item").isFalse();
        assertThat(written)
                .as("the check reads the archived issue at the version a read by name gave")
                .singleElement()
                .isInstanceOf(BatchResult.Written.class);
    }

    @Test
    void aClosedIssueWithAnArchivedItemAndACutListIsAnsweredWithoutTheItemsValues() {
        // Harm: a list cut on the first read is read again by id, which names the archived item
        // with its values, and the issue gets a second version again.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(2), TrackerScene.option("F_status", "Todo"));
        final Built done = new Built(3);
        done.state = "CLOSED";
        done.children = List.of(TrackerScene.ref(4));
        done.childrenPage = new GitHubGraphQl.PageInfo(true, "c1");
        done.childrenTotal = 2;
        final List<GitHubGraphQl.ItemValue> status =
                List.of(
                        TrackerScene.option("F_status", "Done"),
                        TrackerScene.number("F_estimate", 3));
        scene.projects.byNumber.put(
                done.repository + "#" + done.number,
                new GitHubGraphQl.IssueOnBoard(
                        done.issue(), "ITEM_I_3", status, TrackerScene.END, 2, true));
        done.childrenPage = TrackerScene.END;
        done.children = List.of(TrackerScene.ref(4), TrackerScene.ref(5));
        scene.projects.onBoard.put(
                TrackerScene.PROJECT_ID + " " + done.id,
                new GitHubGraphQl.IssueOnBoard(
                        done.issue(), "ITEM_I_3", status, TrackerScene.END, 2, true));
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        final Issue answered =
                scene.tracker.read(new View.Issues(ref(3))).issue(ref(3)).orElseThrow();

        assertThat(answered.onBoard()).as("an archived item counts as no item").isFalse();
        assertThat(answered.fields()).as("without the archived item's values").isEmpty();
    }

    @Test
    void anIssueBlockedByAClosedIssueThatIsNoItemHasOneVersionFromAReadByNameAndALinksWrite() {
        // Harm: the cache leaves a closed blocker that is no item out, a read from GitHub names
        // it, and every links save guarded on the blocked issue is refused as changed elsewhere.
        final TrackerScene scene = new TrackerScene(copies);
        final Built waiting = new Built(1);
        waiting.blockedBy = List.of(TrackerScene.ref(3));
        scene.onBoard(waiting, TrackerScene.option("F_status", "Todo"));
        scene.onBoard(new Built(4), TrackerScene.option("F_status", "Todo"));
        final Built done = new Built(3);
        done.state = "CLOSED";
        scene.offBoard(done);
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final Issue answered =
                scene.tracker.read(new View.Issues(ref(1))).issue(ref(1)).orElseThrow();

        final List<BatchResult> written =
                scene.tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("b"),
                                        List.of(
                                                Expectation.unchanged(
                                                        ref(1),
                                                        answered.version(),
                                                        Part.Own.BLOCKED_BY)),
                                        List.of(
                                                new Command.SetBlockers(
                                                        new CommandId("s"),
                                                        ref(1),
                                                        new Members.Changed<IssueId>(
                                                                List.of(ref(4)), List.of()))))),
                        java.time.Duration.ofMinutes(5));

        assertThat(answered.blockedBy()).as("the closed blocker that is no item").isEmpty();
        assertThat(written)
                .as("the check reads the blocked issue at the version a read by name gave")
                .singleElement()
                .isInstanceOf(BatchResult.Written.class);
    }

    @Test
    void anIssueOutsideBlockedByAClosedIssueThatIsNoItemHasOneVersionFromAReadByNameAndAWrite() {
        // Harm: an issue the cache does not hold is read by name from GitHub with a closed blocker
        // that is no item, a write's check leaves that blocker out, and the save is refused.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(4), TrackerScene.option("F_status", "Todo"));
        final Built done = new Built(3);
        done.state = "CLOSED";
        scene.offBoard(done);
        final Built outside = new Built(7);
        outside.repository = "porelo-ai/other";
        outside.blockedBy = List.of(TrackerScene.ref(3));
        final GitHubGraphQl.IssueOnBoard read =
                new GitHubGraphQl.IssueOnBoard(
                        outside.issue(), null, List.of(), TrackerScene.END, 0, false);
        scene.projects.byNumber.put("porelo-ai/other#7", read);
        scene.projects.onBoard.put(TrackerScene.PROJECT_ID + " " + outside.id, read);
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final IssueRef seven = new IssueRef("porelo-ai/other#7");
        final Issue answered =
                scene.tracker.read(new View.Issues(seven)).issue(seven).orElseThrow();

        final List<BatchResult> written =
                scene.tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("b"),
                                        List.of(
                                                Expectation.unchanged(
                                                        seven,
                                                        answered.version(),
                                                        Part.Own.BLOCKED_BY)),
                                        List.of(
                                                new Command.SetBlockers(
                                                        new CommandId("s"),
                                                        seven,
                                                        new Members.Changed<IssueId>(
                                                                List.of(ref(4)), List.of()))))),
                        java.time.Duration.ofMinutes(5));

        assertThat(answered.blockedBy()).as("the closed blocker that is no item").isEmpty();
        assertThat(written)
                .as("the check reads the issue at the version a read by name gave")
                .singleElement()
                .isInstanceOf(BatchResult.Written.class);
    }
}
