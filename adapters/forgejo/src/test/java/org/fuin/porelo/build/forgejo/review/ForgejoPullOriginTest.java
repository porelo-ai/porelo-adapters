package org.fuin.porelo.build.forgejo.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.forgejo.FakeForgejo.branch;
import static org.fuin.porelo.build.forgejo.FakeForgejo.make;
import static org.fuin.porelo.build.forgejo.FakeForgejo.numbered;
import static org.fuin.porelo.build.forgejo.FakeForgejo.repository;
import static org.fuin.porelo.build.forgejo.FakeForgejo.user;
import static org.fuin.porelo.build.forgejo.review.ForgejoReviewReaderTest.reader;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.forgejo.FakeForgejo;
import org.fuin.porelo.build.review.PullListing;
import org.fuin.porelo.build.review.PullState;
import org.fuin.porelo.forge.forgejo.model.PRBranchInfo;
import org.fuin.porelo.forge.forgejo.model.PullRequest;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.fuin.porelo.forge.forgejo.model.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Where a pull request comes from, and opening one from a fork, on a fake Forgejo client. */
class ForgejoPullOriginTest {

    private static final String TOKEN = ForgejoReviewReaderTest.TOKEN;

    private static final String WEB = ForgejoReviewReaderTest.WEB;

    private static final ForgeAccess ACCESS = ForgejoReviewReaderTest.ACCESS;

    private static final String UPSTREAM = WEB + "core/probe";

    private static final String SHA = "891f1996c1d5fe4f16ee42fd560386699550d60c";

    private final FakeForgejo forge =
            new FakeForgejo(WEB).token(TOKEN).repository(repository("core/probe", "trunk"));

    private static Repository repositoryOf(final String owner) {
        return make(
                Repository.class,
                "fullName",
                owner + "/probe",
                "htmlUrl",
                WEB + owner + "/probe",
                "owner",
                user(2, owner));
    }

    /** An open pull request of a branch of a repository of an owner, into a base. */
    private static PullRequest pull(
            final long number, final String branch, final String owner, final String base) {
        return make(
                PullRequest.class,
                "number",
                number,
                "state",
                "open",
                "head",
                make(PRBranchInfo.class, "ref", branch, "sha", SHA, "repo", repositoryOf(owner)),
                "base",
                make(PRBranchInfo.class, "ref", base));
    }

    private ForgejoPullRequests service() {
        return new ForgejoPullRequests(
                forge.clients("unused")::web,
                Duration.ofMinutes(5),
                Clock.fixed(ForgejoReviewReaderTest.NOW, ZoneOffset.UTC));
    }

    @Test
    void aListedRowCarriesWhoOpenedItFromWhichBranchOfWhoseRepositoryIntoWhatAndWhen() {
        forge.pulls(
                List.of(
                        make(
                                PullRequest.class,
                                "number",
                                7L,
                                "state",
                                "open",
                                "title",
                                "T",
                                "user",
                                user(1, "opener"),
                                "createdAt",
                                OffsetDateTime.parse("2026-12-05T19:50:00+01:00"),
                                "head",
                                make(
                                        PRBranchInfo.class,
                                        "ref",
                                        "refs/pull/7/head",
                                        "label",
                                        "feature/x",
                                        "sha",
                                        SHA,
                                        "repo",
                                        repositoryOf("forker")),
                                "base",
                                make(PRBranchInfo.class, "ref", "trunk"))));

        final PullListing page = service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null);

