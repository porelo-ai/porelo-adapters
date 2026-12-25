package org.fuin.porelo.build.forgejo;

import static org.fuin.porelo.build.forgejo.FakeForgejo.branch;
import static org.fuin.porelo.build.forgejo.FakeForgejo.make;
import static org.fuin.porelo.build.forgejo.FakeForgejo.numbered;
import static org.fuin.porelo.build.forgejo.FakeForgejo.repository;
import static org.fuin.porelo.build.forgejo.FakeForgejo.user;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.Page;
import org.fuin.porelo.forge.forgejo.model.Comment;
import org.fuin.porelo.forge.forgejo.model.Commit;
import org.fuin.porelo.forge.forgejo.model.DeployKey;
import org.fuin.porelo.forge.forgejo.model.Organization;
import org.fuin.porelo.forge.forgejo.model.OrganizationPermissions;
import org.fuin.porelo.forge.forgejo.model.PRBranchInfo;
import org.fuin.porelo.forge.forgejo.model.Permission;
import org.fuin.porelo.forge.forgejo.model.PullRequest;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.fuin.porelo.forge.forgejo.model.User;

/**
 * What Forgejo holds for each published contract case of the directory and administration services
 * and of listing, closing and forking pull requests, as the fake client answers it. The cases name
 * what they ask; a refusal is scripted on the call it would meet.
 */
final class ForgejoServiceScenes {

    private static final String SHA = "bb33e12342d6f5235c9c5acddfdb1fc6f86dedfd";

    private static final String KEY =
            "AAAAC3NzaC1lZDI1NTE5AAAAIOnlyKeyBytes0123456789abcdefghijklmnop";

    private static final String DEPLOY_KEY =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFixtureFixtureFixture1234 host";

    static final String HEAD = "ddb2cdaa1ee183a0c5a021a6a9145a3b8a53a7cf";

    private static final String BASE = "80816f1cded6167373c9b41b162b5319de20eb20";

    private static final String SAID = "Superseded by a newer one.";

    private static final String REPOSITORY = "fixture-org/fixture-repo";

    private static final OffsetDateTime CREATED = OffsetDateTime.parse("2026-12-05T19:50:00+01:00");

    private ForgejoServiceScenes() {}

    /**
     * Sets up the fake of a case of these services.
     *
     * @param name The case's name.
     * @param forge The fake, before any token is set.
     * @return Whether the case is one of these services'.
     */
    static boolean apply(final String name, final FakeForgejo forge) {
        return pullRequests(name, forge) || directory(name, forge) || admin(name, forge);
    }

