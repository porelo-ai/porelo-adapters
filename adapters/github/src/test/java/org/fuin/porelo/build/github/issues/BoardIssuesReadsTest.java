package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.SCOPE;
import static org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import static org.fuin.porelo.build.github.issues.IssueFixtures.onBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.option;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.junit.jupiter.api.Test;

class BoardIssuesReadsTest {

    private final Scene scene = new Scene().withBoard();

    private final BoardIssueReads reads = new BoardIssueReads(new Pace());

    private void hold(final int number, final String body) {
        final Built built = new Built("I_" + number, number);
        built.body = body;
        scene.projects.byNumber.put(
                REPOSITORY + "#" + number,
                onBoard(built.issue(), List.of(option("F_status", "Done"))));
    }

    private static List<String> asked(final int... numbers) {
        final List<String> references = new ArrayList<>();
        for (final int number : numbers) {
            references.add(REPOSITORY + "#" + number);
        }
        return references;
    }

    @Test
    void theIssuesAreAnsweredInTheOrderAskedWithTheirBoardValuesAndNullWhereGitHubShowsNone() {
        hold(1, "one");
        hold(3, "three");

        // 2 is unknown, and 4 is a pull request's number: GitHub reads both as null.
        final List<TrackerIssue> issues = reads.read(scene.call, BOARD, asked(3, 2, 1, 4));

        assertThat(issues).as("one place per reference").hasSize(4);
        assertThat(issues.get(0).reference()).as("the order asked").isEqualTo(REPOSITORY + "#3");
        assertThat(issues.get(1)).as("an unknown issue").isNull();
        assertThat(issues.get(2).reference()).isEqualTo(REPOSITORY + "#1");
        assertThat(issues.get(3)).as("a pull request's number").isNull();
        assertThat(issues.get(0).fields())
                .as("the values on the board, as a board page answers them")
                .containsEntry("Status", "Done");
        assertThat(scene.projects.reads("issueBoardByNumber"))
                .as("one query for all four")
                .hasSize(1);
    }

    @Test
    void anIssueWhoseListsTheReadCutIsReadAgainWhole() {
        final Built built = new Built("I_5", 5);
        built.labels = List.of("bug");
        built.labelsPage = IssueFixtures.more("L1");
        scene.projects.byNumber.put(
                REPOSITORY + "#5", onBoard(built.issue(), List.of(option("F_status", "Done"))));
        final Built whole = new Built("I_5", 5);
        whole.labels = List.of("bug", "ux");
        scene.projects.onBoard.put(
                IssueFixtures.PROJECT_ID + " I_5",
                onBoard(whole.issue(), List.of(option("F_status", "Done"))));

        final List<TrackerIssue> issues = reads.read(scene.call, BOARD, asked(5));

        assertThat(issues.get(0).labels()).as("the labels whole").containsExactly("bug", "ux");
    }

    @Test
    void aQueryGitHubFindsTooCostlyIsAskedAgainInHalves() {
        hold(1, "one");
        hold(2, "two");
        hold(3, "three");
        scene.projects.mostIssuesPerRead = 2;

        final List<TrackerIssue> issues = reads.read(scene.call, BOARD, asked(1, 2, 3));

        assertThat(issues).as("every issue read").hasSize(3);
        assertThat(scene.projects.reads("issueBoardByNumber"))
                .as("three, then one each")
                .extracting(read -> ((List<?>) read.arguments().get(0)).size())
                .containsExactly(3, 1, 1, 1);
    }

    @Test
    void theAnswerStopsBeforeTheIssueThatWouldTakeItPastOneMebibyte() {
        hold(1, "x".repeat(400_000));
        hold(2, "x".repeat(400_000));
        hold(3, "x".repeat(400_000));

        final List<TrackerIssue> issues = reads.read(scene.call, BOARD, asked(1, 2, 3));

        assertThat(issues)
                .as("two such bodies fit, a third would not")
                .extracting(TrackerIssue::reference)
                .containsExactly(REPOSITORY + "#1", REPOSITORY + "#2");
    }

    @Test
    void anIssueAloneBeyondOneMebibyteIsStillAnswered() {
        hold(1, "x".repeat(1_100_000));
        hold(2, "two");

        final List<TrackerIssue> issues = reads.read(scene.call, BOARD, asked(1, 2));

        assertThat(issues)
                .as("at least one issue is answered")
                .extracting(TrackerIssue::reference)
                .containsExactly(REPOSITORY + "#1");
    }

    @Test
    void aScopeThatIsNoBoardIsRefusedBeforeAnyRead() {
        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class, () -> reads.read(scene.call, SCOPE, asked(1)));

        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        assertThat(scene.projects.reads).as("nothing asked of GitHub").isEmpty();
    }

    @Test
    void aReferenceOfNoGitHubIssueHoldsItsPlaceAsNullAndIsNeverAsked() {
        hold(1, "one");

        final List<TrackerIssue> issues =
                reads.read(
                        scene.call,
                        BOARD,
                        List.of("not a reference", REPOSITORY + "#1", REPOSITORY + "#99999999999"));

        assertThat(issues).as("one place per reference").hasSize(3);
        assertThat(issues.get(0)).as("a reference of no GitHub issue").isNull();
        assertThat(issues.get(1).reference()).isEqualTo(REPOSITORY + "#1");
        assertThat(issues.get(2)).as("a number past GitHub's int").isNull();
        assertThat(scene.projects.reads("issueBoardByNumber"))
                .as("one query, for the one issue GitHub can name")
                .hasSize(1);
        final List<TrackerIssue> none = reads.read(scene.call, BOARD, List.of("PROJ-1"));
        assertThat(none)
                .as("only references of no GitHub issue")
                .containsExactly((TrackerIssue) null);
        assertThat(scene.projects.reads("issueBoardByNumber"))
                .as("nothing asked of GitHub for them")
                .hasSize(1);
    }

    @Test
    void aFailureOfGitHubIsNamedAsABoardReadNamesIt() {
        hold(1, "one");
        scene.projects.failing.put(
                "issueBoardByNumber", GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null));

        final ForgeIssuesRefused missing =
                catchThrowableOfType(
                        ForgeIssuesRefused.class, () -> reads.read(scene.call, BOARD, asked(1)));

        assertThat(missing.reason())
                .as("what is not found is the board")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);

        scene.projects.failing.put(
                "issueBoardByNumber",
                GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "Bad credentials", null));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class, () -> reads.read(scene.call, BOARD, asked(1)));

        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.CREDENTIAL_REFUSED);
    }
}
