package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests the board's change tokens over the fakes. */
class BoardChangesTest {

    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");

    /** When GitHub last changed the board, long enough before the marks to have settled. */
    private static final Instant SETTLED = NOW.minus(Duration.ofHours(1));

    private static final String WEB = "https://github.com/";

    private static final String TOKEN = "lent-token-of-the-test";

    private static final String PROJECT = "https://github.com/orgs/acme/projects/7";

    private static final String REPOSITORY = "https://github.com/acme/widgets";

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final FakeGitHubProjects projects = new FakeGitHubProjects(rest.guard);

    private final IssueCall call =
            new IssueCall(WEB, TOKEN, rest, projects, NOW.plus(Duration.ofDays(1)));

    private final Moving clock = new Moving();

    private final BoardChanges changes = new BoardChanges(pace());

    private final BoardChanges.Key board = changes.key(call, PROJECT, "board", "");

    private final BoardChanges.Key unlisted = changes.key(call, REPOSITORY, "unlisted", PROJECT);

    BoardChangesTest() {
        board(SETTLED, "Todo", "Done");
    }

    private Pace pace() {
        return new Pace(clock, LimitFactors.DEFAULT, wait -> {});
    }

    /** A clock a test moves on. */
    private static final class Moving extends Clock {

        private Instant now = NOW;

        void pass(final Duration time) {
            now = now.plus(time);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** Shows project 7 as GitHub last changed it, with Title, Status and Estimate. */
    private void board(final Instant changed, final String... statuses) {
        final List<GitHubGraphQl.FieldOption> options = new ArrayList<>();
        for (final String status : statuses) {
            options.add(new GitHubGraphQl.FieldOption("O_" + status, status, null, null));
        }
        projects.projects.put(
                "acme/7",
                new GitHubGraphQl.ProjectFields(
                        "PVT_7",
                        "Plan",
                        changed,
                        List.of(
                                new GitHubGraphQl.ProjectField(
                                        "F_title", "Title", "TITLE", List.of(), 1),
                                new GitHubGraphQl.ProjectField(
                                        "F_status", "Status", "SINGLE_SELECT", options, 2),
                                new GitHubGraphQl.ProjectField(
                                        "F_estimate", "Estimate", "NUMBER", List.of(), 3)),
                        new GitHubGraphQl.PageInfo(false, null),
                        FakeGitHubProjects.COST));
    }

    /** Puts one open issue in acme/widgets, on the board or off it. */
    private void openIssue(final String id, final boolean onBoard, final String etag) {
        rest.openIssues.put(
                "acme/widgets", List.of(IssueFixtures.restIssue(id, 1, "someone", null)));
        rest.openIssuePages.put("acme/widgets", List.of(new FakeGitHub.TaggedPage(etag, 1)));
        final GitHubGraphQl.BoardIssue issue = new IssueFixtures.Built(id, 1).issue();
        projects.onBoard.put(
                id,
                onBoard ? IssueFixtures.onBoard(issue, List.of()) : IssueFixtures.offBoard(issue));
    }

    /** Looks once the fields kept are no longer fresh, so the look asks GitHub. */
    private boolean look(final IssueCall at, final BoardChanges.Key key, final String token) {
        clock.pass(BoardChanges.SHARED_FOR);
        return changes.unchanged(at, key, token);
    }

    @Test
    void aBoardIsLookedAtByItsFieldsQueryAloneWithoutItsItemList() {
        // Harm: a board's look walking its whole item list, 35 pages on the operator's board,
        // where one query of its fields tells whether anything changed.
        final String token = changes.mark(call, board);
        rest.calls.clear();
        projects.reads.clear();

        assertThat(look(call, board, token)).as("GitHub changed nothing since").isTrue();
        assertThat(projects.reads).as("one query: the board's fields").hasSize(1);
        assertThat(projects.reads.get(0).method()).isEqualTo("projectFields");
        assertThat(rest.calls).as("no REST request").isEmpty();
    }

    @Test
    void aBoardGitHubChangedSinceTheMarkIsChanged() {
        // Harm: an item added, a value set or an issue on the board edited unseen, as GitHub
        // shows each only by the time it last changed the board.
        final String token = changes.mark(call, board);

        board(NOW.minus(Duration.ofMinutes(30)), "Todo", "Done");

        assertThat(look(call, board, token)).as("GitHub's time of the board moved").isFalse();
    }

    @Test
    void aBoardChangedWithinTheSettlingTimeOfTheMarkIsNeverUnchanged() {
        // Harm: a second change in the same second as the one before the mark leaving GitHub's
        // time where it was, so the board is answered unchanged for good.
        board(NOW.minus(Duration.ofSeconds(5)), "Todo", "Done");
        final String token = changes.mark(call, board);

        assertThat(look(call, board, token))
                .as("GitHub's time had not settled at the mark")
                .isFalse();
        final String settledToken = changes.mark(call, board);
        assertThat(look(call, board, settledToken)).as("marked after the time settled").isTrue();
    }

    @Test
    void aChangedFieldDefinitionIsAChange() {
        // Harm: an option added to Status unseen, so Porelo offers only the options it read first.
        final String token = changes.mark(call, board);
        assertThat(look(call, board, token)).as("nothing changed yet").isTrue();

        board(SETTLED, "Todo", "Doing", "Done");

        assertThat(look(call, board, token)).as("the field's options changed").isFalse();
    }

    @Test
    void aFailedReadOfTheFieldsAndARateLimitAreAnsweredNeverTakenAsAChange() {
        // Harm: a board answered unchanged while its fields could not be read, or a failed look
        // or a spent rate limit taken as a change and the board read whole into it.
        final String token = changes.mark(call, board);
        final GitHubException failure =
                GitHubException.of(FailureKind.UNAVAILABLE, "GitHub failed", null);
        projects.failingOnce.put("projectFields", failure);

        assertThatThrownBy(() -> look(call, board, token))
                .as("the fields could not be read")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("GitHub was not reached")
                                    .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
                            assertThat(refused)
                                    .as("GitHub's failure as its cause")
                                    .hasCause(failure);
                        });

