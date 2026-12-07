package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.CursorPage;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.ProjectItemSummary;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** Tests the board's change tokens over the conditional reads of the REST fake. */
class BoardChangesTest {

    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");

    private static final String WEB = "https://github.com/";

    private static final String TOKEN = "lent-token-of-the-test";

    private static final String PROJECT = "https://github.com/orgs/acme/projects/7";

    private static final String REPOSITORY = "https://github.com/acme/widgets";

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final FakeGitHubProjects projects = fieldsShown(new FakeGitHubProjects(rest.guard));

    private final IssueCall call =
            new IssueCall(WEB, TOKEN, rest, projects, NOW.plus(Duration.ofSeconds(30)));

    private final BoardChanges changes = new BoardChanges(pace());

    private final BoardChanges.Key board = changes.key(call, PROJECT, "board", "");

    private final BoardChanges.Key unlisted = changes.key(call, REPOSITORY, "unlisted", PROJECT);

    private static Pace pace() {
        return new Pace(Clock.fixed(NOW, ZoneOffset.UTC), LimitFactors.DEFAULT, wait -> {});
    }

    /** Shows project 7 with its fields Title, Status (Todo, Done) and Estimate. */
    private static FakeGitHubProjects fieldsShown(final FakeGitHubProjects projects) {
        projects.projects.put("acme/7", fields("Todo", "Done"));
        return projects;
    }

    private static GitHubGraphQl.ProjectFields fields(final String... statuses) {
        final List<GitHubGraphQl.FieldOption> options = new ArrayList<>();
        for (final String status : statuses) {
            options.add(new GitHubGraphQl.FieldOption("O_" + status, status, null, null));
        }
        return new GitHubGraphQl.ProjectFields(
                "PVT_7",
                "Plan",
                NOW,
                List.of(
                        new GitHubGraphQl.ProjectField("F_title", "Title", "TITLE", List.of(), 1),
                        new GitHubGraphQl.ProjectField(
                                "F_status", "Status", "SINGLE_SELECT", options, 2),
                        new GitHubGraphQl.ProjectField(
                                "F_estimate", "Estimate", "NUMBER", List.of(), 3)),
                new GitHubGraphQl.PageInfo(false, null),
                FakeGitHubProjects.COST);
    }

    private void items(final FakeGitHub.TaggedPage... pages) {
        rest.projectItemPages.put("acme/7", new ArrayList<>(List.of(pages)));
    }

    private void openIssues(final FakeGitHub.TaggedPage... pages) {
        rest.openIssuePages.put("acme/widgets", new ArrayList<>(List.of(pages)));
    }

    @Test
    void anUnchangedBoardIsUnchangedAndEveryPageIsAskedWithItsTag() {
        // Harm: an unchanged board read whole at every look, or asked without its tags, so each
        // look costs GitHub's rate where a 304 costs none.
        items(new FakeGitHub.TaggedPage("\"p1\"", 100), new FakeGitHub.TaggedPage("\"p2\"", 40));
        final String token = changes.mark(call, board);
        rest.calls.clear();

        assertThat(changes.unchanged(call, board, token))
                .as("GitHub answered 304 for every page")
                .isTrue();
        assertThat(rest.calls("projectItemsIfChanged"))
                .as("each page asked with the tag the mark kept")
                .extracting(asked -> asked.arguments().get(4))
                .containsExactly("\"p1\"", "\"p2\"");
    }

    @Test
    void theItemPagesNameTheBoardsFieldsSoAChangedValueChangesTheirTag() {
        // Harm: an item page asked without its fields keeps its tag when only a value changed,
        // so a moved Status is answered unchanged for good.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String token = changes.mark(call, board);

        items(new FakeGitHub.TaggedPage("\"p1-value-changed\"", 3));

        assertThat(rest.calls("projectItemsIfChanged"))
                .as("every page names the fields a board answers, GitHub's own Title left out")
                .extracting(asked -> asked.arguments().get(5))
                .containsOnly(List.of(2L, 3L));
        assertThat(changes.unchanged(call, board, token))
                .as("the page's tag changed with the value")
                .isFalse();
    }

