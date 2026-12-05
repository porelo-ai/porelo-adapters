package org.fuin.porelo.build.github.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.List;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.model.PullRequestReview;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.junit.jupiter.api.Test;

class PullRequestFactsTest {

    private static final String HEAD = "bb33e12342d6f5235c9c5acddfdb1fc6f86dedfd";

    private static final String OLDER = "aa33e12342d6f5235c9c5acddfdb1fc6f86dedfd";

    @Test
    void aWebRootNamesItsWebHost() {
        assertThat(PullRequestFacts.webHost(URI.create("https://github.com/")))
                .isEqualTo("github.com");
        assertThat(PullRequestFacts.webHost(URI.create("https://git.example.org:8443/")))
                .as("an Enterprise Server keeps its port")
                .isEqualTo("git.example.org:8443");
    }

    @Test
    void aWebRootOfAnotherFormIsRefused() {
        for (final String web :
                List.of(
                        "http://github.com/",
                        "https://user@github.com/",
                        "https://github.com/x",
                        "https://github.com/?x=1",
                        "https://git.example.org/api/v3")) {
            assertThatThrownBy(() -> PullRequestFacts.webHost(URI.create(web)))
                    .as(web)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void aPullRequestsUrlIsReadOnTheForgeTheWebRootNames() {
        final PullRequestFacts.Address address =
                PullRequestFacts.address(
                        URI.create("https://github.com/"),
                        "https://github.com/example-org/example-repo/pull/17");

        assertThat(address)
                .isEqualTo(new PullRequestFacts.Address("example-org", "example-repo", 17));
    }

    @Test
    void anUpstreamEndingInDotGitNamesTheSameRepository() {
        final URI web = URI.create("https://github.com/");

        assertThat(
                        PullRequestFacts.repository(
                                web, "https://github.com/example-org/example-repo.git"))
                .as("git and GitHub's web address treat both forms as one repository")
                .isEqualTo(
                        PullRequestFacts.repository(
                                web, "https://github.com/example-org/example-repo"))
                .isEqualTo(new PullRequestFacts.Address("example-org", "example-repo", 0));
        for (final String upstream :
                List.of(
                        "https://github.com/example-org/example-repo/",
                        "https://github.com/example-org/example-repo.git/")) {
            assertThat(PullRequestFacts.repository(web, upstream))
                    .as(upstream + " is read as the build reader reads it")
                    .isEqualTo(new PullRequestFacts.Address("example-org", "example-repo", 0));
        }
        assertThat(
                        PullRequestFacts.repository(
                                web, "https://github.com/example-org/example.git.git"))
                .as("only one trailing .git is dropped")
                .isEqualTo(new PullRequestFacts.Address("example-org", "example.git", 0));
    }

    @Test
    void anUpstreamWhoseNameIsEmptyOrADotSegmentOnceDotGitIsDroppedIsRefused() {
        for (final String url :
                List.of(
                        "https://github.com/example-org/.git",
                        "https://github.com/example-org/..git",
                        "https://github.com/example-org/...git")) {
            assertThatThrownBy(
                            () ->
                                    PullRequestFacts.repository(
                                            URI.create("https://github.com/"), url))
                    .as(url + " would name another path once the client builds its request")
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void aPullRequestOnAnotherHostIsRefused() {
        for (final String url :
                List.of(
                        "https://evil.example/example-org/example-repo/pull/17",
                        "https://github.com/example-org/example-repo/pull/17?x=1",
                        "https://github.com/example-org/example-repo/issues/17",
                        "https://github.com/example-org/../pull/17",
                        "https://github.com/example-org/example-repo/pull/0",
                        "https://github.com/example-org/example-repo/pull/1234567890")) {
            assertThatThrownBy(
                            () -> PullRequestFacts.address(URI.create("https://github.com/"), url))
                    .as(url)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void theHeadIsApprovedWhenEveryReviewersLastVerdictOnItIsApproval() {
        assertThat(
                        PullRequestFacts.approved(
                                List.of(
                                        review(1, "CHANGES_REQUESTED", HEAD),
                                        review(1, "APPROVED", HEAD),
                                        review(2, "APPROVED", HEAD),
                                        review(2, "COMMENTED", HEAD)),
                                HEAD))
                .as("a later approval replaces a request for changes; a comment changes nothing")
                .isTrue();
    }

    @Test
    void aRequestForChangesOrNoVerdictOnTheHeadIsNotApproved() {
        assertThat(
                        PullRequestFacts.approved(
                                List.of(
                                        review(1, "APPROVED", HEAD),
                                        review(2, "CHANGES_REQUESTED", HEAD)),
                                HEAD))
                .isFalse();
        assertThat(PullRequestFacts.approved(List.of(review(1, "APPROVED", OLDER)), HEAD))
                .as("an approval of an older commit")
                .isFalse();
        assertThat(PullRequestFacts.approved(List.of(review(1, "COMMENTED", HEAD)), HEAD))
                .as("comments alone")
                .isFalse();
        assertThat(
                        PullRequestFacts.approved(
                                List.of(review(1, "APPROVED", HEAD), review(1, "DISMISSED", HEAD)),
                                HEAD))
                .as("a dismissed approval")
                .isFalse();
    }

    private static PullRequestReview review(long user, String state, String commit) {
        return Models.of(
                PullRequestReview.class,
                "id",
                user * 10,
                "user",
                Models.of(SimpleUser.class, "id", user, "login", "reviewer-" + user),
                "state",
                state,
                "commitId",
                commit);
    }
}
