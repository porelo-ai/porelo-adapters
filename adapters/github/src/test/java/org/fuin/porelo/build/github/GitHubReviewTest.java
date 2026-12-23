package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.PullRequestSimple;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The review side of GitHub's adapter, on fakes of the forge clients. */
class GitHubReviewTest {

    private static final String WEB = "https://host-1.example.org/";

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    private static final ForgeAccess ACCESS = new ForgeAccess(WEB, TOKEN);

    private static final String PULL = WEB + "fixture-org/fixture-repo/pull/11";

    private static final String UPSTREAM = WEB + "fixture-org/fixture-repo";

    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");

    private static final ObjectMapper JSON = new ObjectMapper();

    private final FakeClients clients = new FakeClients(WEB, "https://host-1.example.org/api/v3/");

    private final FakeGitHub github = clients.rest;

    private final FakeGitHubThreads threads = clients.threads;

    private final Conversations conversation = Conversations.sample();

    {
        github.guard.token = TOKEN;
        github.guard.repository = "fixture-org/fixture-repo";
    }

    private GitHubReader reader() {
        GitHubScenes.pullRequest(WEB, github, threads, conversation);
        return new GitHubReader(
                any -> clients, Clock.fixed(NOW, ZoneOffset.UTC), LimitFactors.DEFAULT);
    }

    @Test
    void aPullRequestsFactsAreReadAndTheAccountNamed() {
        final ReviewFacts facts = reader().pullRequest(ACCESS, PULL);

        assertThat(facts.state()).isEqualTo(ReviewFacts.State.OPEN);
        assertThat(facts.head()).isEqualTo(GitHubScenes.HEAD);
        assertThat(facts.mergeBase()).isEqualTo(GitHubScenes.BASE);
        assertThat(facts.account()).isEqualTo(new ReviewFacts.Account("3", "fixture-reviewer"));
        assertThat(github.calls).extracting(FakeGitHub.Call::token).containsOnly(TOKEN);
        assertThat(github.deadlines)
                .as("one deadline for the call's every request")
                .containsOnly(NOW.plus(GitHubReader.CALL));
    }

    @Test
    void aMergedPullRequestNamesItsMergeCommit() {
        final GitHubReader reader = reader();
        final var open = github.pulls.get(11L);
        github.pulls.put(
                11L,
                Models.of(
                        org.fuin.porelo.forge.github.model.PullRequest.class,
                        "number",
                        11,
                        "state",
                        org.fuin.porelo.forge.github.model.PullRequest.StateEnum.CLOSED,
                        "merged",
                        true,
                        "mergedAt",
                        java.time.OffsetDateTime.parse("2026-11-05T10:00:00Z"),
                        "head",
                        open.head(),
                        "base",
                        open.base()));
        threads.mergeCommit = "1111111111111111111111111111111111111111";

        final ReviewFacts facts = reader.pullRequest(ACCESS, PULL);

        assertThat(facts.state()).isEqualTo(ReviewFacts.State.MERGED);
        assertThat(facts.mergeCommit()).isEqualTo("1111111111111111111111111111111111111111");
        assertThat(clients.made).contains("threads " + WEB);
    }

    @Test
    void theAccountTheTokenStandsForIsAnswered() {
        final ReviewAccount account = reader().account(ACCESS);

        assertThat(account.id()).isEqualTo("3");
        assertThat(account.login()).isEqualTo("fixture-reviewer");
    }