    @Test
    void aChangedFieldDefinitionIsAChangeWhileTheItemsStayAsTheyWere() {
        // Harm: an option added to Status unseen, so Porelo offers only the options it read first.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String token = changes.mark(call, board);
        assertThat(changes.unchanged(call, board, token)).as("nothing changed yet").isTrue();

        projects.projects.put("acme/7", fields("Todo", "Doing", "Done"));

        assertThat(changes.unchanged(call, board, token))
                .as("the field's options changed")
                .isFalse();
    }

    @Test
    void aFailedReadOfTheFieldsIsAChangeAndKeptButARateLimitIsAnswered() {
        // Harm: a board answered unchanged while its fields could not be read, or a spent rate
        // limit taken as a change and the board read whole into it.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String token = changes.mark(call, board);
        final GitHubException failure =
                GitHubException.of(FailureKind.UNAVAILABLE, "GitHub failed", null);
        projects.failingOnce.put("projectFields", failure);

        assertThat(changes.unchanged(call, board, token))
                .as("the fields could not be read")
                .isFalse();
        assertThat(changes.lastFailure())
                .as("the refusal kept, GitHub's failure as its cause")
                .isInstanceOf(ForgeIssuesRefused.class)
                .hasCause(failure);

        projects.failingOnce.put(
                "projectFields",
                GitHubException.of(FailureKind.RATE_LIMITED, "slow down", Duration.ofSeconds(30)));
        assertThatThrownBy(() -> changes.unchanged(call, board, token))
                .as("GitHub refused the fields for its rate")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("the contract's error")
                                        .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED));
    }

    @Test
    void anotherTokenSharesNeitherTheMarksNorTheTagsOfThisOne() {
        // Harm: a token that sees fewer repositories answered unchanged from, or asked with the
        // tags of, what another token saw.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String token = changes.mark(call, board);
        final FakeGitHub otherRest = new FakeGitHub(WEB);
        otherRest.projectItemPages.put("acme/7", List.of(new FakeGitHub.TaggedPage("\"p1\"", 3)));
        final IssueCall other =
                new IssueCall(
                        WEB,
                        "another-lent-token",
                        otherRest,
                        fieldsShown(new FakeGitHubProjects(otherRest.guard)),
                        NOW.plus(Duration.ofSeconds(30)));
        final BoardChanges.Key otherBoard = changes.key(other, PROJECT, "board", "");

        assertThat(otherBoard).as("the key names whose token read").isNotEqualTo(board);
        assertThat(otherBoard.holder())
                .as("the key names the token only by a salted digest")
                .doesNotContain(TOKEN)
                .doesNotContain("another-lent-token");
        assertThat(changes.unchanged(other, otherBoard, token))
                .as("a token marked under another token")
                .isFalse();
        changes.mark(other, otherBoard);
        assertThat(otherRest.calls("projectItemsIfChanged").get(0).arguments().get(4))
                .as("the other token's first page asked without this token's tag")
                .isNull();
    }

    @Test
    void aCursorLoopOverTwoPagesStopsAtTheFirstPageAskedAgain() {
        // Harm: a list leading c1, c2, c1 asked until the bound, spending GitHub's rate on it.
        final List<String> asked = new ArrayList<>();
        final GitHub looping =
                (GitHub)
                        Proxy.newProxyInstance(
                                GitHub.class.getClassLoader(),
                                new Class<?>[] {GitHub.class},
                                (proxy, method, arguments) -> {
                                    if (!method.getName().equals("projectItemsIfChanged")) {
                                        throw new UnsupportedOperationException(method.getName());
                                    }
                                    final String at = (String) arguments[3];
                                    asked.add(String.valueOf(at));
                                    final String next = "c1".equals(at) ? "c2" : "c1";
                                    return new Conditional<>(
                                            new CursorPage<ProjectItemSummary>(List.of(), next),
                                            "\"" + at + "\"",
                                            true,
                                            null,
                                            null);
                                });
        final IssueCall loop =
                new IssueCall(WEB, TOKEN, looping, projects, NOW.plus(Duration.ofSeconds(30)));

        changes.mark(loop, changes.key(loop, PROJECT, "board", ""));

        assertThat(asked)
                .as("each page asked once, the loop seen at the page asked again")
                .containsExactly("null", "c1", "c2");
    }

    @Test
    void aChangeMadeWhileTheReadRanShowsAtTheNextLook() {
        // Harm: a change made between the mark and the read's last page answered unchanged, so
        // the board Porelo holds misses it for good.
        items(new FakeGitHub.TaggedPage("\"p1\"", 100), new FakeGitHub.TaggedPage("\"p2\"", 40));
        final String token = changes.mark(call, board);

        items(
                new FakeGitHub.TaggedPage("\"p1\"", 100),
                new FakeGitHub.TaggedPage("\"p2-changed\"", 40));

        assertThat(changes.unchanged(call, board, token))
                .as("the second page answered anew")
                .isFalse();
    }

    @Test
    void aPageAddedAfterAFullLastPageIsAChange() {
        // Harm: an item added on a new page unseen, since the full last page before it answers
        // 304 to its own tag.
        items(new FakeGitHub.TaggedPage("\"p1\"", 100));
        final String token = changes.mark(call, board);

        items(new FakeGitHub.TaggedPage("\"p1\"", 100), new FakeGitHub.TaggedPage("\"p2\"", 1));

        assertThat(changes.unchanged(call, board, token))
                .as("a page now follows the full last page")
                .isFalse();
        assertThat(rest.calls("projectItemsIfChanged").getLast().arguments().get(4))
                .as("the full last page asked whole, so its next page shows")
                .isNull();
    }

    @Test
    void aPageRemovedIsAChange() {
        // Harm: items taken off the board unseen while the pages before them stay as they were.
        items(new FakeGitHub.TaggedPage("\"p1\"", 100), new FakeGitHub.TaggedPage("\"p2\"", 5));
        final String token = changes.mark(call, board);

        items(new FakeGitHub.TaggedPage("\"p1\"", 100));

        assertThat(changes.unchanged(call, board, token))
                .as("the board holds a page less")
                .isFalse();
    }

    @Test
    void aTokenThisProcessDoesNotKnowIsChangedWithoutARequest() {
        // Harm: a token from before the adapter started, or a made-up one, answered unchanged,
        // so Porelo keeps a board it never read from this process.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));

        assertThat(changes.unchanged(call, board, "never-marked"))
                .as("a token never marked here")
                .isFalse();
        assertThat(rest.calls).as("nothing asked of GitHub for it").isEmpty();
    }

    @Test
    void aTokenOfAnotherBoardIsChanged() {
        // Harm: one board's token answering for another, which then never reads its changes.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String token = changes.mark(call, board);
        final BoardChanges.Key other =
                changes.key(call, "https://github.com/orgs/acme/projects/8", "board", "");

        assertThat(changes.unchanged(call, other, token))
                .as("the token marks project 7, not 8")
                .isFalse();
    }

    @Test
    void aTokenIsShortRandomAndNamesNoSecret() {
        // Harm: the lent token, or a trace of it, handed out and kept by Porelo in a change token.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));

        final String first = changes.mark(call, board);
        final String second = changes.mark(call, board);

        assertThat(first.length())
                .as("within the contract's bound")
                .isLessThanOrEqualTo(BoardChanges.MOST_TOKEN_LENGTH);
        assertThat(first).as("the lent token is not in it").doesNotContain(TOKEN);
        assertThat(second).as("each mark gets a token of its own").isNotEqualTo(first);
    }

    @Test
    void anUnlistedReadIsUnchangedOnlyWhileTheIssuesAndTheBoardAre() {
        // Harm: issues not on the board kept as they were after an issue changed, or after one
        // was put on the board, which leaves the issue's own time as it was.
        openIssues(new FakeGitHub.TaggedPage("\"i1\"", 0));
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String token = changes.mark(call, unlisted);

        assertThat(changes.unchanged(call, unlisted, token)).as("neither list changed").isTrue();
        assertThat(rest.calls("issuesIfChanged").getLast().arguments())
                .as("the repository's open issues asked with their tag")
                .containsExactly("open", 1, BoardChanges.PAGE_SIZE, "\"i1\"");

        items(new FakeGitHub.TaggedPage("\"p1-changed\"", 3));
        assertThat(changes.unchanged(call, unlisted, token))
                .as("an issue put on the board")
                .isFalse();

        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        openIssues(new FakeGitHub.TaggedPage("\"i1-changed\"", 0));
        assertThat(changes.unchanged(call, unlisted, token))
                .as("an issue of the repository changed")
                .isFalse();
    }

    @Test
    void anIssueOpenedOnAPageAfterAFullLastPageOfOpenIssuesIsAChange() {
        // Harm: an issue opened past a full last page of open issues unseen, since that page
        // answers 304 to its own tag.
        openIssues(new FakeGitHub.TaggedPage("\"i1\"", 100));
        final String token = changes.mark(call, unlisted);

        openIssues(
                new FakeGitHub.TaggedPage("\"i1\"", 100), new FakeGitHub.TaggedPage("\"i2\"", 1));

        assertThat(changes.unchanged(call, unlisted, token))
                .as("a page of open issues now follows the full last page")
                .isFalse();
        assertThat(rest.calls("issuesIfChanged").getLast().arguments().get(3))
                .as("the full last page asked whole, so its next page shows")
                .isNull();
    }

    @Test
    void aRateLimitedPageIsAnsweredRateLimitedWithItsWait() {
        // Harm: a spent rate limit taken as a change, so Porelo reads the board whole into a
        // limit that refuses every page of it.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String token = changes.mark(call, board);
        rest.failingOnce.put(
                "projectItemsIfChanged",
                GitHubException.of(FailureKind.RATE_LIMITED, "slow down", Duration.ofSeconds(30)));

        assertThatThrownBy(() -> changes.unchanged(call, board, token))
                .as("GitHub refused the page for its rate")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("the contract's error")
                                    .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds())
                                    .as("GitHub's wait")
                                    .isEqualTo(30);
                        });
    }

    @Test
    void anotherFailureOfGitHubsIsAChange() {
        // Harm: a board answered unchanged while GitHub could not tell, keeping a stale board.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String token = changes.mark(call, board);
        final GitHubException failure =
                GitHubException.of(FailureKind.UNAVAILABLE, "GitHub failed", null);
        rest.failingOnce.put("projectItemsIfChanged", failure);

        assertThat(changes.unchanged(call, board, token))
                .as("GitHub did not answer the page")
                .isFalse();
        assertThat(changes.lastFailure())
                .as("GitHub's failure kept, its words not lost")
                .isSameAs(failure);
    }

    @Test
    void aUsersProjectIsNeverUnchanged() {
        // Harm: a board the client cannot ask conditionally answered unchanged.
        final BoardChanges.Key users =
                changes.key(call, "https://github.com/users/someone/projects/2", "board", "");

        final String token = changes.mark(call, users);

        assertThat(changes.unchanged(call, users, token)).as("no conditional read").isFalse();
        assertThat(rest.calls).as("nothing asked of GitHub").isEmpty();
    }

    @Test
    void theOldestTokenIsDroppedBeyondTheBound() {
        // Harm: the tokens of a long-running adapter kept without end.
        items(new FakeGitHub.TaggedPage("\"p1\"", 3));
        final String oldest = changes.mark(call, board);
        for (int mark = 0; mark < BoardChanges.MOST_TOKENS; mark++) {
            changes.mark(call, board);
        }

        assertThat(changes.unchanged(call, board, oldest))
                .as("the oldest token dropped, so changed")
                .isFalse();
    }
}
