package org.fuin.porelo.build.github.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.review.PullListing;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.build.review.PullRow;
import org.fuin.porelo.build.review.PullState;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.fuin.porelo.forge.github.model.PrivateUser;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullRequestSimple;
import org.fuin.porelo.forge.github.model.PullRequestSimpleHead;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Listing, closing and forking through the pull request service, on a fake GitHub client. */
class GitHubPullRequestsTest {

    private static final String WEB = "https://host-1.example.org/";

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    private static final String UPSTREAM = WEB + "fixture-org/fixture-repo";

    private static final String SHA = "bb33e12342d6f5235c9c5acddfdb1fc6f86dedfd";

    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private GitHubPullRequests service() {
        return new GitHubPullRequests(any -> rest, Duration.ofMinutes(5), clock);
    }

    private static PullRequestSimple row(
            final int number, final String state, final String login, final boolean merged) {
        return Models.of(
                PullRequestSimple.class,
                "number",
                number,
                "state",
                state,
                "title",
                "Title " + number,
                "user",
                Models.of(SimpleUser.class, "login", login, "id", 1L),
                "head",
                Models.of(PullRequestSimpleHead.class, "sha", SHA),
                "mergedAt",
                merged ? OffsetDateTime.parse("2026-11-19T10:00:00Z") : null);
    }

    private static GitHubException failing(final FailureKind kind) {
        return GitHubException.of(kind, "failed for " + TOKEN, Duration.ofMillis(1500));
    }

    // --- list ---

    @Test
    void anOpenListAnswersEachRowWithItsWebAddressAndHeadCommit() {
        rest.listed.add(row(7, "open", "Someone", false));

        final PullListing page = service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null);

