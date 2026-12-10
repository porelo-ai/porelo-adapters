package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.PROJECT_ID;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.SCOPE;
import static org.fuin.porelo.build.github.issues.IssueFixtures.WEB;
import static org.fuin.porelo.build.github.issues.IssueFixtures.item;
import static org.fuin.porelo.build.github.issues.IssueFixtures.items;
import static org.fuin.porelo.build.github.issues.IssueFixtures.offBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.restIssue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A board read from the adapter's copy of the board: read once per change, its pages cut from it,
 * and the repositories' reads of their issues not on the board taking its issues from it.
 */
class BoardCopyReadsTest {

    private final Scene scene = new Scene().withBoard();

    private final Pace pace = new Pace();

    private final BoardChanges changes = new BoardChanges(pace);

    @TempDir Path files;

    private BoardCopies copies;

    private BoardReads board;

    @BeforeEach
    void start() {
        // A directory of its own, so no test reads what another's walk wrote.
        copies = new BoardCopies(pace, new BoardCopyFiles(files));
        board = new BoardReads(pace, changes, copies);
    }

    /** Reads every page of the board, each in a call of its own as the planner makes them. */
    private List<IssuePage> readWhole(final IssueCall call) {
        final List<IssuePage> pages = new ArrayList<>();
        IssuePage page = board.page(call, BOARD, BoardSide.BOARD, null, null, null);
        pages.add(page);
        while (page.cursor() != null) {
            page = board.page(call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            pages.add(page);
        }
        return pages;
    }

    private static List<String> references(final List<IssuePage> pages) {
        final List<String> references = new ArrayList<>();
        pages.forEach(page -> page.issues().forEach(issue -> references.add(issue.reference())));
        return references;
    }

    @Test
    void aBoardIsReadWholeFromItsCopyWithItsFieldsFirstAndItsTokenLast() {
        // Harm: issues lost or answered twice between the pages of a read cut from the copy.
        final List<GitHubGraphQl.ProjectItem> listed = new ArrayList<>(items(150));
        listed.add(
                3,
                new GitHubGraphQl.ProjectItem(
                        "ITEM_draft",
                        false,
                        java.time.Instant.parse("2026-12-09T10:00:00Z"),
                        null,
                        List.of(),
                        IssueFixtures.END,
                        0));
        scene.projects.items.put(ORG + "/1", listed);

        final List<IssuePage> pages = readWhole(scene.call);

        assertThat(references(pages))
                .as("every issue once, in the board's order, the draft left out")
                .hasSize(150)
                .doesNotHaveDuplicates()
                .startsWith(REPOSITORY + "#1", REPOSITORY + "#2", REPOSITORY + "#3")
                .endsWith(REPOSITORY + "#150");
        assertThat(pages.get(0).fields()).as("the fields on the first page").isNotNull();
        assertThat(pages.subList(1, pages.size()))
                .as("only the first page names the fields")
                .allSatisfy(page -> assertThat(page.fields()).isNull());
        assertThat(pages.getLast().changes())
                .as("the last page answers the board's token")
                .startsWith(BoardChanges.BOARD_FORM);
        assertThat(pages.subList(0, pages.size() - 1))
                .as("only the last page answers a token")
                .allSatisfy(page -> assertThat(page.changes()).isNull());
        assertThat(pages)
                .as("every cursor within the contract's bound")
                .allSatisfy(
                        page ->
                                assertThat(page.cursor() == null ? "" : page.cursor())
                                        .hasSizeLessThanOrEqualTo(256));
    }

    @Test
    void aSecondReadOfAnUnchangedBoardAsksGitHubNoItemPage() {
        // Harm: every read of the board walking its whole item list again, minutes each time.
        scene.projects.items.put(ORG + "/1", items(120));
        final List<String> first = references(readWhole(scene.call));
        final int walked = scene.projects.reads("projectItems").size();

        final List<String> second = references(readWhole(scene.call));

        assertThat(second).as("the same issues").isEqualTo(first);
        assertThat(scene.projects.reads("projectItems"))
                .as("no item page asked again for an unchanged board")
                .hasSize(walked);
    }

    @Test
    void aBoardGitHubChangedIsWalkedAnew() {
        // Harm: a read after the board changed answered from the copy before the change.
        scene.projects.items.put(ORG + "/1", items(3));
        readWhole(scene.call);
        final List<GitHubGraphQl.ProjectItem> more = new ArrayList<>(items(4));
        scene.projects.items.put(ORG + "/1", more);
        scene.withBoardChangedAt(IssueFixtures.UPDATED.plusSeconds(600));
        changes.forget();

        assertThat(references(readWhole(scene.call)))
                .as("the issue added since")
                .contains(REPOSITORY + "#4");
    }

    @Test
    void aWriteThroughTheAdapterEndsTheCopyForNewReads() {
        // Harm: a read after the adapter's own write answered from the copy before it, as a link
        // of a sub-issue moves no time GitHub shows.
        scene.projects.items.put(ORG + "/1", items(3));
        readWhole(scene.call);
        final Built changed = new Built("I_2", 2);
        changed.title = "Retitled";
        scene.projects.items.put(
                ORG + "/1",
                List.of(items(1).get(0), item(changed.issue(), List.of()), items(3).get(2)));

        copies.forget();
        changes.forget();

        assertThat(readWhole(scene.call).get(0).issues())
                .extracting(TrackerIssue::title)
                .as("read anew after the write")
                .contains("Retitled");
    }

    @Test
    void aCursorOfTheCopyIsRefusedToAnotherCredential() {
        // Harm: one credential reading, through a cursor handed on, a copy holding issues of
        // repositories only another credential may see.
        scene.projects.items.put(ORG + "/1", items(150));
        final IssuePage first = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);
        final FakeGitHub otherRest = new FakeGitHub(WEB);
        final FakeGitHubProjects otherProjects = new FakeGitHubProjects(otherRest.guard);
        final IssueCall other =
                new IssueCall(
                        WEB, "another-lent-token", otherRest, otherProjects, scene.call.deadline());

        assertThat(first.cursor()).as("more follow").isNotNull();
        assertThatThrownBy(
                        () -> board.page(other, BOARD, BoardSide.BOARD, null, first.cursor(), null))
                .as("the copy is the other credential's")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(otherProjects.reads).as("nothing read for the other credential").isEmpty();
    }

