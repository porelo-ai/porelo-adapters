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
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.build.github.issues2.ChangedSinceReads;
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
                                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC)),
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
                issues, ACCESS, BOARD, new ChangeToken(token), ChangedSinceReadsTest::model);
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
                                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC)),
                        new Pace(),
                        new BoardChanges(new Pace()),
                        line -> {},
                        new BoardCopyFiles(files.resolve("stranger")));

        final Changes answer =
                ChangedSinceReads.read(
                        stranger,
                        ACCESS,
                        BOARD,
                        new ChangeToken(token),
                        ChangedSinceReadsTest::model);

        assertThat(answer.whole()).as("whole where the token is unknown here").isTrue();
        assertThat(answer.changed()).as("the board as it stands").hasSize(2);
    }

    @Test
    void aQuietBoardCostsOneLookAtTheBoardAndReadsNoItemAndNoIssue() {
        // Harm: a regular check of an unchanged board reading the board or its issues each time.
        final String token = firstToken();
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
