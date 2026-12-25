package org.fuin.porelo.build.github;

import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.AppsListReposAccessibleToInstallation200ResponseRepositoriesInner;
import org.fuin.porelo.forge.github.model.Commit;
import org.fuin.porelo.forge.github.model.DeployKey;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.OrgMembership;
import org.fuin.porelo.forge.github.model.PrivateUser;
import org.fuin.porelo.forge.github.model.PublicUser;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullRequestBase;
import org.fuin.porelo.forge.github.model.PullRequestSimple;
import org.fuin.porelo.forge.github.model.PullRequestSimpleBase;
import org.fuin.porelo.forge.github.model.PullRequestSimpleHead;
import org.fuin.porelo.forge.github.model.Repository;
import org.fuin.porelo.forge.github.model.RepositoryPermissions;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.forge.github.model.SshSigningKey;

/**
 * What the forge client answers in each published contract case of the directory and administration
 * services and of listing, closing and forking pull requests, as fakes. The cases name what they
 * ask; each scene holds what GitHub would show for it, and a refusal is scripted on the call it
 * would meet.
 */
final class GitHubServiceScenes {

    private static final String SHA = "bb33e12342d6f5235c9c5acddfdb1fc6f86dedfd";

    private static final String KEY =
            "AAAAC3NzaC1lZDI1NTE5AAAAIOnlyKeyBytes0123456789abcdefghijklmnop";

    private static final String DEPLOY_KEY =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFixtureFixtureFixture1234 host";

    private static final String REPOSITORY = "fixture-org/fixture-repo";

    private static final OffsetDateTime CREATED = OffsetDateTime.parse("2026-12-05T19:50:00+01:00");

    private GitHubServiceScenes() {}

    /**
     * Sets up the fakes of a case of these services.
     *
     * @param name The case's name.
     * @param clients The scene's fakes.
     * @return Whether the case is one of these services'.
     */
    static boolean apply(final String name, final FakeClients clients) {
        final FakeGitHub rest = clients.rest;
        rest.guard.repository = REPOSITORY;
        switch (name) {
            case "list-pull-requests" -> rest.listed.add(row(true));
            case "list-pull-requests-fork-gone" -> rest.listed.add(row(false));
            case "pull-request-origin" -> {
                GitHubScenes.pullRequest(
                        FakedCase.WEB, rest, clients.threads, Conversations.sample());
                rest.pulls.put(11L, originPull());
            }
            case "pull-request-not-approved" -> {
                GitHubScenes.pullRequest(
                        FakedCase.WEB, rest, clients.threads, Conversations.sample());
                rest.pulls.put(11L, originPull());
                rest.reviews.clear();
            }
            case "pull-request-opened-fork" -> {
                GitHubScenes.opening(rest);
                rest.nextPull = 1;
            }
            case "pull-request-opened-renamed-fork" -> {
                GitHubScenes.opening(rest);
                // The subject is read in the fork, which another repository's name holds.
                rest.guard.repository = null;
                rest.forksOf.put(
                        "fixture-org/fixture-repo",
                        List.of(
                                FakeGitHub.forkRow("someone-else/fixture-repo"),
                                FakeGitHub.forkRow("forker/fixture-repo-renamed")));
                rest.nextPull = 1;
            }
            case "pull-request-unforked" -> {
                GitHubScenes.opening(rest);
                rest.forksOf.put(
                        "fixture-org/fixture-repo",
                        List.of(FakeGitHub.forkRow("someone-else/fixture-repo")));
                rest.repositories.put("forker/fixture-repo", "main");
            }
            case "pull-request-of-from", "pull-request-of-none" -> {
                GitHubScenes.opening(rest);
                rest.openFrom.put(
                        "forker:porelo/t",
                        List.of(Models.of(PullRequestSimple.class, "number", 3, "state", "open")));
            }
            case "close-pull-request-comment",
                    "close-pull-request-comment-lost-answer",
                    "close-pull-request-comment-posted",
                    "close-pull-request-closed-comment" ->
                    commenting(name, clients);
            case "list-pull-requests-refused" ->
                    rest.failing.put("pulls", failure(FailureKind.CREDENTIAL_REFUSED));
            case "list-pull-requests-missing" ->
                    rest.failing.put("pulls", failure(FailureKind.NOT_FOUND));
            case "close-pull-request" ->
                    GitHubScenes.pullRequest(
                            FakedCase.WEB, rest, clients.threads, Conversations.sample());
            case "close-pull-request-lost-answer" -> {
                GitHubScenes.pullRequest(
                        FakedCase.WEB, rest, clients.threads, Conversations.sample());
                rest.failing.put("closePull", failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            }
            case "fork-missing" -> {
                rest.guard.repository = null;
                rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
            }
            case "fork", "fork-rate-limited", "fork-lost-answer" -> {
                rest.guard.repository = null;
                rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
                rest.forked = forkOfUpstream();
                rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);
                if (name.equals("fork-rate-limited")) {
                    rest.failing.put("fork", delayed(FailureKind.RATE_LIMITED));
                }
                if (name.equals("fork-lost-answer")) {
                    rest.failing.put("fork", failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
                }
            }
            case "fork-existing" -> {
                rest.guard.repository = null;
                rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
                rest.models.put("fixture-reviewer/fixture-repo", forkOfUpstream());
                rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);
            }
            case "fork-renamed" -> {
                rest.guard.repository = null;
                rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
                rest.forksOf.put(
                        REPOSITORY,
                        List.of(FakeGitHub.forkRow("fixture-reviewer/fixture-repo-renamed")));
                rest.models.put(
                        "fixture-reviewer/fixture-repo-renamed",
                        Models.of(
                                FullRepository.class,
                                "fullName",
                                "fixture-reviewer/fixture-repo-renamed",
                                "defaultBranch",
                                "main",
                                "fork",
                                true,
                                "parent",
                                Models.of(
                                        org.fuin.porelo.forge.github.model.Repository.class,
                                        "fullName",
                                        REPOSITORY)));
                rest.refs.put("fixture-reviewer/fixture-repo-renamed/heads/main", SHA);
            }
            case "close-pull-request-missing" -> {
                // GitHub shows no such pull request.
            }
            case "close-pull-request-already-closed" -> {
                GitHubScenes.pullRequest(
                        FakedCase.WEB, rest, clients.threads, Conversations.sample());
                rest.pulls.put(
                        11L,
                        Models.of(
                                PullRequest.class,
                                "number",
                                11,
                                "state",
                                PullRequest.StateEnum.CLOSED));
            }
            case "list-pull-requests-rate-limited" ->
                    rest.failing.put("pulls", delayed(FailureKind.RATE_LIMITED));
            default -> {
                return directory(name, rest) || admin(name, rest);
            }
        }
        return true;
    }

