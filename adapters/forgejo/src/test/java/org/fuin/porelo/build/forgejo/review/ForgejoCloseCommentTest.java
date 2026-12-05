package org.fuin.porelo.build.forgejo.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.forgejo.FakeForgejo.make;
import static org.fuin.porelo.build.forgejo.FakeForgejo.user;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import org.fuin.porelo.build.forgejo.FakeForgejo;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.model.Comment;
import org.fuin.porelo.forge.forgejo.model.PullRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Closing a pull request with a comment, on a fake Forgejo client. */
class ForgejoCloseCommentTest {

    private static final String TOKEN = ForgejoReviewReaderTest.TOKEN;

    private static final String WEB = ForgejoReviewReaderTest.WEB;

    private static final String PULL = WEB + "core/probe/pulls/11";

    private final FakeForgejo forge = new FakeForgejo(WEB).token(TOKEN);

    private ForgejoPullRequests service() {
        return new ForgejoPullRequests(
                forge.clients("unused")::web,
                Duration.ofMinutes(5),
                Clock.fixed(ForgejoReviewReaderTest.NOW, ZoneOffset.UTC));
    }

    private static PullRequest pull(final String state) {
        return make(PullRequest.class, "number", 11L, "state", state, "merged", false);
    }

    private static Comment said(final String login, final String body) {
        return make(Comment.class, "body", body, "user", user(9, login));
    }

    private void open(final List<Comment> comments) {
        forge.pull(11, pull("open"))
                .closed(pull("closed"))
                .user(user(3, "porelo-bot"))
                .issueComments(comments)
                .commentPosted(said("porelo-bot", "x"));
    }

    @Test
    void aPullRequestAlreadyClosedGetsNoCommentAndNoWrite() {
        forge.pull(11, pull("closed"));

        service().close(WEB, TOKEN, PULL, "Closing it");

        assertThat(forge.asked()).containsExactly("pull 11");
    }

    @Test
    void theCommentIsPostedOnceAndThenThePullRequestIsClosed() {
        open(List.of());

        service().close(WEB, TOKEN, PULL, "Closing for @someone");

        assertThat(forge.asked())
                .as("a mention is a code span: it notifies no one")
                .containsExactly(
                        "pull 11",
                        "user",
                        "issueComments 11",
                        "createIssueComment 11 Closing for `@someone`",
                        "closePull 11");
    }

    @Test
    void aCommentTheAccountAlreadyPostedIsNotPostedAgainAndTheCloseHappens() {
        open(List.of(said("Porelo-Bot", "Closing it\r\n")));

        service().close(WEB, TOKEN, PULL, "Closing it");

        assertThat(forge.asked())
                .containsExactly("pull 11", "user", "issueComments 11", "closePull 11");
    }

    @Test
    void theSameWordsFromAnotherAccountAreNotTheAccountsComment() {
        open(List.of(said("somebody-else", "Closing it")));

        service().close(WEB, TOKEN, PULL, "Closing it");

        assertThat(forge.asked()).contains("createIssueComment 11 Closing it");
    }

    @Test
    void aCommentWhoseAnswerWasLostIsOfUnknownOutcomeAndNothingIsClosed() {
        open(List.of());
        forge.commentPosted(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, PULL, "Closing it"))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind())
                                    .isEqualTo(PullRequestsFailure.Kind.WRITE_OUTCOME_UNKNOWN);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
        assertThat(forge.asked()).noneMatch(asked -> asked.startsWith("closePull"));
    }

    @Test
    void aCloseWhoseAnswerWasLostAfterTheCommentIsOfUnknownOutcome() {
        open(List.of());
        forge.closed(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, PULL, "Closing it"))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.WRITE_OUTCOME_UNKNOWN));
        assertThat(forge.asked())
                .filteredOn(asked -> asked.startsWith("createIssueComment"))
                .hasSize(1);
    }

    @Test
    void aRefusedCredentialOnTheCommentReadIsRefusedAndNothingIsWritten() {
        open(List.of());
        forge.issueComments(new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, PULL, "Closing it"))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.CREDENTIAL_REFUSED));
        assertThat(forge.asked())
                .noneMatch(
                        asked ->
                                asked.startsWith("createIssueComment")
                                        || asked.startsWith("closePull"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a‮b", "<b>bold</b>", "<https://example.org/>", "&amp; x"})
    void aCommentThatBreaksTheTextRulesIsRefusedBeforeAnyCall(final String comment) {
        open(List.of());

        assertThatThrownBy(() -> service().close(WEB, TOKEN, PULL, comment))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class)
                .hasMessageStartingWith("comment: ");
        assertThat(forge.asked()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\t "})
    void aBlankCommentIsNoCommentAndThePullRequestIsJustClosed(final String comment) {
        forge.pull(11, pull("open")).closed(pull("closed"));

        service().close(WEB, TOKEN, PULL, comment);

        assertThat(forge.asked()).containsExactly("pull 11", "closePull 11");
    }
}