    @Test
    void aTokenGitHubTakesButShowsNoAccountForIsNoAccount() {
        github.failing.put(
                "user", GitHubException.refused(403, "Resource not accessible by integration"));

        assertThatThrownBy(() -> reader().account(ACCESS))
                .as("an installation token reaches GitHub but stands for no account")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_ACCOUNT));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void aRefusedTokenOrSingleSignOnOnTheAccountReadStaysCredentialRefused(int status) {
        github.failing.put(
                "user",
                status == 401
                        ? GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "refused", null)
                        : GitHubException.refused(
                                403,
                                "Resource protected by organization SAML enforcement. You must"
                                        + " grant your Personal Access token access to this"
                                        + " organization."));

        assertThatThrownBy(() -> reader().account(ACCESS))
                .as(
                        "a token GitHub refuses, or holds back for single sign-on, is no answer of"
                                + " NoAccount")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED));
    }

    @Test
    void signInNamesTheEndpointsTheClientGivesAndAsksNothing() {
        final SignInGrant grant = reader().signIn(WEB, "fixture-client-id");

        assertThat(grant.authorizationUrl()).isEqualTo(WEB + "login/device/code");
        assertThat(grant.tokenUrl()).isEqualTo(WEB + "login/oauth/access_token");
        assertThat(github.calls).isEmpty();
    }

    @Test
    void aWholeConversationIsOneCompletePage() {
        final ConversationPage page = reader().comments(ACCESS, PULL, null);

        assertThat(results(page)).hasSize(5);
        assertThat(completeness(page)).isEqualTo("complete");
    }

    @Test
    void anOutdatedThreadIsLeftOutWithoutMakingThePagePartial() {
        conversation.strand("PRRT_1").outdated = true;

        final ConversationPage page = reader().comments(ACCESS, PULL, null);

        assertThat(results(page)).hasSize(3);
        assertThat(completeness(page)).isEqualTo("complete");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Agreed‮.", "Agreed​."})
    void aCommentWithABidiOrZeroWidthCharacterIsHeldAndThePagePartial(final String body) {
        conversation.note(202).body = body;

        final ConversationPage page = reader().comments(ACCESS, PULL, null);

        assertThat(results(page)).hasSize(4);
        assertThat(completeness(page)).isEqualTo("partial");
    }

    @Test
    void aThreadWhoseCommentsAreCutOffLeavesThePagePartial() {
        conversation.strand("PRRT_1").more = true;

        final ConversationPage page = reader().comments(ACCESS, PULL, null);

        assertThat(completeness(page)).isEqualTo("partial");
        assertThat(threads.calls("threadComments")).hasSize(1);
    }

    @Test
    void aCommentOnAFileIsOutsideTheProfileAndLeftOut() {
        final Conversations.Note file =
                Conversations.note(301, "README.md", null, null, "RIGHT", null);
        file.file = true;
        conversation.notes.add(file);
        conversation.strands.add(
                Conversations.strand("PRRT_file", false, "README.md", "RIGHT", file));

        final ConversationPage page = reader().comments(ACCESS, PULL, null);

        assertThat(results(page)).hasSize(5);
        assertThat(completeness(page)).isEqualTo("complete");
    }

    @Test
    void aCommentIsWrittenOnceAsANewThread() throws IOException {
        final String thread = reader().post(ACCESS, PULL, submission(), true);

        assertThat(thread).isEqualTo("4467633645");
        assertThat(github.calls("createReviewComment")).hasSize(1);
    }

    @Test
    void aWriteWhoseAnswerWasLostIsOfUnknownOutcomeAndNeverRepeated() throws IOException {
        github.failing.put("createReviewComment", failure(FailureKind.WRITE_OUTCOME_UNKNOWN, null));
        final GitHubReader reader = reader();
        final String document = submission();

        assertThatThrownBy(() -> reader.post(ACCESS, PULL, document, true))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(
                                                ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        assertThat(github.calls("createReviewComment")).as("sent once").hasSize(1);
    }

    @Test
    void aResolveWhoseAnswerWasLostIsOfUnknownOutcomeAndNeverRepeated() {
        conversation.strand("PRRT_2").resolved = false;
        threads.failing.put(
                "resolveReviewThread", failure(FailureKind.WRITE_OUTCOME_UNKNOWN, null));
        final GitHubReader reader = reader();

        assertThatThrownBy(() -> reader.resolve(ACCESS, PULL, "201"))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(
                                                ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        assertThat(threads.calls("resolveReviewThread")).hasSize(1);
    }

    @Test
    void anOpenThreadIsResolvedOnceAndAResolvedOneWithoutAWrite() {
        conversation.strand("PRRT_2").resolved = false;
        reader().resolve(ACCESS, PULL, "201");
        assertThat(threads.calls("resolveReviewThread"))
                .singleElement()
                .satisfies(call -> assertThat(call.arguments()).containsExactly("PRRT_2"));

        final FakeClients again = new FakeClients(WEB, "unused");
        GitHubScenes.pullRequest(WEB, again.rest, again.threads, Conversations.sample());
        new GitHubReader(any -> again, Clock.systemUTC(), LimitFactors.DEFAULT)
                .resolve(ACCESS, PULL, "201");
        assertThat(again.threads.calls("resolveReviewThread")).isEmpty();
    }

    @Test
    void aThreadNotAmongThoseReadWhollyIsNoSuchThreadAndOtherwiseAFailure() {
        assertThatThrownBy(() -> reader().resolve(ACCESS, PULL, "999"))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_THREAD));

        conversation.strand("PRRT_1").noIds = true;
        assertThatThrownBy(() -> reader().resolve(ACCESS, PULL, "999"))
                .isNotInstanceOf(ForgeReviewRefused.class)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRefusedCredentialIsRefusedAsSuch() {
        github.failing.put("pull", failure(FailureKind.CREDENTIAL_REFUSED, null));

        assertThatThrownBy(() -> reader().pullRequest(ACCESS, PULL))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED));
    }

    @Test
    void aThreadsReadGraphQlAloneRefusesIsARefusedCredential() {
        final GitHubException refused = GraphQlRefusals.of(TOKEN, "FORBIDDEN");
        assertThat(refused.status())
                .as("GitHub answered 200, so the status alone names no refusal")
                .isEqualTo(200);
        threads.failing.put("reviewThreads", refused);

        assertThatThrownBy(() -> reader().comments(ACCESS, PULL, null))
                .as("a token GraphQL refuses, though REST let it through, may not read")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        thrown ->
                                assertThat(thrown.reason())
                                        .as("the reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED))
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void aThreadsReadGraphQlFindsNothingForIsNoSuchPullRequest() {
        threads.failing.put("reviewThreads", GraphQlRefusals.of(TOKEN, "NOT_FOUND"));

        assertThatThrownBy(() -> reader().comments(ACCESS, PULL, null))
                .as("GitHub's GraphQL names no such pull request")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        thrown ->
                                assertThat(thrown.reason())
                                        .as("the reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST))
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void theFirstGraphQlErrorTypeTheContractHasAWordForNamesTheRefusal() {
        threads.failing.put(
                "reviewThreads",
                GraphQlRefusals.of(TOKEN, "SOMETHING_NEW", "FORBIDDEN", "NOT_FOUND"));

        assertThatThrownBy(() -> reader().comments(ACCESS, PULL, null))
                .as("an unknown type is passed over, the first known one counts")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        thrown ->
                                assertThat(thrown.reason())
                                        .as("the reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED));
    }

    @Test
    void aGraphQlErrorOfATypeTheContractHasNoWordForStaysAFailure() {
        threads.failing.put("reviewThreads", GraphQlRefusals.of(TOKEN, "SOMETHING_NEW"));

        assertThatThrownBy(() -> reader().comments(ACCESS, PULL, null))
                .as("no contract error is guessed")
                .isNotInstanceOf(ForgeReviewRefused.class)
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void aRateLimitSaysWhenToAskAgainAndTheClientsDefaultWhenGitHubSaysNothing() {
        github.failing.put("pull", failure(FailureKind.RATE_LIMITED, Duration.ofMillis(41_500)));
        assertThatThrownBy(() -> reader().pullRequest(ACCESS, PULL))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeReviewRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).isEqualTo(42);
                        });

        github.failing.put("pull", failure(FailureKind.RATE_LIMITED, null));
        assertThatThrownBy(() -> reader().pullRequest(ACCESS, PULL))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.retryAfterSeconds())
                                        .as("the delay the client names when GitHub says none")
                                        .isEqualTo(
                                                Objects.requireNonNull(
                                                                failure(
                                                                                FailureKind
                                                                                        .RATE_LIMITED,
                                                                                null)
                                                                        .delay())
                                                        .toSeconds()));
    }

    @Test
    void aMissingPullRequestIsNoSuchPullRequestAndAnUnansweredReadUnreachable() {
        github.failing.put("pull", failure(FailureKind.NOT_FOUND, null));
        assertThatThrownBy(() -> reader().pullRequest(ACCESS, PULL))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST));

        github.failing.put("pull", failure(FailureKind.UNAVAILABLE, null));
        assertThatThrownBy(() -> reader().pullRequest(ACCESS, PULL))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.UNREACHABLE));
    }

    @Test
    void theTokenIsInNoAnswerEvenWhenTheClientsWordsCarryIt() {
        for (final FailureKind kind : FailureKind.values()) {
            github.failing.put("pull", GitHubException.of(kind, "sent with " + TOKEN, null));
            assertThatThrownBy(() -> reader().pullRequest(ACCESS, PULL))
                    .as(kind.name())
                    .satisfies(
                            thrown -> {
                                assertThat(String.valueOf(thrown.getMessage()))
                                        .doesNotContain(TOKEN);
                                assertThat(thrown.getCause()).isNull();
                            });
        }
    }

    @Test
    void aPullRequestOnAnotherHostIsRefusedBeforeAnyClientIsMade() {
        assertThatThrownBy(
                        () ->
                                reader().pullRequest(
                                                ACCESS,
                                                "https://elsewhere.example/fixture-org/fixture-repo/pull/11"))
                .isInstanceOf(GitHubReview.InvalidArgument.class);
        assertThat(github.calls).isEmpty();
    }

    @Test
    void anApiThatNamesNoInstanceMakesNoClient() {
        assertThatThrownBy(
                        () -> reader().pullRequest(new ForgeAccess(WEB + "api/v3/", TOKEN), PULL))
                .isInstanceOf(GitHubReview.InvalidArgument.class);
        assertThat(clients.made).isEmpty();
    }

    @Test
    void aBranchIsOpenedOnceAndFoundOpenWhenAskedAgain() {
        opening();
        final GitHubReader reader = reader();

        final var opened = reader.open(ACCESS, UPSTREAM, "porelo/t", null, null, null);
        final var again = reader.open(ACCESS, UPSTREAM, "porelo/t", null, null, null);

        assertThat(opened.url()).isEqualTo(UPSTREAM + "/pull/1");
        assertThat(opened.opened()).isTrue();
        assertThat(again.url()).isEqualTo(opened.url());
        assertThat(again.opened()).isFalse();
        assertThat(github.calls("createPull"))
                .singleElement()
                .satisfies(
                        call ->
                                assertThat(call.arguments())
                                        .as("titled by the newest commit's subject, into main")
                                        .containsExactly("Fix the login", "porelo/t", "main"));
    }

    @Test
    void aCreateGitHubRefusedAnswersTheOneOpenSinceAndIsNotSentAgain() {
        opening();
        github.failingOnce.put("createPull", failure(FailureKind.REFUSED, null));
        final GitHubReader reader = reader();
        final List<PullRequestSimple> none = List.of();
        github.openFrom.put("fixture-org:porelo/t", none);

        assertThatThrownBy(() -> reader.open(ACCESS, UPSTREAM, "porelo/t", "Title", null, null))
                .as("none found on the reread: retryable")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.UNREACHABLE));
        assertThat(github.calls("createPull")).hasSize(1);
    }

    /** Harm: the caller is given the number of another pull request than the address names. */
    @Test
    void theOneOpenedMeanwhileIsAnsweredWithItsOwnNumber() {
        opening();
        github.failingOnce.put("createPull", failure(FailureKind.REFUSED, null));
        github.beforeAnswer =
                call -> {
                    if (call.method().equals("createPull")) {
                        github.openFrom.put(
                                "fixture-org:porelo/t",
                                List.of(
                                        Models.of(
                                                PullRequestSimple.class,
                                                "number",
                                                12,
                                                "state",
                                                "open")));
                    }
                };

        assertThat(reader().open(ACCESS, UPSTREAM, "porelo/t", "Title", null, null))
                .isEqualTo(
                        new org.fuin.porelo.build.api.PullRequest(
                                UPSTREAM + "/pull/12", 12L, false));
    }

    @Test
    void aCreateRefusedForTheCredentialIsRefusedAsSuch() {
        opening();
        github.failing.put("createPull", failure(FailureKind.CREDENTIAL_REFUSED, null));

        assertThatThrownBy(() -> reader().open(ACCESS, UPSTREAM, "porelo/t", null, null, null))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://host-1.example.org/fixture-org/fixture-repo.git",
                "git@host-1.example.org:fixture-org/fixture-repo.git",
                "ssh://git@host-1.example.org/fixture-org/fixture-repo",
                "ssh://git@host-1.example.org:2222/fixture-org/fixture-repo"
            })
    void theOpenPullRequestIsFoundForEveryUpstreamForm(final String upstream) {
        assertThat(reader().pullRequestOf(ACCESS, upstream, "porelo/t", null)).isNull();
        assertThat(github.calls("pullsOfHead"))
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.owner() + "/" + call.repo())
                                    .isEqualTo("fixture-org/fixture-repo");
                            assertThat(call.arguments().get(0)).isEqualTo("fixture-org:porelo/t");
                        });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://other.example.org/fixture-org/fixture-repo",
                "git@other.example.org:fixture-org/fixture-repo.git",
                "ssh://git@other.example.org/fixture-org/fixture-repo",
                "http://host-1.example.org/fixture-org/fixture-repo",
                "git@host-1.example.org:../fixture-repo"
            })
    void anUpstreamOnAnotherHostIsRefusedBeforeAnyCall(final String upstream) {
        assertThatThrownBy(() -> reader().pullRequestOf(ACCESS, upstream, "porelo/t", null))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageNotContaining(TOKEN);
        assertThat(github.calls).isEmpty();
    }

    @Test
    void aResolveAnsweredWithoutTheThreadsStateIsOfUnknownOutcomeAndNotRepeated() {
        conversation.strand("PRRT_2").resolved = false;
        threads.resolvedState = null;
        final GitHubReader reader = reader();

        assertThatThrownBy(() -> reader.resolve(ACCESS, PULL, "201"))
                .as("GitHub took the request and did not say what became of the thread")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(
                                                ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        assertThat(threads.calls("resolveReviewThread")).as("one write").hasSize(1);
    }

    @Test
    void aWriteGitHubAnsweredUnreadablyIsOfUnknownOutcomeAndNotRepeated() throws IOException {
        github.failing.put("createReviewComment", failure(FailureKind.MALFORMED, null));
        final GitHubReader reader = reader();
        final String document = submission();

        assertThatThrownBy(() -> reader.post(ACCESS, PULL, document, true))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(
                                                ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        assertThat(github.calls("createReviewComment")).hasSize(1);
    }

    @Test
    void aResolveGitHubAnswersWithTheThreadStillOpenIsNoSuccess() {
        conversation.strand("PRRT_2").resolved = false;
        threads.resolvedState = false;
        final GitHubReader reader = reader();

        assertThatThrownBy(() -> reader.resolve(ACCESS, PULL, "201"))
                .as("an open thread is never reported resolved")
                .isNotInstanceOf(ForgeReviewRefused.class)
                .isInstanceOf(IllegalStateException.class);
        assertThat(threads.calls("resolveReviewThread")).hasSize(1);
    }

    @Test
    void threadsGitHubNamesTwiceAcrossPagesLeaveTheReadIncomplete() {
        threads.repeated = true;
        final GitHubReader reader = reader();

        assertThatThrownBy(() -> reader.resolve(ACCESS, PULL, "17"))
                .as("a moved page cursor that repeats threads may have skipped the one asked for")
                .isNotInstanceOf(ForgeReviewRefused.class)
                .isInstanceOf(IllegalStateException.class);
        assertThat(threads.calls("reviewThreads")).as("both pages read").hasSize(2);
        assertThat(threads.calls("resolveReviewThread")).as("nothing written").isEmpty();
    }

    @Test
    void aThreadOfTheReadingAccountsOwnPendingReviewIsNotResolved() {
        conversation.strand("PRRT_2").resolved = false;
        conversation.strand("PRRT_2").notes.forEach(note -> note.pending = true);
        final GitHubReader reader = reader();

        assertThatThrownBy(() -> reader.resolve(ACCESS, PULL, "201"))
                .as("a comment nobody else sees opens no thread Porelo was shown")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_THREAD));
        assertThat(threads.calls("resolveReviewThread")).isEmpty();
    }

    @Test
    void aReplysIdNamesNoThread() {
        final GitHubReader reader = reader();

        assertThatThrownBy(() -> reader.resolve(ACCESS, PULL, "202"))
                .as("a thread is named by its root comment alone")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_THREAD));
        assertThat(threads.calls)
                .extracting(FakeGitHub.Call::method)
                .containsExactly("reviewThreads");
    }

    @ParameterizedTest
    @ValueSource(strings = {"submitted-comment.sarif.json", "submitted-reply.sarif.json"})
    void aPostNamingThreadsToResolveIsRefusedWholeAndItsCommentIsNotWritten(final String name)
            throws IOException {
        final ObjectNode resolving = submission(name);
        ((ObjectNode) resolving.at("/runs/0/properties"))
                .putArray("porelo/resolveThreads")
                .add("4467633645");
        final GitHubReader reader = reader();

        assertThatThrownBy(
                        () -> reader.post(ACCESS, PULL, JSON.writeValueAsString(resolving), true))
                .as("a resolve goes through resolve alone, never beside a post")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NOT_IN_PROFILE));
        assertThat(github.calls).as("nothing reached GitHub").isEmpty();
    }

    @Test
    void aJudgmentIsNeverPostedEvenAsAReply() throws IOException {
        final ObjectNode judging = submission("submitted-reply.sarif.json");
        ((ObjectNode) judging.at("/runs/0/results/0/properties")).put("porelo/judgment", "reject");
        final GitHubReader reader = reader();

        assertThatThrownBy(() -> reader.post(ACCESS, PULL, JSON.writeValueAsString(judging), false))
                .as("a reject discards a push at Porelo and never reaches a forge")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NOT_IN_PROFILE));
        assertThat(github.calls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "a b",
                "a:b",
                "a?b",
                "a#b",
                "a%2Fb",
                "../x",
                "a//b",
                "a/.hidden",
                "a\nb"
            })
    void aBranchGitWouldNotNameIsRefusedBeforeAnyCall(final String branch) {
        final GitHubReader reader = reader();

        assertThatThrownBy(() -> reader.open(ACCESS, UPSTREAM, branch, null, null, null))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("branch");
        assertThat(github.calls).isEmpty();
    }

    @Test
    void aGivenTitleIsUsedAndTheBranchIsNotRead() {
        opening();

        reader().open(ACCESS, UPSTREAM, "porelo/t", "Given", null, null);

        assertThat(github.calls("createPull").get(0).arguments().get(0)).isEqualTo("Given");
        assertThat(github.calls("compare")).as("no branch read").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "\t\n"})
    void aBlankGivenTitleIsNoTitleAndTheCommitsSubjectIsUsed(final String title) {
        opening();

        reader().open(ACCESS, UPSTREAM, "porelo/t", title, null, null);

        assertThat(github.calls("createPull").get(0).arguments().get(0))
                .as("a title without words is taken as none")
                .isEqualTo("Fix the login");
    }

    @Test
    void aNewestCommitWithoutWordsIsTitledByTheBranch() {
        opening();
        github.baseMessage = "  \n";

        reader().open(ACCESS, UPSTREAM, "porelo/t", null, null, null);

        assertThat(github.calls("createPull").get(0).arguments().get(0))
                .as("the branch names it")
                .isEqualTo("porelo/t");
    }

    private void opening() {
        github.repositories.put("fixture-org/fixture-repo", "main");
        github.baseMessage = "Fix the login\n\nWith a body.";
    }

    private static List<JsonNode> results(final ConversationPage page) {
        final List<JsonNode> out = new java.util.ArrayList<>();
        document(page).at("/runs/0/results").forEach(out::add);
        return out;
    }

    private static String completeness(final ConversationPage page) {
        return document(page).at("/runs/0/properties/porelo~1completeness").asText();
    }

    private static JsonNode document(final ConversationPage page) {
        try {
            return JSON.readTree(page.document());
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static String submission() throws IOException {
        return JSON.writeValueAsString(submission("submitted-comment.sarif.json"));
    }

    private static ObjectNode submission(final String name) throws IOException {
        final String path = "/org/fuin/porelo/build/api/review/fixtures/" + name;
        final ObjectNode document;
        try (InputStream in = GitHubReviewTest.class.getResourceAsStream(path)) {
            document = (ObjectNode) JSON.readTree(Objects.requireNonNull(in, path));
        }
        final ObjectNode run = (ObjectNode) document.at("/runs/0");
        ((ObjectNode) run.get("properties")).put("porelo/pullRequest", PULL);
        ((ObjectNode) run.at("/versionControlProvenance/0"))
                .put("repositoryUri", UPSTREAM)
                .put("revisionId", GitHubScenes.HEAD);
        return document;
    }

    private static GitHubException failure(final FailureKind kind, final Duration delay) {
        return GitHubException.of(kind, "the fake fails with " + kind, delay);
    }
}
