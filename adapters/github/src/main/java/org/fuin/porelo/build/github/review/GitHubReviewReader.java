package org.fuin.porelo.build.github.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.review.ProfileCheck;
import org.fuin.porelo.build.api.review.SarifReading;
import org.fuin.porelo.build.api.review.SarifRefused;
import org.fuin.porelo.build.review.ReviewPage;
import org.fuin.porelo.build.review.Submission;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.RateLimit;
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

    /**
     * Constructor.
     *
     * @param http Gives the client each call sends with.
     */
    public GitHubReviewReader(Supplier<java.net.http.HttpClient> http) {
        this(new GitHubReview(http));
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
                account == null ? null : new ReviewFacts.Account(account.id(), account.login()));
    }

    @Override
    public ReviewAccount account(ForgeAccess access) {
        final PullRequestFacts.Account account =
                answering(() -> review.account(api(access), access.token()));
        return new ReviewAccount(account.id(), account.login());
    }

    @Override
    public SignInGrant signIn(String api, @Nullable String clientId) {
        return GitHubSignIn.grant(api, clientId);
    }

    @Override
    public @Nullable String pullRequestOf(ForgeAccess access, String upstream, String branch) {
        return answering(() -> review.pullRequestOf(api(access), access.token(), upstream, branch));
    }

    @Override
    public org.fuin.porelo.build.api.PullRequest open(
            ForgeAccess access, String upstream, String branch, @Nullable String title) {
        final GitHubReview.Opened opened =
                answering(() -> review.open(api(access), access.token(), upstream, branch, title));
        return new org.fuin.porelo.build.api.PullRequest(opened.url(), opened.opened());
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

    /** The REST base of the instance the call names; anything else is refused before a request. */
    private static String api(ForgeAccess access) {
        return GitHubInstance.restBase(access.api());
    }

    private static <T> T answering(Supplier<T> call) {
        try {
            return call.get();
        } catch (ReviewFailure ex) {
            throw refused(ex);
        } catch (GitHubException ex) {
            // Answered, but with nothing the contract names: a 422, a 5xx on a read, a 403 that
            // refuses no token.
            throw new IllegalStateException(
                    "GitHub answered " + ex.status() + ": " + ex.getMessage(), ex);
        }
    }

    private static ForgeReviewRefused refused(ReviewFailure failure) {
        return switch (failure.kind()) {
            case RATE_LIMITED -> ForgeReviewRefused.rateLimited(retryAfter(failure));
            case NOT_IN_PROFILE -> ForgeReviewRefused.notInProfile(failure.field());
            case CREDENTIAL_REFUSED ->
                    new ForgeReviewRefused(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
            case NO_SUCH_PULL_REQUEST ->
                    new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
            case NO_SUCH_THREAD -> new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_THREAD);
            case UNREACHABLE -> new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
            case WRITE_OUTCOME_UNKNOWN ->
                    new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        };
    }

    /** What GitHub said to wait, rounded up to seconds; 0 when it said nothing. */
    private static long retryAfter(ReviewFailure failure) {
        if (!(failure.getCause() instanceof GitHubException github)) {
            return 0;
        }
        final RateLimit limit = github.rateLimit();
        if (limit == null) {
            return 0;
        }
        final Duration retry = limit.retryAfter();
        final Instant reset = limit.reset();
        final Duration wait =
                retry != null
                        ? retry
                        : reset != null ? Duration.between(Instant.now(), reset) : Duration.ZERO;
        return Math.max(0, (wait.toMillis() + 999) / 1000);
    }
}
