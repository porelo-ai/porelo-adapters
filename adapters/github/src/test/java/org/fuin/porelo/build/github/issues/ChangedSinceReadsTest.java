package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.TOKEN;
import static org.fuin.porelo.build.github.issues.IssueFixtures.WEB;
import static org.fuin.porelo.build.github.issues.IssueFixtures.item;
import static org.fuin.porelo.build.github.issues.IssueFixtures.items;
import static org.fuin.porelo.build.github.issues.IssueFixtures.onBoard;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.build.github.tracker.ChangedSinceReads;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.model.Version;
import org.fuin.porelo.issues.api.view.Changes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What changed on a board since a token, asked through the adapter's reader: a change by someone
 * else, a card gone, a token of no use, and what each question costs. It lies here because the
 * reader's collaborators are this package's.
 */
class ChangedSinceReadsTest {

    private static final ForgeAccess ACCESS = new ForgeAccess(WEB, TOKEN);

    private final Scene scene = new Scene().withBoard();

    private final BoardChanges changes = new BoardChanges(new Pace());

    private final Instant changedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @TempDir Path files;

    private GitHubIssues issues;

    @BeforeEach
    void start() {
        issues =
                new GitHubIssues(
                        new IssueCall.Maker(
                                web -> scene.rest,
                                web -> scene.projects,
                                Duration.ofMinutes(1),
                                Clock.systemUTC()),
                        new Pace(),
                        changes,
                        line -> {},
                        new BoardCopyFiles(files));
    }

    private static Issue model(final TrackerIssue issue) {
        return new Issue(
                new IssueRef(issue.reference()),
                issue.number(),
                URI.create(issue.url()),
                new ScopeRef(issue.scope()),
                new Version(issue.version()),
                Instant.parse(issue.updated()),
                null,
                issue.title(),
                issue.body(),
                issue.type(),
                true,
                null,
                null,
                issue.assignees(),
                issue.labels(),
                null,
                List.of(),
                List.of(),
                true,
                false,
                issue.fields().get("Status"),
                List.of(),
                Map.of(),
                Map.of());
    }

    private Changes since(final String token) {
        return ChangedSinceReads.read(
                issues,
                ACCESS,
                BOARD,
                List.of(),
                new ChangeToken(token),
                (issue, onBoard) -> model(issue),
                null);
    }

