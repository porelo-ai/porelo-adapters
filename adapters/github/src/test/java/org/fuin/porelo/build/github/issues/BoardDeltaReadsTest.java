package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.END;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.WEB;
import static org.fuin.porelo.build.github.issues.IssueFixtures.item;
import static org.fuin.porelo.build.github.issues.IssueFixtures.items;
import static org.fuin.porelo.build.github.issues.IssueFixtures.onBoard;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A board read asked with the token of an earlier one: what changed since, not the whole board. */
class BoardDeltaReadsTest {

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

    private List<IssuePage> read(final BoardReads reads, final IssueCall call, final String since) {
        final List<IssuePage> pages = new ArrayList<>();
        IssuePage page = reads.page(call, BOARD, BoardSide.BOARD, null, null, since);
        pages.add(page);
        while (page.cursor() != null) {
            page = reads.page(call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            pages.add(page);
        }
        return pages;
    }

    private static List<TrackerIssue> issues(final List<IssuePage> pages) {
        return pages.stream().flatMap(page -> page.issues().stream()).toList();
    }

    private static List<String> references(final List<IssuePage> pages) {
        return issues(pages).stream().map(TrackerIssue::reference).toList();
    }

    private static List<String> gone(final List<IssuePage> pages) {
        return pages.stream().flatMap(page -> page.gone().stream()).toList();
    }

    /** The token of a first whole read of three issues. */
    private String firstToken() {
        scene.projects.items.put(ORG + "/1", items(3));
        return read(board, scene.call, null).getLast().changes();
    }

    /** An item with the Status Done set at the time given. */
    private static GitHubGraphQl.ProjectItem done(final Built built, final Instant at) {
        return item(
                built.issue(),
                List.of(new GitHubGraphQl.ItemValue("F_status", "O_done", "Done", null, null, at)));
    }

    private void boardChanged(final List<GitHubGraphQl.ProjectItem> now) {
        scene.projects.items.put(ORG + "/1", now);
        scene.withBoardChangedAt(changedAt);
        changes.forget();
    }

    private List<GitHubGraphQl.ProjectItem> statusOfTwoDone() {
        return List.of(items(1).get(0), done(new Built("I_2", 2), changedAt), items(3).get(2));
    }

    @Test
    void aChangedStatusAnswersADeltaOfThatIssueAskingGitHubNoFullWalk() {
        // Harm: a status moved on one card re-reading and re-sending the whole board.
        final String token = firstToken();
        final int fieldReads = scene.projects.reads("projectFields").size();
        final int itemReads = scene.projects.reads("projectItems").size();
        boardChanged(statusOfTwoDone());

        final List<IssuePage> pages = read(board, scene.call, token);

        assertThat(pages).as("one page").hasSize(1);
        assertThat(pages.get(0).delta()).as("answered as a delta").isTrue();
        assertThat(references(pages)).as("the one issue").containsExactly(REPOSITORY + "#2");
        assertThat(issues(pages).get(0).fields())
                .as("its new status")
                .containsEntry("Status", "Done");
        assertThat(pages.get(0).gone()).as("none gone").isEmpty();
        assertThat(pages.get(0).fields()).as("fields absent in a delta").isNull();
        assertThat(pages.get(0).changes())
                .as("a new token")
                .startsWith(BoardChanges.BOARD_FORM)
                .isNotEqualTo(token);
        assertThat(scene.projects.reads("projectFields"))
                .as("the look alone")
                .hasSize(fieldReads + 1);
        final List<FakeGitHubProjects.Read> asked =
                scene.projects
                        .reads("projectItems")
                        .subList(itemReads, scene.projects.reads("projectItems").size());
        assertThat(asked)
                .as("a filtered page and a count of one item, no walk of the board")
                .hasSize(2)
                .anySatisfy(read -> assertThat(read.arguments().get(3)).isEqualTo(1))
                .anySatisfy(
                        read ->
                                assertThat(String.valueOf(read.arguments().get(4)))
                                        .startsWith("updated:>="));
    }

    /**
     * Writes the Status Done on 40 issues through the adapter's copies, as GitHubIssues does: the
     * copies readied, GitHub changed, the issues read back and laid.
     *
     * @param filterSeesIt Whether GitHub's item list already shows the change.
     * @param timeSeenAfter The board's time the read back after the write sees.
     * @return The references written.
     */
    private List<String> writeFortyDone(final boolean filterSeesIt, final Instant timeSeenAfter) {
        final List<BoardCopies.Target> targets =
                copies.beforeWrite(scene.call, changes.holder(scene.call.token()));
        final List<GitHubGraphQl.ProjectItem> now = new ArrayList<>();
        final List<String> written = new ArrayList<>();
        for (int number = 1; number <= 40; number++) {
            final Built built = new Built("I_" + number, number);
            final List<GitHubGraphQl.ItemValue> values =
                    List.of(
                            new GitHubGraphQl.ItemValue(
                                    "F_status", "O_done", "Done", null, null, changedAt));
            now.add(item(built.issue(), values));
            scene.projects.byNumber.put(REPOSITORY + "#" + number, onBoard(built.issue(), values));
            written.add(REPOSITORY + "#" + number);
        }
        if (filterSeesIt) {
            scene.projects.items.put(ORG + "/1", now);
        }
        scene.withBoardChangedAt(timeSeenAfter);
        changes.forget();
        copies.afterWrite(scene.call, targets, written);
        scene.withBoardChangedAt(changedAt);
        changes.forget();
        return written;
    }

    @Test
    void fortyIssuesWrittenThroughTheAdapterAreTheNextTokenReadsDeltaWithNoItemPageRead() {
        // Harm: every write through Porelo answering the next poll whole, a walk of minutes.
        scene.projects.items.put(ORG + "/1", items(40));
        final String token = read(board, scene.call, null).getLast().changes();
        final List<String> written = writeFortyDone(true, changedAt);
        final int itemReads = scene.projects.reads("projectItems").size();

        final List<IssuePage> pages = read(board, scene.call, token);

        assertThat(pages.get(0).delta()).as("answered as a delta").isTrue();
        assertThat(references(pages))
                .as("exactly the issues written")
                .containsExactlyInAnyOrderElementsOf(written);
        assertThat(issues(pages))
                .as("each as written")
                .allSatisfy(issue -> assertThat(issue.fields()).containsEntry("Status", "Done"));
        assertThat(scene.projects.reads("projectItems")).as("no item page read").hasSize(itemReads);
    }

    @Test
    void aWriteIsTheNextDeltaWhileGitHubsItemListAndBoardTimeStillLag() {
        // Harm: a poll after a write answering an issue as it stood before the write.
        scene.projects.items.put(ORG + "/1", items(40));
        final String token = read(board, scene.call, null).getLast().changes();
        final List<String> written = writeFortyDone(false, IssueFixtures.UPDATED);
        final int itemReads = scene.projects.reads("projectItems").size();

        final List<IssuePage> pages = read(board, scene.call, token);

        assertThat(pages.get(0).delta()).as("answered as a delta").isTrue();
        assertThat(references(pages))
                .as("exactly the issues written")
                .containsExactlyInAnyOrderElementsOf(written);
        assertThat(issues(pages))
                .as("each as read back, not as the lagging item list shows it")
                .allSatisfy(issue -> assertThat(issue.fields()).containsEntry("Status", "Done"));
        assertThat(scene.projects.reads("projectItems")).as("no item page read").hasSize(itemReads);
    }

    @Test
    void aRemovedItemIsAnsweredInGone() {
        // Harm: a card taken off the board staying on the reader's board for ever.
        final String token = firstToken();
        boardChanged(List.of(items(1).get(0), items(3).get(2)));

        final List<IssuePage> pages = read(board, scene.call, token);

        assertThat(pages.get(0).delta()).as("a delta").isTrue();
        assertThat(gone(pages)).as("the removed one").containsExactly(REPOSITORY + "#2");
        assertThat(issues(pages)).as("no issue changed").isEmpty();
    }

    @Test
    void aDeltaLaidOnTheFirstReadEqualsAWholeReadNow() {
        // Harm: a reader that applies deltas drifting from the board it shows.
        final String token = firstToken();
        final List<TrackerIssue> first = issues(read(board, scene.call, null));
        final List<GitHubGraphQl.ProjectItem> now =
                List.of(
                        done(new Built("I_1", 1), changedAt),
                        items(3).get(2),
                        done(new Built("I_4", 4), changedAt));
        boardChanged(now);

        final List<IssuePage> delta = read(board, scene.call, token);
        final Map<String, TrackerIssue> laid = new LinkedHashMap<>();
        first.forEach(issue -> laid.put(issue.reference(), issue));
        gone(delta).forEach(laid::remove);
        issues(delta).forEach(issue -> laid.put(issue.reference(), issue));
        final Pace freshPace = new Pace();
        final BoardReads fresh =
                new BoardReads(
                        freshPace,
                        new BoardChanges(freshPace),
                        new BoardCopies(
                                freshPace,
                                new BoardCopyFiles(
                                        files.resolve(java.util.UUID.randomUUID().toString()))));
        final Map<String, TrackerIssue> whole = new LinkedHashMap<>();
        issues(read(fresh, scene.call, null)).forEach(issue -> whole.put(issue.reference(), issue));

        assertThat(delta.get(0).delta()).as("a delta").isTrue();
        assertThat(gone(delta)).as("the removed one").containsExactly(REPOSITORY + "#2");
        assertThat(laid)
                .as("the delta laid on the first read is the whole read now")
                .isEqualTo(whole);
    }

    @Test
    void aChangedFieldDefinitionAnswersTheWholeBoard() {
        // Harm: a delta of values laid on a board whose fields were redefined.
        final String token = firstToken();
        boardChanged(statusOfTwoDone());
        final GitHubGraphQl.ProjectFields shown = scene.projects.projects.get(ORG + "/1");
        final List<GitHubGraphQl.ProjectField> fields = new ArrayList<>(shown.fields());
        fields.add(new GitHubGraphQl.ProjectField("F_more", "More", "TEXT", List.of(), 5));
        scene.projects.projects.put(
                ORG + "/1",
                new GitHubGraphQl.ProjectFields(
                        shown.id(), shown.title(), shown.updatedAt(), fields, END, shown.cost()));

        final List<IssuePage> pages = read(board, scene.call, token);

        assertThat(pages.get(0).delta()).as("the whole board").isFalse();
        assertThat(references(pages)).as("every issue").hasSize(3);
        assertThat(pages.get(0).fields()).as("with its fields").isNotNull();
    }

    @Test
    void aTokenOfAnotherCredentialAnswersTheWholeBoard() {
        // Harm: a credential learning what changed on a board it has not read.
        final String token = firstToken();
        final FakeGitHub otherRest = new FakeGitHub(WEB);
        final FakeGitHubProjects otherProjects = new FakeGitHubProjects(otherRest.guard);
        otherProjects.projects.putAll(scene.projects.projects);
        otherProjects.items.putAll(scene.projects.items);
        final IssueCall other =
                new IssueCall(
                        WEB, "another-lent-token", otherRest, otherProjects, scene.call.deadline());
        // The other credential holds a copy of its own, made in the same second.
        read(board, other, null);
        boardChanged(statusOfTwoDone());
        otherProjects.projects.putAll(scene.projects.projects);
        otherProjects.items.putAll(scene.projects.items);

        final List<IssuePage> pages = read(board, other, token);

        assertThat(pages.get(0).delta()).as("the whole board").isFalse();
        assertThat(references(pages)).as("every issue").hasSize(3);
    }

    @Test
    void aPatchThatDoesNotReachTheProjectsTimeAnswersTheWholeBoard() {
        // Harm: a change the filter missed, which moved the project, never reaching the reader.
        final String token = firstToken();
        boardChanged(
                List.of(
                        items(1).get(0),
                        done(new Built("I_2", 2), changedAt.minusSeconds(5)),
                        items(3).get(2)));

        final List<IssuePage> pages = read(board, scene.call, token);

        assertThat(pages.get(0).delta()).as("the whole board").isFalse();
        assertThat(references(pages)).as("every issue").hasSize(3);
    }

    @Test
    void aClosedIssueIsAChangedIssueNeverGone() {
        // Harm: a closed issue dropped from the reader's board instead of shown closed.
        final String token = firstToken();
        final Built closed = new Built("I_2", 2);
        closed.state = "CLOSED";
        closed.stateReason = "COMPLETED";
        closed.closedAt = changedAt;
        boardChanged(
                List.of(
                        items(1).get(0),
                        item(
                                closed.issue(),
                                List.of(
                                        new GitHubGraphQl.ItemValue(
                                                "F_status",
                                                "O_done",
                                                "Done",
                                                null,
                                                null,
                                                changedAt))),
                        items(3).get(2)));

        final List<IssuePage> pages = read(board, scene.call, token);

        assertThat(pages.get(0).delta()).as("a delta").isTrue();
        assertThat(gone(pages)).as("nothing gone").isEmpty();
        assertThat(issues(pages))
                .as("the closed issue as changed")
                .singleElement()
                .satisfies(issue -> assertThat(issue.state()).isEqualTo("completed"));
    }
}
