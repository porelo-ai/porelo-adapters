package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.PROJECT_ID;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.SCOPE;
import static org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import static org.fuin.porelo.build.github.issues.IssueFixtures.WEB;
import static org.fuin.porelo.build.github.issues.IssueFixtures.item;
import static org.fuin.porelo.build.github.issues.IssueFixtures.items;
import static org.fuin.porelo.build.github.issues.IssueFixtures.more;
import static org.fuin.porelo.build.github.issues.IssueFixtures.number;
import static org.fuin.porelo.build.github.issues.IssueFixtures.offBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.onBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.option;
import static org.fuin.porelo.build.github.issues.IssueFixtures.restIssue;
import static org.fuin.porelo.build.github.issues.IssueFixtures.restPull;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class BoardReadsTest {

    private final Scene scene = new Scene().withBoard();

    private final Changes changes = new Changes();

    /** The board read page by page from GitHub, as when no copy of it is at hand. */
    private final BoardReads board = new BoardReads(new Pace(), changes, new NoCopies());

    /** Copies that are never at hand, as when a board grew too large to copy. */
    static final class NoCopies extends BoardCopies {

        NoCopies() {
            super(new Pace(), new BoardCopyFiles(java.nio.file.Path.of("target", "no-copies")));
        }

        @Override
        Found find(
                final IssueCall call,
                final String holder,
                final References.Project project,
                final ProjectFieldsRead look,
                final java.time.Instant lookAt,
                final Updater update) {
            return new Found(null, "no copies in this test");
        }

        @Override
        boolean checkDue(
                final IssueCall call, final String holder, final References.Project project) {
            return false;
        }
    }

    /** The board's change tokens, answered as a test sets them. */
    static final class Changes extends BoardChanges {

        final List<Key> marked = new ArrayList<>();

        final List<String> asked = new ArrayList<>();

        boolean unchanged;

        Changes() {
            super(new Pace());
        }

        @Override
        public String mark(
                final IssueCall call,
                final Key key,
                final Supplier<@Nullable Set<String>> onBoard) {
            marked.add(key);
            return "mark-" + marked.size();
        }

        @Override
        public boolean unchanged(
                final IssueCall call,
                final Key key,
                final String since,
                final Supplier<@Nullable Set<String>> onBoard) {
            asked.add(since);
            return unchanged;
        }
    }

    @Test
    void aBoardIsReadInTwoPagesWithItsFieldsOnTheFirstAndItsChangeTokenOnTheLast() {
        final List<GitHubGraphQl.ProjectItem> listed = new ArrayList<>(items(101));
        listed.add(
                1,
                new GitHubGraphQl.ProjectItem(
                        "ITEM_draft",
                        false,
                        java.time.Instant.parse("2026-12-09T10:00:00Z"),
                        null,
                        List.of(),
                        IssueFixtures.END,
                        0));
        scene.projects.items.put(ORG + "/1", listed);

        final IssuePage first =
                board.page(scene.call, BOARD, BoardSide.BOARD, null, null, "mark-old");
        final IssuePage last =
                board.page(scene.call, BOARD, BoardSide.BOARD, null, first.cursor(), null);

        assertThat(changes.asked)
                .as("the token given is asked about once")
                .containsExactly("mark-old");
        assertThat(changes.marked)
                .as("one token taken, at the read's start, for the board")
                .containsExactly(changes.key(scene.call, BOARD, "board", ""));
        assertThat(first.fields())
                .as("the first page names the fields, GitHub's own Title left out")
                .containsExactly(
                        new BoardField("Status", BoardField.Kind.SELECT, List.of("Todo", "Done")),
                        new BoardField("Estimate", BoardField.Kind.NUMBER, List.of()),
                        new BoardField("Note", BoardField.Kind.TEXT, List.of()));
        assertThat(first.issues()).as("a draft is left out of a full page").hasSize(99);
        assertThat(first.cursor()).as("more follow").isNotNull();
        assertThat(first.cursor().length()).as("the contract's bound").isLessThanOrEqualTo(256);
        assertThat(first.changes()).as("only the last page answers the token").isNull();
        assertThat(last.fields()).as("only the first page names the fields").isNull();
        assertThat(last.issues())
                .as("the rest of the board")
                .extracting(TrackerIssue::reference)
                .containsExactly(REPOSITORY + "#100", REPOSITORY + "#101");
        assertThat(last.cursor()).as("the last page").isNull();
        assertThat(last.changes()).as("the token taken at the start").isEqualTo("mark-1");
    }

    @Test
    void anUnchangedBoardIsAnsweredFromSinceWithoutAnyRead() {
        changes.unchanged = true;

        final IssuePage page =
                board.page(scene.call, BOARD, BoardSide.BOARD, null, null, "mark-old");

        assertThat(page.unchanged()).as("nothing changed since the token").isTrue();
        assertThat(page.changes()).as("the same token again").isEqualTo("mark-old");
        assertThat(page.issues()).as("no issues beside an unchanged board").isEmpty();
        assertThat(page.cursor()).as("no further page").isNull();
        assertThat(scene.projects.reads).as("no GraphQL read").isEmpty();
        assertThat(scene.rest.calls).as("no REST read").isEmpty();
        assertThat(changes.marked).as("no new token taken").isEmpty();
    }

    @Test
    void aPageGitHubFindsTooCostlyIsAskedAgainSmallerFromTheSameCursor() {
        scene.projects.items.put(ORG + "/1", items(3));
        scene.projects.mostItemsPerPage = 30;

        final IssuePage page = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);

        assertThat(scene.projects.reads("projectItems"))
                .as("halved until GitHub answers, each from the board's start")
                .extracting(read -> read.arguments().get(2), read -> read.arguments().get(3))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(null, 100),
                        org.assertj.core.groups.Tuple.tuple(null, 50),
                        org.assertj.core.groups.Tuple.tuple(null, 25));
        assertThat(page.issues()).as("every item read").hasSize(3);
        assertThat(page.changes()).as("the read's one page is its last").isEqualTo("mark-1");
    }

    @Test
    void aPageAboveTheContractsSizeIsAskedAgainSmaller() {
        final List<GitHubGraphQl.ProjectItem> big = new ArrayList<>();
        for (int number = 1; number <= 3; number++) {
            final Built built = new Built("I_" + number, number);
            built.body = "x".repeat(400_000);
            big.add(item(built.issue(), List.of()));
        }
        scene.projects.items.put(ORG + "/1", big);

        final IssuePage page = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);

        assertThat(IssueAnswers.bytes(page))
                .as("the page fits the contract's 1 MiB")
                .isLessThanOrEqualTo(IssueAnswers.MOST_PAGE_BYTES);
        assertThat(page.issues()).as("two such bodies would not fit").hasSize(1);
        assertThat(page.cursor()).as("the rest follows on further pages").isNotNull();
    }

    @Test
    void itemsWhoseListsAPageCutAreReadAgainWhole() {
        final Built built = new Built("I_5", 5);
        built.labels = List.of("bug");
        built.labelsPage = more("L1");
        scene.projects.items.put(ORG + "/1", List.of(item(built.issue(), List.of())));
        final Built whole = new Built("I_5", 5);
        whole.labels = List.of("bug", "ux");
        scene.projects.onBoard.put(
                PROJECT_ID + " I_5", onBoard(whole.issue(), List.of(option("F_status", "Done"))));

        final IssuePage page = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);

        assertThat(scene.projects.reads("issueBoard"))
                .as("only the cut issue read again by id")
                .extracting(read -> read.arguments().get(0))
                .containsExactly(List.of("I_5"));
        assertThat(page.issues().get(0).labels())
                .as("the labels whole")
                .containsExactly("bug", "ux");
        assertThat(page.issues().get(0).fields())
                .as("the values the read by id gave")
                .containsEntry("Status", "Done");
    }

    @Test
    void anIssueOnTheBoardAnswersTheSameVersionAsItsOwnRead() {
        final GitHubGraphQl.BoardIssue issue = new Built("I_7", 7).issue();
        final List<GitHubGraphQl.ItemValue> values =
                List.of(option("F_status", "Done"), number("F_estimate", 2.0));
        scene.projects.items.put(ORG + "/1", List.of(item(issue, values)));
        scene.projects.onBoard.put(IssueLists.NO_PROJECT + " I_7", offBoard(issue));
        scene.rest.issuesHeld.put(REPOSITORY + "#7", restIssue("I_7", 7, "alice", null));

        final String fromBoard =
                board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null)
                        .issues()
                        .get(0)
                        .version();
        // Issue and Edit read the issue without its board, as GitHubIssues and BoardWrites do.
        final String fromIssue =
                new IssueReads(new Pace())
                        .issue(scene.call, new References.Issue(ORG, "app", 7), null)
                        .version();

        assertThat(fromBoard)
                .as("an Edit finds no conflict on an unchanged issue")
                .isEqualTo(fromIssue);
    }

    @Test
    void aPageGitHubFoundTooCostlyIsAskedAsSmallOnTheNextPage() {
        scene.projects.items.put(ORG + "/1", items(40));
        scene.projects.mostItemsPerPage = 30;

        final IssuePage first = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);

        assertThat(BoardReads.Cursor.parse(first.cursor(), BoardReads.Cursor.BOARD).size())
                .as("the next page asked at the size GitHub answered, not too costly again")
                .isEqualTo(25);
    }

    @Test
    void aPageCutForOneLargeIssueIsNotCarriedToTheNextPage() {
        final List<GitHubGraphQl.ProjectItem> listed = new ArrayList<>();
        // Two issues of 600,000 bytes each fit a page alone, never together.
        for (int number = 1; number <= 2; number++) {
            final Built large = new Built("I_" + number, number);
            large.body = "x".repeat(600_000);
            listed.add(item(large.issue(), List.of()));
        }
        listed.add(item(new Built("I_3", 3).issue(), List.of()));
        scene.projects.items.put(ORG + "/1", listed);

        final IssuePage first = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);

        assertThat(first.issues()).as("the large issue alone").hasSize(1);
        assertThat(BoardReads.Cursor.parse(first.cursor(), BoardReads.Cursor.BOARD).size())
                .as("the small issues after it read a whole page at a time")
                .isEqualTo(IssuePage.MAX_ISSUES);
    }

    @Test
    void aFurtherPageWithoutACursorIsUnreachable() {
        scene.projects.items.put(ORG + "/1", items(3));
        scene.projects.stuckCursor = "";

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null));

        assertThat(refused.reason())
                .as("a blank cursor leads nowhere: GitHub's fault, not the adapter's")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void anEmptyPageWithMoreToFollowIsUnreachable() {
        scene.projects.items.put(ORG + "/1", List.of());
        scene.projects.stuckCursor = "more";

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null));

        assertThat(refused.reason())
                .as("a page that reads nothing yet goes on would read forever")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aGitHubCursorHoldingTheSeparatorIsUnreachable() {
        scene.projects.items.put(ORG + "/1", items(3));
        scene.projects.stuckCursor = "a|b";

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null));

        assertThat(refused.reason())
                .as("the cursor would be read back cut at the separator")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aGitHubCursorTooLongToCarryIsUnreachable() {
        scene.projects.items.put(ORG + "/1", items(3));
        scene.projects.stuckCursor = "c".repeat(255);

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null));

        assertThat(refused.reason())
                .as("the page's cursor would pass the contract's 256 characters")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aCursorWithoutItsChangeTokenIsNoCursorOfTheRead() {
        scene.projects.items.put(ORG + "/1", items(3));

        final IllegalArgumentException refused =
                catchThrowableOfType(
                        IllegalArgumentException.class,
                        () ->
                                board.page(
                                        scene.call,
                                        BOARD,
                                        BoardSide.BOARD,
                                        null,
                                        "b|100|i1|",
                                        null));

        assertThat(refused)
                .as("a cursor this adapter never answered, its change token missing")
                .isNotNull();
    }

    @Test
    void anUnlistedPageLongerThanAskedIsUnreachable() {
        final List<Issue> open = new ArrayList<>();
        for (int number = 1; number <= 101; number++) {
            open.add(restIssue("I_" + number, number, "alice", null));
        }
        final GitHub overlong =
                (GitHub)
                        Proxy.newProxyInstance(
                                GitHub.class.getClassLoader(),
                                new Class<?>[] {GitHub.class},
                                (proxy, method, arguments) -> {
                                    if (!method.getName().equals("issues")) {
                                        throw new UnsupportedOperationException(method.getName());
                                    }
                                    return new Page<>(open, false);
                                });
        final IssueCall call =
                new IssueCall(
                        WEB, IssueFixtures.TOKEN, overlong, scene.projects, scene.call.deadline());

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> board.page(call, SCOPE, BoardSide.UNLISTED, BOARD, null, null));

        assertThat(refused.reason())
                .as("more issues than asked is no page GitHub sends")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
        assertThat(scene.projects.reads("issueBoard"))
                .as("refused before any issue of it is read further")
                .isEmpty();
    }

    @Test
    void anUnlistedPageCutForOneLargeIssueWidensAgainAfterIt() {
        final List<Issue> open = new ArrayList<>();
        for (int number = 1; number <= 120; number++) {
            open.add(restIssue("I_" + number, number, "alice", null));
            final Built built = new Built("I_" + number, number);
            if (number <= 2) {
                // Two issues of 600,000 bytes each fit a page alone, never together.
                built.body = "x".repeat(600_000);
            }
            scene.projects.onBoard.put(PROJECT_ID + " I_" + number, offBoard(built.issue()));
        }
        scene.rest.openIssues.put(REPOSITORY, open);

        final IssuePage first =
                board.page(scene.call, SCOPE, BoardSide.UNLISTED, BOARD, null, null);
        final List<Integer> sizes = new ArrayList<>();
        String cursor = first.cursor();
        for (int page = 0; page < 9 && cursor != null; page++) {
            sizes.add(BoardReads.Cursor.parse(cursor, BoardReads.Cursor.UNLISTED).size());
            cursor =
                    board.page(scene.call, SCOPE, BoardSide.UNLISTED, BOARD, cursor, null).cursor();
        }

        assertThat(first.issues()).as("the large issue alone").hasSize(1);
        assertThat(sizes)
                .as("each next page as wide as the issues read so far allow, never one for good")
                .containsExactly(1, 1, 1, 1, 5, 5, 5, 5, 25);
    }

    @Test
    void aCursorGitHubAnswersAgainIsUnreachable() {
        scene.projects.items.put(ORG + "/1", items(3));
        scene.projects.stuckCursor = "same";
        final IssuePage first = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                board.page(
                                        scene.call,
                                        BOARD,
                                        BoardSide.BOARD,
                                        null,
                                        first.cursor(),
                                        null));

        assertThat(refused.reason())
                .as("a read that would turn in a circle is GitHub's fault")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aProjectGitHubDoesNotShowAnswersNoSuchScope() {
        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                board.page(
                                        scene.call,
                                        WEB + "orgs/" + ORG + "/projects/9",
                                        BoardSide.BOARD,
                                        null,
                                        null,
                                        null));

        assertThat(refused.reason())
                .as("GitHub's 404 for the project")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
    }

    @Test
    @Timeout(10)
    void anUnlistedListPageWhoseIssuesAreAllOnTheBoardIsReadOnNeverAnsweredEmpty() {
        final List<Issue> open = new ArrayList<>();
        for (int number = 1; number <= 150; number++) {
            open.add(restIssue("I_" + number, number, "alice", null));
            final Built built = new Built("I_" + number, number);
            // GitHub lists the first hundred open issues, all of them on the board, as one page.
            scene.projects.onBoard.put(
                    PROJECT_ID + " I_" + number,
                    number <= 100 ? onBoard(built.issue(), List.of()) : offBoard(built.issue()));
        }
        scene.rest.openIssues.put(REPOSITORY, open);

        final List<String> references = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            final IssuePage page =
                    board.page(scene.call, SCOPE, BoardSide.UNLISTED, BOARD, cursor, null);
            cursor = page.cursor();
            if (cursor != null) {
                assertThat(page.issues())
                        .as("a page naming a next one holds an issue, or a reader cannot go on")
                        .isNotEmpty();
            }
            page.issues().forEach(issue -> references.add(issue.reference()));
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(references)
                .as("the issues off the board, each once")
                .hasSize(50)
                .doesNotHaveDuplicates()
                .first()
                .isEqualTo(REPOSITORY + "#101");
    }

    @Test
    @Timeout(10)
    void aBoardPageOfDraftsAloneIsReadOnNeverAnsweredEmpty() {
        final List<GitHubGraphQl.ProjectItem> listed = new ArrayList<>();
        for (int at = 0; at < 100; at++) {
            listed.add(
                    new GitHubGraphQl.ProjectItem(
                            "ITEM_draft_" + at,
                            false,
                            java.time.Instant.parse("2026-12-09T10:00:00Z"),
                            null,
                            List.of(),
                            IssueFixtures.END,
                            0));
        }
        listed.addAll(items(2));
        scene.projects.items.put(ORG + "/1", listed);

        final IssuePage first = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);

        assertThat(first.issues())
                .as("the read goes on past a page of drafts to the issues after it")
                .extracting(TrackerIssue::reference)
                .containsExactly(REPOSITORY + "#1", REPOSITORY + "#2");
        assertThat(first.cursor()).as("the board's last page").isNull();
        assertThat(first.fields()).as("still the first page of the read").isNotNull();
        assertThat(first.changes())
                .as("the token taken at the read's start, answered on its last page")
                .isEqualTo("mark-1");
    }

    @Test
    void unlistedIssuesAreTheOpenOnesWithoutAnItemOnTheBoardWithTheirAuthorsStanding() {
        scene.rest.openIssues.put(
                REPOSITORY,
                List.of(
                        restIssue("I_1", 1, "alice", AuthorAssociation.OWNER),
                        restPull("PR_2", 2),
                        restIssue("I_3", 3, "bob", AuthorAssociation.FIRST_TIME_CONTRIBUTOR),
                        restIssue("I_4", 4, "dave", AuthorAssociation.CONTRIBUTOR)));
        scene.projects.onBoard.put(
                PROJECT_ID + " I_1", onBoard(new Built("I_1", 1).issue(), List.of()));
        scene.projects.onBoard.put(PROJECT_ID + " I_3", offBoard(new Built("I_3", 3).issue()));
        scene.projects.onBoard.put(PROJECT_ID + " I_4", offBoard(new Built("I_4", 4).issue()));

        final IssuePage page = board.page(scene.call, SCOPE, BoardSide.UNLISTED, BOARD, null, null);

        assertThat(page.issues())
                .as("the issue on the board and the pull request left out")
                .extracting(
                        TrackerIssue::reference, TrackerIssue::author, TrackerIssue::authorStanding)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                REPOSITORY + "#3", "bob", TrackerIssue.Standing.NONE),
                        org.assertj.core.groups.Tuple.tuple(
                                REPOSITORY + "#4", "dave", TrackerIssue.Standing.CONTRIBUTOR));
        assertThat(page.issues().get(0).archived()).as("not on the board").isNull();
        assertThat(page.fields()).as("no board fields beside unlisted issues").isNull();
        assertThat(page.changes()).as("the read's one page is its last").isEqualTo("mark-1");
        assertThat(changes.marked)
                .as("the token of the repository's issues not on that board")
                .containsExactly(changes.key(scene.call, SCOPE, "unlisted", BOARD));
        assertThat(scene.rest.calls("issues").get(0).arguments().get(0))
                .as("only open issues are asked for")
                .isEqualTo("open");
    }

    @Test
    void anUnlistedReadOfARepositoryGitHubDoesNotShowAnswersNoSuchScope() {
        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> board.page(scene.call, SCOPE, BoardSide.UNLISTED, BOARD, null, null));

        assertThat(refused.reason())
                .as("GitHub's 404 for the repository")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
    }

    @Test
    void everyBoardRequestCarriesTheTokenLentForTheCall() {
        scene.projects.items.put(ORG + "/1", items(2));

        board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);

        assertThat(scene.projects.reads)
                .as("every GraphQL read")
                .extracting(FakeGitHubProjects.Read::token)
                .containsOnly(IssueFixtures.TOKEN);
    }
}
