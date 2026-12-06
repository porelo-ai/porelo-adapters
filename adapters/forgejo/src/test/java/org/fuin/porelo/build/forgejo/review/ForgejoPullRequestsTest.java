package org.fuin.porelo.build.forgejo.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.forgejo.FakeForgejo.make;
import static org.fuin.porelo.build.forgejo.FakeForgejo.repository;
import static org.fuin.porelo.build.forgejo.FakeForgejo.user;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.forgejo.FakeForgejo;
import org.fuin.porelo.build.review.PullListing;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.build.review.PullRow;
import org.fuin.porelo.build.review.PullState;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.PRBranchInfo;
import org.fuin.porelo.forge.forgejo.model.PullRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Listing, closing and forking through the pull request service, on a fake Forgejo client. */
class ForgejoPullRequestsTest {

    private static final String TOKEN = ForgejoReviewReaderTest.TOKEN;

    private static final String WEB = ForgejoReviewReaderTest.WEB;

    private static final String UPSTREAM = WEB + "core/probe";

    private static final String SHA = "891f1996c1d5fe4f16ee42fd560386699550d60c";

    private final FakeForgejo forge = new FakeForgejo(WEB).token(TOKEN);

    private ForgejoPullRequests service() {
        return new ForgejoPullRequests(
                forge.clients("unused")::web,
                Duration.ofMinutes(5),
                Clock.fixed(ForgejoReviewReaderTest.NOW, ZoneOffset.UTC));
    }

    private static PullRequest row(
            final long number, final String state, final String login, final boolean merged) {
        return make(
                PullRequest.class,
                "number",
                number,
                "state",
                state,
                "title",
                "Title " + number,
                "user",
                user(1, login),
                "head",
                make(
                        PRBranchInfo.class,
                        "sha",
                        SHA,
                        "ref",
                        "refs/pull/" + number + "/head",
                        "label",
                        "branch"),
                "merged",
                merged,
                "mergedAt",
                merged ? OffsetDateTime.parse("2026-11-19T10:00:00Z") : null);
    }

    private static FakeForgejo.Failure failing(final FailureKind kind) {
        return new FakeForgejo.Failure(kind, Duration.ofMillis(1500));
    }

    // --- list ---

    @Test
    void anOpenListAnswersEachRowWithItsWebAddressAndHeadCommit() {
        forge.pulls(List.of(row(7, "open", "Someone", false)));

        final PullListing page = service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null);

