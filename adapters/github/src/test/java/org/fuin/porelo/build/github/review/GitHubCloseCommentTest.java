package org.fuin.porelo.build.github.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.PrivateUser;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Closing a pull request with a comment, on a fake GitHub client. */
class GitHubCloseCommentTest {

    private static final String WEB = "https://host-1.example.org/";

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    private static final String PULL = WEB + "fixture-org/fixture-repo/pull/11";

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private GitHubPullRequests service() {
        return new GitHubPullRequests(
                any -> rest,
                Duration.ofMinutes(5),
                Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC));
    }

    private void open() {
        rest.guard.token = TOKEN;
        rest.pulls.put(
                11L,
                Models.of(PullRequest.class, "number", 11, "state", PullRequest.StateEnum.OPEN));
        rest.user = Models.of(PrivateUser.class, "login", "porelo-bot", "id", 3L);
    }

    private static IssueComment said(final String login, final String body) {
        return Models.of(
                IssueComment.class,
                "body",
                body,
                "user",
                Models.of(SimpleUser.class, "login", login, "id", 9L));
    }

    @Test
    void aPullRequestAlreadyClosedGetsNoCommentAndNoWrite() {
        rest.guard.token = TOKEN;
        rest.pulls.put(
                11L,
                Models.of(PullRequest.class, "number", 11, "state", PullRequest.StateEnum.CLOSED));

        service().close(WEB, TOKEN, PULL, "Closing it");

        assertThat(rest.calls("createIssueComment")).isEmpty();
        assertThat(rest.calls("closePull")).isEmpty();
        assertThat(rest.calls("issueComments")).as("nothing read either").isEmpty();
    }

    @Test
    void theCommentIsPostedOnceAndThenThePullRequestIsClosed() {
        open();

        service().close(WEB, TOKEN, PULL, "Closing for @someone");

        assertThat(rest.calls("createIssueComment"))
                .singleElement()
                .satisfies(
                        call ->
                                assertThat(call.arguments())
                                        .as("a mention is a code span: it notifies no one")
                                        .containsExactly(11L, "Closing for `@someone`"));
        assertThat(rest.calls("closePull")).hasSize(1);
        assertThat(rest.calls.stream().map(FakeGitHub.Call::method))
                .containsSubsequence("issueComments", "createIssueComment", "closePull");
    }

    @Test
    void aCommentTheAccountAlreadyPostedIsNotPostedAgainAndTheCloseHappens() {
        open();
        rest.issueComments.add(said("Porelo-Bot", "Closing it\r\n"));

        service().close(WEB, TOKEN, PULL, "Closing it");

        assertThat(rest.calls("createIssueComment")).isEmpty();
        assertThat(rest.calls("closePull")).hasSize(1);
    }

    @Test
    void theSameWordsFromAnotherAccountAreNotTheAccountsComment() {
        open();
        rest.issueComments.add(said("somebody-else", "Closing it"));

        service().close(WEB, TOKEN, PULL, "Closing it");

        assertThat(rest.calls("createIssueComment")).hasSize(1);
    }

    @Test
    void theCommentsAreReadToTheEndOfTheirPages() {
        open();
        for (int i = 0; i < 100; i++) {
            rest.issueComments.add(said("somebody-else", "n" + i));
        }
        rest.issueComments.add(said("porelo-bot", "Closing it"));

        service().close(WEB, TOKEN, PULL, "Closing it");

        assertThat(rest.calls("issueComments")).hasSize(2);
        assertThat(rest.calls("createIssueComment")).as("found on the second page").isEmpty();
        assertThat(rest.calls("closePull")).hasSize(1);
    }

    @Test
    void aCommentWhoseAnswerWasLostIsOfUnknownOutcomeAndNothingIsClosed() {
        open();
        rest.failingOnce.put(
                "createIssueComment",
                GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "lost " + TOKEN, null));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, PULL, "Closing it"))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind())
                                    .isEqualTo(PullRequestsFailure.Kind.WRITE_OUTCOME_UNKNOWN);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
        assertThat(rest.calls("closePull")).isEmpty();
    }

    @Test
    void aCloseWhoseAnswerWasLostAfterTheCommentIsOfUnknownOutcome() {
        open();
        rest.failingOnce.put(
                "closePull", GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "lost", null));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, PULL, "Closing it"))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.WRITE_OUTCOME_UNKNOWN));
        assertThat(rest.calls("createIssueComment")).hasSize(1);
        assertThat(rest.calls("closePull")).hasSize(1);
    }

    @Test
    void aRefusedCredentialOnTheCommentReadIsRefusedAndNothingIsWritten() {
        open();
        rest.failing.put(
                "issueComments", GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "no", null));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, PULL, "Closing it"))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.CREDENTIAL_REFUSED));
        assertThat(rest.calls("createIssueComment")).isEmpty();
        assertThat(rest.calls("closePull")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a‮b", "<b>bold</b>", "<https://example.org/>", "&amp; x"})
    void aCommentThatBreaksTheTextRulesIsRefusedBeforeAnyCall(final String comment) {
        open();

        assertThatThrownBy(() -> service().close(WEB, TOKEN, PULL, comment))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("comment: ");
        assertThat(rest.calls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\t "})
    void aBlankCommentIsNoCommentAndThePullRequestIsJustClosed(final String comment) {
        open();

        service().close(WEB, TOKEN, PULL, comment);

        assertThat(rest.calls("issueComments")).isEmpty();
        assertThat(rest.calls("createIssueComment")).isEmpty();
        assertThat(rest.calls("closePull")).hasSize(1);
    }
}