    @Test
    void aCursorOfACopyNoLongerKeptIsRefusedNeverMappedOntoAnother() {
        // Harm: a read going on in a newer copy at the same place, skipping or repeating issues.
        scene.projects.items.put(ORG + "/1", items(150));
        final IssuePage first = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);
        final String gone = first.cursor().replaceFirst("\\|[0-9a-f]+\\|", "|0123456789abcdef|");

        assertThatThrownBy(() -> board.page(scene.call, BOARD, BoardSide.BOARD, null, gone, null))
                .as("a copy of that id is not kept")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRepositorysReadTakesTheBoardsIssuesFromTheCopyAndAsksOnlyTheOthersById() {
        // Harm: each repository's read asking GitHub about every open issue whether the board
        // holds it, a request or more per repository and read.
        scene.projects.items.put(ORG + "/1", items(2));
        scene.rest.openIssues.put(
                REPOSITORY,
                List.of(
                        restIssue("I_1", 1, "alice", null),
                        restIssue("I_2", 2, "alice", null),
                        restIssue("I_9", 9, "bob", null)));
        scene.rest.openIssuePages.put(REPOSITORY, List.of(new FakeGitHub.TaggedPage("\"o\"", 3)));
        scene.projects.onBoard.put(PROJECT_ID + " I_9", offBoard(new Built("I_9", 9).issue()));

        final IssuePage page = board.page(scene.call, SCOPE, BoardSide.UNLISTED, BOARD, null, null);

        assertThat(page.issues())
                .extracting(TrackerIssue::reference)
                .as("the open issue not on the board")
                .containsExactly(REPOSITORY + "#9");
        assertThat(scene.projects.reads("issueBoard"))
                .as("only the issue the copy does not hold asked by id")
                .extracting(read -> read.arguments().get(0))
                .containsExactly(List.of("I_9"));
        assertThat(scene.rest.calls("issues"))
                .as("the open issues walked once, for the token and the page alike")
                .isEmpty();
        assertThat(page.changes()).as("the repository's token").startsWith(BoardChanges.LIST_FORM);
    }

    @Test
    void aPageGitHubFindsTooCostlyIsWalkedSmallerFromTheSameCursor() {
        // Harm: a board whose pages GitHub finds too costly never copied.
        scene.projects.items.put(ORG + "/1", items(3));
        scene.projects.mostItemsPerPage = 30;

        assertThat(references(readWhole(scene.call))).as("every issue read").hasSize(3);
        assertThat(scene.projects.reads("projectItems"))
                .extracting(read -> read.arguments().get(3))
                .as("halved until GitHub answers")
                .containsExactly(100, 50, 25);
    }
}