        assertThat(page.rows())
                .containsExactly(
                        new PullRow(
                                WEB + "core/probe/pulls/7",
                                7,
                                "Title 7",
                                SHA,
                                PullState.OPEN,
                                new PullRequestOpening(
                                        "Someone", "1", "branch", null, null, null)));
        assertThat(page.cursor()).isNull();
        assertThat(forge.asked())
                .as("the list asks for newest created first by name, not by the instance's default")
                .containsExactly("pulls open sort newest page 1");
    }

    @Test
    void mergedAndClosedAreToldApartInTheForgesClosedList() {
        forge.pulls(
                List.of(
                        row(3, "closed", "a", true),
                        row(2, "closed", "a", false),
                        row(1, "open", "a", false)));

        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.MERGED, null, null).rows())
                .extracting(PullRow::number, PullRow::state)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(3L, PullState.MERGED));
        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.CLOSED, null, null).rows())
                .extracting(PullRow::number, PullRow::state)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(2L, PullState.CLOSED));
        assertThat(forge.asked())
                .allMatch(asked -> asked.equals("pulls closed sort newest page 1"));
    }

    @Test
    void anAuthorFiltersByLoginWithoutRegardToCase() {
        forge.pulls(
                List.of(row(3, "open", "Fixture-Author", false), row(2, "open", "other", false)));

        assertThat(
                        service()
                                .list(WEB, TOKEN, UPSTREAM, PullState.OPEN, "fixture-author", null)
                                .rows())
                .extracting(PullRow::number)
                .containsExactly(3L);
    }

    @Test
    void aListLongerThanAPageIsCutIntoPagesByAnOpaqueCursor() {
        final List<PullRequest> all = new ArrayList<>();
        for (long number = 40; number >= 1; number--) {
            all.add(row(number, "open", "a", false));
        }
        forge.pulls(all);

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
        final List<PullRequest> all = new ArrayList<>();
        for (long number = 40; number >= 11; number--) {
            all.add(row(number, "closed", "a", false));
        }
        all.add(row(10, "closed", "a", true));
        forge.pulls(all);

        final PullListing page = service().list(WEB, TOKEN, UPSTREAM, PullState.MERGED, null, null);

        assertThat(page.rows()).extracting(PullRow::number).containsExactly(10L);
        assertThat(forge.asked())
                .containsExactly(
                        "pulls closed sort newest page 1", "pulls closed sort newest page 2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "0", "-1", "1.5", "100001", "1 "})
    void aCursorThisAdapterDidNotGiveIsRefused(final String cursor) {
        assertThatThrownBy(() -> service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, cursor))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class)
                .hasMessageStartingWith("cursor");
        assertThat(forge.asked()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "git@forge.example.org:core/probe.git",
                "ssh://git@forge.example.org/core/probe.git",
                "https://forge.example.org/core/probe.git"
            })
    void everyFormOfTheUpstreamNamesTheSameRepository(final String upstream) {
        final FakeForgejo own = new FakeForgejo("https://forge.example.org/").token(TOKEN);
        own.pulls(List.of(row(1, "open", "a", false)));

        assertThat(
                        new ForgejoPullRequests(
                                        own.clients("unused")::web,
                                        Duration.ofMinutes(5),
                                        Clock.fixed(ForgejoReviewReaderTest.NOW, ZoneOffset.UTC))
                                .list(
                                        "https://forge.example.org/",
                                        TOKEN,
                                        upstream,
                                        PullState.OPEN,
                                        null,
                                        null)
                                .rows())
                .hasSize(1);
        assertThat(own.calls().get(0).owner()).isEqualTo("core");
        assertThat(own.calls().get(0).repo()).isEqualTo("probe");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "git@other.example.org:core/probe.git",
                "https://other.example.org/core/probe",
                "https://host-1.example.org/core"
            })
    void anUpstreamOnAnotherHostOrNoRepositoryIsRefusedBeforeAnyRequest(final String upstream) {
        assertThatThrownBy(() -> service().list(WEB, TOKEN, upstream, PullState.OPEN, null, null))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class)
                .hasMessageStartingWith("upstream");
        assertThat(forge.asked()).isEmpty();
    }

    @Test
    void anInstanceAddressThatIsNoWebRootMakesNoClient() {
        final List<String> made = new ArrayList<>();
        final ForgejoPullRequests service =
                new ForgejoPullRequests(
                        root -> {
                            made.add(root);
                            return forge;
                        },
                        Duration.ofMinutes(5),
                        Clock.fixed(ForgejoReviewReaderTest.NOW, ZoneOffset.UTC));

        assertThatThrownBy(
                        () ->
                                service.list(
                                        WEB + "api/v1/",
                                        TOKEN,
                                        UPSTREAM,
                                        PullState.OPEN,
                                        null,
                                        null))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class);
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
        forge.pulls(failing(kind));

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

    private static PullRequest pull(final long number, final String state, final boolean merged) {
        return make(PullRequest.class, "number", number, "state", state, "merged", merged);
    }

    @Test
    void anOpenPullRequestIsClosedOnce() {
        forge.pull(11, pull(11, "open", false)).closed(pull(11, "closed", false));

        service().close(WEB, TOKEN, UPSTREAM + "/pulls/11", null);

        assertThat(forge.asked()).containsExactly("pull 11", "closePull 11");
    }

    @ParameterizedTest
    @CsvSource({"closed, false", "closed, true"})
    void aPullRequestAlreadyClosedOrMergedIsDoneWithoutAWrite(
            final String state, final boolean merged) {
        forge.pull(11, pull(11, state, merged));

        service().close(WEB, TOKEN, UPSTREAM + "/pulls/11", null);

        assertThat(forge.asked()).containsExactly("pull 11");
    }

    @Test
    void aPullRequestForgejoDoesNotShowIsNamedAsMissing() {
        forge.pull(12, failing(FailureKind.NOT_FOUND));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, UPSTREAM + "/pulls/12", null))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST));
    }

    @ParameterizedTest
    @ValueSource(strings = {"WRITE_OUTCOME_UNKNOWN", "MALFORMED"})
    void aCloseWhoseAnswerWasLostIsNeverRepeated(final FailureKind kind) {
        forge.pull(11, pull(11, "open", false)).closed(failing(kind));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, UPSTREAM + "/pulls/11", null))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind())
                                    .isEqualTo(PullRequestsFailure.Kind.WRITE_OUTCOME_UNKNOWN);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
        assertThat(forge.asked()).containsExactly("pull 11", "closePull 11");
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
        forge.pull(11, pull(11, "open", false)).closed(failing(kind));

        assertThatThrownBy(() -> service().close(WEB, TOKEN, UPSTREAM + "/pulls/11", null))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(named);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aCloseAddressOfAnotherHostIsRefusedBeforeAnyRequest() {
        assertThatThrownBy(
                        () ->
                                service()
                                        .close(
                                                WEB,
                                                TOKEN,
                                                "https://other.example.org/core/probe/pulls/11",
                                                null))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class);
        assertThat(forge.asked()).isEmpty();
    }

    // --- fork ---

    private static org.fuin.porelo.forge.forgejo.model.Repository forkOf(
            final String fullName, final String parent) {
        return make(
                org.fuin.porelo.forge.forgejo.model.Repository.class,
                "fullName",
                fullName,
                "fork",
                true,
                "parent",
                repository(parent, "main"));
    }

    private void failsAs(final Runnable call, final PullRequestsFailure.Kind kind) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(kind);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aForkIsMadeIntoTheTokensAccountAndAnsweredByItsWebAddress() {
        forge.user(user(3, "fixture-reviewer"))
                .repository("fixture-reviewer/probe", failing(FailureKind.NOT_FOUND))
                .forked(forkOf("fixture-reviewer/probe", "core/probe"));

        assertThat(service().fork(WEB, TOKEN, UPSTREAM))
                .isEqualTo(new ForkedRepository(WEB + "fixture-reviewer/probe", true));
        assertThat(forge.asked())
                .as("the upstream's forks are read for a renamed one before the name is")
                .containsExactly("user", "forks page 1", "repository", "fork null/null");
    }

    @Test
    void aForkThatIsThereIsAnsweredWithoutForkingAgain() {
        forge.user(user(3, "fixture-reviewer"))
                .repository(
                        "fixture-reviewer/probe",
                        make(
                                org.fuin.porelo.forge.forgejo.model.Repository.class,
                                "fullName",
                                "fixture-reviewer/probe",
                                "fork",
                                true,
                                "parent",
                                repository("Core/probe", "main")));

        assertThat(service().fork(WEB, TOKEN, UPSTREAM))
                .isEqualTo(new ForkedRepository(WEB + "fixture-reviewer/probe", false));
        assertThat(forge.asked()).doesNotContain("fork null/null");
    }

    @Test
    void aRenamedForkFoundAmongTheUpstreamsForksIsAnsweredWithoutForkingAgain() {
        forge.user(user(3, "fixture-reviewer"))
                .forks(
                        List.of(
                                FakeForgejo.forkOf("someone/probe", "core/probe"),
                                FakeForgejo.forkOf("fixture-reviewer/renamed", "Core/probe")))
                .forked(repository("fixture-reviewer/probe-1", "main"));

        assertThat(service().fork(WEB, TOKEN, UPSTREAM))
                .as("the renamed fork is the account's fork, not made now")
                .isEqualTo(new ForkedRepository(WEB + "fixture-reviewer/renamed", false));
        assertThat(forge.asked())
                .as("neither forked again nor read under the upstream's name")
                .noneMatch(asked -> asked.startsWith("fork ") || asked.startsWith("repository"));
    }

    @Test
    void anUpstreamWithMoreForksThanOneCallReadsFailsAndForksNothing() {
        final List<org.fuin.porelo.forge.forgejo.model.Repository> many = new ArrayList<>();
        for (int each = 0; each <= ForgejoForks.PAGES * ForgejoForks.PER_PAGE; each++) {
            many.add(FakeForgejo.forkOf("someone" + each + "/probe", "core/probe"));
        }
        forge.user(user(3, "fixture-reviewer"))
                .forks(many)
                .forked(repository("fixture-reviewer/probe", "main"));

        assertThatThrownBy(() -> service().fork(WEB, TOKEN, UPSTREAM))
                .as("a fork beyond the bound is never forked again blind")
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .as("named a failure, not a missing repository")
                                        .isEqualTo(PullRequestsFailure.Kind.FAILED));
        assertThat(forge.asked())
                .as("nothing is forked")
                .noneMatch(asked -> asked.startsWith("fork "));
    }

    @Test
    void aRepositoryOfTheNameThatIsNoForkOfTheUpstreamFailsAndForksNothing() {
        forge.user(user(3, "fixture-reviewer"))
                .repository("fixture-reviewer/probe", repository("fixture-reviewer/probe", "main"));

        assertThatThrownBy(() -> service().fork(WEB, TOKEN, UPSTREAM))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.FAILED));
        assertThat(forge.asked()).doesNotContain("fork null/null");
    }

    @Test
    void theAccountsOwnRepositoryIsNoOneToFork() {
        forge.user(user(3, "core"));

        assertThatThrownBy(() -> service().fork(WEB, TOKEN, UPSTREAM))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure ->
                                assertThat(failure.kind())
                                        .isEqualTo(PullRequestsFailure.Kind.FAILED));
        assertThat(forge.asked()).containsExactly("user");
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
        forge.user(user(3, "fixture-reviewer"))
                .repository("fixture-reviewer/probe", failing(FailureKind.NOT_FOUND))
                .forked(failing(kind));

        assertThatThrownBy(() -> service().fork(WEB, TOKEN, UPSTREAM))
                .isInstanceOfSatisfying(
                        PullRequestsFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(named);
                            assertThat(failure.getMessage()).doesNotContain(TOKEN);
                        });
    }

    @Test
    void aForkOfAnotherParentIsNoAnswer() {
        forge.user(user(3, "fixture-reviewer"))
                .repository("fixture-reviewer/probe", forkOf("fixture-reviewer/probe", "other/x"));

        failsAs(() -> service().fork(WEB, TOKEN, UPSTREAM), PullRequestsFailure.Kind.FAILED);
        assertThat(forge.asked()).doesNotContain("fork null/null");
    }

    @Test
    void aRenamedForkTheCreateAnswersIsTheForkButWasNotMadeNow() {
        forge.user(user(3, "fixture-reviewer"))
                .repository("fixture-reviewer/probe", failing(FailureKind.NOT_FOUND))
                .forked(forkOf("fixture-reviewer/renamed", "core/probe"));

        assertThat(service().fork(WEB, TOKEN, UPSTREAM))
                .isEqualTo(new ForkedRepository(WEB + "fixture-reviewer/renamed", false));
    }

    @Test
    void anAnswerOfAnotherOwnerOrParentOrNoParentIsNoFork() {
        for (final org.fuin.porelo.forge.forgejo.model.Repository answer :
                List.of(
                        forkOf("someone-else/probe", "core/probe"),
                        forkOf("fixture-reviewer/probe", "other/x"),
                        make(
                                org.fuin.porelo.forge.forgejo.model.Repository.class,
                                "fullName",
                                "fixture-reviewer/probe",
                                "fork",
                                true))) {
            final FakeForgejo own =
                    new FakeForgejo(WEB)
                            .token(TOKEN)
                            .user(user(3, "fixture-reviewer"))
                            .repository("fixture-reviewer/probe", failing(FailureKind.NOT_FOUND))
                            .forked(answer);
            failsAs(
                    () ->
                            new ForgejoPullRequests(
                                            own.clients("unused")::web,
                                            Duration.ofMinutes(5),
                                            Clock.fixed(
                                                    ForgejoReviewReaderTest.NOW, ZoneOffset.UTC))
                                    .fork(WEB, TOKEN, UPSTREAM),
                    PullRequestsFailure.Kind.FAILED);
        }
    }

    @Test
    void anOwnerIsComparedWithoutRegardToCase() {
        forge.user(user(3, "fixture-reviewer"))
                .repository("fixture-reviewer/probe", failing(FailureKind.NOT_FOUND))
                .forked(forkOf("Fixture-Reviewer/probe", "core/probe"));

        assertThat(service().fork(WEB, TOKEN, UPSTREAM).forked()).isTrue();
    }

    @Test
    void aTokenWhoseAccountForgejoDoesNotShowIsRefusedAsCredential() {
        forge.user(failing(FailureKind.NOT_FOUND));

        failsAs(
                () -> service().fork(WEB, TOKEN, UPSTREAM),
                PullRequestsFailure.Kind.CREDENTIAL_REFUSED);
    }

    @Test
    void aCloseRefusedBecauseTheHeadWasDecidedMeanwhileIsDone() {
        forge.pull(11, pull(11, "open", false));
        final Forgejo racing =
                (Forgejo)
                        Proxy.newProxyInstance(
                                Forgejo.class.getClassLoader(),
                                new Class<?>[] {Forgejo.class},
                                (proxy, method, args) -> {
                                    try {
                                        if (method.getName().equals("closePull")) {
                                            forge.pull(11, pull(11, "closed", false));
                                            throw ForgejoException.refused(422, "refused " + TOKEN);
                                        }
                                        if (method.getName().equals("within")) {
                                            return proxy;
                                        }
                                        return method.invoke(forge, args);
                                    } catch (InvocationTargetException ex) {
                                        throw ex.getCause();
                                    }
                                });

        new ForgejoPullRequests(
                        any -> racing,
                        Duration.ofMinutes(5),
                        Clock.fixed(ForgejoReviewReaderTest.NOW, ZoneOffset.UTC))
                .close(WEB, TOKEN, UPSTREAM + "/pulls/11", null);

        assertThat(forge.asked()).containsExactly("pull 11", "pull 11");
    }

    @Test
    void aListTheFilterEmptiesReadsFivePagesAndHandsOutTheCursorAfterThem() {
        forge.pulls(List.of(row(1, "open", "a", false))).pullsEndless();

        final PullListing first =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(10),
                        () -> service().list(WEB, TOKEN, UPSTREAM, PullState.MERGED, null, null));
        final PullListing second =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(10),
                        () ->
                                service()
                                        .list(
                                                WEB,
                                                TOKEN,
                                                UPSTREAM,
                                                PullState.MERGED,
                                                null,
                                                first.cursor()));

        assertThat(first.rows()).isEmpty();
        assertThat(first.cursor()).isEqualTo("6");
        assertThat(second.cursor()).isEqualTo("11");
        assertThat(forge.asked()).hasSize(10).first().isEqualTo("pulls closed sort newest page 1");
        assertThat(forge.asked()).last().isEqualTo("pulls closed sort newest page 10");
    }

    @Test
    void aRowWithNoAuthorLoginFitsNoAuthorFilter() {
        forge.pulls(
                List.of(
                        make(
                                PullRequest.class,
                                "number",
                                5L,
                                "state",
                                "open",
                                "head",
                                make(PRBranchInfo.class, "sha", SHA))));

        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, "someone", null).rows())
                .isEmpty();
        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null).rows())
                .hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"empty", "absent", "noBranch"})
    void aRowWithNoHeadCommitIsNoRow(final String kind) {
        forge.pulls(
                List.of(
                        make(
                                PullRequest.class,
                                "number",
                                5L,
                                "state",
                                "open",
                                "head",
                                "noBranch".equals(kind)
                                        ? null
                                        : make(
                                                PRBranchInfo.class,
                                                "sha",
                                                "empty".equals(kind) ? "" : null))));

        assertThatThrownBy(() -> service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "bad\u202elogin"})
    void anAuthorThatIsNoLoginIsRefusedBeforeAnyRequest(final String author) {
        assertThatThrownBy(() -> service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, author, null))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class)
                .hasMessageStartingWith("author");
        assertThat(forge.asked()).isEmpty();
    }
}
