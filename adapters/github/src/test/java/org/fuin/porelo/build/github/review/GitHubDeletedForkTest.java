package org.fuin.porelo.build.github.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubThreads;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.review.ReviewPage;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.PrivateUser;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullRequestBase;
import org.fuin.porelo.forge.github.model.PullRequestSimpleHead;
import org.fuin.porelo.forge.github.model.Repository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What is answered of a pull request whose fork is gone, and whose fault a page not written is. */
class GitHubDeletedForkTest {

    private static final String WEB = "https://host-1.example.org/";

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    private static final ForgeAccess ACCESS = new ForgeAccess(WEB, TOKEN);

    private static final String BASE_REPOSITORY = WEB + "fixture-org/fixture-repo";

    private static final String PULL = BASE_REPOSITORY + "/pull/11";

    private static final String HEAD = "bb33e12342d6f5235c9c5acddfdb1fc6f86dedfd";

    private static final String BASE = "1111111111111111111111111111111111111111";

    private static final String MERGE = "3333333333333333333333333333333333333333";

    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final FakeGitHubThreads threads = new FakeGitHubThreads(rest.guard);

    private GitHubReviewReader reader(final ReviewPage.Writer pages) {
        rest.guard.token = TOKEN;
        rest.mergeBase = BASE;
        rest.reviews.add(new Page<>(List.of(), false));
        rest.comments.add(new Page<>(List.of(), false));
        rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
        threads.mergeCommit = MERGE;
        return new GitHubReviewReader(
                new GitHubReview(
                        any -> rest,
                        any -> threads,
                        Duration.ofMinutes(5),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        pages));
    }

    private void pull(final PullRequest.StateEnum state, final boolean merged) {
        final OffsetDateTime decided =
                state == PullRequest.StateEnum.OPEN
                        ? null
                        : OffsetDateTime.parse("2026-11-05T10:00:00Z");
        rest.pulls.put(
                11L,
                Models.of(
                        PullRequest.class,
                        "number",
                        11,
                        "state",
                        state,
                        "merged",
                        merged,
                        "mergedAt",
                        merged ? decided : null,
                        "closedAt",
                        decided,
                        "head",
                        Models.of(PullRequestSimpleHead.class, "ref", "feature/x", "sha", HEAD),
                        "base",
                        Models.of(
                                PullRequestBase.class,
                                "ref",
                                "main",
                                "sha",
                                BASE,
                                "repo",
                                Models.of(
                                        Repository.class,
                                        "htmlUrl",
                                        URI.create(BASE_REPOSITORY)))));
    }

    @ParameterizedTest
    @CsvSource({"true, MERGED", "false, CLOSED"})
    void aDecidedPullRequestNamesTheBaseRepository(
            final boolean merged, final ReviewFacts.State state) {
        pull(PullRequest.StateEnum.CLOSED, merged);

        final ReviewFacts facts = reader(ReviewPage::document).pullRequest(ACCESS, PULL);

        assertThat(facts.state()).as("the state").isEqualTo(state);
        assertThat(facts.repository())
                .as("the repository that still holds the head commit")
                .isEqualTo(BASE_REPOSITORY);
        assertThat(facts.head()).as("the head").isEqualTo(HEAD);
        assertThat(facts.mergeBase()).as("the merge base").isEqualTo(BASE);
        assertThat(facts.mergeCommit()).as("the merge commit").isEqualTo(merged ? MERGE : null);
        assertThat(facts.decidedAt())
                .as("when it was decided")
                .isEqualTo(Instant.parse("2026-11-05T10:00:00Z"));
        assertThat(facts.opening().sourceOwner()).as("the fork's owner, unknown now").isNull();
    }

    @Test
    void anOpenPullRequestHasNoFacts() {
        pull(PullRequest.StateEnum.OPEN, false);

        assertThatThrownBy(() -> reader(ReviewPage::document).pullRequest(ACCESS, PULL))
                .as("no branch is left to review")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fork is gone");
    }

    @Test
    void aFaultWhileWritingAPageIsNotTheCallersCursor() {
        pull(PullRequest.StateEnum.CLOSED, true);

        assertThatThrownBy(
                        () ->
                                reader(
                                                (run, results, word) -> {
                                                    throw new IllegalArgumentException(
                                                            "the adapter's own fault");
                                                })
                                        .comments(ACCESS, PULL, null))
                .as("the caller sent nothing wrong")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the adapter's own fault");
    }

    @Test
    void aCursorThisAdapterDidNotWriteIsNamedBeforeAnyCall() {
        assertThatThrownBy(() -> reader(ReviewPage::document).comments(ACCESS, PULL, "x"))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("cursor");
        assertThat(rest.calls).as("nothing is asked").isEmpty();
    }
}
