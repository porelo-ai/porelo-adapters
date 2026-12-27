package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.tracker.TrackerScene.REPOSITORY;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.IssueFieldValueSingleSelectOption;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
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
        return new IssueRef("app#" + number);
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
        final IssueRef seven = new IssueRef("other#7");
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

    @Test
    void anIssueOutsideWithAClosedSubIssueThatIsNoItemHasOneVersionFromAReadByNameAndAWrite() {
        // Harm: a parent read by name names a closed sub-issue the cache leaves out, and every
        // links save guarded on its sub-issues is refused as changed elsewhere.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(4), TrackerScene.option("F_status", "Todo"));
        final Built done = new Built(3);
        done.state = "CLOSED";
        scene.offBoard(done);
        final Built outside = new Built(7);
        outside.repository = "porelo-ai/other";
        outside.children = List.of(TrackerScene.ref(3));
        final GitHubGraphQl.IssueOnBoard read =
                new GitHubGraphQl.IssueOnBoard(
                        outside.issue(), null, List.of(), TrackerScene.END, 0, false);
        scene.projects.byNumber.put("porelo-ai/other#7", read);
        scene.projects.onBoard.put(TrackerScene.PROJECT_ID + " " + outside.id, read);
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final IssueRef seven = new IssueRef("other#7");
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
                                                        Part.Own.CHILDREN)),
                                        List.of(
                                                new Command.SetBlockers(
                                                        new CommandId("s"),
                                                        seven,
                                                        new Members.Changed<IssueId>(
                                                                List.of(ref(4)), List.of()))))),
                        java.time.Duration.ofMinutes(5));

        assertThat(answered.children()).as("the closed sub-issue that is no item").isEmpty();
        assertThat(written)
                .as("the check reads the parent at the version a read by name gave")
                .singleElement()
                .isInstanceOf(BatchResult.Written.class);
    }

    private static final FieldName PRIORITY = new FieldName("Priority");

    /** An issue holding the organization's Priority High, as REST and GraphQL each show it. */
    private static Built withPriority(final int number) {
        final Built built = new Built(number);
        built.own =
                List.of(
                        Models.of(
                                IssueFieldValue.class,
                                "issueFieldId",
                                31L,
                                "issueFieldName",
                                "Priority",
                                "dataType",
                                IssueFieldValue.DataTypeEnum.SINGLE_SELECT,
                                "value",
                                "High",
                                "singleSelectOption",
                                Models.of(
                                        IssueFieldValueSingleSelectOption.class,
                                        "id",
                                        2L,
                                        "name",
                                        "High")));
        built.options = List.of(new GitHubGraphQl.IssueFieldOption("Priority", "High"));
        return built;
    }

    @Test
    void anOrganizationsPriorityHasOneKindFromAReadFromGitHubAndFromTheCache() {
        // Harm: a write guarding Priority with the version a read by name gave is refused as
        // changed elsewhere, though nobody changed it.
        final TrackerScene scene = new TrackerScene(copies);
        scene.rest.issueFieldsHeld.add(IssueCases.priority());
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        scene.onBoard(withPriority(7), TrackerScene.option("F_status", "Todo"));

        final Issue named = scene.tracker.read(new View.Issues(ref(7))).issue(ref(7)).orElseThrow();
        scene.tracker.read(new View.Reload());
        final Issue held =
                scene.tracker.read(new View.WholeBoard()).issues().stream()
                        .filter(issue -> issue.ref().equals(ref(7)))
                        .findFirst()
                        .orElseThrow();
        final List<BatchResult> written = guardingPriority(scene, named);

        assertThat(named.fields().get(PRIORITY))
                .as("Priority as read from GitHub")
                .isEqualTo(new FieldValue.Option("High"));
        assertThat(held.fields().get(PRIORITY))
                .as("Priority as the cache answers it")
                .isEqualTo(new FieldValue.Option("High"));
        assertThat(named.version()).as("one version in both").isEqualTo(held.version());
        assertThat(written)
                .as("a write guarding Priority with the version of the read by name")
                .singleElement()
                .isInstanceOf(BatchResult.Written.class);
    }

    @Test
    void anOrganizationsPriorityKeepsItsKindOnAnIssueWhoseClosedLinksAreLeftOut() {
        // Harm: an issue made anew without its closed sub-issue or blocker loses the kind of its
        // Priority again, and a write guarding it is refused.
        final TrackerScene scene = new TrackerScene(copies);
        scene.rest.issueFieldsHeld.add(IssueCases.priority());
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        final Built done = new Built(3);
        done.state = "CLOSED";
        scene.offBoard(done);
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final Built waiting = withPriority(7);
        waiting.blockedBy = List.of(TrackerScene.ref(3));
        scene.onBoard(waiting, TrackerScene.option("F_status", "Todo"));

        final Issue named = scene.tracker.read(new View.Issues(ref(7))).issue(ref(7)).orElseThrow();

        assertThat(named.blockedBy()).as("the closed blocker that is no item").isEmpty();
        assertThat(named.fields().get(PRIORITY))
                .as("Priority as read from GitHub")
                .isEqualTo(new FieldValue.Option("High"));
    }

    /** Moves an issue, expecting its Priority as the version given with it has it. */
    private static List<BatchResult> guardingPriority(final TrackerScene scene, final Issue seen) {
        return scene.tracker.execute(
                List.of(
                        new Batch(
                                new BatchId("b"),
                                List.of(
                                        Expectation.unchanged(
                                                seen.ref(),
                                                seen.version(),
                                                new Part.BoardField(PRIORITY))),
                                List.of(
                                        new Command.SetTitle(
                                                new CommandId("s"), seen.ref(), "Read it anew")))),
                java.time.Duration.ofMinutes(5));
    }

    /** Shows a closed issue of a board repository, its item archived or removed. */
    private static TrackerScene withClosed(final Path copies, final boolean archived) {
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        final Built done = new Built(3);
        done.state = "CLOSED";
        scene.offBoard(done);
        final GitHubGraphQl.IssueOnBoard shown = place(done, archived);
        scene.projects.byNumber.put(done.repository + "#" + done.number, shown);
        scene.projects.onBoard.put(TrackerScene.PROJECT_ID + " " + done.id, shown);
        return scene;
    }

    private static GitHubGraphQl.IssueOnBoard place(final Built done, final boolean archived) {
        return archived
                ? new GitHubGraphQl.IssueOnBoard(
                        done.issue(),
                        "ITEM_I_3",
                        List.of(TrackerScene.option("F_status", "Done")),
                        TrackerScene.END,
                        1,
                        true)
                : new GitHubGraphQl.IssueOnBoard(
                        done.issue(), null, List.of(), TrackerScene.END, 0, false);
    }

    @Test
    void aNamedIssueTheCacheHoldsIsAnsweredArchivedOnlyWhenGitHubHoldsAnArchivedItemOfIt() {
        // Harm: the planner takes a done and archived story for one that was taken off the board.
        final TrackerScene kept = withClosed(copies.resolve("archived"), true);
        final TrackerScene removed = withClosed(copies.resolve("removed"), false);
        kept.tracker.read(new View.WholeBoard());
        removed.tracker.read(new View.WholeBoard());

        final Issue archived =
                kept.tracker.read(new View.Issues(ref(3))).issue(ref(3)).orElseThrow();
        final Issue gone =
                removed.tracker.read(new View.Issues(ref(3))).issue(ref(3)).orElseThrow();

        assertThat(kept.projects.calls)
                .as("the cache holds the issue, so none is read by number")
                .noneMatch(call -> call.toString().contains("issueBoardByNumber"));
        assertThat(archived.archived()).as("the archived one").isTrue();
        assertThat(archived.onBoard()).as("the archived one on the board").isFalse();
        assertThat(gone.archived()).as("the removed one").isFalse();
        assertThat(gone.onBoard()).as("the removed one on the board").isFalse();
        assertThat(archived.version()).as("one version in both").isEqualTo(gone.version());
    }

    @Test
    void aNamedIssueTheCacheDoesNotHoldIsAnsweredArchivedOnlyWhenGitHubHoldsAnArchivedItem() {
        // Harm: the same mistake for a closed issue of a repository the board no longer shows.
        final IssueRef foreign = new IssueRef("other#3");
        final List<Issue> answered = new java.util.ArrayList<>();
        for (final boolean archived : List.of(true, false)) {
            final TrackerScene scene = new TrackerScene(copies.resolve("foreign-" + archived));
            scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
            final Built done = new Built(3);
            done.repository = "porelo-ai/other";
            done.state = "CLOSED";
            scene.projects.byNumber.put("porelo-ai/other#3", place(done, archived));
            scene.tracker.read(new View.WholeBoard());
            answered.add(scene.tracker.read(new View.Issues(foreign)).issue(foreign).orElseThrow());
        }

        assertThat(answered)
                .extracting(Issue::archived)
                .as("archived")
                .containsExactly(true, false);
        assertThat(answered).extracting(Issue::onBoard).as("on board").containsOnly(false);
        assertThat(answered.get(0).version())
                .as("one version in both")
                .isEqualTo(answered.get(1).version());
    }

    @Test
    void aFailedLookForArchivedItemsFailsTheReadInsteadOfAnsweringNotArchived() {
        // Harm: a guess of not archived is taken for GitHub's word.
        final TrackerScene scene = withClosed(copies, true);
        scene.tracker.read(new View.WholeBoard());
        scene.projects.mostIssuesPerRead = 0;

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> scene.tracker.read(new View.Issues(ref(3))))
                .as("the read while GitHub refuses the look")
                .isInstanceOf(org.fuin.porelo.issues.api.TrackerException.class);
    }

    @Test
    void namingOnlyLiveItemsAsksGitHubNothing() {
        // Harm: every look at the board's own issues costs a request of the shared rate limit.
        final TrackerScene scene = withClosed(copies, true);
        scene.tracker.read(new View.WholeBoard());
        final int before = scene.requests();

        scene.tracker.read(new View.Issues(ref(1)));

        assertThat(scene.requests()).as("requests after the read").isEqualTo(before);
    }
}
