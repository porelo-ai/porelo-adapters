package org.fuin.porelo.build.github.review;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.review.ForkCheck;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.fuin.porelo.forge.github.model.ReposCreateForkRequest;
import org.jspecify.annotations.Nullable;

/**
 * Forks a repository into the account a token stands for, or finds the fork already there, and
 * waits, within the call's length, until the fork's default branch reads: GitHub documents that a
 * fork's contents may not be there when it answers.
 */
final class GitHubFork {

    private static final Duration POLL = Duration.ofSeconds(2);

    private final Clock clock;

    private final GitHubPullRequests.Pause pause;

    /**
     * Constructor.
     *
     * @param clock What time it is, for what a call has left.
     * @param pause How the call waits for the fork's contents.
     */
    GitHubFork(Clock clock, GitHubPullRequests.Pause pause) {
        this.clock = clock;
        this.pause = pause;
    }

    /**
     * Forks, or finds the fork, and waits for its contents.
     *
     * @param call The clients of the call.
     * @param token The token lent for this call.
     * @param source The repository to fork.
     * @return The fork's https address and whether this call made it.
     * @throws GitHubException When GitHub fails a request; the caller names it.
     * @throws PullRequestsFailure When the fork cannot be made or its contents do not come.
     */
    ForkedRepository fork(GitHubCalls.Call call, String token, PullRequestFacts.Address source) {
        final GitHub client = call.rest();
        final String host = PullRequestFacts.webHost(call.web());
        final String login = login(client, token);
        if (login.equalsIgnoreCase(source.owner())) {
            throw new PullRequestsFailure(
                    PullRequestsFailure.Kind.FAILED, "the repository is the account's own");
        }
        final String upstream = source.owner() + "/" + source.repo();
        final FullRepository there = existing(client, token, login, source, upstream);
        // Found first, under any name: GitHub, asked again under another name, was recorded making
        // a second fork into an organization. What it answers is held to the same rule.
        final FullRepository fork = there != null ? there : made(client, token, source);
        final String full = fork.fullName();
        if (!isForkOf(fork, login, upstream) || full == null) {
            throw new PullRequestsFailure(
                    PullRequestsFailure.Kind.FAILED,
                    "GitHub answered the fork with a repository that is not the account's fork");
        }
        final int slash = full.indexOf('/');
        final String owner = full.substring(0, slash);
        final String name = full.substring(slash + 1);
        await(client, token, owner, name, fork.defaultBranch(), call.end());
        // A fork made now carries the upstream's name; another name is an older, renamed fork.
        return new ForkedRepository(
                "https://" + host + "/" + owner + "/" + name,
                there == null && ForkCheck.sameName(full, source.repo()));
    }

    /** The login of the account the token stands for; an account GitHub does not show is none. */
    static String login(GitHub client, String token) {
        try {
            return new PullRequestFacts(client).account(token).login();
        } catch (GitHubException ex) {
            if (ex.kind() == FailureKind.NOT_FOUND) {
                throw new PullRequestsFailure(
                        PullRequestsFailure.Kind.CREDENTIAL_REFUSED,
                        "GitHub shows no account for the token",
                        ex);
            }
            throw ex;
        }
    }

    /** Whether the repository is the fork of the upstream the account {@code login} holds. */
    static boolean isForkOf(FullRepository repository, String login, String upstream) {
        final var parent = repository.parent();
        return ForkCheck.isForkOf(
                repository.fullName(),
                repository.fork(),
                parent == null ? null : parent.fullName(),
                login,
                upstream);
    }

    /** Asks GitHub to fork; an answer lost on this write leaves its outcome unknown. */
    private static FullRepository made(
            GitHub client, String token, PullRequestFacts.Address source) {
        try {
            return client.fork(
                    token,
                    source.owner(),
                    source.repo(),
                    new ReposCreateForkRequest(null, null, null));
        } catch (GitHubException ex) {
            throw PullRequestsFailure.of(
                    "GitHub",
                    ex.kind().name(),
                    ex.delay(),
                    true,
                    PullRequestsFailure.Kind.NO_SUCH_REPOSITORY,
                    ex);
        }
    }

    /**
     * The account's fork of the upstream under whatever name it bears now, found among the
     * upstream's forks; else none, once no repository of the upstream's name stands in the way of a
     * new fork.
     */
    private static @Nullable FullRepository existing(
            GitHub client,
            String token,
            String login,
            PullRequestFacts.Address source,
            String upstream) {
        final String name;
        try {
            name = GitHubForks.nameOf(client, token, source.owner(), source.repo(), login);
        } catch (GitHubForks.TooMany ex) {
            throw new PullRequestsFailure(
                    PullRequestsFailure.Kind.FAILED, GitHubForks.TooMany.MESSAGE);
        }
        final FullRepository found;
        try {
            found = client.repository(token, login, name == null ? source.repo() : name);
        } catch (GitHubException ex) {
            if (ex.kind() == FailureKind.NOT_FOUND) {
                if (name == null) {
                    return null;
                }
                // Not the upstream missing: the fork GitHub listed went before it was read.
                throw new PullRequestsFailure(
                        PullRequestsFailure.Kind.FAILED,
                        "the account's fork went while it was read",
                        ex);
            }
            throw ex;
        }
        if (!isForkOf(found, login, upstream)) {
            throw new PullRequestsFailure(
                    PullRequestsFailure.Kind.FAILED,
                    "the account holds a repository of that name that is no fork of it");
        }
        return found;
    }

    /** Waits until the fork's default branch reads, or the call's length has passed. */
    private void await(
            GitHub client,
            String token,
            String owner,
            String name,
            @Nullable String branch,
            Instant end) {
        String named = branch;
        GitHubException last = null;
        while (true) {
            try {
                if (named == null || named.isEmpty()) {
                    named = client.repository(token, owner, name).defaultBranch();
                }
                if (named != null && !named.isEmpty()) {
                    client.ref(token, owner, name, "heads/" + named);
                    return;
                }
            } catch (GitHubException ex) {
                // GitHub documents a 409 while a new fork is copied, and may not answer for a
                // moment.
                if (ex.kind() != FailureKind.NOT_FOUND
                        && ex.kind() != FailureKind.REFUSED
                        && ex.kind() != FailureKind.UNAVAILABLE) {
                    throw ex;
                }
                last = ex;
            }
            if (!clock.instant().plus(POLL).isBefore(end)) {
                throw new PullRequestsFailure(
                        PullRequestsFailure.Kind.FAILED,
                        "the fork's contents were not there within the call's length",
                        last);
            }
            try {
                pause.sleep(POLL);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new PullRequestsFailure(
                        PullRequestsFailure.Kind.FAILED, "the wait for the fork was cut short");
            }
        }
    }
}
