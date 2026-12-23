package org.fuin.porelo.build.github.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.github.FakeGitHub.forkRow;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.review.PullListing;
import org.fuin.porelo.build.review.PullState;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.fuin.porelo.forge.github.model.MinimalRepository;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullRequestBase;
import org.fuin.porelo.forge.github.model.PullRequestSimple;
import org.fuin.porelo.forge.github.model.PullRequestSimpleBase;
import org.fuin.porelo.forge.github.model.PullRequestSimpleHead;
import org.fuin.porelo.forge.github.model.Repository;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Where a pull request comes from, and opening one from a fork, on a fake GitHub client. */
class GitHubPullOriginTest {

    private static final String WEB = "https://host-1.example.org/";

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    private static final String UPSTREAM = WEB + "fixture-org/fixture-repo";

    private static final ForgeAccess ACCESS = new ForgeAccess(WEB, TOKEN);

    private static final String SHA = "bb33e12342d6f5235c9c5acddfdb1fc6f86dedfd";

    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private GitHubPullRequests service() {
        return new GitHubPullRequests(any -> rest, Duration.ofMinutes(5), clock);
    }

    private GitHubReviewReader reader() {
        rest.guard.token = TOKEN;
        return new GitHubReviewReader(
                new GitHubReview(any -> rest, any -> null, Duration.ofMinutes(5), clock));
    }

    private static Repository repository(final String owner) {
        return Models.of(
                Repository.class,
                "htmlUrl",
                URI.create("https://host-1.example.org/" + owner + "/fixture-repo"),
                "owner",
                Models.of(SimpleUser.class, "login", owner, "id", 2L));
    }

    private static PullRequestSimple listed(final boolean complete) {
        return Models.of(
                PullRequestSimple.class,
                "number",
                7,
                "state",
                "open",
                "title",
                "T",
                "user",
                complete ? Models.of(SimpleUser.class, "login", "opener", "id", 1L) : null,
                "head",
                Models.of(
                        PullRequestSimpleHead.class,
                        "sha",
                        SHA,
                        "ref",
                        complete ? "feature/x" : "",
                        "repo",
                        complete ? repository("forker") : null),
                "base",
                Models.of(PullRequestSimpleBase.class, "ref", complete ? "main" : ""),
                "createdAt",
                complete
                        ? OffsetDateTime.parse("2026-12-05T19:50:00+01:00")
                        : OffsetDateTime.parse("2026-12-05T18:50:00Z"));
    }

