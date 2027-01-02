package org.fuin.porelo.build.forgejo.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.forgejo.FakeForgejo.make;
import static org.fuin.porelo.build.forgejo.FakeForgejo.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.forgejo.FakeForgejo;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.PRBranchInfo;
import org.fuin.porelo.forge.forgejo.model.PullRequest;
import org.fuin.porelo.forge.forgejo.model.PullReview;
import org.fuin.porelo.forge.forgejo.model.PullReviewComment;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.fuin.porelo.forge.forgejo.model.ServerVersion;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The review service on a fake Forgejo client: what it asks and what it makes of the answers. */
class ForgejoReviewReaderTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    static final String TOKEN = "0123456789abcdef0123456789abcdef01234567";

    static final String WEB = "https://forgejo.example.org/";

    static final ForgeAccess ACCESS = new ForgeAccess(WEB, TOKEN);

    private static final String PULL = WEB + "core/probe/pulls/1";

    static final String HEAD = "9f4b530e5ed93571ea9c468722a4d8189acd5c20";

    private static final String BASE = "1111111111111111111111111111111111111111";

    private static final String MERGE_BASE = "2222222222222222222222222222222222222222";

    static final Instant NOW = Instant.parse("2026-11-28T06:00:00Z");

    private final FakeForgejo forge = new FakeForgejo(WEB).token(TOKEN).only("core/probe");

    @Test
    void aResolveIsNotSupportedAndAsksNothing() {
        assertThatThrownBy(() -> reader(forge).resolve(ACCESS, PULL, "2"))
                .as("Forgejo's API has no call to resolve a conversation")
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        e -> assertThat(e.function()).isEqualTo("thread-resolve"));
        assertThat(forge.calls()).as("an unsupported resolve reaches no forge").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "http://forgejo.example.org/",
                "https://forgejo.example.org/api/v1",
                "https://forgejo.example.org/api/v1/",
                "https://user@forgejo.example.org/",
                "http://127.0.0.1.evil.com/",
                "http://127.0.0.1@evil.com/",
                "HTTP://127.0.0.1/"
            })
    void anAddressThatNamesNoInstanceIsRefusedBeforeAnyClientIsMade(final String api) {
        // The token never travels in the clear, nor to an address Porelo did not name.
        assertThatThrownBy(() -> reader(forge).pullRequest(new ForgeAccess(api, TOKEN), PULL))
                .hasMessageStartingWith("api")
                .satisfies(e -> assertThat(e.getMessage().contains(TOKEN)).isFalse());
        assertThat(forge.addresses()).as("no client was made").isEmpty();
        assertThat(forge.calls()).as("nothing was asked").isEmpty();
    }

    @Test
    void aPullRequestOnAnotherHostIsRefusedBeforeAnyCall() {
        assertThatThrownBy(
                        () ->
                                reader(forge)
                                        .pullRequest(
                                                ACCESS,
                                                "https://elsewhere.example/core/probe/pulls/1"))
                .as("the token goes only to the instance it was lent for")
                .hasMessageStartingWith("url");
        assertThat(forge.calls()).as("nothing is asked of either host").isEmpty();
    }

    @Test
    void aPullRequestsFactsAreRead() {
        facts(forge);
        final ReviewFacts facts = reader(forge).pullRequest(ACCESS, PULL);
        assertThat(facts)
                .isEqualTo(
                        new ReviewFacts(
                                WEB + "core/probe",
                                HEAD,
                                BASE,
                                MERGE_BASE,
                                ReviewFacts.State.OPEN,
                                false,
                                null,
                                null,
                                null,
                                new ReviewFacts.Account("1", "core"),
                                new PullRequestOpening(null, null, "porelo/t", null, "main", null),
                                1L));
        assertThat(forge.asked())
                .as("the pull request, its reviews and the reading account")
                .containsExactly("pull 1", "reviews 1 page 1", "user");
        assertThat(forge.calls())
                .as("every call with the lent token, within the call's length")
                .allSatisfy(
                        call -> {
                            assertThat(call.token()).isEqualTo(TOKEN);
                            assertThat(call.deadline()).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
                        });
        assertThat(forge.addresses()).containsOnly(WEB);
    }

    @Test
    void aMergedPullRequestNamesItsMergeAndTime() {
        forge.pull(
                        1,
                        pull(
                                "merged",
                                true,
                                "3333333333333333333333333333333333333333",
                                OffsetDateTime.parse("2026-11-27T10:15:30.5+01:00")))
                .reviews(List.of())
                .user(user(1, "core"));
        final ReviewFacts facts = reader(forge).pullRequest(ACCESS, PULL);
        assertThat(facts.state()).isEqualTo(ReviewFacts.State.MERGED);
        assertThat(facts.mergeCommit()).isEqualTo("3333333333333333333333333333333333333333");
        assertThat(facts.mergedHead()).isEqualTo("main");
        assertThat(facts.decidedAt()).isEqualTo(Instant.parse("2026-11-27T09:15:30Z"));
    }

    @ParameterizedTest
    @CsvSource({"true, MERGED", "false, CLOSED"})
    void aDecidedPullRequestOfADeletedForkNamesTheBaseRepository(
            final boolean merged, final ReviewFacts.State state) {
        forge.pull(1, ofADeletedFork("closed", merged)).reviews(List.of()).user(user(1, "core"));

        final ReviewFacts facts = reader(forge).pullRequest(ACCESS, PULL);

        assertThat(facts.state()).as("the state").isEqualTo(state);
        assertThat(facts.repository())
                .as("the repository that still holds the head commit")
                .isEqualTo(WEB + "core/probe");
        assertThat(facts.head()).as("the head").isEqualTo(HEAD);
        assertThat(facts.mergeBase()).as("the merge base").isEqualTo(MERGE_BASE);
        assertThat(facts.decidedAt())
                .as("when it was decided")
                .isEqualTo(Instant.parse("2026-11-27T09:15:30Z"));
        assertThat(facts.opening().sourceOwner()).as("the fork's owner, unknown now").isNull();
    }

    @Test
    void anOpenPullRequestOfADeletedForkHasNoFacts() {
        forge.pull(1, ofADeletedFork("open", false)).reviews(List.of()).user(user(1, "core"));

        assertThatThrownBy(() -> reader(forge).pullRequest(ACCESS, PULL))
                .as("no branch is left to review")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fork is gone");
    }

    private static PullRequest ofADeletedFork(final String state, final boolean merged) {
        final OffsetDateTime decided = OffsetDateTime.parse("2026-11-27T10:15:30+01:00");
        return make(
                PullRequest.class,
                "number",
                1L,
                "state",
                state,
                "merged",
                merged,
                "mergedAt",
                merged ? decided : null,
                "closedAt",
                "open".equals(state) ? null : decided,
                "mergeCommitSha",
                merged ? "3333333333333333333333333333333333333333" : null,
                "mergeBase",
                MERGE_BASE,
                "head",
                make(
                        PRBranchInfo.class,
                        "ref",
                        "refs/pull/1/head",
                        "label",
                        "porelo/t",
                        "sha",
                        HEAD),
                "base",
                make(
                        PRBranchInfo.class,
                        "ref",
                        "main",
                        "sha",
                        BASE,
                        "repo",
                        make(
                                Repository.class,
                                "fullName",
                                "core/probe",
                                "htmlUrl",
                                WEB + "core/probe")));
    }

    @Test
    void aFaultWhileWritingAPageIsNotTheCallersCursor() {
        facts(forge);
        final ForgejoReviewReader reader =
                new ForgejoReviewReader(
                        forge.clients("unused")::web,
                        Duration.ofMinutes(5),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        (run, results, word) -> {
                            throw new IllegalArgumentException("the adapter's own fault");
                        });

        assertThatThrownBy(() -> reader.comments(ACCESS, PULL, null))
                .as("the caller sent nothing wrong")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the adapter's own fault");
    }

    @Test
    void aCursorThisAdapterDidNotWriteIsNamedBeforeAnyCall() {
        assertThatThrownBy(() -> reader(forge).comments(ACCESS, PULL, "x"))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class)
                .hasMessageStartingWith("cursor");
        assertThat(forge.calls()).as("nothing is asked").isEmpty();
    }

    @Test
    void aDismissedRequestForChangesNoLongerBlocksAnApproval() {
        facts(forge)
                .reviews(
                        List.of(
                                review(7, 3, "REQUEST_CHANGES", true),
                                review(8, 2, "APPROVED", false)));
        assertThat(reader(forge).pullRequest(ACCESS, PULL).approved())
                .as("Forgejo no longer counts a dismissed review")
                .isTrue();
    }

    @Test
    void aLaterRequestForChangesWithdrawsTheSameReviewersApproval() {
        facts(forge)
                .reviews(
                        List.of(
                                review(8, 2, "APPROVED", false),
                                review(9, 2, "REQUEST_CHANGES", false)));
        assertThat(reader(forge).pullRequest(ACCESS, PULL).approved()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forgejo.example.org/core/probe.git",
                "git@forgejo.example.org:core/probe.git",
                "ssh://git@forgejo.example.org:2222/core/probe"
            })
    void theBranchsPullRequestIsLookedForAtTheInstance(final String upstream) {
        forge.pulls(List.of(FakeForgejo.pullRequest(5, "feature", "core/probe", "main")));
        assertThat(reader(forge).pullRequestOf(ACCESS, upstream, "feature", null))
                .as("the open pull request from the branch, at its address on the instance")
                .isEqualTo(new FoundPullRequest(WEB + "core/probe/pulls/5", 5L));
        assertThat(forge.asked()).containsExactly("pulls open page 1");
    }

    @Test
    void aBranchWithoutAnOpenPullRequestHasNone() {
        forge.pulls(List.of(FakeForgejo.pullRequest(5, "other", "core/probe", "main")));
        assertThat(reader(forge).pullRequestOf(ACCESS, WEB + "core/probe", "feature", null))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "git@evil.example:core/probe.git",
                "ssh://git@evil.example/core/probe.git",
                "https://evil.example/core/probe"
            })
    void anUpstreamOnAnotherHostIsRefusedBeforeAnyCall(final String upstream) {
        assertThatThrownBy(() -> reader(forge).pullRequestOf(ACCESS, upstream, "feature", null))
                .hasMessageStartingWith("upstream");
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void aReplySentAsANewThreadIsRefusedAndAsksNothing() {
        final ObjectNode document = submission();
        result(document).with("properties").put("porelo/replyTo", "2");
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, document.toString(), true))
                .as("the document answers a thread, the call opens one")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.field())
                                        .isEqualTo("runs[0].results[0].properties.porelo/replyTo"));
        assertThat(forge.calls()).as("nothing is asked").isEmpty();
    }

    @Test
    void aReplyIsNotSupportedAndAsksNothing() {
        final ObjectNode document = submission();
        result(document).with("properties").put("porelo/replyTo", "2");
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, document.toString(), false))
                .as("Forgejo has no reply to a review comment")
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        e -> assertThat(e.function()).isEqualTo("comment"));
        assertThat(forge.calls()).as("a held write asks nothing").isEmpty();
    }

    @Test
    void aSubmissionNamingAnotherPullRequestAsksNothing() {
        assertThatThrownBy(
                        () ->
                                reader(forge)
                                        .post(
                                                ACCESS,
                                                WEB + "core/probe/pulls/2",
                                                submission().toString(),
                                                true))
                .as("a release for one pull request never lands on another")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.field())
                                        .isEqualTo("runs[0].properties.porelo/pullRequest"));
        assertThat(forge.calls()).as("nothing is written").isEmpty();
    }

    @Test
    void aPostWritesOneReviewAndAnswersItsCommentsId() {
        forge.createdReview(make(PullReview.class, "id", 900L))
                .reviewComments(900, List.of(make(PullReviewComment.class, "id", 101L)));
        assertThat(reader(forge).post(ACCESS, PULL, submission().toString(), true))
                .as("the thread is named by its comment, not by the review")
                .isEqualTo("101");
        assertThat(forge.asked())
                .containsExactly("createReview 1 on " + HEAD, "reviewComments 1 review 900");
    }

    @ParameterizedTest
    @ValueSource(strings = {"16.0.0", "17.0.0+gitea-1.22.0"})
    void severalLinesAreWrittenToAForgejoThatKeepsThem(final String version) {
        forge.version(make(ServerVersion.class, "version", version))
                .createdReview(make(PullReview.class, "id", 900L))
                .reviewComments(900, List.of(make(PullReviewComment.class, "id", 101L)));
        assertThat(reader(forge).post(ACCESS, PULL, onSeveralLines(), true)).isEqualTo("101");
        assertThat(forge.asked())
                .as("the version is asked before the one write")
                .containsExactly(
                        "version", "createReview 1 on " + HEAD, "reviewComments 1 review 900");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"15.0.15+gitea-1.22.0", "1.22.0", "", "development", "99999999999.0"})
    void severalLinesAreNeverWrittenToAForgejoThatMayDropThem(final String version) {
        forge.version(make(ServerVersion.class, "version", version));
        assertRegionRefusedUnwritten();
    }

    @ParameterizedTest
    @EnumSource(
            value = FailureKind.class,
            names = {"MALFORMED", "NOT_FOUND", "REFUSED"})
    void severalLinesAreNeverWrittenWhereForgejoGivesNoVersion(final FailureKind kind) {
        forge.version(new FakeForgejo.Failure(kind));
        assertRegionRefusedUnwritten();
    }

    private void assertRegionRefusedUnwritten() {
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, onSeveralLines(), true))
                .as("a comment cut to its first line would pass for the released one")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e -> assertThat(e.field()).isEqualTo("runs[0].results[0].region"));
        assertThat(forge.asked()).as("nothing is written").containsExactly("version");
    }

    @ParameterizedTest
    @CsvSource({
        "UNAVAILABLE,UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN,UNREACHABLE",
        "RATE_LIMITED,RATE_LIMITED",
        "CREDENTIAL_REFUSED,CREDENTIAL_REFUSED"
    })
    void aVersionNotAnsweredForNowRefusesNoLines(
            final FailureKind kind, final ForgeReviewRefused.Reason reason) {
        // Named as the lines' fault, a released comment would be given up though a retry sends it.
        forge.version(new FakeForgejo.Failure(kind));
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, onSeveralLines(), true))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class, e -> assertThat(e.reason()).isEqualTo(reason));
        assertThat(forge.asked()).as("nothing is written").containsExactly("version");
    }

    private static String onSeveralLines() {
        final ObjectNode document = submission();
        ((ObjectNode) result(document).at("/locations/0/physicalLocation/region"))
                .put("startLine", 10)
                .put("endLine", 12);
        return document.toString();
    }

    @Test
    void aLostCreateAnswerIsWriteOutcomeUnknownAfterExactlyOneCall() {
        forge.createdReview(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, submission().toString(), true))
                .as("the comment may have landed, so Porelo must not send it again")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.reason())
                                        .isEqualTo(
                                                ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        assertThat(forge.asked()).as("exactly one create, never repeated").hasSize(1);
    }

    @Test
    void aCreateAnsweredWithoutAReviewIdIsWriteOutcomeUnknownAfterOneCall() {
        forge.createdReview(make(PullReview.class));
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, submission().toString(), true))
                .as("an answer without a review may still have written the comment")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.reason())
                                        .isEqualTo(
                                                ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        assertThat(forge.asked()).as("the create is never repeated").hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED,CREDENTIAL_REFUSED",
        "NOT_FOUND,NO_SUCH_PULL_REQUEST",
        "UNAVAILABLE,UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN,WRITE_OUTCOME_UNKNOWN"
    })
    void aRefusedWriteKeepsItsMeaning(
            final FailureKind kind, final ForgeReviewRefused.Reason reason) {
        forge.createdReview(new FakeForgejo.Failure(kind));
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, submission().toString(), true))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e -> {
                            assertThat(e.reason()).isEqualTo(reason);
                            assertThat(String.valueOf(e.getMessage()).contains(TOKEN)).isFalse();
                        });
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 413, 422, 423})
    void aCommentForgejoRefusesIsNamedAsNotWrittenAndDoesNotBlameTheToken(final int status) {
        // Answered as a failure, it would count as perhaps written and could not be released again;
        // blamed on the token, a working one would be replaced for nothing.
        forge.createdReview(ForgejoException.refused(status, "no, " + TOKEN));
        assertNotInProfile(submission().toString(), "runs[0].results[0]");
    }

    @ParameterizedTest
    @CsvSource({"422,runs[0].results[0].region", "403,runs[0].results[0]"})
    void onlyLinesForgejoFindsInvalidAreNamedAsTheReason(final int status, final String field) {
        forge.version(make(ServerVersion.class, "version", "17.0.0"))
                .createdReview(ForgejoException.refused(status, "no"));
        assertNotInProfile(onSeveralLines(), field);
    }

    private void assertNotInProfile(final String document, final String field) {
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, document, true))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e -> {
                            assertThat(e.reason())
                                    .isEqualTo(ForgeReviewRefused.Reason.NOT_IN_PROFILE);
                            assertThat(e.field()).isEqualTo(field);
                            assertThat(String.valueOf(e.getMessage()).contains(TOKEN)).isFalse();
                        });
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 502})
    void aCommentForgejoFailedOnMayStandAndIsNeverNamedAsRefused(final int status) {
        forge.createdReview(ForgejoException.refused(status, "no"));
        assertThatThrownBy(() -> reader(forge).post(ACCESS, PULL, submission().toString(), true))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.reason())
                                        .isNotEqualTo(ForgeReviewRefused.Reason.NOT_IN_PROFILE));
    }

    @Test
    void aForgejoOnTheLoopbackAddressIsAskedOverHttp() {
        final FakeForgejo local = new FakeForgejo("http://127.0.0.1:3997/").token(TOKEN);
        local.pull(1, new FakeForgejo.Failure(FailureKind.NOT_FOUND));
        assertThatThrownBy(
                        () ->
                                reader(local)
                                        .pullRequest(
                                                new ForgeAccess("http://127.0.0.1:3997/", TOKEN),
                                                "http://127.0.0.1:3997/core/probe/pulls/1"))
                .as("the instance is asked, and knows no such pull request")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST));
        assertThat(local.addresses()).containsExactly("http://127.0.0.1:3997/");
    }

    @Test
    void theAccountIsTheOneTheTokenStandsFor() {
        forge.user(user(7, "reviewer"));
        assertThat(reader(forge).account(ACCESS)).isEqualTo(new ReviewAccount("7", "reviewer"));
    }

    @Test
    void aRefusedTokenNamesNoAccountAndNotTheToken() {
        forge.user(new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
        assertThatThrownBy(() -> reader(forge).account(ACCESS))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e -> {
                            assertThat(e.reason())
                                    .isEqualTo(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
                            assertThat(String.valueOf(e.getMessage()).contains(TOKEN)).isFalse();
                        });
    }

    @Test
    void aTokenWhoseScopeDoesNotReachTheAccountIsNoAccount() {
        forge.user(
                ForgejoException.refused(
                        403, "token does not have at least one of required scope(s): [read:user]"));
        assertThatThrownBy(() -> reader(forge).account(ACCESS))
                .as("Forgejo took the token but its scope shows no account")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e ->
                                assertThat(e.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_ACCOUNT));
    }

    @Test
    void anOtherRefusalOnTheAccountReadIsNoAnswerOfNoAccount() {
        forge.user(ForgejoException.refused(403, "user is blocked"));
        assertThatThrownBy(() -> reader(forge).account(ACCESS))
                .as("a 403 that names no missing scope says nothing of the account")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anAccountWithoutALoginIsNoAnswer() {
        forge.user(make(org.fuin.porelo.forge.forgejo.model.User.class, "id", 7L));
        assertThatThrownBy(() -> reader(forge).account(ACCESS))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRateLimitWaitsWhatTheClientSaysRoundedUpToAWholeSecond() {
        forge.pull(1, new FakeForgejo.Failure(FailureKind.RATE_LIMITED, Duration.ofMillis(89_001)));
        assertThatThrownBy(() -> reader(forge).pullRequest(ACCESS, PULL))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e -> {
                            assertThat(e.reason())
                                    .isEqualTo(ForgeReviewRefused.Reason.RATE_LIMITED);
                            assertThat(e.retryAfterSeconds()).isEqualTo(90);
                        });
    }

    @Test
    void aRateLimitNamingNoWaitWaitsTheClientsOwn() {
        forge.pull(1, new FakeForgejo.Failure(FailureKind.RATE_LIMITED));
        assertThatThrownBy(() -> reader(forge).pullRequest(ACCESS, PULL))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        e -> assertThat(e.retryAfterSeconds()).isEqualTo(60));
    }

    @Test
    void theConversationIsOneCompletePageWithoutThePendingReview() throws IOException {
        facts(forge)
                .reviews(
                        List.of(
                                review(10, 1, "COMMENT", false),
                                review(11, 2, "PENDING", false),
                                review(12, 2, "REQUEST_CHANGES", false)))
                .reviewComments(10, List.of(comment(101, 1, "core", "Use the constant.", 27, 0)))
                .reviewComments(
                        12,
                        List.of(
                                comment(102, 2, "reviewer", "Agreed.", 27, 0),
                                comment(103, 2, "reviewer", "And the old one.", 0, 4)));
        final ConversationPage page = reader(forge).comments(ACCESS, PULL, null);
        final JsonNode run = JSON.readTree(page.document()).path("runs").path(0);
        assertThat(run.path("results").size())
                .as("a root with its reply and an old-side root")
                .isEqualTo(3);
        assertThat(run.at("/properties/porelo~1completeness").asText())
                .as("everything was read and nothing held")
                .isEqualTo("complete");
        assertThat(page.cursor()).as("one page holds it all").isNull();
        assertThat(forge.asked())
                .as("the pending review's comments are not even asked")
                .doesNotContain("reviewComments 1 review 11");
    }

    @Test
    void aConversationOfMoreReviewsThanOneCallReadsIsPartial() throws IOException {
        final List<PullReview> reviews = new ArrayList<>();
        for (long id = 1;
                id <= (long) ForgejoReviewReader.PAGES * ForgejoReviewReader.PER_PAGE + 1;
                id++) {
            reviews.add(review(id, 2, "COMMENT", false));
            forge.reviewComments(id, List.of());
        }
        facts(forge).reviews(reviews);
        final ConversationPage page = reader(forge).comments(ACCESS, PULL, null);
        assertThat(
                        JSON.readTree(page.document())
                                .at("/runs/0/properties/porelo~1completeness")
                                .asText())
                .as("a read cut off says so")
                .isEqualTo("partial");
    }

    @Test
    void aCommentWithAZeroWidthCharacterIsHeldAndTheConversationPartial() throws IOException {
        facts(forge)
                .reviews(List.of(review(10, 1, "COMMENT", false)))
                .reviewComments(
                        10,
                        List.of(
                                comment(101, 1, "core", "Use the constant.", 27, 0),
                                comment(102, 1, "core", "Hidden​ words.", 27, 0)));
        final JsonNode run =
                JSON.readTree(reader(forge).comments(ACCESS, PULL, null).document())
                        .path("runs")
                        .path(0);
        assertThat(run.path("results").size()).as("the held comment is left out").isEqualTo(1);
        assertThat(run.at("/properties/porelo~1completeness").asText()).isEqualTo("partial");
    }

    @Test
    void theSignInIsTheBrowserGrantAtTheEndpointsTheInstancesClientNames() {
        final SignInGrant grant = reader(forge).signIn(WEB, "fixture-client-id");
        assertThat(grant)
                .isEqualTo(
                        new SignInGrant(
                                SignInGrant.Kind.BROWSER,
                                WEB + "login/oauth/authorize",
                                WEB + "login/oauth/access_token",
                                "fixture-client-id",
                                "write:repository write:issue read:user read:organization"));
        assertThat(forge.calls()).as("nothing is asked of Forgejo").isEmpty();
    }

    /** The pull request's facts: open, its reviews none, read by core. */
    private static FakeForgejo facts(final FakeForgejo forge) {
        return forge.pull(1, pull("open", false, null, null))
                .reviews(List.of())
                .user(user(1, "core"));
    }

    private static PullRequest pull(
            final String state,
            final boolean merged,
            final String mergeCommit,
            final OffsetDateTime mergedAt) {
        final Repository head =
                make(Repository.class, "fullName", "core/probe", "htmlUrl", WEB + "core/probe");
        return make(
                PullRequest.class,
                "number",
                1L,
                "state",
                state,
                "merged",
                merged,
                "mergedAt",
                mergedAt,
                "mergeCommitSha",
                mergeCommit,
                "mergeBase",
                MERGE_BASE,
                "head",
                make(
                        PRBranchInfo.class,
                        "ref",
                        "porelo/t",
                        "label",
                        "porelo/t",
                        "sha",
                        HEAD,
                        "repo",
                        head),
                "base",
                make(PRBranchInfo.class, "ref", "main", "sha", BASE));
    }

    private static PullReview review(
            final long id, final long reviewer, final String state, final boolean dismissed) {
        return make(
                PullReview.class,
                "id",
                id,
                "state",
                state,
                "dismissed",
                dismissed,
                "commitId",
                HEAD,
                "user",
                user(reviewer, reviewer == 1 ? "core" : "reviewer"));
    }

    static PullReviewComment comment(
            final long id,
            final long author,
            final String login,
            final String body,
            final int position,
            final int original) {
        return make(
                PullReviewComment.class,
                "id",
                id,
                "body",
                body,
                "path",
                "src/Main.java",
                "position",
                position,
                "originalPosition",
                original,
                "createdAt",
                OffsetDateTime.parse("2026-11-27T10:00:00Z").plusMinutes(id),
                "user",
                user(author, login));
    }

    static ForgejoReviewReader reader(final FakeForgejo forge) {
        return new ForgejoReviewReader(
                forge.clients("unused")::web,
                Duration.ofMinutes(5),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /** Porelo's submitted comment, as one new-side line on the pull request. */
    static ObjectNode submission() {
        final ObjectNode document;
        try {
            document =
                    (ObjectNode)
                            JSON.readTree(
                                    resource(
                                            "/org/fuin/porelo/build/api/review/fixtures/submitted-comment.sarif.json"));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        final ObjectNode run = (ObjectNode) document.at("/runs/0");
        ((ObjectNode) run.get("properties")).put("porelo/pullRequest", PULL);
        ((ObjectNode) run.at("/versionControlProvenance/0"))
                .put("repositoryUri", WEB + "core/probe")
                .put("revisionId", HEAD);
        final ObjectNode result = result(document);
        result.remove("fixes");
        ((ObjectNode) result.at("/locations/0/physicalLocation/region")).put("endLine", 27);
        return document;
    }

    private static ObjectNode result(final ObjectNode document) {
        return (ObjectNode) document.path("runs").path(0).path("results").path(0);
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in = ForgejoReviewReaderTest.class.getResourceAsStream(name)) {
            return new String(
                    Objects.requireNonNull(in, name).readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
