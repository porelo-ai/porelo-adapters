package org.fuin.porelo.build.github.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.review.ProfileCheck;
import org.fuin.porelo.build.api.review.SarifReading;
import org.fuin.porelo.build.api.review.SarifRefused;
import org.fuin.porelo.build.review.Caused;
import org.fuin.porelo.build.review.ReviewPage;
import org.fuin.porelo.build.review.Submission;
import org.fuin.porelo.forge.github.GitHubException;
import org.jspecify.annotations.Nullable;

/**
 * Answers Porelo's review contract for GitHub: holds what Porelo sends to profile 2 before any
 * call, holds its own pages to it before answering, resolves a thread when asked, and names each
 * failure by the contract's errors.
 */
public final class GitHubReviewReader implements ReviewReader {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final GitHubReview review;

    /**
     * Constructor.
     *
     * @param review The calls to GitHub.
     */
    public GitHubReviewReader(GitHubReview review) {
        this.review = review;
    }

    @Override
    public ReviewFacts pullRequest(ForgeAccess access, String url) {
        final PullRequestFacts.Facts facts =
                answering(() -> review.pullRequest(api(access), access.token(), url));
        final ReviewFacts.State state =
                switch (facts.state()) {
                    case "merged" -> ReviewFacts.State.MERGED;
                    case "closed" -> ReviewFacts.State.CLOSED;
                    default -> ReviewFacts.State.OPEN;
                };
        if (state == ReviewFacts.State.MERGED && facts.mergeCommit() == null) {
            throw new IllegalStateException(
                    "a merged pull request's facts were read without its merge commit");
        }
        final PullRequestFacts.Account account = facts.account();
        return new ReviewFacts(
                facts.repository(),
                facts.head(),
                facts.base(),
                facts.mergeBase(),
                state,
                facts.approved(),
                facts.mergeCommit(),
                facts.mergedHead(),
                facts.decidedAt(),
                account == null ? null : new ReviewFacts.Account(account.id(), account.login()),
                facts.opening(),
                facts.number());
    }

    @Override
    public ReviewAccount account(ForgeAccess access) {
        final PullRequestFacts.Account account =
                answering(() -> review.account(api(access), access.token()));
        return new ReviewAccount(account.id(), account.login());
    }

    @Override
    public SignInGrant signIn(String api, @Nullable String clientId) {
        return review.signIn(api, clientId);
    }

    /**
     * Finds the open pull request from a branch, of a fork when one is named.
     *
     * @param access The instance and the token.
     * @param upstream The repository the pull request goes into.
     * @param branch The branch's name.
     * @param from The owner of the fork the branch lies in, or {@code null} for the repository's
     *     own branch.
     * @return The pull request's URL and number, or {@code null} when none is open.
     */
    @Override
    public @Nullable FoundPullRequest pullRequestOf(
            ForgeAccess access, String upstream, String branch, @Nullable String from) {
        return answering(
                () -> review.pullRequestOf(api(access), access.token(), upstream, branch, from));
    }

    /**
     * Opens the pull request of a branch, of a fork's when one is named, with a description.
     *
     * @param access The instance and the token.
     * @param upstream The repository the pull request goes into.
     * @param branch The branch to open from.
     * @param title The title, or {@code null} for the subject of the branch's newest commit.
     * @param from The owner of the fork the branch lies in, or {@code null} for the repository's
     *     own branch.
     * @param body The description, or {@code null} for none.
     * @return The pull request's URL and whether this call opened it.
     */
    @Override
    public org.fuin.porelo.build.api.PullRequest open(
            ForgeAccess access,
            String upstream,
            String branch,
            @Nullable String title,
            @Nullable String from,
            @Nullable String body) {
        final GitHubReview.Opened opened =
                answering(
                        () ->
                                review.open(
                                        api(access),
                                        access.token(),
                                        upstream,
                                        branch,
                                        title,
                                        from,
                                        body));
        return new org.fuin.porelo.build.api.PullRequest(
                opened.url(), opened.number(), opened.opened());
    }

    @Override
    public ConversationPage comments(ForgeAccess access, String url, @Nullable String cursor) {
        final ReviewPage.Page page =
                answering(() -> review.comments(api(access), access.token(), url, cursor));
        final byte[] document = page.text().getBytes(StandardCharsets.UTF_8);
        try {
            ProfileCheck.check(ProfileCheck.Channel.ADAPTER, SarifReading.read(document));
        } catch (SarifRefused ex) {
            // A page this adapter wrote that profile 2 refuses is its own fault, never sent on.
            throw new IllegalStateException(
                    "the adapter wrote a page profile 2 refuses: " + ex.rule() + " at " + ex.path(),
                    ex);
        }
        return new ConversationPage(document, page.cursor());
    }

    @Override
    public String post(ForgeAccess access, String url, String document, boolean opens) {
        final byte[] bytes = document.getBytes(StandardCharsets.UTF_8);
        Submission.requireOpens(bytes, opens);
        try {
            ProfileCheck.check(ProfileCheck.Channel.TASK, SarifReading.read(bytes));
        } catch (SarifRefused ex) {
            throw ForgeReviewRefused.notInProfile(
                    ex.path().isEmpty() ? ex.rule().text() : ex.path());
        }
        final JsonNode submission;
        try {
            submission = JSON.readTree(bytes);
        } catch (IOException ex) {
            throw new IllegalStateException("a submission SARIF read is no JSON", ex);
        }
        return answering(() -> review.post(api(access), access.token(), url, submission));
    }

    @Override
    public void resolve(ForgeAccess access, String url, String thread) {
        answering(
                () -> {
                    review.resolve(api(access), access.token(), url, thread);
                    return thread;
                });
    }

    /** The instance the call names; anything but its web address is refused before a client. */
    private static String api(ForgeAccess access) {
        return access.api();
    }

    private static <T> T answering(Supplier<T> call) {
        try {
            return call.get();
        } catch (ReviewFailure ex) {
            throw refused(ex);
        } catch (GitHubException ex) {
            // Answered, but with nothing the contract names; its words go to the log alone.
            throw new IllegalStateException(ReviewFailure.unanswered(ex), ex);
        }
    }

    private static ForgeReviewRefused refused(ReviewFailure failure) {
        final ForgeReviewRefused refused = named(failure);
        // A document outside the profile is the adapter's own refusal: no forge failed.
        return failure.kind() == ReviewFailure.Kind.NOT_IN_PROFILE
                ? refused
                : Caused.byForge(refused, failure);
    }

    private static ForgeReviewRefused named(ReviewFailure failure) {
        return switch (failure.kind()) {
            case RATE_LIMITED -> ForgeReviewRefused.rateLimited(failure.retryAfter());
            case NOT_IN_PROFILE -> ForgeReviewRefused.notInProfile(failure.field());
            case CREDENTIAL_REFUSED ->
                    new ForgeReviewRefused(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
            case NO_ACCOUNT -> new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_ACCOUNT);
            case NO_SUCH_PULL_REQUEST ->
                    new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
            case NO_SUCH_THREAD -> new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_THREAD);
            case UNREACHABLE -> new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
            case WRITE_OUTCOME_UNKNOWN ->
                    new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        };
    }
}