    @Test
    void aListedRowCarriesWhoOpenedItFromWhichBranchOfWhoseRepositoryIntoWhatAndWhen() {
        rest.listed.add(listed(true));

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
                                "main",
                                Instant.parse("2026-12-05T18:50:00Z")));
    }

    @Test
    void aListedRowWhoseForgeSaidNothingOfItCarriesNone() {
        rest.listed.add(listed(false));

        assertThat(service().list(WEB, TOKEN, UPSTREAM, PullState.OPEN, null, null).rows())
                .singleElement()
                .extracting(row -> row.opening())
                .as("a deleted fork has no owner to name; nothing is made up")
                .isEqualTo(
                        new PullRequestOpening(
                                null,
                                null,
                                null,
                                null,
                                null,
                                Instant.parse("2026-12-05T18:50:00Z")));
    }

    @Test
    void aPullRequestsFactsCarryItsOrigin() {
        rest.pulls.put(
                11L,
                Models.of(
                        PullRequest.class,
                        "number",
                        11,
                        "state",
                        PullRequest.StateEnum.OPEN,
                        "merged",
                        false,
                        "user",
                        Models.of(SimpleUser.class, "login", "opener", "id", 1L),
                        "createdAt",
                        OffsetDateTime.parse("2026-12-05T18:50:00Z"),
                        "head",
                        Models.of(
                                PullRequestSimpleHead.class,
                                "ref",
                                "feature/x",
                                "sha",
                                SHA,
                                "repo",
                                repository("forker")),
                        "base",
                        Models.of(PullRequestBase.class, "ref", "main", "sha", SHA)));
        rest.mergeBase = SHA;
        rest.reviews.add(new org.fuin.porelo.forge.github.Page<>(List.of(), false));
        rest.guard.token = TOKEN;

        final PullRequestFacts.Facts facts =
                new PullRequestFacts(rest)
                        .read(
                                TOKEN,
                                new PullRequestFacts.Address("fixture-org", "fixture-repo", 11));

        assertThat(facts.opening())
                .isEqualTo(
                        new PullRequestOpening(
                                "opener",
                                "1",
                                "feature/x",
                                "forker",
                                "main",
                                Instant.parse("2026-12-05T18:50:00Z")));
    }

    @Test
    void aBranchOfAForkIsOpenedWithItsOwnerAndTheBodyWithItsMentionEscaped() {
        opening();

        final var opened =
                reader().open(ACCESS, UPSTREAM, "feature/x", "Title", "forker", "Thanks @someone");

        assertThat(opened.opened()).isTrue();
        assertThat(rest.createdRequest)
                .satisfies(
                        sent -> {
                            assertThat(sent.head()).isEqualTo("forker:feature/x");
                            assertThat(sent.base()).isEqualTo("main");
                            assertThat(sent.body())
                                    .as("a mention notifies no one")
                                    .isEqualTo("Thanks `@someone`");
                        });
        assertThat(rest.calls("pullsOfHead").get(0).arguments().get(0))
                .as("the fork's pull request is looked for by the fork's head")
                .isEqualTo("forker:feature/x");
    }

    @Test
    void aBranchOfTheRepositoryItselfIsOpenedWithoutAnOwnerAndWithoutABody() {
        opening();

        reader().open(ACCESS, UPSTREAM, "feature/x", "Title", null, null);

        assertThat(rest.createdRequest)
                .satisfies(
                        sent -> {
                            assertThat(sent.head()).isEqualTo("feature/x");
                            assertThat(sent.body()).isNull();
                        });
    }

    @Test
    void aTitleOfAForksBranchIsTheSubjectOfTheNewestCommitReadInTheFork() {
        opening();
        rest.forksOf.put("fixture-org/fixture-repo", List.of(forkRow("forker/fixture-repo")));

        reader().open(ACCESS, UPSTREAM, "feature/x", null, "forker", null);

        assertThat(rest.calls("compare").get(0).owner())
                .as("the branch lies in the fork")
                .isEqualTo("forker");
    }

    @Test
    void aForkUnderAnotherNameIsFoundAmongTheUpstreamsForksWhenNoTitleIsGiven() {
        opening();
        rest.forksOf.put(
                "fixture-org/fixture-repo",
                List.of(forkRow("someone/fixture-repo"), forkRow("forker/renamed")));

        reader().open(ACCESS, UPSTREAM, "feature/x", null, "forker", null);

        assertThat(rest.calls("compare").get(0))
                .as("the subject is read in the fork under its new name")
                .satisfies(
                        call -> {
                            assertThat(call.owner()).as("the fork's owner").isEqualTo("forker");
                            assertThat(call.repo()).as("the fork's new name").isEqualTo("renamed");
                        });
        assertThat(rest.createdRequest.head())
                .as("the fork is opened from its owner's branch, whatever the fork is named")
                .isEqualTo("forker:feature/x");
    }

    @Test
    void anAccountWithNoForkAmongTheUpstreamsForksIsRefused() {
        opening();
        rest.forksOf.put(
                "fixture-org/fixture-repo",
                List.of(
                        forkRow("someone/fixture-repo"),
                        Models.of(
                                MinimalRepository.class,
                                "fullName",
                                "forker/fixture-repo",
                                "fork",
                                false)));
        rest.models.put(
                "forker/fixture-repo",
                Models.of(
                        FullRepository.class,
                        "fullName",
                        "forker/fixture-repo",
                        "defaultBranch",
                        "main",
                        "fork",
                        false));

        assertThatThrownBy(() -> reader().open(ACCESS, UPSTREAM, "feature/x", null, "forker", null))
                .isInstanceOf(ForgeReviewRefused.class);
        assertThat(rest.calls("compare"))
                .as("a repository that merely bears the upstream's name is not read")
                .isEmpty();
        assertThat(rest.calls("createPull")).as("nothing is opened").isEmpty();
    }

    @Test
    void aForkOnTheLastRowOfTheLastPageReadIsFound() {
        opening();
        final List<MinimalRepository> many = new ArrayList<>();
        for (int each = 1; each < GitHubForks.PAGES * GitHubForks.PER_PAGE; each++) {
            many.add(forkRow("someone" + each + "/fixture-repo"));
        }
        many.add(forkRow("forker/fixture-repo"));
        rest.forksOf.put("fixture-org/fixture-repo", many);

        reader().open(ACCESS, UPSTREAM, "feature/x", null, "forker", null);

        assertThat(rest.calls("forks"))
                .as("every page of the bound is read, the last one whole")
                .hasSize(GitHubForks.PAGES);
        assertThat(rest.calls("compare").get(0).owner())
                .as("the fork on the bound's last row is read")
                .isEqualTo("forker");
    }

    @Test
    void anUpstreamWithMoreForksThanOneCallReadsIsRefused() {
        opening();
        final List<MinimalRepository> many = new ArrayList<>();
        for (int each = 0; each < GitHubForks.PAGES * GitHubForks.PER_PAGE; each++) {
            many.add(forkRow("someone" + each + "/fixture-repo"));
        }
        many.add(forkRow("forker/fixture-repo"));
        rest.forksOf.put("fixture-org/fixture-repo", many);

        assertThatThrownBy(() -> reader().open(ACCESS, UPSTREAM, "feature/x", null, "forker", null))
                .as("a fork beyond the bound is never guessed at")
                .isInstanceOf(ForgeReviewRefused.class);
        assertThat(rest.calls("forks"))
                .as("the bound is the pages read")
                .hasSize(GitHubForks.PAGES);
    }

    @Test
    void theOpenPullRequestOfAForksBranchIsFoundAndAnotherOwnersIsNot() {
        rest.openFrom.put(
                "forker:feature/x",
                List.of(Models.of(PullRequestSimple.class, "number", 9, "state", "open")));

        assertThat(reader().pullRequestOf(ACCESS, UPSTREAM, "feature/x", "forker"))
                .isEqualTo(new FoundPullRequest(WEB + "fixture-org/fixture-repo/pull/9", 9L));
        assertThat(reader().pullRequestOf(ACCESS, UPSTREAM, "feature/x", "another")).isNull();
        assertThat(reader().pullRequestOf(ACCESS, UPSTREAM, "feature/x", null))
                .as("the repository's own branch of that name is none")
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a b", "a:b", "../x", "a/b", "..", "a?b", "a\nb"})
    void aForkOwnerThatIsNoLoginIsRefusedBeforeAnyCall(final String from) {
        assertThatThrownBy(() -> reader().open(ACCESS, UPSTREAM, "feature/x", "T", from, null))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("from");
        assertThatThrownBy(() -> reader().pullRequestOf(ACCESS, UPSTREAM, "feature/x", from))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("from");
        assertThat(rest.calls).as("nothing is asked").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a\u202Eb",
                "<b>bold</b>",
                "see <https://example.org/>",
                "&amp; reference",
                "```suggestion\nx\n```"
            })
    void aBodyThatBreaksThePostedDocumentsTextRulesIsRefusedBeforeAnyCall(final String body) {
        assertThatThrownBy(() -> reader().open(ACCESS, UPSTREAM, "feature/x", "T", null, body))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("body");
        assertThat(rest.calls).as("nothing is asked").isEmpty();
    }

    @Test
    void aBlankBodyIsNoBody() {
        opening();

        reader().open(ACCESS, UPSTREAM, "feature/x", "T", null, "  \n");

        assertThat(rest.createdRequest.body()).isNull();
    }

    private void opening() {
        rest.repositories.put("fixture-org/fixture-repo", "main");
        rest.baseMessage = "Fix the login\n\nWith a body.";
    }
}