        assertThat(page.rows())
                .singleElement()
                .extracting(row -> row.opening())
                .as("the opening time in UTC to the second")
                .isEqualTo(
                        new PullRequestOpening(
                                "opener",
                                "1",
                                "feature/x",
                                "forker",
                                "trunk",
                                Instant.parse("2026-12-05T18:50:00Z")));
    }

    @Test
    void theBranchOfARowWhoseForkIsGoneIsTheLabelAsForgejoKeepsItThere() {
        forge.pulls(
                List.of(
                        make(
                                PullRequest.class,
                                "number",
                                7L,
                                "state",
                                "open",
                                "user",
                                user(1, "opener"),
                                "head",
                                make(
                                        PRBranchInfo.class,
                                        "ref",
                                        "refs/pull/7/head",
                                        "label",
                                        "feature/x",
                                        "sha",
                                        SHA))));

        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null).rows())
                .singleElement()
                .extracting(row -> row.opening())
                .satisfies(
                        opening -> {
                            assertThat(opening.branch()).isEqualTo("feature/x");
                            assertThat(opening.sourceOwner()).isNull();
                        });
    }

    @Test
    void aGhostAuthorWithAnIdBelowOneIsNeitherNamedNorNumbered() {
        forge.pulls(
                List.of(
                        make(
                                PullRequest.class,
                                "number",
                                7L,
                                "state",
                                "open",
                                "user",
                                make(User.class, "id", -1L, "login", "Ghost"),
                                "head",
                                make(PRBranchInfo.class, "sha", SHA))));

        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null).rows())
                .singleElement()
                .extracting(row -> row.opening())
                .satisfies(
                        opening -> {
                            assertThat(opening.author()).isNull();
                            assertThat(opening.authorId()).isNull();
                        });
    }

    @Test
    void aListedRowWhoseForgeSaidNothingOfItCarriesNone() {
        forge.pulls(
                List.of(
                        make(
                                PullRequest.class,
                                "number",
                                7L,
                                "state",
                                "open",
                                "head",
                                make(PRBranchInfo.class, "sha", SHA))));

        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null).rows())
                .singleElement()
                .extracting(row -> row.opening())
                .as("nothing is made up")
                .isEqualTo(PullRequestOpening.UNKNOWN);
    }

    @Test
    void aPullRequestsFactsAreReadWithItsOrigin() {
        final PullRequest read =
                make(
                        PullRequest.class,
                        "number",
                        1L,
                        "state",
                        "open",
                        "merged",
                        false,
                        "user",
                        user(1, "opener"),
                        "createdAt",
                        OffsetDateTime.parse("2026-12-05T18:50:00Z"),
                        "mergeBase",
                        "2222222222222222222222222222222222222222",
                        "head",
                        make(
                                PRBranchInfo.class,
                                "ref",
                                "refs/pull/1/head",
                                "label",
                                "feature/x",
                                "sha",
                                ForgejoReviewReaderTest.HEAD,
                                "repo",
                                repositoryOf("forker")),
                        "base",
                        make(
                                PRBranchInfo.class,
                                "ref",
                                "trunk",
                                "sha",
                                "1111111111111111111111111111111111111111"));
        forge.pull(1, read).reviews(List.of()).user(user(1, "core"));

        final var read1 = reader(forge).pullRequest(ACCESS, UPSTREAM + "/pulls/1");

        assertThat(read1.opening())
                .isEqualTo(
                        new PullRequestOpening(
                                "opener",
                                "1",
                                "feature/x",
                                "forker",
                                "trunk",
                                Instant.parse("2026-12-05T18:50:00Z")));
        assertThat(read1.head()).isEqualTo(ForgejoReviewReaderTest.HEAD);
    }

    @Test
    void aBranchOfAForkIsOpenedWithItsOwnerAndTheBodyWithItsMentionEscaped() {
        forge.pulls(List.of(pull(3, "feature/x", "core", "trunk")))
                .forks(List.of(fork("forker", "probe")))
                .branch("feature/x", branch(SHA, "Fix the login"))
                .created(numbered(4L));

        final var opened =
                reader(forge)
                        .open(ACCESS, UPSTREAM, "feature/x", null, "forker", "Thanks @someone");

        assertThat(opened.opened())
                .as("the repository's own branch of that name is not it")
                .isTrue();
        assertThat(forge.asked())
                .last()
                .isEqualTo("createPull forker:feature/x into trunk titled Fix the login");
        assertThat(forge.calls())
                .filteredOn(call -> call.what().equals("branch"))
                .singleElement()
                .satisfies(
                        call ->
                                assertThat(call.owner())
                                        .as("read in the fork")
                                        .isEqualTo("forker"));
    }

    @Test
    void aForkUnderAnotherNameIsFoundAmongTheUpstreamsForksWhenNoTitleIsGiven() {
        forge.pulls(List.of())
                .forks(List.of(fork("someone", "probe"), fork("forker", "probe-renamed")))
                .branch("feature/x", branch(SHA, "Fix the login"))
                .created(numbered(4L));

        reader(forge).open(ACCESS, UPSTREAM, "feature/x", null, "forker", null);

        assertThat(forge.calls())
                .filteredOn(call -> call.what().equals("branch"))
                .singleElement()
                .satisfies(
                        call ->
                                assertThat(call.owner() + "/" + call.repo())
                                        .as("the subject is read in the fork under its new name")
                                        .isEqualTo("forker/probe-renamed"));
        assertThat(forge.asked())
                .as("the fork is opened from its owner's branch, whatever the fork is named")
                .last()
                .isEqualTo("createPull forker:feature/x into trunk titled Fix the login");
    }

    @Test
    void anAccountWithNoForkAmongTheUpstreamsForksIsRefused() {
        forge.pulls(List.of())
                .forks(
                        List.of(
                                fork("someone", "probe"),
                                repository("forker/probe", "trunk"),
                                make(Repository.class, "fullName", "forker/probe2", "fork", true)))
                .repository("forker/probe", repositoryOf("forker"))
                .branch("feature/x", branch(SHA, "Fix the login"))
                .created(numbered(4L));

        assertThatThrownBy(
                        () ->
                                reader(forge)
                                        .open(ACCESS, UPSTREAM, "feature/x", null, "forker", null))
                .isInstanceOf(ForgeReviewRefused.class);
        assertThat(forge.calls())
                .as("a repository that merely bears the upstream's name is neither read nor opened")
                .noneMatch(call -> call.owner().equals("forker"));
        assertThat(forge.asked())
                .as("nothing is opened")
                .noneMatch(asked -> asked.startsWith("createPull"));
    }

    @Test
    void aForkOfAnotherParentIsRefused() {
        forge.pulls(List.of())
                .forks(List.of(FakeForgejo.forkOf("forker/probe", "someone/probe")))
                .branch("feature/x", branch(SHA, "Fix the login"))
                .created(numbered(4L));

        assertThatThrownBy(
                        () ->
                                reader(forge)
                                        .open(ACCESS, UPSTREAM, "feature/x", null, "forker", null))
                .as("a fork of a sibling fork is no fork of the upstream")
                .isInstanceOf(ForgeReviewRefused.class);
    }

    @Test
    void aForkOnTheLastRowOfTheLastPageReadIsFound() {
        final List<Repository> many = new ArrayList<>();
        for (int each = 1;
                each < ForgejoReviewReader.FORK_PAGES * ForgejoReviewReader.PER_PAGE;
                each++) {
            many.add(fork("someone" + each, "probe"));
        }
        many.add(fork("forker", "probe"));
        forge.pulls(List.of())
                .forks(many)
                .branch("feature/x", branch(SHA, "Fix the login"))
                .created(numbered(4L));

        reader(forge).open(ACCESS, UPSTREAM, "feature/x", null, "forker", null);

        assertThat(forge.asked())
                .as("every page of the bound is read, the last one whole")
                .filteredOn(asked -> asked.startsWith("forks"))
                .hasSize(ForgejoReviewReader.FORK_PAGES);
        assertThat(forge.asked())
                .as("the fork on the bound's last row is opened from")
                .last()
                .isEqualTo("createPull forker:feature/x into trunk titled Fix the login");
    }

    @Test
    void anUpstreamWithMoreForksThanOneCallReadsIsRefused() {
        final List<Repository> many = new ArrayList<>();
        for (int each = 0;
                each < ForgejoReviewReader.FORK_PAGES * ForgejoReviewReader.PER_PAGE + 1;
                each++) {
            many.add(fork("someone" + each, "probe"));
        }
        many.add(fork("forker", "probe"));
        forge.pulls(List.of()).forks(many).created(numbered(4L));

        assertThatThrownBy(
                        () ->
                                reader(forge)
                                        .open(ACCESS, UPSTREAM, "feature/x", null, "forker", null))
                .as("a fork beyond the bound is never guessed at")
                .isInstanceOf(ForgeReviewRefused.class);
        assertThat(forge.asked())
                .as("the bound is the pages read")
                .filteredOn(asked -> asked.startsWith("forks"))
                .hasSize(ForgejoReviewReader.FORK_PAGES);
    }

    /** A repository of an owner that is a fork of the upstream. */
    private static Repository fork(final String owner, final String name) {
        return make(
                Repository.class,
                "fullName",
                owner + "/" + name,
                "htmlUrl",
                WEB + owner + "/" + name,
                "owner",
                user(2, owner),
                "fork",
                true,
                "parent",
                repository("core/probe", "trunk"));
    }

    @Test
    void theBodyReachesForgejoWithItsMentionAsACodeSpan() {
        forge.pulls(List.of()).created(numbered(4L));

        reader(forge).open(ACCESS, UPSTREAM, "t", "Title", null, "Thanks @someone");

        assertThat(forge.createdOptions())
                .singleElement()
                .extracting(option -> option.body())
                .isEqualTo("Thanks `@someone`");
    }

    @Test
    void theOpenPullRequestOfAForkIsFoundAndNotOpenedTwice() {
        forge.pulls(
                List.of(
                        pull(3, "feature/x", "another", "trunk"),
                        pull(5, "feature/x", "core", "trunk"),
                        pull(6, "feature/x", "Forker", "trunk")));

        final var opened =
                reader(forge).open(ACCESS, UPSTREAM, "feature/x", "Title", "forker", null);

        assertThat(opened.url()).isEqualTo(WEB + "core/probe/pulls/6");
        assertThat(opened.opened()).isFalse();
        assertThat(forge.asked()).noneMatch(asked -> asked.startsWith("createPull"));
    }

    @Test
    void theOpenPullRequestIsFoundByItsOwnerAndBranchNeverByTheBranchAlone() {
        forge.pulls(
                List.of(
                        pull(3, "feature/x", "another", "trunk"),
                        pull(6, "feature/x", "forker", "trunk"),
                        pull(7, "other", "forker", "trunk")));

        assertThat(reader(forge).pullRequestOf(ACCESS, UPSTREAM, "feature/x", "forker"))
                .isEqualTo(WEB + "core/probe/pulls/6");
        assertThat(reader(forge).pullRequestOf(ACCESS, UPSTREAM, "feature/x", "nobody")).isNull();
        assertThat(reader(forge).pullRequestOf(ACCESS, UPSTREAM, "feature/x", null))
                .as("no pull request of the repository's own branch of that name")
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a b", "a:b", "../x", "a/b", ".hidden", "a?b"})
    void aForkOwnerThatIsNoLoginIsRefusedBeforeAnyCall(final String from) {
        assertThatThrownBy(() -> reader(forge).open(ACCESS, UPSTREAM, "t", "T", from, null))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class)
                .hasMessageStartingWith("from");
        assertThatThrownBy(() -> reader(forge).pullRequestOf(ACCESS, UPSTREAM, "t", from))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class)
                .hasMessageStartingWith("from");
        assertThat(forge.calls()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a‮b", "<b>bold</b>", "<https://example.org/>", "&amp; x"})
    void aBodyThatBreaksThePostedDocumentsTextRulesIsRefusedBeforeAnyCall(final String body) {
        assertThatThrownBy(() -> reader(forge).open(ACCESS, UPSTREAM, "t", "T", null, body))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class)
                .hasMessageStartingWith("body");
        assertThat(forge.calls()).isEmpty();
    }
}