    private static boolean pullRequests(final String name, final FakeForgejo forge) {
        switch (name) {
            case "list-pull-requests" -> forge.pulls(List.of(row(true)));
            case "list-pull-requests-fork-gone" -> forge.pulls(List.of(row(false)));
            case "pull-request-origin" ->
                    forge.only(REPOSITORY)
                            .pull(11, originPull())
                            .reviews(
                                    List.of(
                                            ForgejoConversation.review(1, "APPROVED"),
                                            ForgejoConversation.review(2, "COMMENT")))
                            .user(user(3, "fixture-reviewer"));
            case "pull-request-not-approved" ->
                    forge.only(REPOSITORY)
                            .pull(11, originPull())
                            .reviews(List.of())
                            .user(user(3, "fixture-reviewer"));
            case "pull-request-of-from", "pull-request-of-none" ->
                    forge.only(REPOSITORY)
                            .repository(repository(REPOSITORY, "main"))
                            .pulls(List.of(fromFork(3, "forker")));
            case "pull-request-opened-fork" ->
                    forge.only(REPOSITORY)
                            .repository(repository(REPOSITORY, "main"))
                            .pulls(List.of(fromFork(3, "someone-else")))
                            .expect("createPull", "forker:porelo/t into main titled Fix the login")
                            .created(numbered(1L));
            case "pull-request-opened-renamed-fork" ->
                    forge.repository(repository(REPOSITORY, "main"))
                            .pulls(List.of(fromFork(3, "someone-else")))
                            .forks(
                                    List.of(
                                            FakeForgejo.forkOf(
                                                    "someone-else/fixture-repo", REPOSITORY),
                                            FakeForgejo.forkOf(
                                                    "forker/fixture-repo-renamed", REPOSITORY)))
                            .branch("porelo/t", branch(SHA, "Fix the login"))
                            .expect("createPull", "forker:porelo/t into main titled Fix the login")
                            .created(numbered(1L));
            case "pull-request-unforked" ->
                    forge.only(REPOSITORY)
                            .repository(repository(REPOSITORY, "main"))
                            .pulls(List.of())
                            .forks(
                                    List.of(
                                            FakeForgejo.forkOf(
                                                    "someone-else/fixture-repo", REPOSITORY)));
            case "close-pull-request-comment" ->
                    commenting(forge).commentPosted(make(Comment.class, "body", SAID));
            case "close-pull-request-comment-lost-answer" ->
                    commenting(forge)
                            .commentPosted(
                                    new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "close-pull-request-comment-posted" ->
                    commenting(forge)
                            .issueComments(
                                    List.of(
                                            make(
                                                    Comment.class,
                                                    "body",
                                                    SAID,
                                                    "user",
                                                    user(3, "fixture-reviewer"))));
            case "close-pull-request-closed-comment" ->
                    forge.user(user(3, "fixture-reviewer")).pull(11, pull("closed"));
            case "list-pull-requests-refused" ->
                    forge.pulls(new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "list-pull-requests-missing" ->
                    forge.pulls(new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "close-pull-request" -> forge.pull(11, pull("open")).closed(pull("closed"));
            case "close-pull-request-lost-answer" ->
                    forge.pull(11, pull("open"))
                            .closed(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "fork-missing" ->
                    forge.user(user(3, "fixture-reviewer"))
                            .repository(
                                    "fixture-reviewer/fixture-repo",
                                    new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .forked(new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "fork", "fork-rate-limited", "fork-lost-answer" ->
                    forge.user(user(3, "fixture-reviewer"))
                            .repository(
                                    "fixture-reviewer/fixture-repo",
                                    new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .forked(
                                    switch (name) {
                                        case "fork-rate-limited" ->
                                                delayed(FailureKind.RATE_LIMITED);
                                        case "fork-lost-answer" ->
                                                new FakeForgejo.Failure(
                                                        FailureKind.WRITE_OUTCOME_UNKNOWN);
                                        default ->
                                                forkOf(
                                                        "fixture-reviewer/fixture-repo",
                                                        "fixture-org/fixture-repo");
                                    });
            case "fork-existing" ->
                    forge.user(user(3, "fixture-reviewer"))
                            .repository(
                                    "fixture-reviewer/fixture-repo",
                                    forkOf(
                                            "fixture-reviewer/fixture-repo",
                                            "fixture-org/fixture-repo"));
            case "fork-renamed" ->
                    forge.user(user(3, "fixture-reviewer"))
                            .forks(
                                    List.of(
                                            FakeForgejo.forkOf(
                                                    "fixture-reviewer/fixture-repo-renamed",
                                                    REPOSITORY)));
            case "close-pull-request-missing" ->
                    forge.pull(11, new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "close-pull-request-already-closed" -> forge.pull(11, pull("closed"));
            case "list-pull-requests-rate-limited" ->
                    forge.pulls(delayed(FailureKind.RATE_LIMITED));
            default -> {
                return false;
            }
        }
        return true;
    }

    private static Repository forkOf(final String fullName, final String parent) {
        return make(
                Repository.class,
                "fullName",
                fullName,
                "defaultBranch",
                "main",
                "fork",
                true,
                "parent",
                repository(parent, "main"));
    }

    private static boolean directory(final String name, final FakeForgejo forge) {
        switch (name) {
            case "profile" ->
                    forge.answer(
                            "profile:octo",
                            make(
                                    User.class,
                                    "login",
                                    "octo",
                                    "fullName",
                                    "Octo Cat",
                                    "email",
                                    "octo@example.org"));
            case "profile-missing" ->
                    forge.answer("profile:nobody", new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "profile-without-token", "keys-signing" -> {
                // Refused before any request.
            }
            case "keys" -> forge.answer("plain:octo", List.of("ssh-ed25519 " + KEY + " laptop"));
            case "keys-missing" ->
                    forge.answer("plain:nobody", new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "membership" -> forge.answer("permissions", permissions());
            case "membership-missing-organization" ->
                    forge.answer("permissions", new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "membership-none" ->
                    forge.answer(
                            "permissions",
                            make(
                                    OrganizationPermissions.class,
                                    "isOwner",
                                    false,
                                    "isAdmin",
                                    false,
                                    "canRead",
                                    false,
                                    "canWrite",
                                    false));
            case "membership-refused" ->
                    forge.answer(
                            "permissions", new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "reach-refused" ->
                    forge.user(new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "reach-missing" ->
                    forge.user(user(7, "me"))
                            .answer("permissions", permissions())
                            .answer(
                                    "organization",
                                    ForgejoException.refused(
                                            403,
                                            "token does not have at least one of required"
                                                    + " scope(s): [write:organization]"))
                            .repository(repository("acme/app", "main"));
            case "profile-refused" ->
                    forge.answer(
                            "profile:octo",
                            new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "keys-refused" ->
                    forge.answer(
                            "keys:octo", new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "repositories-second-page" -> forge.answer("repositories", manyRepositories(51));
            case "reach" ->
                    forge.user(user(7, "me"))
                            .answer("permissions", permissions())
                            .answer("organization", make(Organization.class))
                            .repository(repository("acme/app", "main"));
            case "reachable", "reachable-search" ->
                    forge.answer(
                            "reachable",
                            List.of(
                                    make(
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
                                            make(Permission.class, "push", true)),
                                    make(
                                            Repository.class,
                                            "fullName",
                                            "ann/Tools",
                                            "cloneUrl",
                                            "https://git.example/ann/Tools.git",
                                            "sshUrl",
                                            "git@git.example:ann/Tools.git",
                                            "defaultBranch",
                                            "main",
                                            "empty",
                                            true,
                                            "_private",
                                            false)));
            case "reachable-second-page" ->
                    // A full page of 50, and one more.
                    forge.answer(
                            "reachable",
                            java.util.stream.IntStream.rangeClosed(1, 51)
                                    .mapToObj(
                                            each -> each == 51 ? "acme/last" : "acme/repo-" + each)
                                    .map(
                                            fullName ->
                                                    make(
                                                            Repository.class,
                                                            "fullName",
                                                            fullName,
                                                            "cloneUrl",
                                                            "https://git.example/"
                                                                    + fullName
                                                                    + ".git",
                                                            "sshUrl",
                                                            "git@git.example:" + fullName + ".git",
                                                            "defaultBranch",
                                                            "main",
                                                            "_private",
                                                            false))
                                    .toList());
            case "reachable-refused" ->
                    forge.answer(
                            "reachable", new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "repositories" ->
                    forge.answer(
                            "repositories",
                            List.of(
                                    make(Repository.class, "name", "app", "originalUrl", ""),
                                    make(
                                            Repository.class,
                                            "name",
                                            "mirror",
                                            "originalUrl",
                                            "https://origin.example/acme/mirror",
                                            "mirror",
                                            true)));
            case "repositories-missing" ->
                    forge.answer("repositories", new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "revision" ->
                    forge.answer(
                            "commits:fixture-org/fixture-repo",
                            List.of(make(Commit.class, "sha", SHA)));
            case "revision-empty" ->
                    forge.answer(
                            "commits:fixture-org/fixture-repo",
                            ForgejoException.refused(409, "Git Repository is empty."));
            case "revision-missing" ->
                    forge.answer(
                            "commits:fixture-org/fixture-repo",
                            new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "revision-rate-limited" ->
                    forge.answer(
                            "commits:fixture-org/fixture-repo", delayed(FailureKind.RATE_LIMITED));
            default -> {
                return false;
            }
        }
        return true;
    }

    private static boolean admin(final String name, final FakeForgejo forge) {
        switch (name) {
            case "deploy-keys" ->
                    forge.deployKeyPages(
                            page ->
                                    new Page<DeployKey>(
                                            page == 1 ? List.of(held(5)) : List.of(), false));
            case "deploy-keys-refused" ->
                    forge.deployKeyPages(
                            page -> new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "deploy-keys-missing" ->
                    forge.deployKeyPages(page -> new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "deploy-keys-rate-limited" ->
                    forge.deployKeyPages(page -> delayed(FailureKind.RATE_LIMITED));
            case "add-deploy-key-existing" ->
                    forge.deployKeyPages(
                            page ->
                                    new Page<DeployKey>(
                                            page == 1 ? List.of(held(5)) : List.of(), false));
            case "remove-deploy-key-already-gone" ->
                    forge.deletedKey(new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "create-repository-existing" -> existing(forge, true, List.of());
            case "add-deploy-key" -> forge.addedKey(held(100));
            case "add-deploy-key-lost-answer" ->
                    forge.addedKey(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "remove-deploy-key" -> {
                // The fake deletes any key.
            }
            case "create-repository" ->
                    forge.repository(new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .createdRepository(repository("fixture-org/fixture-new", "main"), null);
            case "create-repository-other-visibility" -> existing(forge, false, List.of());
            case "create-repository-not-empty" ->
                    existing(forge, true, List.of(make(Commit.class, "sha", SHA)));
            case "create-repository-missing-organization" ->
                    forge.repository(new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .createdRepository(
                                    new FakeForgejo.Failure(FailureKind.NOT_FOUND), null);
            default -> {
                return false;
            }
        }
        return true;
    }

    /** A repository of the name Porelo asks to make, with its visibility and commits. */
    private static void existing(
            final FakeForgejo forge, final boolean isPrivate, final List<Commit> commits) {
        forge.repository(
                make(
                        Repository.class,
                        "fullName",
                        "fixture-org/fixture-new",
                        "htmlUrl",
                        "https://forge.example/fixture-org/fixture-new",
                        "_private",
                        isPrivate));
        forge.answer("commits:fixture-org/fixture-new", commits);
    }

    private static FakeForgejo.Failure delayed(final FailureKind kind) {
        return new FakeForgejo.Failure(kind, Duration.ofSeconds(30));
    }

    private static OrganizationPermissions permissions() {
        return make(
                OrganizationPermissions.class,
                "isOwner",
                true,
                "isAdmin",
                true,
                "canRead",
                true,
                "canWrite",
                true);
    }

    private static List<Repository> manyRepositories(final int count) {
        return java.util.stream.IntStream.rangeClosed(1, count)
                .mapToObj(each -> make(Repository.class, "name", "repo-" + each))
                .toList();
    }

    private static DeployKey held(final long id) {
        return make(
                DeployKey.class, "id", id, "title", "host", "key", DEPLOY_KEY, "readOnly", true);
    }

    /** A listed pull request, from a fork unless that fork is gone. */
    private static PullRequest row(final boolean forkThere) {
        return make(
                PullRequest.class,
                "number",
                7L,
                "state",
                "open",
                "title",
                "Title 7",
                "user",
                user(1, "someone"),
                "head",
                make(
                        PRBranchInfo.class,
                        "sha",
                        SHA,
                        "ref",
                        // Forgejo names the head by its pull ref once the fork or branch is gone.
                        forkThere ? "feature/x" : "refs/pull/7/head",
                        "label",
                        "feature/x",
                        "repo",
                        forkThere ? headRepository("forker") : null),
                "base",
                make(PRBranchInfo.class, "ref", "main"),
                "createdAt",
                CREATED,
                "merged",
                false);
    }

    /** The repository a head branch lies in, owned by one account. */
    private static Repository headRepository(final String owner) {
        return make(
                Repository.class,
                "fullName",
                owner + "/fixture-repo",
                "htmlUrl",
                "https://forge.example/" + owner + "/fixture-repo",
                "owner",
                user(2, owner));
    }

    /** An open pull request from a branch of an owner's repository. */
    private static PullRequest fromFork(final long number, final String owner) {
        return make(
                PullRequest.class,
                "number",
                number,
                "state",
                "open",
                "head",
                make(PRBranchInfo.class, "ref", "porelo/t", "repo", headRepository(owner)),
                "base",
                make(PRBranchInfo.class, "ref", "main"));
    }

    /** Pull request 11 as someone opened it from a branch of the repository itself. */
    static PullRequest originPull() {
        return make(
                PullRequest.class,
                "number",
                11L,
                "state",
                "open",
                "merged",
                false,
                "user",
                user(1, "someone"),
                "createdAt",
                CREATED,
                "mergeBase",
                BASE,
                "head",
                make(
                        PRBranchInfo.class,
                        "ref",
                        "feature/x",
                        "label",
                        "feature/x",
                        "sha",
                        HEAD,
                        "repo",
                        headRepository("fixture-org")),
                "base",
                make(PRBranchInfo.class, "ref", "main", "sha", BASE));
    }

    /** An open pull request 11 to close, and the account the comment would be said as. */
    private static FakeForgejo commenting(final FakeForgejo forge) {
        return forge.user(user(3, "fixture-reviewer"))
                .pull(11, pull("open"))
                .issueComments(List.of())
                .closed(pull("closed"));
    }

    private static PullRequest pull(final String state) {
        return make(PullRequest.class, "number", 11L, "state", state, "merged", false);
    }
}