    /** The token of a whole read of three issues. */
    private String firstToken() {
        scene.projects.items.put(ORG + "/1", items(3));
        IssuePage page = issues.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null);
        while (page.cursor() != null) {
            page = issues.board(ACCESS, BOARD, BoardSide.BOARD, null, page.cursor(), null);
        }
        return page.changes();
    }

    private void boardChanged(final List<GitHubGraphQl.ProjectItem> now) {
        scene.projects.items.put(ORG + "/1", now);
        scene.withBoardChangedAt(changedAt);
        changes.forget();
    }

    private static List<GitHubGraphQl.ItemValue> done() {
        return List.of(
                new GitHubGraphQl.ItemValue(
                        "F_status", "O_done", "Done", null, null, Instant.now()));
    }

    /** Lets GitHub show the first issues by name, as on the board. */
    private static void readable(final Scene at, final int count) {
        for (int number = 1; number <= count; number++) {
            at.projects.byNumber.put(
                    REPOSITORY + "#" + number,
                    onBoard(new Built("I_" + number, number).issue(), List.of()));
        }
    }

    private int asked() {
        return scene.projects.calls.size() + scene.rest.calls.size();
    }

    /**
     * The requests asked but the reads of the board's fields, which every poll makes once: no
     * change of a field or its options moves the board's time, as measured on GitHub.
     */
    private int askedButFields() {
        return asked() - scene.projects.calls("projectFields").size();
    }

    /** The reads by name that asked for the blocker of the library. */
    private long blockerReads() {
        return scene.projects.reads("issueBoardByNumber").stream()
                .filter(read -> read.toString().contains("repository=lib"))
                .count();
    }

    @Test
    void aBlockerNoItemWaitsOnAnyMoreIsGoneAndNoLongerRead() throws java.io.IOException {
        // Harm: an issue off the board that no item waits on any more stays with the caller and
        // in the token for good, read by name at every poll.
        final String library = ORG + "/lib";
        final Built seven = new Built("I_7", 7);
        seven.repository = library;
        scene.projects.byNumber.put(library + "#7", IssueFixtures.offBoard(seven.issue()));
        // A token that follows the blocker the second item waited on.
        final String lines =
                "b\t"
                        + firstToken()
                        + "\np\t\t-1\t-1\nx\t"
                        + library
                        + "#7\tv0\t"
                        + WEB
                        + library
                        + "\t1\t"
                        + REPOSITORY
                        + "#2\n";
        issues.keepMarks(ACCESS, BOARD, "followsTheBlocker", lines);
        final String token = "cs2.followsTheBlocker";
        final Built free = new Built("I_2", 2);
        free.title = "Waits on nothing";
        scene.projects.byNumber.put(REPOSITORY + "#2", onBoard(free.issue(), done()));
        boardChanged(List.of(items(1).get(0), item(free.issue(), done()), items(3).get(2)));

        final Changes next = since(token);
        final long byName = blockerReads();
        changes.forget();
        since(next.token().value());

        assertThat(next.whole()).as("a delta").isFalse();
        assertThat(next.gone()).as("no item waits on it").contains(new IssueRef(library + "#7"));
        assertThat(next.changed())
                .as("told gone, never changed")
                .extracting(issue -> issue.ref().value())
                .doesNotContain(library + "#7");
        assertThat(blockerReads()).as("not read by name any more").isEqualTo(byName);
    }

    @Test
    void aStatusChangedByAnotherPersonShowsAsThatIssueAloneAtTheNextQuestion() {
        // Harm: a card moved on GitHub by someone else never reaching the caller's board.
        final String token = firstToken();
        final Built two = new Built("I_2", 2);
        scene.projects.byNumber.put(REPOSITORY + "#2", onBoard(two.issue(), done()));
        boardChanged(List.of(items(1).get(0), item(two.issue(), done()), items(3).get(2)));

        final Changes answer = since(token);

        assertThat(answer.whole()).as("a delta, not the whole board").isFalse();
        assertThat(answer.changed())
                .as("exactly the moved card, with its new column")
                .extracting(issue -> issue.ref().value(), Issue::column)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(REPOSITORY + "#2", "Done"));
        assertThat(answer.gone()).as("nothing left the board").isEmpty();
        assertThat(answer.token().value()).as("a token for the next question").isNotEqualTo(token);
    }

    @Test
    void aChangedIssueIsAnsweredAsAReadByNameShowsItNeverAsTheLaggingItemListDoes() {
        // Harm: an older issue answered because GitHub's item list lags behind its own issue read.
        final String token = firstToken();
        final Built lagging = new Built("I_2", 2);
        final Built fresh = new Built("I_2", 2);
        fresh.title = "Retitled just now";
        scene.projects.byNumber.put(REPOSITORY + "#2", onBoard(fresh.issue(), done()));
        boardChanged(List.of(items(1).get(0), item(lagging.issue(), done()), items(3).get(2)));

        final Changes answer = since(token);

        assertThat(answer.changed())
                .as("the title of the read by name")
                .extracting(Issue::title)
                .containsExactly("Retitled just now");
    }

    @Test
    void anIssueThatLeftTheBoardIsInGone() {
        // Harm: a card taken off the board staying on the caller's board for ever.
        final String token = firstToken();
        boardChanged(List.of(items(1).get(0), items(3).get(2)));

        final Changes answer = since(token);

        assertThat(answer.gone())
                .as("the removed card")
                .containsExactly(new IssueRef(REPOSITORY + "#2"));
        assertThat(answer.changed()).as("no issue changed").isEmpty();
        assertThat(answer.whole()).as("a delta").isFalse();
    }

    @Test
    void anIssueGitHubShowsNoMoreByNameIsGoneNeverKeptOlder() {
        // Harm: a deleted issue answered from the item list that still lists it.
        final String token = firstToken();
        boardChanged(
                List.of(
                        items(1).get(0),
                        item(new Built("I_2", 2).issue(), done()),
                        items(3).get(2)));

        final Changes answer = since(token);

        assertThat(answer.gone())
                .as("no read by name shows it")
                .containsExactly(new IssueRef(REPOSITORY + "#2"));
        assertThat(answer.changed()).as("not answered from the list").isEmpty();
    }

    @Test
    void aDamagedTokenAnswersTheWholeBoardNeverAnError() {
        // Harm: a caller holding a bad token stuck on an error instead of reloading the board.
        firstToken();
        readable(scene, 3);

        final Changes answer = since("g1:damaged%%not-a-token");

        assertThat(answer.whole()).as("the whole board").isTrue();
        assertThat(answer.changed()).as("all three issues").hasSize(3);
        assertThat(answer.token().value()).as("a token for the next question").isNotBlank();
    }

    @Test
    void aTokenThisAdapterNeverIssuedAnswersTheWholeBoard() {
        // Harm: a token of a board or an adapter this one never read taken for its own.
        final String token = firstToken();
        final Scene other = new Scene().withBoard();
        other.projects.items.put(ORG + "/1", items(2));
        readable(other, 2);
        final GitHubIssues stranger =
                new GitHubIssues(
                        new IssueCall.Maker(
                                web -> other.rest,
                                web -> other.projects,
                                Duration.ofMinutes(1),
                                Clock.systemUTC()),
                        new Pace(),
                        new BoardChanges(new Pace()),
                        line -> {},
                        new BoardCopyFiles(files.resolve("stranger")));

        final Changes answer =
                ChangedSinceReads.read(
                        stranger,
                        ACCESS,
                        BOARD,
                        List.of(),
                        new ChangeToken(token),
                        (issue, onBoard) -> model(issue),
                        null);

        assertThat(answer.whole()).as("whole where the token is unknown here").isTrue();
        assertThat(answer.changed()).as("the board as it stands").hasSize(2);
    }

    @Test
    void aQuietBoardCostsOneLookAtTheBoardAndReadsNoItemAndNoIssue() {
        // Harm: a regular check of an unchanged board reading the board or its issues each time.
        final String token = since(firstToken()).token().value();
        final int before = asked();
        final int itemReads = scene.projects.reads("projectItems").size();
        final int byName = scene.projects.reads("issueBoardByNumber").size();
        changes.forget();

        final Changes answer = since(token);

        assertThat(answer.none()).as("nothing changed").isTrue();
        assertThat(answer.token().value()).as("the token stands").isEqualTo(token);
        assertThat(asked() - before).as("one query of the board's fields").isEqualTo(1);
        assertThat(scene.projects.reads("projectItems")).as("no item page").hasSize(itemReads);
        assertThat(scene.projects.reads("issueBoardByNumber"))
                .as("no issue by name")
                .hasSize(byName);
    }

    @Test
    void aReadByNameThatFailsThrowsAndTheSameTokenAnswersTheChangeOnceGitHubIsBack() {
        // Harm: a change dropped because the read of the issue failed, the token moving past it.
        final String token = firstToken();
        final Built two = new Built("I_2", 2);
        scene.projects.byNumber.put(REPOSITORY + "#2", onBoard(two.issue(), done()));
        boardChanged(List.of(items(1).get(0), item(two.issue(), done()), items(3).get(2)));
        scene.projects.failingOnce.put(
                "issueBoardByNumber",
                GitHubException.of(FailureKind.UNAVAILABLE, "GitHub is down", null));

        assertThatThrownBy(() -> since(token))
                .as("an error, never a smaller answer")
                .isInstanceOf(TrackerException.class)
                .satisfies(
                        e ->
                                assertThat(((TrackerException) e).failure())
                                        .isInstanceOf(Failure.Unreachable.class));
        final Changes later = since(token);

        assertThat(later.changed())
                .as("the change is still told with the old token")
                .extracting(issue -> issue.ref().value())
                .containsExactly(REPOSITORY + "#2");
    }

    @Test
    void aLookGitHubDidNotAnswerFailsThePollAndTheSameTokenLaterAnswersWithoutAWalk() {
        // Harm: a cut connection during the look taken for a change, so the board is walked and
        // answered whole, spending the limit and the caller's time for nothing.
        final String token = since(firstToken()).token().value();
        changes.forget();
        scene.projects.failingOnce.put(
                "projectFields",
                GitHubException.of(FailureKind.UNAVAILABLE, "connection reset", null));
        final int itemReads = scene.projects.reads("projectItems").size();

        assertThatThrownBy(() -> since(token))
                .as("an error, never an answer from a walk")
                .isInstanceOfSatisfying(
                        TrackerException.class,
                        e ->
                                assertThat(e.failure())
                                        .as("GitHub was not reached")
                                        .isInstanceOf(Failure.Unreachable.class));
        changes.forget();
        final Changes later = since(token);

        assertThat(later.none()).as("the same token, nothing changed").isTrue();
        assertThat(later.token().value()).as("the token stands").isEqualTo(token);
        assertThat(scene.projects.reads("projectItems"))
                .as("no item page, during the failure or after it")
                .hasSize(itemReads);
    }

    @Test
    void aScopeGitHubRefusesIsInFailedAndThePollStillAnswers() {
        // Harm: one repository GitHub does not show fails the whole poll, or its refusal is lost
        // and the caller drops what it held of that repository.
        final String token = firstToken();
        final String hidden = WEB + REPOSITORY;
        final GitHubException missing =
                GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null);
        scene.rest.failing.put("issues", missing);
        scene.rest.failing.put("issuesIfChanged", missing);

        final Changes answer =
                ChangedSinceReads.read(
                        issues,
                        ACCESS,
                        BOARD,
                        List.of(hidden),
                        new ChangeToken(token),
                        (issue, onBoard) -> model(issue),
                        null);

        assertThat(answer.failed())
                .as("the repository GitHub does not show, alone")
                .containsOnlyKeys(new ScopeRef(hidden));
        assertThat(answer.failed().get(new ScopeRef(hidden)))
                .as("named as not found")
                .isInstanceOf(Failure.NotFound.class);
        assertThat(answer.whole()).as("the board still answers its delta").isFalse();
    }

    /** A look that answers the board and the repository as settled two hours ago. */
    private static ChangedSinceReads.Looker settledLook(final List<String> asked) {
        final Instant then = Instant.now().minus(Duration.ofHours(2));
        return new ChangedSinceReads.Looker() {
            @Override
            public String projectId() {
                return IssueFixtures.PROJECT_ID;
            }

            @Override
            public GitHubGraphQl.Look look(
                    final String projectId, final List<String> repositories) {
                asked.add(projectId + " " + repositories);
                return new GitHubGraphQl.Look(
                        then,
                        3,
                        List.of(),
                        false,
                        Map.of(REPOSITORY, new GitHubGraphQl.RepositoryMark(then, 0)),
                        Map.of(),
                        new org.fuin.porelo.forge.github.GraphQlCost(
                                1, 5000, Instant.now().plus(Duration.ofMinutes(30))),
                        Instant.now());
            }
        };
    }

    private Changes looked(final String token, final ChangedSinceReads.Looker looker) {
        return looked(token, looker, List.of(WEB + REPOSITORY));
    }

    @Test
    void theFirstPollAfterAWholeReadWithNothingChangedIsOneLook() {
        // Harm: every opening of the board makes its next poll read every repository's list.
        final List<String> looks = new java.util.ArrayList<>();
        final ChangedSinceReads.Looker looker = settledLook(looks);
        scene.projects.items.put(ORG + "/1", items(3));
        final String token =
                ChangedSinceReads.whole(
                                issues,
                                ACCESS,
                                BOARD,
                                (issue, onBoard) -> model(issue),
                                looker,
                                read -> {})
                        .token()
                        .value();
        final int before = askedButFields();
        final int looksBefore = looks.size();

        final Changes answer = looked(token, looker, List.of());

        assertThat(answer.none()).as("nothing changed").isTrue();
        assertThat(askedButFields() - before).as("no request but the look and the fields").isZero();
        assertThat(looks.size() - looksBefore).as("one look").isEqualTo(1);
    }

    @Test
    void aQuietPollIsOneLookAndAsksNeitherTheBoardNorAnyList() {
        // Harm: a quiet poll waits on the board's look and every repository's list one after
        // another, keeping the planner's board from showing for seconds each time.
        final List<String> looks = new java.util.ArrayList<>();
        final ChangedSinceReads.Looker looker = settledLook(looks);
        final String token = looked(firstToken(), looker).token().value();
        final int before = askedButFields();
        final int fieldsBefore = scene.projects.calls("projectFields").size();

        final Changes answer = looked(token, looker);

        assertThat(answer.none()).as("nothing changed").isTrue();
        assertThat(scene.projects.calls("projectFields").size() - fieldsBefore)
                .as("the board's fields read once")
                .isEqualTo(1);
        assertThat(answer.token().value()).as("the same token").isEqualTo(token);
        assertThat(askedButFields() - before).as("no request but the look and the fields").isZero();
        assertThat(looks).as("one look per poll").hasSize(2);
    }

    @Test
    void optionsSetAnewWhileTheBoardsTimeStandsAreAChangeOfTheBoard() {
        // Harm: options set anew on GitHub, which gives every option a new id, empties the items'
        // values and moves no time of the board, as measured, are never told, and the planner
        // keeps values and ids GitHub no longer has.
        final List<String> looks = new java.util.ArrayList<>();
        final ChangedSinceReads.Looker looker = settledLook(looks);
        final String token = looked(firstToken(), looker).token().value();
        final GitHubGraphQl.ProjectFields held =
                java.util.Objects.requireNonNull(scene.projects.projects.get(ORG + "/1"));
        final List<GitHubGraphQl.ProjectField> fields = new java.util.ArrayList<>();
        for (final GitHubGraphQl.ProjectField field : held.fields()) {
            final List<GitHubGraphQl.FieldOption> options = new java.util.ArrayList<>();
            for (final GitHubGraphQl.FieldOption option : field.options()) {
                options.add(
                        new GitHubGraphQl.FieldOption(
                                option.id() + "_anew",
                                option.name(),
                                option.color(),
                                option.description()));
            }
            fields.add(
                    new GitHubGraphQl.ProjectField(
                            field.id(),
                            field.name(),
                            field.dataType(),
                            options,
                            field.databaseId()));
        }
        scene.projects.projects.put(
                ORG + "/1",
                new GitHubGraphQl.ProjectFields(
                        held.id(),
                        held.title(),
                        held.updatedAt(),
                        fields,
                        held.pageInfo(),
                        held.cost()));

        final Changes answer = looked(token, looker);

        assertThat(answer.none()).as("the options set anew are a change of the board").isFalse();
        assertThat(answer.token().value()).as("a new token").isNotEqualTo(token);
    }

    /** A look whose answer a test sets, counting each time it is asked. */
    private static final class Looks implements ChangedSinceReads.Looker {

        Instant boardAt = Instant.now().minus(Duration.ofHours(2));

        int items = 3;

        final Map<String, GitHubGraphQl.RepositoryMark> repositories =
                new java.util.LinkedHashMap<>();

        /** GitHub's rate window reset, by its own clock. */
        Instant resetAt = Instant.now().plus(Duration.ofMinutes(30));

        /** GitHub's own time of its answer; null where it did not say. */
        @org.jspecify.annotations.Nullable Instant answeredAt;

        int asked;

        /** The generations of versions of listed issues kept beside the board's copy. */
        Map<String, Map<String, String>> kept = Map.of();

        @Override
        public String projectId() {
            return IssueFixtures.PROJECT_ID;
        }

        @Override
        public Map<String, Map<String, String>> listedVersions() {
            return kept;
        }

        @Override
        public void keepListed(final Map<String, Map<String, String>> generations) {
            kept = new java.util.LinkedHashMap<>(generations);
        }

        @Override
        public GitHubGraphQl.Look look(final String projectId, final List<String> names) {
            asked++;
            final Map<String, GitHubGraphQl.RepositoryMark> marks = new java.util.HashMap<>();
            for (final String name : names) {
                final GitHubGraphQl.RepositoryMark mark = repositories.get(name);
                if (mark != null) {
                    marks.put(name, mark);
                }
            }
            return new GitHubGraphQl.Look(
                    boardAt,
                    items,
                    List.of(),
                    false,
                    marks,
                    Map.of(),
                    new org.fuin.porelo.forge.github.GraphQlCost(1, 5000, resetAt),
                    answeredAt);
        }
    }

    private Changes looked(
            final String token, final ChangedSinceReads.Looker looker, final List<String> scopes) {
        return ChangedSinceReads.read(
                issues,
                ACCESS,
                BOARD,
                scopes,
                new ChangeToken(token),
                (issue, onBoard) -> model(issue),
                looker);
    }

    @Test
    void anEditOfAnItemsIssueIsToldWhenOnlyItsRepositorysMarkMoved() {
        // Harm: the project's time and item count stand while an item's issue is retitled, so a
        // poll reads only the repository's list, which holds no item, and the edit is lost.
        final Looks looks = new Looks();
        final Instant then = looks.boardAt;
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(then, 3));
        scene.rest.openIssues.put(REPOSITORY, List.of());
        final String token = looked(firstToken(), looks).token().value();
        final Built two = new Built("I_2", 2);
        two.title = "Retitled";
        scene.projects.byNumber.put(REPOSITORY + "#2", onBoard(two.issue(), List.of()));
        boardChanged(List.of(items(1).get(0), item(two.issue(), List.of()), items(3).get(2)));
        looks.repositories.put(
                REPOSITORY, new GitHubGraphQl.RepositoryMark(then.plusSeconds(90), 3));

        final Changes answer = looked(token, looks);

        assertThat(answer.changed())
                .as("the retitled item")
                .extracting(Issue::title)
                .containsExactly("Retitled");
    }

    @Test
    void aChangeInTheSecondOfAMarkIsToldWhenGitHubsOwnClockHadNotLeftThatSecond() {
        // Harm: a mark taken as settled by the local clock while GitHub's own clock stands in the
        // same minute, so a second change in that second leaves every mark as it was and is lost.
        final Looks looks = new Looks();
        // By the local clock two hours ago; by GitHub's, whose window began just after it, now.
        looks.resetAt = looks.boardAt.plus(Duration.ofHours(1)).plusSeconds(5);
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(looks.boardAt, 3));
        scene.rest.openIssues.put(REPOSITORY, List.of());
        final String token = looked(firstToken(), looks).token().value();
        final Built two = new Built("I_2", 2);
        two.title = "Changed in the same second";
        scene.projects.byNumber.put(REPOSITORY + "#2", onBoard(two.issue(), List.of()));
        boardChanged(List.of(items(1).get(0), item(two.issue(), List.of()), items(3).get(2)));

        final Changes answer = looked(token, looks);

        assertThat(answer.changed())
                .as("the change GitHub stamped with the marked time")
                .extracting(Issue::title)
                .containsExactly("Changed in the same second");
    }

    /** Whether a second poll of an unchanged board asks nothing but the look. */
    private boolean quietAfter(final Looks looks) {
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(looks.boardAt, 3));
        scene.rest.openIssues.put(REPOSITORY, List.of());
        final String token = looked(firstToken(), looks).token().value();
        final int before = askedButFields();
        looked(token, looks);
        return askedButFields() == before;
    }

    @Test
    void aMarkGitHubAnsweredSixtyOneSecondsAfterIsSettled() {
        // Harm: a mark GitHub's own answer shows long past kept unsettled, so every poll of a
        // quiet board reads the board and its lists again.
        final Looks looks = new Looks();
        // The rate window says nothing: it began at the mark itself.
        looks.resetAt = looks.boardAt.plus(Duration.ofHours(1));
        looks.answeredAt = looks.boardAt.plusSeconds(61);

        assertThat(quietAfter(looks)).as("settled, so the next poll is the look alone").isTrue();
    }

    @Test
    void aMarkGitHubAnsweredFiftyNineSecondsAfterIsNotSettled() {
        // Harm: a mark taken as settled while a change in its second may still follow, so that
        // change leaves every mark as it was and is lost.
        final Looks looks = new Looks();
        looks.resetAt = looks.boardAt.plus(Duration.ofHours(1));
        looks.answeredAt = looks.boardAt.plusSeconds(59);

        assertThat(quietAfter(looks)).as("not settled, so the next poll reads again").isFalse();
    }

    @Test
    void oneRepositoryThatMovedHasItsListReadAndNoOther() {
        // Harm: every repository's list read at each poll where one moved, so a board of many
        // repositories costs a request for each at every edit.
        final String other = ORG + "/other";
        final Looks looks = new Looks();
        final Instant then = looks.boardAt;
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(then, 3));
        looks.repositories.put(other, new GitHubGraphQl.RepositoryMark(then, 0));
        scene.rest.openIssues.put(REPOSITORY, List.of());
        scene.rest.openIssues.put(other, List.of());
        final List<String> scopes = List.of(WEB + REPOSITORY, WEB + other);
        final String token = looked(firstToken(), looks, scopes).token().value();
        looks.repositories.put(other, new GitHubGraphQl.RepositoryMark(then.plusSeconds(90), 0));
        final int before = scene.rest.calls.size();

        looked(token, looks, scopes);

        assertThat(scene.rest.calls.subList(before, scene.rest.calls.size()))
                .as("the list of the repository that moved, alone")
                .extracting(call -> call.owner() + "/" + call.repo())
                .isNotEmpty()
                .containsOnly(other);
    }

    @Test
    void aListAnsweredAnewTellsOnlyTheIssuesThatChangedOrArrivedSinceItsMark() {
        // Harm: a new issue in a repository tells the planner every other open issue there as
        // changed, though none did.
        assertThat(arrivedAfter(IssueFixtures.UPDATED))
                .as("the issue that arrived, and not the one that stood as marked")
                .containsExactly(REPOSITORY + "#10");
    }

    @Test
    void aListAnsweredAnewAfterAMarkNotSettledTellsOnlyWhatArrivedOrChangedInItsSecondOrLater() {
        // Harm: a new issue right after a read tells every other open issue there as changed.
        assertThat(arrivedAfter(Instant.now()))
                .as("the issue that arrived; the one older than the look's newest is not told")
                .containsExactly(REPOSITORY + "#10");
    }

    /** Opens an issue in a repository whose list was marked with the newest time given. */
    private List<String> arrivedAfter(final Instant newest) {
        final Looks looks = new Looks();
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(newest, 1));
        final org.fuin.porelo.forge.github.model.Issue nine =
                IssueFixtures.restIssue(
                        "I_9",
                        9,
                        "alice",
                        org.fuin.porelo.forge.github.model.AuthorAssociation.OWNER);
        scene.rest.openIssues.put(REPOSITORY, List.of(nine));
        scene.projects.onBoard.put(
                IssueFixtures.PROJECT_ID + " I_9",
                IssueFixtures.offBoard(new Built("I_9", 9).issue()));
        scene.rest.openIssuePages.put(
                REPOSITORY,
                List.of(new org.fuin.porelo.build.github.FakeGitHub.TaggedPage("W/\"one\"", 1)));
        final String token = looked(firstToken(), looks).token().value();
        scene.rest.openIssues.put(
                REPOSITORY,
                List.of(
                        nine,
                        IssueFixtures.restIssue(
                                "I_10",
                                10,
                                "alice",
                                org.fuin.porelo.forge.github.model.AuthorAssociation.OWNER)));
        scene.projects.onBoard.put(
                IssueFixtures.PROJECT_ID + " I_10",
                IssueFixtures.offBoard(new Built("I_10", 10).issue()));
        scene.rest.openIssuePages.put(
                REPOSITORY,
                List.of(new org.fuin.porelo.build.github.FakeGitHub.TaggedPage("W/\"two\"", 2)));
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(newest, 2));

        return looked(token, looks).changed().stream().map(each -> each.ref().value()).toList();
    }

    @Test
    void aBoardWhoseTimeMovedHasNoListReadWhoseRepositoryStood() {
        // Harm: every move on the board costs a request for each repository's list.
        final String other = ORG + "/other";
        final Looks looks = new Looks();
        final Instant then = looks.boardAt;
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(then, 0));
        looks.repositories.put(other, new GitHubGraphQl.RepositoryMark(then, 0));
        scene.rest.openIssues.put(REPOSITORY, List.of());
        scene.rest.openIssues.put(other, List.of());
        final List<String> scopes = List.of(WEB + REPOSITORY, WEB + other);
        final String token = looked(firstToken(), looks, scopes).token().value();
        looks.boardAt = then.plusSeconds(90);
        final int before = scene.rest.calls("issuesIfChanged").size();

        looked(token, looks, scopes);

        assertThat(scene.rest.calls("issuesIfChanged").size() - before)
                .as("lists read when only the board's time moved")
                .isZero();
    }

    @Test
    void anIssueAListAnswersAnewWithItsVersionKeptIsNotToldThoughItsTimeMoved() {
        // Harm: a comment on an open issue off the board, which moves its time but not its
        // content, is told to the planner as a change.
        final Looks looks = new Looks();
        looks.repositories.put(
                REPOSITORY, new GitHubGraphQl.RepositoryMark(IssueFixtures.UPDATED, 1));
        scene.rest.openIssues.put(
                REPOSITORY,
                List.of(
                        IssueFixtures.restIssue(
                                "I_9",
                                9,
                                "alice",
                                org.fuin.porelo.forge.github.model.AuthorAssociation.OWNER)));
        scene.projects.onBoard.put(
                IssueFixtures.PROJECT_ID + " I_9",
                IssueFixtures.offBoard(new Built("I_9", 9).issue()));
        scene.rest.openIssuePages.put(
                REPOSITORY,
                List.of(new org.fuin.porelo.build.github.FakeGitHub.TaggedPage("W/\"one\"", 1)));
        final ChangedSinceReads.Model byContent =
                (issue, onBoard) ->
                        withVersion(model(issue), issue.reference() + " " + issue.title());
        final List<String> scopes = List.of(WEB + REPOSITORY);
        final String token =
                ChangedSinceReads.read(
                                issues,
                                ACCESS,
                                BOARD,
                                scopes,
                                new ChangeToken(firstToken()),
                                byContent,
                                looks)
                        .token()
                        .value();
        final Built commented = new Built("I_9", 9);
        commented.updatedAt = IssueFixtures.UPDATED.plus(Duration.ofHours(1));
        scene.projects.onBoard.put(
                IssueFixtures.PROJECT_ID + " I_9", IssueFixtures.offBoard(commented.issue()));
        scene.rest.openIssuePages.put(
                REPOSITORY,
                List.of(new org.fuin.porelo.build.github.FakeGitHub.TaggedPage("W/\"two\"", 1)));
        looks.repositories.put(
                REPOSITORY,
                new GitHubGraphQl.RepositoryMark(
                        IssueFixtures.UPDATED.plus(Duration.ofHours(1)), 1));

        final Changes answer =
                ChangedSinceReads.read(
                        issues, ACCESS, BOARD, scopes, new ChangeToken(token), byContent, looks);

        assertThat(scene.rest.calls("issuesIfChanged")).as("the list read anew").isNotEmpty();
        assertThat(answer.changed()).as("issues told changed").isEmpty();
    }

    /**
     * A token whose list holds issue 9 as first read, the list then answered anew with it edited.
     */
    private String editedAfter(final Looks looks) {
        looks.repositories.put(
                REPOSITORY, new GitHubGraphQl.RepositoryMark(IssueFixtures.UPDATED, 1));
        scene.rest.openIssues.put(
                REPOSITORY,
                List.of(
                        IssueFixtures.restIssue(
                                "I_9",
                                9,
                                "alice",
                                org.fuin.porelo.forge.github.model.AuthorAssociation.OWNER)));
        scene.projects.onBoard.put(
                IssueFixtures.PROJECT_ID + " I_9",
                IssueFixtures.offBoard(new Built("I_9", 9).issue()));
        scene.rest.openIssuePages.put(
                REPOSITORY,
                List.of(new org.fuin.porelo.build.github.FakeGitHub.TaggedPage("W/\"one\"", 1)));
        return looked(firstToken(), looks).token().value();
    }

    /** Edits issue 9's title, which moves its version, its list's tag and its repository's mark. */
    private void editNine(final Looks looks) {
        final Built edited = new Built("I_9", 9);
        edited.title = "Read the board again";
        edited.updatedAt = IssueFixtures.UPDATED.plus(Duration.ofHours(1));
        scene.projects.onBoard.put(
                IssueFixtures.PROJECT_ID + " I_9", IssueFixtures.offBoard(edited.issue()));
        scene.rest.openIssuePages.put(
                REPOSITORY,
                List.of(new org.fuin.porelo.build.github.FakeGitHub.TaggedPage("W/\"two\"", 1)));
        looks.repositories.put(
                REPOSITORY,
                new GitHubGraphQl.RepositoryMark(
                        IssueFixtures.UPDATED.plus(Duration.ofHours(1)), 1));
    }

    private static List<String> told(final Changes answer) {
        return answer.changed().stream().map(each -> each.ref().value()).toList();
    }

    @Test
    void aSecondCallerWithTheSameCredentialIsToldAnEditTheFirstWasAlreadyTold() {
        // Harm: two callers polling with one credential, and the one that polls second never
        // hears of an edit of an issue off the board.
        final Looks looks = new Looks();
        final String first = editedAfter(looks);
        final String second = looked(firstToken(), looks).token().value();
        editNine(looks);

        assertThat(told(looked(first, looks)))
                .as("the first caller")
                .containsExactly(REPOSITORY + "#9");
        assertThat(told(looked(second, looks)))
                .as("the second caller, whose token saw the issue before the edit")
                .containsExactly(REPOSITORY + "#9");
    }

    @Test
    void aPollAskedAgainWithTheSameTokenAfterItsAnswerWasLostIsToldTheEditAgain() {
        // Harm: an answer lost on its way to the caller takes the edit with it, since the retry
        // with the token before finds the edited version kept.
        final Looks looks = new Looks();
        final String token = editedAfter(looks);
        editNine(looks);

        looked(token, looks);
        final Changes retried = looked(token, looks);

        assertThat(told(retried)).as("the retry").containsExactly(REPOSITORY + "#9");
    }

    /** An open issue as REST lists it in the repository given. */
    private static org.fuin.porelo.forge.github.model.Issue openIn(
            final String repository, final int number) {
        return org.fuin.porelo.build.github.Models.of(
                org.fuin.porelo.forge.github.model.Issue.class,
                "nodeId",
                "I_" + repository.replace('/', '_') + "_" + number,
                "number",
                number,
                "htmlUrl",
                URI.create(WEB + repository + "/issues/" + number),
                "state",
                "open",
                "title",
                "Read the board",
                "updatedAt",
                java.time.OffsetDateTime.ofInstant(IssueFixtures.UPDATED, java.time.ZoneOffset.UTC),
                "user",
                org.fuin.porelo.build.github.Models.of(
                        org.fuin.porelo.forge.github.model.SimpleUser.class, "login", "alice"));
    }

    private static void aCursorThePlannerTakes(final Changes answer, final String which) {
        final String token = answer.token().value();
        assertThat(token.length())
                .as(which + ": at most the characters the planner takes")
                .isLessThanOrEqualTo(
                        org.fuin.porelo.issues.api.IssuesProtocol.MAX_CURSOR_CHARACTERS);
        assertThat(token.chars().noneMatch(Character::isISOControl))
                .as(which + ": no control character")
                .isTrue();
    }

    @Test
    void everyTokenAnsweredForABoardOfTheOperatorsSizeIsACursorThePlannerTakes() {
        // Harm: the planner refuses every token of a real board, which lists 27 repositories of
        // thousands of open issues, and never polls it.
        final List<String> scopes = new java.util.ArrayList<>();
        for (int repository = 0; repository < 27; repository++) {
            final String name = ORG + "/repository-" + repository;
            scopes.add(WEB + name);
            final List<org.fuin.porelo.forge.github.model.Issue> open = new java.util.ArrayList<>();
            for (int number = 1; number <= 130; number++) {
                open.add(openIn(name, number));
            }
            scene.rest.openIssues.put(name, open);
        }

        final Changes first =
                ChangedSinceReads.read(
                        issues,
                        ACCESS,
                        BOARD,
                        scopes,
                        new ChangeToken(firstToken()),
                        (issue, onBoard) -> model(issue),
                        null);
        final Changes next =
                ChangedSinceReads.read(
                        issues,
                        ACCESS,
                        BOARD,
                        scopes,
                        first.token(),
                        (issue, onBoard) -> model(issue),
                        null);

        aCursorThePlannerTakes(first, "after the lists were read");
        assertThat(scene.rest.calls("issuesIfChanged").size() + scene.rest.calls("issues").size())
                .as("the 27 lists read")
                .isGreaterThanOrEqualTo(27);
        assertThat(next.whole()).as("the token placed").isFalse();
        assertThat(next.changed()).as("nothing changed since").isEmpty();
        aCursorThePlannerTakes(next, "after a quiet poll");
    }

    @Test
    void aTokenFromBeforeARestartIsPlacedByTheAdapterOnTheSameFolder() {
        // Harm: every restart of the adapter makes the planner read the whole board again.
        final String token = since(firstToken()).token().value();
        final GitHubIssues restarted =
                new GitHubIssues(
                        new IssueCall.Maker(
                                web -> scene.rest,
                                web -> scene.projects,
                                Duration.ofMinutes(1),
                                Clock.systemUTC()),
                        new Pace(),
                        new BoardChanges(new Pace()),
                        line -> {},
                        new BoardCopyFiles(files));

        final Changes answer =
                ChangedSinceReads.read(
                        restarted,
                        ACCESS,
                        BOARD,
                        List.of(),
                        new ChangeToken(token),
                        (issue, onBoard) -> model(issue),
                        null);

        assertThat(answer.whole()).as("the token placed after the restart").isFalse();
        assertThat(answer.changed()).as("nothing changed").isEmpty();
    }

    @Test
    void aTokenWhoseMarksWereDroppedForNewerOnesAnswersTheWholeBoard() throws java.io.IOException {
        // Harm: a token whose marks are no longer kept taken for an empty one, so the planner
        // misses every change since.
        final String token = since(firstToken()).token().value();
        readable(scene, 3);
        for (int newer = 0; newer < BoardCopyFiles.MOST_MARKS; newer++) {
            issues.keepMarks(ACCESS, BOARD, "newer" + newer, "b\techo marker " + newer + "\n");
        }

        final Changes answer = since(token);

        assertThat(answer.whole()).as("whole where the marks were dropped").isTrue();
        assertThat(answer.changed()).as("the board as it stands").hasSize(3);
    }

    @Test
    void aPollWhoseMarksCannotBeKeptFailsAndAnswersNoToken() throws java.io.IOException {
        // Harm: a token answered whose marks were never kept, so the next poll reads the whole
        // board and nobody is told why.
        final String token = since(firstToken()).token().value();
        try (java.util.stream.Stream<Path> kept = java.nio.file.Files.list(files)) {
            for (final Path folder :
                    kept.filter(each -> each.getFileName().toString().endsWith(".marks"))
                            .toList()) {
                try (java.util.stream.Stream<Path> marks = java.nio.file.Files.list(folder)) {
                    for (final Path each : marks.toList()) {
                        java.nio.file.Files.delete(each);
                    }
                }
                java.nio.file.Files.delete(folder);
                java.nio.file.Files.writeString(folder, "echo marker");
            }
        }
        final Built edited = new Built("I_2", 2);
        edited.title = "Read the board again";
        boardChanged(List.of(items(1).get(0), item(edited.issue(), done()), items(3).get(2)));

        assertThatThrownBy(() -> since(token))
                .as("the poll whose marks could not be kept")
                .isInstanceOfSatisfying(
                        TrackerException.class,
                        failed ->
                                assertThat(failed.failure().message())
                                        .as("the cause, without the token")
                                        .contains("could not be kept")
                                        .doesNotContain(TOKEN));
    }

    /** An issue as the model made it, with the version given. */
    private static Issue withVersion(final Issue issue, final String version) {
        return new Issue(
                issue.ref(),
                issue.number(),
                issue.url(),
                issue.scope(),
                new Version(version),
                issue.updated(),
                issue.author(),
                issue.title(),
                issue.body(),
                issue.type(),
                issue.open(),
                issue.closed(),
                issue.closeReason(),
                issue.assignees(),
                issue.labels(),
                issue.parent(),
                issue.children(),
                issue.blockedBy(),
                issue.onBoard(),
                issue.archived(),
                issue.column(),
                issue.movesTo(),
                issue.fields(),
                issue.fieldsSet());
    }

    @Test
    void aListAnsweredWholeTellsTheIssuesItsMarkHeldAndNoLongerHoldsAsGone() {
        // Harm: an open issue off the board that was closed stays in the caller's copy for ever,
        // since a whole list names only what it holds now.
        final Looks looks = new Looks();
        final Instant then = looks.boardAt;
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(then, 1));
        scene.rest.openIssues.put(
                REPOSITORY,
                List.of(
                        IssueFixtures.restIssue(
                                "I_9",
                                9,
                                "alice",
                                org.fuin.porelo.forge.github.model.AuthorAssociation.OWNER)));
        scene.projects.onBoard.put(
                IssueFixtures.PROJECT_ID + " I_9",
                IssueFixtures.offBoard(new Built("I_9", 9).issue()));
        scene.rest.openIssuePages.put(
                REPOSITORY,
                List.of(new org.fuin.porelo.build.github.FakeGitHub.TaggedPage("W/\"one\"", 1)));
        final String token = looked(firstToken(), looks).token().value();
        scene.rest.openIssues.put(REPOSITORY, List.of());
        scene.rest.openIssuePages.put(
                REPOSITORY,
                List.of(new org.fuin.porelo.build.github.FakeGitHub.TaggedPage("W/\"none\"", 0)));
        looks.repositories.put(REPOSITORY, new GitHubGraphQl.RepositoryMark(null, 0));

        final Changes answer = looked(token, looks);

        assertThat(answer.gone())
                .as("the issue the list no longer holds")
                .contains(new IssueRef(REPOSITORY + "#9"));
    }

    @Test
    void aTokenNamingAScopeThatIsNoRepositoryAnswersWholeNeverAnErrorAtEveryPoll()
            throws java.io.IOException {
        // Harm: a damaged token failing every poll for good instead of reloading the board.
        firstToken();
        readable(scene, 3);
        issues.keepMarks(ACCESS, BOARD, "damaged", "b\tboard\nl\tnot a scope\t\t\t-1\t-1\n");
        final String damaged = "cs2.damaged";

        final Changes answer = looked(damaged, new Looks());

        assertThat(answer.whole()).as("the whole board").isTrue();
    }

    @Test
    void aLookGitHubCutIsUnreachableAndTheTokenStands() {
        // Harm: a cut look answered as an internal fault, or as a change read whole.
        final ChangedSinceReads.Looker cut =
                new ChangedSinceReads.Looker() {
                    @Override
                    public String projectId() {
                        return IssueFixtures.PROJECT_ID;
                    }

                    @Override
                    public GitHubGraphQl.Look look(
                            final String projectId, final List<String> repositories) {
                        throw GitHubException.of(FailureKind.UNAVAILABLE, "connection reset", null);
                    }
                };

        assertThatThrownBy(() -> looked(firstToken(), cut))
                .as("an error, never a change")
                .isInstanceOfSatisfying(
                        TrackerException.class,
                        e ->
                                assertThat(e.failure())
                                        .as("GitHub was not reached")
                                        .isInstanceOf(Failure.Unreachable.class));
    }

    @Test
    void aRateLimitCarriesGitHubsWaitAndItsOwnWords() {
        // Harm: GitHub's wait replaced by a guess and its words lost, so the caller asks too soon
        // and nobody can tell why it was refused.
        final String token = firstToken();
        final Built two = new Built("I_2", 2);
        scene.projects.byNumber.put(REPOSITORY + "#2", onBoard(two.issue(), done()));
        boardChanged(List.of(items(1).get(0), item(two.issue(), done()), items(3).get(2)));
        scene.projects.failingOnce.put(
                "issueBoardByNumber",
                GitHubException.of(
                        FailureKind.RATE_LIMITED,
                        "You have exceeded a secondary rate limit",
                        java.time.Duration.ofSeconds(90)));

        assertThatThrownBy(() -> since(token))
                .as("GitHub's limit as the failure")
                .isInstanceOf(TrackerException.class)
                .satisfies(
                        e ->
                                assertThat(((TrackerException) e).failure())
                                        .isInstanceOfSatisfying(
                                                Failure.RateLimited.class,
                                                limited -> {
                                                    assertThat(limited.retryAfter())
                                                            .as("GitHub's wait")
                                                            .isEqualTo(Duration.ofSeconds(90));
                                                    assertThat(limited.message())
                                                            .as("GitHub's words")
                                                            .contains("secondary rate limit");
                                                }));
    }

    @Test
    void theAnswerAndTheErrorNeverCarryTheTokenLent() {
        // Harm: the credential leaking into a failure a caller logs.
        firstToken();
        scene.projects.failing.put(
                "projectFields",
                GitHubException.of(FailureKind.UNAVAILABLE, "down " + TOKEN, null));
        changes.forget();

        assertThatThrownBy(() -> since("g1:whatever"))
                .as("the failure's text")
                .isInstanceOf(TrackerException.class)
                .satisfies(
                        e -> {
                            assertThat(((TrackerException) e).failure().message())
                                    .as("the failure's message")
                                    .doesNotContain(TOKEN);
                            for (Throwable at = e; at != null; at = at.getCause()) {
                                assertThat(String.valueOf(at.getMessage()))
                                        .as("every message down the causes")
                                        .doesNotContain(TOKEN);
                            }
                        });
    }

    @Test
    void aWholeAnswerIsReadByNameNeverAsTheLaggingItemListShowsIt() {
        // Harm: a caller reloading the board keeps an older title for good, since no later delta
        // names an issue that did not change again.
        firstToken();
        readable(scene, 3);
        final Built fresh = new Built("I_2", 2);
        fresh.title = "Retitled just now";
        scene.projects.byNumber.put(REPOSITORY + "#2", onBoard(fresh.issue(), List.of()));

        final Changes answer = since("g1:damaged%%not-a-token");

        assertThat(answer.whole()).as("the whole board").isTrue();
        assertThat(answer.changed())
                .as("the title of the read by name")
                .extracting(Issue::title)
                .contains("Retitled just now");
    }

    @Test
    void anIssueTheReadByNameShowsOffTheBoardIsGoneNeverAnsweredOnIt() {
        // Harm: a card taken off the board between the list and the read kept on the caller's
        // board without a column.
        final String token = firstToken();
        final Built two = new Built("I_2", 2);
        scene.projects.byNumber.put(REPOSITORY + "#2", IssueFixtures.offBoard(two.issue()));
        boardChanged(List.of(items(1).get(0), item(two.issue(), done()), items(3).get(2)));

        final Changes answer = since(token);

        assertThat(answer.gone())
                .as("off the board")
                .containsExactly(new IssueRef(REPOSITORY + "#2"));
        assertThat(answer.changed()).as("not answered as on it").isEmpty();
    }

    @Test
    void moreChangedIssuesThanOneReadByNameTakesAreAllAnswered() {
        // Harm: the issues past the first read's bound dropped from a large change.
        final String token = firstToken();
        final int count = 150;
        final List<GitHubGraphQl.ProjectItem> now = new java.util.ArrayList<>();
        for (int number = 1; number <= count; number++) {
            final Built changed = new Built("I_" + number, number);
            changed.title = "Changed " + number;
            now.add(item(changed.issue(), done()));
            scene.projects.byNumber.put(
                    REPOSITORY + "#" + number, onBoard(changed.issue(), done()));
        }
        boardChanged(now);

        final Changes answer = since(token);

        assertThat(answer.changed()).as("every changed issue").hasSize(count);
    }
}