        projects.failingOnce.put(
                "projectFields",
                GitHubException.of(FailureKind.RATE_LIMITED, "slow down", Duration.ofSeconds(30)));
        assertThatThrownBy(() -> look(call, board, token))
                .as("GitHub refused the fields for its rate")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("the contract's error")
                                        .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED));
    }

    @Test
    void anotherTokenSharesNeitherTheMarksNorTheFieldsOfThisOne() {
        // Harm: a token that sees fewer repositories answered unchanged from, or with the fields
        // read for, another token.
        final String token = changes.mark(call, board);
        final FakeGitHub otherRest = new FakeGitHub(WEB);
        final FakeGitHubProjects otherProjects = new FakeGitHubProjects(otherRest.guard);
        otherProjects.projects.put("acme/7", projects.projects.get("acme/7"));
        final IssueCall other =
                new IssueCall(
                        WEB,
                        "another-lent-token",
                        otherRest,
                        otherProjects,
                        NOW.plus(Duration.ofDays(1)));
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
        assertThat(otherProjects.reads("projectFields"))
                .as("the other token's mark read the fields itself")
                .hasSize(1);
    }

    @Test
    void aTokenThisProcessDoesNotKnowIsChangedWithoutARequest() {
        // Harm: a token from before the adapter started, or a made-up one, answered unchanged,
        // so Porelo keeps a board it never read from this process.
        assertThat(changes.unchanged(call, board, "never-marked"))
                .as("a token never marked here")
                .isFalse();
        assertThat(rest.calls).as("nothing asked of GitHub's REST API").isEmpty();
        assertThat(projects.reads).as("nothing asked of GitHub's GraphQL API").isEmpty();
    }

    @Test
    void aTokenOfAnotherBoardIsChanged() {
        // Harm: one board's token answering for another, which then never reads its changes.
        final String token = changes.mark(call, board);
        final BoardChanges.Key other =
                changes.key(call, "https://github.com/orgs/acme/projects/8", "board", "");

        assertThat(look(call, other, token)).as("the token marks project 7, not 8").isFalse();
    }

    @Test
    void aTokenIsShortAndNamesNoSecret() {
        // Harm: the lent token handed out and kept by Porelo in a change token.
        openIssue("I_1", false, "\"i1\"");
        for (final String token :
                List.of(changes.mark(call, board), changes.mark(call, unlisted))) {
            assertThat(token.length())
                    .as("within the contract's bound")
                    .isLessThanOrEqualTo(BoardChanges.MOST_TOKEN_LENGTH);
            assertThat(token).as("the lent token is not in it").doesNotContain(TOKEN);
            assertThat(new String(decoded(token), StandardCharsets.ISO_8859_1))
                    .as("nor in its bytes")
                    .doesNotContain(TOKEN);
        }
    }

    @Test
    void aBoardTokenIsJudgedByTheNextAdapterProcessWithOneQuery() {
        // Harm: every start of the adapter reading the whole board again, minutes and hundreds of
        // requests, although nothing on it changed.
        final String token = changes.mark(call, board);
        final BoardChanges next = new BoardChanges(pace());
        projects.reads.clear();
        clock.pass(BoardChanges.SHARED_FOR);

        assertThat(next.unchanged(call, next.key(call, PROJECT, "board", ""), token))
                .as("the next process judges the token by what it carries")
                .isTrue();
        assertThat(projects.reads).as("one query: the board's fields").hasSize(1);

        board(NOW.minus(Duration.ofMinutes(10)), "Todo", "Done");
        assertThat(next.unchanged(call, next.key(call, PROJECT, "board", ""), token))
                .as("the board changed since")
                .isFalse();
    }

    @Test
    void aRepositoryTokenIsJudgedAfterARestartByItsKeptTagsNeverReadWhole(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path lists) {
        // Harm: every start of the adapter reading every repository's open issues whole, minutes
        // with every other call waiting, although nothing changed.
        openIssue("I_1", false, "\"i1\"");
        final BoardChanges first = new BoardChanges(pace(), new ListMarkFiles(lists));
        final String token = first.mark(call, first.key(call, REPOSITORY, "unlisted", PROJECT));
        clock.pass(BoardChanges.SHARED_FOR);
        final BoardChanges next = new BoardChanges(pace(), new ListMarkFiles(lists));
        final BoardChanges.Key key = next.key(call, REPOSITORY, "unlisted", PROJECT);
        final int before = rest.calls("issuesIfChanged").size();

        assertThat(next.unchanged(call, key, token)).as("nothing changed").isTrue();
        assertThat(
                        rest.calls("issuesIfChanged")
                                .subList(before, rest.calls("issuesIfChanged").size()))
                .as("one conditional read with the tag kept before the restart")
                .singleElement()
                .satisfies(read -> assertThat(read.arguments().get(3)).isEqualTo("\"i1\""));

        rest.openIssues.put("acme/widgets", List.of());
        rest.openIssuePages.put("acme/widgets", List.of(new FakeGitHub.TaggedPage("\"e\"", 0)));
        final BoardChanges third = new BoardChanges(pace(), new ListMarkFiles(lists));
        assertThat(third.unchanged(call, third.key(call, REPOSITORY, "unlisted", PROJECT), token))
                .as("the open issue left the repository while it restarted")
                .isFalse();
    }

    @Test
    void aQuietRepositoryListAsksAllItsKeptPagesAtOnce() {
        // Harm: a quiet poll of a board with many repositories taking seconds, every page of every
        // list asked after the one before, while the person waits on the window.
        rest.openIssuePages.put(
                "acme/widgets",
                List.of(
                        new FakeGitHub.TaggedPage("\"p1\"", 100),
                        new FakeGitHub.TaggedPage("\"p2\"", 100),
                        new FakeGitHub.TaggedPage("\"p3\"", 5)));
        final String token = changes.mark(call, unlisted);
        final java.util.concurrent.CyclicBarrier together =
                new java.util.concurrent.CyclicBarrier(3);
        rest.onConditionalIssues =
                () -> {
                    try {
                        together.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (final Exception e) {
                        throw new IllegalStateException("the pages were not asked at once", e);
                    }
                };

        assertThat(look(call, unlisted, token)).as("nothing changed").isTrue();
        assertThat(together.isBroken()).as("all three pages were in flight together").isFalse();
    }

    @Test
    void aRepositoryTokenIsJudgedByTheNextAdapterProcessFromItsOpenIssues() {
        // Harm: an issue opened, closed, transferred or deleted while the adapter restarted kept
        // as it was, or every start reading every repository whole.
        openIssue("I_1", false, "\"i1\"");
        final String token = changes.mark(call, unlisted);
        clock.pass(BoardChanges.SHARED_FOR);
        final BoardChanges next = new BoardChanges(pace());
        final BoardChanges.Key key = next.key(call, REPOSITORY, "unlisted", PROJECT);

        assertThat(next.unchanged(call, key, token)).as("nothing changed").isTrue();
        assertThat(rest.calls("issuesIfChanged").getLast().arguments().get(3))
                .as("without the ended process's tags each page is read whole")
                .isNull();
        assertThat(next.unchanged(call, key, token))
                .as("judged again with the tags the first look kept")
                .isTrue();
        assertThat(rest.calls("issuesIfChanged").getLast().arguments().get(3))
                .as("the kept tag sent")
                .isEqualTo("\"i1\"");

        rest.openIssues.put("acme/widgets", List.of());
        rest.openIssuePages.put("acme/widgets", List.of(new FakeGitHub.TaggedPage("\"e\"", 0)));
        final BoardChanges third = new BoardChanges(pace());
        assertThat(third.unchanged(call, third.key(call, REPOSITORY, "unlisted", PROJECT), token))
                .as("the open issue left the repository")
                .isFalse();
    }

    @Test
    void aTokenNoAdapterGaveIsChangedNeverAnError() {
        // Harm: a made-up or damaged token answered unchanged, or failing the read for good.
        openIssue("I_1", false, "\"i1\"");
        final String good = changes.mark(call, board);
        final String repository = changes.mark(call, unlisted);
        for (final String token :
                List.of(
                        "b2_",
                        "b2_!!!",
                        "b2_AAAA",
                        good.substring(0, good.length() - 2),
                        good + "AA",
                        "u2_" + good.substring(3),
                        "u2_%%",
                        repository.substring(0, repository.length() - 1))) {
            assertThat(look(call, board, token)).as(token + " for the board").isFalse();
            assertThat(look(call, unlisted, token)).as(token + " for the repository").isFalse();
        }
    }

    @Test
    void aBoardTokenOfALaterTimeThanNowIsChanged() {
        // Harm: a forged token claiming a read still to come answered unchanged.
        final String token = changes.mark(call, board);
        final byte[] bytes = decoded(token);
        java.nio.ByteBuffer.wrap(bytes)
                .putInt(bytes.length - 4, (int) NOW.plus(Duration.ofDays(9)).getEpochSecond());
        final String forged = "b2_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        assertThat(look(call, board, forged)).as("read at a time still to come").isFalse();
    }

    private static byte[] decoded(final String token) {
        return Base64.getUrlDecoder().decode(token.substring(3));
    }

    @Test
    void anUnlistedReadIsUnchangedOnlyWhileTheIssuesAndTheirHoldOnTheBoardAre() {
        // Harm: issues not on the board kept as they were after an issue changed, or after one
        // was put on the board, which leaves the issue's own time as it was.
        openIssue("I_1", false, "\"i1\"");
        final String token = changes.mark(call, unlisted);

        assertThat(look(call, unlisted, token)).as("nothing changed").isTrue();
        assertThat(rest.calls("issuesIfChanged").getLast().arguments())
                .as("the repository's open issues asked with their tag")
                .containsExactly("open", 1, BoardChanges.PAGE_SIZE, "\"i1\"");
        assertThat(rest.calls("projectItemsIfChanged"))
                .as("the board's item list never walked")
                .isEmpty();

        openIssue("I_1", true, "\"i1\"");
        board(NOW.minus(Duration.ofMinutes(10)), "Todo", "Done");
        assertThat(look(call, unlisted, token)).as("the issue put on the board").isFalse();

        openIssue("I_1", false, "\"i1-changed\"");
        assertThat(look(call, unlisted, token)).as("an issue of the repository changed").isFalse();
    }

    @Test
    void anUnlistedLookIsChangedWhenTheBoardMovedAndNeverAsksIssuesById() {
        // Harm: an issue put on or taken off the board unseen in the repository's list, or each
        // look asking GitHub about every open issue by id.
        openIssue("I_1", false, "\"i1\"");
        final String token = changes.mark(call, unlisted);

        assertThat(look(call, unlisted, token)).as("nothing changed").isTrue();
        board(NOW.minus(Duration.ofMinutes(10)), "Todo", "Done");
        assertThat(look(call, unlisted, token)).as("the board moved").isFalse();
        assertThat(projects.calls("issueBoard")).as("no issue asked by id").isEmpty();
    }

    @Test
    void aRepositoryTokenOutlivesABoardMoveThatLeftItsIssuesHoldAsItWas() {
        // Harm: every repository read whole at every change of the board, though its issues not
        // on the board stayed the same; or an issue put on the board kept in the list.
        openIssue("I_1", false, "\"i1\"");
        final String token = changes.mark(call, unlisted, () -> Set.of("I_other"));
        board(NOW.minus(Duration.ofMinutes(10)), "Todo", "Done");

        assertThat(look(call, unlisted, token, Set.of("I_other", "I_new")))
                .as("the board moved, its hold of the repository's open issue did not")
                .isTrue();
        assertThat(look(call, unlisted, token, Set.of("I_1")))
                .as("the repository's open issue put on the board")
                .isFalse();
        assertThat(look(call, unlisted, token, null))
                .as("the board's issues not at hand: changed")
                .isFalse();
        final BoardChanges next = new BoardChanges(pace());
        clock.pass(BoardChanges.SHARED_FOR);
        assertThat(
                        next.unchanged(
                                call,
                                next.key(call, REPOSITORY, "unlisted", PROJECT),
                                token,
                                () -> Set.of("I_other")))
                .as("judged the same by the next adapter process")
                .isTrue();
    }

    private boolean look(
            final IssueCall at,
            final BoardChanges.Key key,
            final String token,
            final @Nullable Set<String> onBoard) {
        clock.pass(BoardChanges.SHARED_FOR);
        return changes.unchanged(at, key, token, () -> onBoard);
    }

    @Test
    void anIssueOpenedOnAPageAfterAFullLastPageOfOpenIssuesIsAChange() {
        // Harm: an issue opened past a full last page of open issues unseen, since that page
        // answers 304 to its own tag.
        rest.openIssuePages.put("acme/widgets", List.of(new FakeGitHub.TaggedPage("\"i1\"", 100)));
        final String token = changes.mark(call, unlisted);

        rest.openIssuePages.put(
                "acme/widgets",
                List.of(
                        new FakeGitHub.TaggedPage("\"i1\"", 100),
                        new FakeGitHub.TaggedPage("\"i2\"", 1)));

        assertThat(look(call, unlisted, token))
                .as("a page of open issues now follows the full last page")
                .isFalse();
        assertThat(rest.calls("issuesIfChanged").getLast().arguments().get(3))
                .as("the full last page asked whole, so its next page shows")
                .isNull();
    }

    @Test
    void aRateLimitedPageIsAnsweredRateLimitedWithItsWait() {
        // Harm: a spent rate limit taken as a change, so Porelo reads the issues whole into a
        // limit that refuses every page of them.
        openIssue("I_1", false, "\"i1\"");
        final String token = changes.mark(call, unlisted);
        rest.failingOnce.put(
                "issuesIfChanged",
                GitHubException.of(FailureKind.RATE_LIMITED, "slow down", Duration.ofSeconds(30)));

        assertThatThrownBy(() -> look(call, unlisted, token))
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
    void aListGitHubDidNotAnswerIsAnErrorNeverUnchangedNorAChange() {
        // Harm: issues answered unchanged while GitHub could not tell, keeping stale ones, or
        // the list read whole for a failure that tells nothing.
        openIssue("I_1", false, "\"i1\"");
        final String token = changes.mark(call, unlisted);
        final GitHubException failure =
                GitHubException.of(FailureKind.UNAVAILABLE, "GitHub failed", null);
        rest.failingOnce.put("issuesIfChanged", failure);

        assertThatThrownBy(() -> look(call, unlisted, token))
                .as("GitHub did not answer the page")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("GitHub was not reached")
                                    .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
                            assertThat(refused).as("GitHub's words kept").hasCause(failure);
                        });
    }

    @Test
    void aUsersProjectIsNeverUnchanged() {
        // Harm: a board the client cannot read answered unchanged.
        final BoardChanges.Key users =
                changes.key(call, "https://github.com/users/someone/projects/2", "board", "");

        final String token = changes.mark(call, users);

        assertThat(look(call, users, token)).as("no read of it").isFalse();
        assertThat(rest.calls).as("nothing asked of GitHub").isEmpty();
        assertThat(projects.reads).as("nothing asked of GitHub").isEmpty();
    }

    @Test
    void theOldestTagsAreDroppedBeyondTheBoundAndTheirTokenStillJudged() {
        // Harm: the tags of a long-running adapter kept without end, or a token whose tags were
        // dropped answered wrongly.
        openIssue("I_1", false, "\"i1\"");
        final String oldest = changes.mark(call, unlisted);
        for (int mark = 0; mark < BoardChanges.MOST_TOKENS; mark++) {
            changes.mark(call, unlisted);
        }

        assertThat(look(call, unlisted, oldest)).as("judged from what it carries").isTrue();
        assertThat(rest.calls("issuesIfChanged").getLast().arguments().get(3))
                .as("its tags dropped, the page read whole")
                .isNull();
    }

    @Test
    void manyRepositoriesReadsOfOneBoardNeverWalkItsItemList() {
        // Harm: each repository's read of the issues not on the board walking the whole item list
        // again, as many times the board's size as there are repositories.
        final List<BoardChanges.Key> keys = new ArrayList<>();
        for (int at = 0; at < 21; at++) {
            final String id = "I_" + at;
            rest.openIssues.put(
                    "acme/repository-" + at,
                    List.of(IssueFixtures.restIssue(id, 1, "someone", null)));
            rest.openIssuePages.put(
                    "acme/repository-" + at, List.of(new FakeGitHub.TaggedPage("\"i\"", 1)));
            projects.onBoard.put(
                    id, IssueFixtures.onBoard(new IssueFixtures.Built(id, 1).issue(), List.of()));
            keys.add(
                    changes.key(
                            call, "https://github.com/acme/repository-" + at, "unlisted", PROJECT));
        }
        final List<String> tokens = new ArrayList<>();
        for (final BoardChanges.Key key : keys) {
            tokens.add(changes.mark(call, key));
        }
        final String boardToken = changes.mark(call, board);

        assertThat(rest.calls("projectItemsIfChanged")).as("no item page asked").isEmpty();
        assertThat(projects.reads("projectFields")).as("the board's fields read once").hasSize(1);
        assertThat(projects.calls("issueBoard")).as("no issue asked by id").isEmpty();

        // A poll as the planner makes it: the board first, then each repository.
        clock.pass(BoardChanges.SHARED_FOR);
        rest.calls.clear();
        projects.calls.clear();
        projects.reads.clear();
        assertThat(changes.unchanged(call, board, boardToken)).as("the board").isTrue();
        for (int at = 0; at < keys.size(); at++) {
            assertThat(changes.unchanged(call, keys.get(at), tokens.get(at)))
                    .as("repository " + at + " unchanged")
                    .isTrue();
        }
        assertThat(projects.reads).as("one GraphQL query, the board's fields").hasSize(1);
        assertThat(rest.calls)
                .as("each repository's open issues asked once, with their tag")
                .hasSize(21)
                .extracting(asked -> asked.arguments().get(3))
                .containsOnly("\"i\"");
    }

    @Test
    void aWriteThroughTheAdapterLetsTheNextLookAskGitHub() {
        // Harm: a repository's look answering from fields read before a write moved the board.
        openIssue("I_1", false, "\"i1\"");
        final String token = changes.mark(call, unlisted);
        openIssue("I_1", true, "\"i1\"");
        board(NOW.minus(Duration.ofMinutes(10)), "Todo", "Done");

        changes.forget();

        assertThat(changes.unchanged(call, unlisted, token))
                .as("the look after the write read the board anew and saw the issue put on it")
                .isFalse();
    }
}
