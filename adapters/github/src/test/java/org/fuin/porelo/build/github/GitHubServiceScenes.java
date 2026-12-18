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
            case "list-pull-requests-github" -> rest.listed.add(row(true));
            case "list-pull-requests-fork-gone-github" -> rest.listed.add(row(false));
            case "pull-request-origin-github" -> {
                GitHubScenes.pullRequest(
                        FakedCase.WEB, rest, clients.threads, Conversations.sample());
                rest.pulls.put(11L, originPull());
            }
            case "pull-request-opened-fork-github" -> {
                GitHubScenes.opening(rest);
                rest.nextPull = 1;
            }
            case "pull-request-opened-renamed-fork-github" -> {
                GitHubScenes.opening(rest);
                // The subject is read in the fork, which another repository's name holds.
                rest.guard.repository = null;
                rest.forksOf.put(
                        "porelo-ai-test/foo-2",
                        List.of(
                                FakeGitHub.forkRow("someone-else/foo-2"),
                                FakeGitHub.forkRow("forker/foo-renamed")));
                rest.nextPull = 1;
            }
            case "pull-request-unforked-github" -> {
                GitHubScenes.opening(rest);
                rest.forksOf.put(
                        "porelo-ai-test/foo-2", List.of(FakeGitHub.forkRow("someone-else/foo-2")));
                rest.repositories.put("forker/foo-2", "main");
            }
            case "pull-request-of-from-github" -> {
                GitHubScenes.opening(rest);
                rest.openFrom.put(
                        "forker:porelo/t",
                        List.of(Models.of(PullRequestSimple.class, "number", 3, "state", "open")));
            }
            case "close-pull-request-comment-github",
                    "close-pull-request-comment-lost-answer-github",
                    "close-pull-request-comment-posted-github",
                    "close-pull-request-closed-comment-github" ->
                    commenting(name, clients);
            case "list-pull-requests-refused-github" ->
                    rest.failing.put("pulls", failure(FailureKind.CREDENTIAL_REFUSED));
            case "list-pull-requests-missing-github" ->
                    rest.failing.put("pulls", failure(FailureKind.NOT_FOUND));
            case "close-pull-request-github" ->
                    GitHubScenes.pullRequest(
                            FakedCase.WEB, rest, clients.threads, Conversations.sample());
            case "close-pull-request-lost-answer-github" -> {
                GitHubScenes.pullRequest(
                        FakedCase.WEB, rest, clients.threads, Conversations.sample());
                rest.failing.put("closePull", failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            }
            case "fork-missing-github" -> {
                rest.guard.repository = null;
                rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
            }
            case "fork-github", "fork-rate-limited-github", "fork-lost-answer-github" -> {
                rest.guard.repository = null;
                rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
                rest.forked = forkOfUpstream();
                rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);
                if (name.equals("fork-rate-limited-github")) {
                    rest.failing.put("fork", delayed(FailureKind.RATE_LIMITED));
                }
                if (name.equals("fork-lost-answer-github")) {
                    rest.failing.put("fork", failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
                }
            }
            case "fork-existing-github" -> {
                rest.guard.repository = null;
                rest.user = Models.of(PrivateUser.class, "login", "fixture-reviewer", "id", 3L);
                rest.models.put("fixture-reviewer/fixture-repo", forkOfUpstream());
                rest.refs.put("fixture-reviewer/fixture-repo/heads/main", SHA);
            }
            case "fork-renamed-github" -> {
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
            case "close-pull-request-missing-github" -> {
                // GitHub shows no such pull request.
            }
            case "close-pull-request-already-closed-github" -> {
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
            case "list-pull-requests-rate-limited-github" ->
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
            case "profile-github", "profile-without-token-github" ->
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
            case "profile-missing-github", "keys-missing-github" -> {
                // GitHub knows no such login.
            }
            case "keys-github" ->
                    rest.keyPages.put("octo", List.of("ssh-ed25519 " + KEY + " laptop"));
            case "keys-signing-github" ->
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
            case "membership-github" ->
                    rest.memberships.put(
                            "acme/ann",
                            Models.of(
                                    OrgMembership.class,
                                    "state",
                                    OrgMembership.StateEnum.ACTIVE,
                                    "role",
                                    OrgMembership.RoleEnum.ADMIN));
            case "membership-missing-organization-github" ->
                    rest.failing.put("orgMembership", failure(FailureKind.NOT_FOUND));
            case "membership-none-github" -> {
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
            case "membership-refused-github" ->
                    rest.failing.put("orgMembership", failure(FailureKind.CREDENTIAL_REFUSED));
            case "reach-refused-github" ->
                    rest.failing.put("user", failure(FailureKind.CREDENTIAL_REFUSED));
            case "reach-github", "reach-missing-github" -> {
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
                if (name.equals("reach-missing-github")) {
                    rest.failing.put(
                            "deployKeys",
                            GitHubException.refused(403, "Resource not accessible by integration"));
                }
            }
            case "reachable-github", "reachable-search-github" -> {
                rest.reached.add(
                        Models.of(
                                Repository.class,
                                "fullName",
                                "acme/app",
                                "cloneUrl",
                                "https://github.com/acme/app.git",
                                "sshUrl",
                                "git@github.com:acme/app.git",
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
                                "https://github.com/ann/Tools.git",
                                "sshUrl",
                                "git@github.com:ann/Tools.git",
                                "defaultBranch",
                                "main",
                                "_private",
                                false));
            }
            case "reachable-second-page-github" -> {
                for (int each = 1; each <= 51; each++) {
                    rest.reached.add(
                            Models.of(
                                    Repository.class,
                                    "fullName",
                                    "acme/repo-" + each,
                                    "cloneUrl",
                                    "https://github.com/acme/repo-" + each + ".git",
                                    "sshUrl",
                                    "git@github.com:acme/repo-" + each + ".git",
                                    "defaultBranch",
                                    "main"));
                }
            }
            case "reachable-refused-github" ->
                    rest.failing.put("userRepositories", failure(FailureKind.CREDENTIAL_REFUSED));
            case "installation-none-github" -> {
                // The installation sees no repository.
            }
            case "installation-github" ->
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
            case "revision-github" ->
                    rest.commitsOf.put(REPOSITORY, List.of(Models.of(Commit.class, "sha", SHA)));
            case "revision-empty-github" ->
                    rest.failing.put(
                            "commits", GitHubException.refused(409, "Git Repository is empty."));
            case "revision-missing-github" -> {
                // GitHub shows no commits of the repository.
            }
            case "revision-rate-limited-github" ->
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
            case "deploy-keys-github", "add-deploy-key-existing-github" ->
                    rest.deployKeyPages = GitHubServiceScenes::heldKey;
            case "deploy-keys-refused-github" ->
                    rest.failing.put("deployKeys", failure(FailureKind.CREDENTIAL_REFUSED));
            case "deploy-keys-missing-github" ->
                    rest.failing.put("deployKeys", failure(FailureKind.NOT_FOUND));
            case "deploy-keys-rate-limited-github" ->
                    rest.failing.put("deployKeys", delayed(FailureKind.RATE_LIMITED));
            case "remove-deploy-key-already-gone-github" ->
                    rest.failing.put("deleteDeployKey", failure(FailureKind.NOT_FOUND));
            case "add-deploy-key-github" -> {
                // No key is there yet: the fake's list is empty and its add answers id 100.
            }
            case "add-deploy-key-lost-answer-github" ->
                    rest.failing.put("addDeployKey", failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "remove-deploy-key-github" -> {
                // The fake deletes any key.
            }
            case "create-repository-github" -> rest.guard.repository = null;
            case "create-repository-existing-github" -> {
                rest.guard.repository = null;
                existing(rest, true, List.of());
            }
            case "create-repository-other-visibility-github" -> {
                rest.guard.repository = null;
                existing(rest, false, List.of());
            }
            case "create-repository-not-empty-github" -> {
                rest.guard.repository = null;
                existing(rest, true, List.of(Models.of(Commit.class, "sha", SHA)));
            }
            case "create-repository-missing-organization-github" -> {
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
            case "close-pull-request-comment-lost-answer-github" ->
                    rest.failing.put(
                            "createIssueComment", failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "close-pull-request-comment-posted-github" ->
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
            case "close-pull-request-closed-comment-github" ->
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
