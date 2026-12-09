package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.item;
import static org.fuin.porelo.build.github.issues.IssueFixtures.onBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ref;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A write that gives an issue a parent, or takes it from one, changes the parents' sub-issues too,
 * while GitHub's board time does not move for a link: the next look answers the parents as they
 * stand, not as the copy held them before.
 */
class ParentWritesTest {

    private static final String STORY = REPOSITORY + "#1";

    private static final String OTHER_STORY = REPOSITORY + "#2";

    private final Scene scene = new Scene().withBoard();

    private final Pace pace = new Pace();

    private final BoardChanges changes = new BoardChanges(pace);

    /** Where the copies' files go, never the account's own cache. */
    @TempDir static Path files;

    private final BoardCopies copies =
            new BoardCopies(
                    pace,
                    new BoardCopyFiles(files.resolve(java.util.UUID.randomUUID().toString())));

    private final BoardReads board = new BoardReads(pace, changes, copies);

    private final Instant changedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Test
    void aStoryIsAnsweredWithBothChildrenCreatedUnderItAtTheNextLook() {
        // Harm: a story the planner just made shown without its issues until the hourly check.
        final String token = boardOfTwoStories(List.of(), List.of());

        written(
                REPOSITORY + "#41",
                () -> {
                    child(41, 1);
                    stories(List.of(ref("I_41", 41)), List.of());
                });
        written(
                REPOSITORY + "#42",
                () -> {
                    child(42, 1);
                    stories(List.of(ref("I_41", 41), ref("I_42", 42)), List.of());
                });

        assertThat(answered(token, STORY).children())
                .as("the story as GitHub shows it after both children were made under it")
                .containsExactly(REPOSITORY + "#41", REPOSITORY + "#42");
    }

    @Test
    void aChildMovedToAnotherStoryLeavesTheOldStoryAndJoinsTheNewOneAtTheNextLook() {
        // Harm: a child shown under the story it left, or missing from the one it joined.
        child(41, 1);
        final String token = boardOfTwoStories(List.of(ref("I_41", 41)), List.of());

        written(
                REPOSITORY + "#41",
                () -> {
                    child(41, 2);
                    stories(List.of(), List.of(ref("I_41", 41)));
                });

        assertThat(answered(token, STORY).children())
                .as("the story the child left has no sub-issue any more")
                .isEmpty();
        assertThat(answered(token, OTHER_STORY).children())
                .as("the story the child joined has it")
                .containsExactly(REPOSITORY + "#41");
    }

    /** Puts two stories on the board with the children given, reads it whole, gives its token. */
    private String boardOfTwoStories(
            final List<GitHubGraphQl.IssueRef> first, final List<GitHubGraphQl.IssueRef> second) {
        stories(first, second);
        final List<GitHubGraphQl.ProjectItem> items = new ArrayList<>();
        items.add(item(story(1, first).issue(), List.of()));
        items.add(item(story(2, second).issue(), List.of()));
        for (final GitHubGraphQl.IssueRef one : first) {
            items.add(item(childOf(one.number(), 1).issue(), List.of()));
        }
        scene.projects.items.put(ORG + "/1", items);
        return read(null).getLast().changes();
    }

    /**
     * Writes one issue's parent through the adapter: GitHub shows it as {@code change} leaves it,
     * with no time moved, neither the issue's, its item's nor the board's, as measured, and the
     * copy lays it read back.
     */
    private void written(final String reference, final Runnable change) {
        final BoardCopies.Write write =
                copies.beforeWrite(scene.call, changes.holder(scene.call.token()));
        change.run();
        changes.forget();
        copies.afterWrite(scene.call, write, List.of(reference));
        changes.forget();
    }

    /** Shows the two stories by name with the children given, as GitHub stands now. */
    private void stories(
            final List<GitHubGraphQl.IssueRef> first, final List<GitHubGraphQl.IssueRef> second) {
        shown(STORY, onBoard(story(1, first).issue(), List.of()));
        shown(OTHER_STORY, onBoard(story(2, second).issue(), List.of()));
    }

    /** Shows an issue on the board by name as a sub-issue of the story given. */
    private void child(final int number, final int parent) {
        shown(REPOSITORY + "#" + number, onBoard(childOf(number, parent).issue(), List.of()));
    }

    private static Built childOf(final int number, final int parent) {
        final Built child = new Built("I_" + number, number);
        child.parent = new GitHubGraphQl.IssueParent("I_" + parent, parent, REPOSITORY);
        return child;
    }

    private static Built story(final int number, final List<GitHubGraphQl.IssueRef> children) {
        final Built story = new Built("I_" + number, number);
        story.children = children;
        return story;
    }

    /** Shows an issue to a read by its number and to one by its node id alike. */
    private void shown(final String reference, final GitHubGraphQl.IssueOnBoard issue) {
        scene.projects.byNumber.put(reference, issue);
        scene.projects.onBoard.put(issue.issue().id(), issue);
    }

    /** The issue a look with the token answers. */
    private TrackerIssue answered(final String token, final String reference) {
        final List<IssuePage> pages = read(token);
        assertThat(pages.get(0).delta()).as("the look is answered as a delta").isTrue();
        return pages.stream()
                .flatMap(page -> page.issues().stream())
                .filter(issue -> issue.reference().equals(reference))
                .findFirst()
                .orElseThrow(() -> new AssertionError(reference + " is not in the delta"));
    }

    private List<IssuePage> read(final String since) {
        final List<IssuePage> pages = new ArrayList<>();
        IssuePage page = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, since);
        pages.add(page);
        while (page.cursor() != null) {
            page = board.page(scene.call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            pages.add(page);
        }
        return pages;
    }
}
