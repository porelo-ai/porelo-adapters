package org.fuin.porelo.build.github.directory;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.api.TokenReach.Need;
import org.fuin.porelo.build.api.TokenReach.State;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.build.http.directory.UnknownReach;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.jspecify.annotations.Nullable;

/**
 * How far a GitHub token reaches in an organization, changing nothing. A move reads who owns the
 * organization (members), makes a repository and adds a host's read key (administration), pushes
 * and fetches (contents) and changes a workflow file (workflows). Each is asked by a read the move
 * makes itself, or the nearest one to it. A classic token's scopes, when GitHub names them, tell a
 * lacking scope; a fine-grained token's permissions are named nowhere, so a refused read is missing
 * and a granted one leaves a write unknown. Only a refusal for want of the permission is missing: a
 * rate limit, a server fault or anything else says nothing.
 */
final class GitHubReach {

    private GitHubReach() {}

    /**
     * Asks how far the token reaches.
     *
     * @param client The GitHub client of the instance.
     * @param token The token lent for the call.
     * @param org The organization.
     * @param repo A repository of it the token should reach.
     * @return One reach per need, in the order members, administration, contents, workflows.
     */
    static List<TokenReach> of(GitHub client, String token, String org, String repo) {
        try {
            client.user(token);
        } catch (GitHubException ex) {
            // A 401 says the token itself is refused; a rate limit, single sign-on or a fault
            // says nothing of how far it reaches.
            if (ex.kind() == FailureKind.CREDENTIAL_REFUSED
                    && ex.status() == 401
                    && !ex.singleSignOnRequired()) {
                throw new DirectoryFailure(
                        Kind.CREDENTIAL_REFUSED, "GitHub refused the lent token");
            }
            return UnknownReach.of(
                    "Members: Read",
                    "Administration: Read and write",
                    "Contents: Read and write",
                    "Workflows: Read and write");
        }
        // The read a founding makes first to learn who owns the organization.
        final @Nullable Set<String> held = scopes(client, token);
        final boolean classic = held != null;
        final State members = read(() -> client.membership(token, org), true);
        final State keys = read(() -> client.deployKeys(token, org, repo, 1, 1), classic);
        final State commits = read(() -> client.commits(token, org, repo, 1, 1), classic);
        if (held == null) {
            return List.of(
                    new TokenReach(Need.MEMBERS, "Members: Read", members),
                    new TokenReach(Need.ADMINISTRATION, "Administration: Read and write", keys),
                    new TokenReach(Need.CONTENTS, "Contents: Read and write", commits),
                    // Workflows is a write alone; no read shows it.
                    new TokenReach(Need.WORKFLOWS, "Workflows: Read and write", State.UNKNOWN));
        }
        final boolean readsMembers =
                held.contains("read:org")
                        || held.contains("write:org")
                        || held.contains("admin:org");
        final boolean repoScope = held.contains("repo");
        return List.of(
                new TokenReach(Need.MEMBERS, "read:org", scoped(readsMembers, members)),
                // A classic scope covers the writing too, once a read shows the organization lets
                // the token in at all.
                new TokenReach(Need.ADMINISTRATION, "repo", scoped(repoScope, keys)),
                new TokenReach(Need.CONTENTS, "repo", scoped(repoScope, commits)),
                new TokenReach(
                        Need.WORKFLOWS, "workflow", scoped(held.contains("workflow"), commits)));
    }

    /**
     * The classic scopes GitHub names for the token: none present for a fine-grained or App token,
     * whose reach is told by reads alone; a present empty set for a classic token with no scope.
     */
    private static @Nullable Set<String> scopes(GitHub client, String token) {
        try {
            final Optional<List<String>> named = client.scopes(token);
            if (named.isEmpty()) {
                return null;
            }
            final Set<String> held = new HashSet<>();
            for (String header : named.get()) {
                for (String scope : header.split(",")) {
                    held.add(scope.strip());
                }
            }
            return held;
        } catch (GitHubException ex) {
            return null;
        }
    }

    /** A classic scope lacking is missing; one held stands as the read shows. */
    private static State scoped(boolean held, State read) {
        return held ? read : State.MISSING;
    }

    /**
     * What a read says of a permission: refused for want of it is missing; granted is the need met
     * when reading is all it asks, and otherwise leaves the writing unknown. A 409 is GitHub's
     * empty repository, read.
     */
    private static State read(Supplier<?> asked, boolean readIsAll) {
        try {
            asked.get();
        } catch (GitHubException ex) {
            if (ex.singleSignOnRequired()) {
                return State.UNKNOWN;
            }
            // Only a 403 says a permission is lacking; a 401 says nothing of one.
            if (ex.kind() == FailureKind.CREDENTIAL_REFUSED && ex.status() == 403) {
                return State.MISSING;
            }
            if (!(ex.kind() == FailureKind.REFUSED && ex.status() == 409)) {
                return State.UNKNOWN;
            }
        }
        return readIsAll ? State.READY : State.UNKNOWN;
    }
}