    /** The account's fork of the upstream, as GitHub shows it. */
    private static FullRepository forkOfUpstream() {
        return Models.of(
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
                        REPOSITORY));
    }

    private static boolean directory(final String name, final FakeGitHub rest) {
        rest.guard.repository = null;
        switch (name) {
            case "profile", "profile-refused", "profile-without-token" ->
                    rest.profiles.put(
                            "octo",
                            Models.of(
                                    PublicUser.class,
                                    "login",
                                    "octo",
                                    "name",
                                    "Octo Cat",
                                    "email",
                                    "octo@example.org"));
            case "profile-missing", "keys-missing" -> {
                // GitHub knows no such login.
            }
            case "keys", "keys-refused" ->
                    rest.keyPages.put("octo", List.of("ssh-ed25519 " + KEY + " laptop"));
            case "keys-signing" ->
                    rest.signing.put(
                            "octo",
                            List.of(
                                    new Page<>(
                                            List.of(
                                                    Models.of(
                                                            SshSigningKey.class,
                                                            "key",
                                                            "ssh-ed25519 " + KEY + " signer")),
                                            false)));
            case "membership" ->
                    rest.memberships.put(
                            "acme/ann",
                            Models.of(
                                    OrgMembership.class,
                                    "state",
                                    OrgMembership.StateEnum.ACTIVE,
                                    "role",
                                    OrgMembership.RoleEnum.ADMIN));
            case "membership-missing-organization" ->
                    rest.failing.put("orgMembership", failure(FailureKind.NOT_FOUND));
            case "membership-none" -> {
                // GitHub shows the person no membership; the token's own admin membership says
                // that it sees every one.
                rest.failing.put("orgMembership", failure(FailureKind.NOT_FOUND));
                rest.ownMemberships.put(
                        "acme",
                        Models.of(
                                OrgMembership.class,
                                "state",
                                OrgMembership.StateEnum.ACTIVE,
                                "role",
                                OrgMembership.RoleEnum.ADMIN));
            }
            case "membership-refused" ->
                    rest.failing.put("orgMembership", failure(FailureKind.CREDENTIAL_REFUSED));
            case "reach-refused" ->
                    rest.failing.put("user", failure(FailureKind.CREDENTIAL_REFUSED));
            case "reach", "reach-missing" -> {
                rest.ownMemberships.put(
                        "acme",
                        Models.of(
                                OrgMembership.class,
                                "state",
                                OrgMembership.StateEnum.ACTIVE,
                                "role",
                                OrgMembership.RoleEnum.MEMBER));
                rest.user = Models.of(PublicUser.class, "login", "ann");
                rest.commitsOf.put("acme/app", List.of(Models.of(Commit.class, "sha", SHA)));
                if (name.equals("reach-missing")) {
                    rest.failing.put(
                            "deployKeys",
                            GitHubException.refused(403, "Resource not accessible by integration"));
                }
            }
            case "reachable", "reachable-search" -> {
                rest.reached.add(
                        Models.of(
                                Repository.class,
                                "fullName",
                                "acme/app",
                                "cloneUrl",
                                "https://git.example/acme/app.git",
                                "sshUrl",
                                "git@git.example:acme/app.git",
                                "defaultBranch",
                                "main",
                                "_private",
                                true,
                                "permissions",
                                Models.of(RepositoryPermissions.class, "push", true)));
                rest.reached.add(
                        Models.of(
                                Repository.class,
                                "fullName",
                                "ann/Tools",
                                "cloneUrl",
                                "https://git.example/ann/Tools.git",
                                "sshUrl",
                                "git@git.example:ann/Tools.git",
                                "defaultBranch",
                                "main",
                                "_private",
                                false));
            }
            case "reachable-second-page" -> {
                // A full page of 100, and one more.
                for (int each = 1; each <= 101; each++) {
                    final String fullName = each == 101 ? "acme/last" : "acme/repo-" + each;
                    rest.reached.add(
                            Models.of(
                                    Repository.class,
                                    "fullName",
                                    fullName,
                                    "cloneUrl",
                                    "https://git.example/" + fullName + ".git",
                                    "sshUrl",
                                    "git@git.example:" + fullName + ".git",
                                    "defaultBranch",
                                    "main"));
                }
            }
            case "reachable-refused" ->
                    rest.failing.put("userRepositories", failure(FailureKind.CREDENTIAL_REFUSED));
            case "installation-none" -> {
                // The installation sees no repository.
            }
            case "installation" ->
                    rest.installed.add(
                            Models.of(
                                    AppsListReposAccessibleToInstallation200ResponseRepositoriesInner
                                            .class,
                                    "owner",
                                    Models.of(
                                            SimpleUser.class,
                                            "login",
                                            "fixture-org",
                                            "type",
                                            "Organization")));
            case "revision" ->
                    rest.commitsOf.put(REPOSITORY, List.of(Models.of(Commit.class, "sha", SHA)));
            case "revision-empty" ->
                    rest.failing.put(
                            "commits", GitHubException.refused(409, "Git Repository is empty."));
            case "revision-missing" -> {
                // GitHub shows no commits of the repository.
            }
            case "host-keys" ->
                    rest.hostKeys =
                            List.of(
                                    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl",
                                    "ecdsa-sha2-nistp256 AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTYAAABBBEmKSENjQEezOmxkZMy7opKgwFB9nkt5YRrYMjNuG5N87uRgg6CLrbo5wAdT/y6v0mKV0U2w0WZ2YB/++Tpockg=",
                                    "ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAAAgQC7");
            case "host-keys-none" -> rest.hostKeys = null;
            case "host-keys-rate-limited" ->
                    rest.failing.put("meta", delayed(FailureKind.RATE_LIMITED));
            case "host-keys-unreachable" ->
                    rest.failing.put(
                            "meta", GitHubException.of(FailureKind.UNAVAILABLE, "gone", null));
            case "revision-rate-limited" ->
                    rest.failing.put("commits", delayed(FailureKind.RATE_LIMITED));
            default -> {
                return false;
            }
        }
        return true;
    }

    private static boolean admin(final String name, final FakeGitHub rest) {
        rest.guard.repository = REPOSITORY;
        switch (name) {
            case "deploy-keys", "add-deploy-key-existing" ->
                    rest.deployKeyPages = GitHubServiceScenes::heldKey;
            case "deploy-keys-refused" ->
                    rest.failing.put("deployKeys", failure(FailureKind.CREDENTIAL_REFUSED));
            case "deploy-keys-missing" ->
                    rest.failing.put("deployKeys", failure(FailureKind.NOT_FOUND));
            case "deploy-keys-rate-limited" ->
                    rest.failing.put("deployKeys", delayed(FailureKind.RATE_LIMITED));
            case "remove-deploy-key-already-gone" ->
                    rest.failing.put("deleteDeployKey", failure(FailureKind.NOT_FOUND));
            case "add-deploy-key" -> {
                // No key is there yet: the fake's list is empty and its add answers id 100.
            }
            case "add-deploy-key-lost-answer" ->
                    rest.failing.put("addDeployKey", failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "remove-deploy-key" -> {
                // The fake deletes any key.
            }
            case "create-repository" -> rest.guard.repository = null;
            case "create-repository-existing" -> {
                rest.guard.repository = null;
                existing(rest, true, List.of());
            }
            case "create-repository-other-visibility" -> {
                rest.guard.repository = null;
                existing(rest, false, List.of());
            }
            case "create-repository-not-empty" -> {
                rest.guard.repository = null;
                existing(rest, true, List.of(Models.of(Commit.class, "sha", SHA)));
            }
            case "create-repository-missing-organization" -> {
                rest.guard.repository = null;
                rest.failing.put("createRepository", failure(FailureKind.NOT_FOUND));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** The one deploy key the repository holds, on its first page. */
    private static Page<DeployKey> heldKey(final int page) {
        return new Page<>(
                page == 1
                        ? List.of(
                                Models.of(
                                        DeployKey.class,
                                        "id",
                                        5L,
                                        "title",
                                        "host",
                                        "key",
                                        DEPLOY_KEY,
                                        "readOnly",
                                        true))
                        : List.of(),
                false);
    }

    /** A repository of the name Porelo asks to make, with its visibility and commits. */
    private static void existing(
            final FakeGitHub rest, final boolean isPrivate, final List<Commit> commits) {
        rest.models.put(
                "fixture-org/fixture-new",
                Models.of(
                        FullRepository.class,
                        "fullName",
                        "fixture-org/fixture-new",
                        "_private",
                        isPrivate));
        rest.commitsOf.put("fixture-org/fixture-new", commits);
    }

    /** A listed pull request, from a fork unless that fork is gone. */
    private static PullRequestSimple row(final boolean forkThere) {
        return Models.of(
                PullRequestSimple.class,
                "number",
                7,
                "state",
                "open",
                "title",
                "Title 7",
                "user",
                Models.of(SimpleUser.class, "login", "someone", "id", 1L),
                "head",
                Models.of(
                        PullRequestSimpleHead.class,
                        "sha",
                        SHA,
                        "ref",
                        "feature/x",
                        "repo",
                        forkThere ? headRepository("forker") : null),
                "base",
                Models.of(PullRequestSimpleBase.class, "ref", "main"),
                "createdAt",
                CREATED);
    }

    /** The repository a head branch lies in, owned by one account. */
    private static org.fuin.porelo.forge.github.model.Repository headRepository(
            final String owner) {
        return Models.of(
                org.fuin.porelo.forge.github.model.Repository.class,
                "htmlUrl",
                URI.create(FakedCase.WEB + owner + "/fixture-repo"),
                "owner",
                Models.of(SimpleUser.class, "login", owner, "id", 9L));
    }

    /** Pull request 11 as someone opened it from a branch of the repository itself. */
    private static PullRequest originPull() {
        return Models.of(
                PullRequest.class,
                "number",
                11,
                "state",
                PullRequest.StateEnum.OPEN,
                "merged",
                false,
                "user",
                Models.of(SimpleUser.class, "login", "someone", "id", 1L),
                "createdAt",
                CREATED,
                "head",
                Models.of(
                        PullRequestSimpleHead.class,
                        "ref",
                        "feature/x",
                        "sha",
                        GitHubScenes.HEAD,
                        "repo",
                        Models.of(
                                org.fuin.porelo.forge.github.model.Repository.class,
                                "htmlUrl",
                                URI.create(FakedCase.WEB + REPOSITORY),
                                "owner",
                                Models.of(SimpleUser.class, "login", "fixture-org", "id", 9L))),
                "base",
                Models.of(PullRequestBase.class, "ref", "main", "sha", GitHubScenes.BASE));
    }

    /**
     * The cases that close a pull request with a comment, as the account has or has not said it.
     */
    private static void commenting(final String name, final FakeClients clients) {
        final FakeGitHub rest = clients.rest;
        GitHubScenes.pullRequest(FakedCase.WEB, rest, clients.threads, Conversations.sample());
        switch (name) {
            case "close-pull-request-comment-lost-answer" ->
                    rest.failing.put(
                            "createIssueComment", failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "close-pull-request-comment-posted" ->
                    rest.issueComments.add(
                            Models.of(
                                    IssueComment.class,
                                    "body",
                                    "Superseded by a newer one.",
                                    "user",
                                    Models.of(
                                            SimpleUser.class,
                                            "login",
                                            "fixture-reviewer",
                                            "id",
                                            3L)));
            case "close-pull-request-closed-comment" ->
                    rest.pulls.put(
                            11L,
                            Models.of(
                                    PullRequest.class,
                                    "number",
                                    11,
                                    "state",
                                    PullRequest.StateEnum.CLOSED));
            default -> {
                // The comment is not there yet.
            }
        }
    }

    private static GitHubException failure(final FailureKind kind) {
        return GitHubException.of(kind, "the fake fails with " + kind, null);
    }

    private static GitHubException delayed(final FailureKind kind) {
        return GitHubException.of(kind, "the fake fails with " + kind, Duration.ofSeconds(30));
    }
}
