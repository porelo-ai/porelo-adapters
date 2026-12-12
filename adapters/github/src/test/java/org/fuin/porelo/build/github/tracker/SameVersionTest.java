package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.tracker.TrackerScene.REPOSITORY;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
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
}