        assertThat(page.rows())
                .containsExactly(
                        new PullRow(
                                WEB + "fixture-org/fixture-repo/pull/7",
                                7,
                                "Title 7",
                                SHA,
                                PullState.OPEN,
                                new PullRequestOpening(
                                        "Someone",
                                        "1",
                                        null,
                                        null,
                                        null,
                                        Instant.parse("2026-01-01T00:00:00Z"))));
        assertThat(page.cursor()).as("no page after the last").isNull();
        assertThat(rest.calls("pulls")).hasSize(1);
        assertThat(rest.calls("pulls").get(0).arguments()).containsExactly("open", 1);
    }

    @Test
    void mergedAndClosedAreToldApartInTheForgesClosedList() {
        rest.listed.add(row(3, "closed", "a", true));
        rest.listed.add(row(2, "closed", "a", false));
        rest.listed.add(row(1, "open", "a", false));

        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.MERGED, null, null).rows())
                .extracting(PullRow::number, PullRow::state)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(3L, PullState.MERGED));
        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.CLOSED, null, null).rows())
                .extracting(PullRow::number, PullRow::state)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(2L, PullState.CLOSED));
        assertThat(rest.calls("pulls").get(0).arguments().get(0)).isEqualTo("closed");
    }

    @Test
    void anAuthorFiltersByLoginWithoutRegardToCase() {
        rest.listed.add(row(3, "open", "Fixture-Author", false));
        rest.listed.add(row(2, "open", "someone-else", false));

        assertThat(
                        service()
                                .list(WEB, TOKEN, UPSTREAM, PullState.OPEN, "fixture-author", null)
                                .rows())
                .extracting(PullRow::number)
                .containsExactly(3L);
    }

    @Test
    void aListLongerThanAPageIsCutIntoPagesByAnOpaqueCursor() {
        for (int number = 40; number >= 1; number--) {
            rest.listed.add(row(number, "open", "a", false));
        }

        final PullListing first = service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null);
        final PullListing second =
                service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, first.cursor());

        assertThat(first.rows()).hasSize(PullListing.PER_PAGE);
        assertThat(first.rows().get(0).number()).as("newest first").isEqualTo(40);
        assertThat(first.cursor()).isNotNull();
        assertThat(second.rows()).hasSize(10);
        assertThat(second.cursor()).isNull();
    }

    @Test
    void aPageTheFilterEmptiesIsReadOnToTheNext() {
        for (int number = 40; number >= 11; number--) {
            rest.listed.add(row(number, "closed", "a", false));
        }
        rest.listed.add(row(10, "closed", "a", true));

        final PullListing page = service().list(WEB, TOKEN, UPSTREAM, PullState.MERGED, null, null);

        assertThat(page.rows()).extracting(PullRow::number).containsExactly(10L);
        assertThat(rest.calls("pulls")).as("two pages of the forge for one of ours").hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "0", "-1", "1.5", "100001", "1 "})
    void aCursorThisAdapterDidNotGiveIsRefused(final String cursor) {
        assertThatThrownBy(() -> service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, cursor))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("cursor");
        assertThat(rest.calls).as("nothing asked of GitHub").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "git@host-1.example.org:fixture-org/fixture-repo.git",
                "ssh://git@host-1.example.org/fixture-org/fixture-repo.git",
                "https://host-1.example.org/fixture-org/fixture-repo.git"
            })
    void everyFormOfTheUpstreamNamesTheSameRepository(final String upstream) {
        rest.listed.add(row(1, "open", "a", false));

        assertThat(service().list(WEB, TOKEN, upstream, PullState.OPEN, null, null).rows())
                .hasSize(1);
        assertThat(rest.calls("pulls").get(0).owner()).isEqualTo("fixture-org");
        assertThat(rest.calls("pulls").get(0).repo()).isEqualTo("fixture-repo");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "git@other.example.org:fixture-org/fixture-repo.git",
                "https://other.example.org/fixture-org/fixture-repo",
                "https://host-1.example.org/fixture-org"
            })
    void anUpstreamOnAnotherHostOrNoRepositoryIsRefusedBeforeAnyRequest(final String upstream) {
        assertThatThrownBy(() -> service().list(WEB, TOKEN, upstream, PullState.OPEN, null, null))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("upstream");
        assertThat(rest.calls).isEmpty();
    }

    @Test
    void anInstanceAddressThatIsNoWebRootMakesNoClient() {
        final List<String> made = new ArrayList<>();
        final GitHubPullRequests service =
                new GitHubPullRequests(
                        root -> {
                            made.add(root);
                            return rest;
                        },
                        Duration.ofMinutes(5),
                        clock);

        assertThatThrownBy(
                        () ->
                                service.list(
                                        "https://api.github.com/",
                                        TOKEN,
                                        UPSTREAM,
                                        PullState.OPEN,
                                        null,
                                        null))
                .isInstanceOf(GitHubReview.InvalidArgument.class);
        assertThat(made).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED, CREDENTIAL_REFUSED",
        "NOT_FOUND, NO_SUCH_REPOSITORY",
        "RATE_LIMITED, RATE_LIMITED",
        "UNAVAILABLE, UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN, UNREACHABLE",
        "REFUSED, FAILED",
        "MALFORMED, FAILED"
    })
    void aListRefusalIsNamedByTheKindAloneAndNeverCarriesTheToken(
            final FailureKind kind, final PullRequestsFailure.Kind named) {
        rest.failing.put("pulls", failing(kind));

        assertThatThrownBy(() -> service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(named);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                            assertThat(failure.retryAfter())
                                    .isEqualTo(
                                            named == PullRequestsFailure.Kind.RATE_LIMITED ? 2 : 0);
                        });
    }

    // --- close ---

    private static PullRequest pull(final int number, final PullRequest.StateEnum state) {
        return Models.of(PullRequest.class, "number", number, "state", state);
    }

    @Test
    void anOpenPullRequestIsClosedOnce() {
        rest.pulls.put(11L, pull(11, PullRequest.StateEnum.OPEN));

        service().close(WEB, TOKEN, UPSTREAM + "/pull/11", null);

        assertThat(rest.calls("closePull")).hasSize(1);
        assertThat(rest.calls("closePull").get(0).arguments()).containsExactly(11L);
    }

    @Test
    void aPullRequestAlreadyClosedOrMergedIsDoneWithoutAWrite() {
        rest.pulls.put(11L, pull(11, PullRequest.StateEnum.CLOSED));

        service().close(WEB, TOKEN, UPSTREAM + "/pull/11", null);

        assertThat(rest.calls("closePull")).isEmpty();
    }

    @Test
    void aPullRequestGitHubDoesNotShowIsNamedAsMissing() {
        assertThatThrownBy(() -> service().close(WEB, TOKEN, UPSTREAM + "/pull/12", null))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST));
    }

    @ParameterizedTest
    @ValueSource(strings = {"WRITE_OUTCOME_UNKNOWN", "MALFORMED"})
    void aCloseWhoseAnswerWasLostIsNeverRepeated(final FailureKind kind) {
        rest.pulls.put(11L, pull(11, PullRequest.StateEnum.OPEN));
        rest.failing.put("closePull", failing(kind));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, UPSTREAM + "/pull/11", null))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind())
                                    .isEqualTo(PullRequestsFailure.Kind.WRITE_OUTCOME_UNKNOWN);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
        assertThat(rest.calls("closePull")).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED, CREDENTIAL_REFUSED",
        "NOT_FOUND, NO_SUCH_PULL_REQUEST",
        "RATE_LIMITED, RATE_LIMITED",
        "UNAVAILABLE, UNREACHABLE",
        "REFUSED, FAILED"
    })
    void aCloseRefusalIsNamedByTheKindAlone(
            final FailureKind kind, final PullRequestsFailure.Kind named) {
        rest.pulls.put(11L, pull(11, PullRequest.StateEnum.OPEN));
        rest.failing.put("closePull", failing(kind));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, UPSTREAM + "/pull/11", null))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(named);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aCloseRefusedBecauseTheHeadWasDecidedMeanwhileIsDone() {
        rest.pulls.put(11L, pull(11, PullRequest.StateEnum.OPEN));
        final GitHub racing =
                (GitHub)
                        Proxy.newProxyInstance(
                                GitHub.class.getClassLoader(),
                                new Class<?>[] {GitHub.class},
                                (proxy, method, args) -> {
                                    try {
                                        if (method.getName().equals("closePull")) {
                                            rest.pulls.put(
                                                    11L, pull(11, PullRequest.StateEnum.CLOSED));
                                            throw GitHubException.refused(422, "refused " + TOKEN);
                                        }
                                        if (method.getName().equals("within")) {
                                            return proxy;
                                        }
                                        return method.invoke(rest, args);
                                    } catch (InvocationTargetException ex) {
                                        throw ex.getCause();
                                    }
                                });

        new GitHubPullRequests(any -> racing, Duration.ofMinutes(5), clock)
                .close(WEB, TOKEN, UPSTREAM + "/pull/11", null);

        assertThat(rest.calls("pull")).as("read before and after the refused close").hasSize(2);
    }

    @Test
    void aCloseAddressOfAnotherHostIsRefusedBeforeAnyRequest() {
        assertThatThrownBy(
                        () ->
                                service()
                                        .close(
                                                WEB,
                                                TOKEN,
                                                "https://other.example.org/fixture-org/fixture-repo/pull/11",
                                                null))
                .isInstanceOf(GitHubReview.InvalidArgument.class);
        assertThat(rest.calls).isEmpty();
    }

    // --- fork ---

    private void account() {
        rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
    }

    private static FullRepository fork(final String fullName) {
        return forkOf(fullName, "fixture-org/fixture-repo");
    }

    private static FullRepository forkOf(final String fullName, final String parent) {
        return Models.of(
                FullRepository.class,
                "fullName",
                fullName,
                "defaultBranch",
                "main",
                "fork",
                true,
                "parent",
                Models.of(org.fuin.porelo.forge.github.model.Repository.class, "fullName", parent));
    }

    private static void failsAs(final Runnable call, final PullRequestsFailure.Kind kind) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(kind);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
    }

    private GitHubPullRequests waiting(final Instant[] now, final List<Duration> waited) {
        final Clock moving =
                new Clock() {
                    @Override
                    public ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(final ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        return now[0];
                    }
                };
        return new GitHubPullRequests(
                any -> rest,
                Duration.ofMinutes(1),
                moving,
                time -> {
                    waited.add(time);
                    now[0] = now[0].plus(time);
                });
    }

    @Test
    void aForkIsMadeIntoTheTokensAccountAndAnsweredByItsWebAddress() {
        account();
        rest.forked = fork("fixture-reviewer/fixture-repo");
        rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);

        assertThat(service().fork(WEB, TOKEN, UPSTREAM))
                .isEqualTo(new ForkedRepository(WEB + "fixture-reviewer/fixture-repo", true));
        assertThat(rest.calls("fork")).hasSize(1);
        assertThat(rest.calls("fork").get(0).owner()).isEqualTo("fixture-org");
    }

    @Test
    void aForkThatIsThereIsAnsweredWithoutForkingAgain() {
        account();
        rest.models.put(
                "fixture-reviewer/fixture-repo",
                Models.of(
                        FullRepository.class,
                        "fullName",
                        "fixture-reviewer/fixture-repo",
                        "defaultBranch",
                        "main",
                        "fork",
                        true,
                        "parent",
                        Models.of(
                                org.fuin.porelo.forge.github.model.Repository.class,
                                "fullName",
                                "Fixture-Org/fixture-repo")));
        rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);

        assertThat(service().fork(WEB, TOKEN, UPSTREAM))
                .isEqualTo(new ForkedRepository(WEB + "fixture-reviewer/fixture-repo", false));
        assertThat(rest.calls("fork")).as("no second fork").isEmpty();
    }

    @Test
    void aRenamedForkFoundAmongTheUpstreamsForksIsAnsweredWithoutForkingAgain() {
        account();
        rest.forksOf.put(
                "fixture-org/fixture-repo",
                List.of(
                        FakeGitHub.forkRow("someone/fixture-repo"),
                        FakeGitHub.forkRow("fixture-reviewer/renamed")));
        rest.models.put("fixture-reviewer/renamed", fork("fixture-reviewer/renamed"));
        rest.forked = fork("fixture-reviewer/fixture-repo-1");
        rest.refs.put("fixture-reviewer/renamed/heads/main", SHA);

        assertThat(service().fork(WEB, TOKEN, UPSTREAM))
                .as("the renamed fork is the account's fork, not made now")
                .isEqualTo(new ForkedRepository(WEB + "fixture-reviewer/renamed", false));
        assertThat(rest.calls("fork")).as("no second fork").isEmpty();
        assertThat(rest.calls("repository"))
                .as("the repository of the upstream's name is not read for it")
                .noneMatch(
                        call ->
                                call.repo().equals("fixture-repo")
                                        && call.owner().equals("fixture-reviewer"));
    }

    @Test
    void anUpstreamWithMoreForksThanOneCallReadsFailsAndForksNothing() {
        account();
        final List<org.fuin.porelo.forge.github.model.MinimalRepository> many = new ArrayList<>();
        for (int each = 0; each <= GitHubForks.PAGES * GitHubForks.PER_PAGE; each++) {
            many.add(FakeGitHub.forkRow("someone" + each + "/fixture-repo"));
        }
        rest.forksOf.put("fixture-org/fixture-repo", many);
        rest.forked = fork("fixture-reviewer/fixture-repo");

        assertThatThrownBy(() -> service().fork(WEB, TOKEN, UPSTREAM))
                .as("a fork beyond the bound is never forked again blind")
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .as("named a failure, not a missing repository")
                                        .isEqualTo(PullRequestsFailure.Kind.FAILED));
        assertThat(rest.calls("fork")).as("nothing is forked").isEmpty();
    }

    @Test
    void theCallWaitsUntilTheForksDefaultBranchReads() {
        account();
        rest.forked = fork("fixture-reviewer/fixture-repo");
        rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);
        rest.refsMissing = 2;
        final List<Duration> waited = new ArrayList<>();

        final ForkedRepository made =
                waiting(new Instant[] {NOW}, waited).fork(WEB, TOKEN, UPSTREAM);

        assertThat(made.forked()).isTrue();
        assertThat(waited).as("waited twice, then read").hasSize(2);
        assertThat(rest.calls("ref")).hasSize(3);
    }

    @Test
    void aForkWhoseContentsNeverComeFailsWithinTheCallsLength() {
        account();
        rest.forked = fork("fixture-reviewer/fixture-repo");
        rest.refsMissing = Integer.MAX_VALUE;
        final List<Duration> waited = new ArrayList<>();

        assertThatThrownBy(() -> waiting(new Instant[] {NOW}, waited).fork(WEB, TOKEN, UPSTREAM))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.FAILED));
        assertThat(waited.stream().mapToLong(Duration::toSeconds).sum())
                .as("never past the call's minute")
                .isLessThanOrEqualTo(60);
    }

    @Test
    void aRepositoryOfTheNameThatIsNoForkOfTheUpstreamFailsAndForksNothing() {
        account();
        rest.models.put(
                "fixture-reviewer/fixture-repo",
                Models.of(
                        FullRepository.class,
                        "fullName",
                        "fixture-reviewer/fixture-repo",
                        "defaultBranch",
                        "main"));

        assertThatThrownBy(() -> service().fork(WEB, TOKEN, UPSTREAM))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.FAILED));
        assertThat(rest.calls("fork")).isEmpty();
    }

    @Test
    void theAccountsOwnRepositoryIsNoOneToFork() {
        account();

        assertThatThrownBy(() -> service().fork(WEB, TOKEN, WEB + "fixture-reviewer/fixture-repo"))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.FAILED));
        assertThat(rest.calls("fork")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED, CREDENTIAL_REFUSED",
        "NOT_FOUND, NO_SUCH_REPOSITORY",
        "RATE_LIMITED, RATE_LIMITED",
        "UNAVAILABLE, UNREACHABLE",
        "WRITE_OUTCOME_UNKNOWN, WRITE_OUTCOME_UNKNOWN",
        "REFUSED, FAILED",
        "MALFORMED, WRITE_OUTCOME_UNKNOWN"
    })
    void aForkRefusalIsNamedByTheKindAloneAndNeverCarriesTheToken(
            final FailureKind kind, final PullRequestsFailure.Kind named) {
        account();
        rest.forked = fork("fixture-reviewer/fixture-repo");
        rest.failing.put("fork", failing(kind));

        assertThatThrownBy(() -> service().fork(WEB, TOKEN, UPSTREAM))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(named);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"REFUSED", "UNAVAILABLE", "NOT_FOUND"})
    void aForkBeingCopiedIsWaitedForWhateverTheRefusalOfTheEmptyRepositoryIsCalled(
            final FailureKind kind) {
        account();
        rest.forked = fork("fixture-reviewer/fixture-repo");
        rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);
        rest.failingOnce.put("ref", failing(kind));
        final List<Duration> waited = new ArrayList<>();

        assertThat(waiting(new Instant[] {NOW}, waited).fork(WEB, TOKEN, UPSTREAM).forked())
                .isTrue();
        assertThat(waited).hasSize(1);
        assertThat(rest.calls("ref")).hasSize(2);
    }

    @Test
    void aRefusalOfAnotherKindWhileWaitingEndsTheCall() {
        account();
        rest.forked = fork("fixture-reviewer/fixture-repo");
        rest.failing.put("ref", failing(FailureKind.CREDENTIAL_REFUSED));

        failsAs(
                () -> waiting(new Instant[] {NOW}, new ArrayList<>()).fork(WEB, TOKEN, UPSTREAM),
                PullRequestsFailure.Kind.CREDENTIAL_REFUSED);
    }

    @Test
    void aForkThatNamesNoDefaultBranchIsAskedForItAndWaitedFor() {
        account();
        rest.forked =
                Models.of(
                        FullRepository.class,
                        "fullName",
                        "fixture-reviewer/fixture-repo",
                        "defaultBranch",
                        "",
                        "fork",
                        true,
                        "parent",
                        Models.of(
                                org.fuin.porelo.forge.github.model.Repository.class,
                                "fullName",
                                "fixture-org/fixture-repo"));
        rest.failingOnce.put("repository", failing(FailureKind.NOT_FOUND));
        rest.repositories.put("fixture-reviewer/fixture-repo", "main");
        rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);

        assertThat(service().fork(WEB, TOKEN, UPSTREAM).forked()).isTrue();
        assertThat(rest.calls("ref").get(0).arguments()).containsExactly("heads/main");
    }

    @Test
    void aWaitThatIsInterruptedFailsAndKeepsTheInterrupt() {
        account();
        rest.forked = fork("fixture-reviewer/fixture-repo");
        rest.refsMissing = 5;
        final GitHubPullRequests interrupted =
                new GitHubPullRequests(
                        any -> rest,
                        Duration.ofMinutes(1),
                        clock,
                        time -> {
                            throw new InterruptedException();
                        });

        try {
            failsAs(() -> interrupted.fork(WEB, TOKEN, UPSTREAM), PullRequestsFailure.Kind.FAILED);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aForkOfAnotherParentIsNoAnswer() {
        account();
        rest.models.put(
                "fixture-reviewer/fixture-repo",
                forkOf("fixture-reviewer/fixture-repo", "other/x"));

        failsAs(() -> service().fork(WEB, TOKEN, UPSTREAM), PullRequestsFailure.Kind.FAILED);
        assertThat(rest.calls("fork")).isEmpty();
    }

    @Test
    void aRenamedForkTheCreateAnswersIsTheForkButWasNotMadeNow() {
        account();
        rest.forked = fork("fixture-reviewer/renamed");
        rest.refs.put("fixture-reviewer/renamed/heads/main", SHA);

        assertThat(service().fork(WEB, TOKEN, UPSTREAM))
                .isEqualTo(new ForkedRepository(WEB + "fixture-reviewer/renamed", false));
    }

    @Test
    void anAnswerOfAnotherOwnerOrParentOrNoParentIsNoFork() {
        account();
        for (final FullRepository answer :
                List.of(
                        fork("someone-else/fixture-repo"),
                        forkOf("fixture-reviewer/fixture-repo", "other/x"),
                        Models.of(
                                FullRepository.class,
                                "fullName",
                                "fixture-reviewer/fixture-repo",
                                "defaultBranch",
                                "main",
                                "fork",
                                true))) {
            rest.forked = answer;
            failsAs(
                    () ->
                            waiting(new Instant[] {NOW}, new ArrayList<>())
                                    .fork(WEB, TOKEN, UPSTREAM),
                    PullRequestsFailure.Kind.FAILED);
        }
    }

    @Test
    void anOwnerIsComparedWithoutRegardToCase() {
        account();
        rest.forked = fork("Fixture-Reviewer/fixture-repo");
        rest.refs.put("Fixture-Reviewer/fixture-repo/heads/main", SHA);

        assertThat(service().fork(WEB, TOKEN, UPSTREAM).forked()).isTrue();
    }

    @Test
    void aTokenWhoseAccountGitHubDoesNotShowIsRefusedAsCredential() {
        failsAs(
                () -> service().fork(WEB, TOKEN, UPSTREAM),
                PullRequestsFailure.Kind.CREDENTIAL_REFUSED);
    }

    @Test
    void aRowWithNoAuthorLoginFitsNoAuthorFilter() {
        rest.listed.add(
                Models.of(
                        PullRequestSimple.class,
                        "number",
                        5,
                        "state",
                        "open",
                        "head",
                        Models.of(PullRequestSimpleHead.class, "sha", SHA)));

        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, "someone", null).rows())
                .isEmpty();
        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null).rows())
                .hasSize(1);
    }

    @Test
    void aRowWithNoHeadCommitIsNoRow() {
        rest.listed.add(
                Models.of(
                        PullRequestSimple.class,
                        "number",
                        5,
                        "state",
                        "open",
                        "head",
                        Models.of(PullRequestSimpleHead.class, "sha", "")));

        assertThatThrownBy(() -> service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "bad\u202elogin"})
    void anAuthorThatIsNoLoginIsRefusedBeforeAnyRequest(final String author) {
        assertThatThrownBy(() -> service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, author, null))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("author");
        assertThat(rest.calls).isEmpty();
    }
}
