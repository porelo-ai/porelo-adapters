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

    private static final String HEAD = "ddb2cdaa1ee183a0c5a021a6a9145a3b8a53a7cf";

    private static final String BASE = "80816f1cded6167373c9b41b162b5319de20eb20";

    private static final String SAID = "Superseded by a newer one.";

    private static final String PROBE = "core/probe";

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
            case "list-pull-requests-forgejo" -> forge.pulls(List.of(row(true)));
            case "list-pull-requests-fork-gone-forgejo" -> forge.pulls(List.of(row(false)));
            case "pull-request-origin-forgejo" ->
                    forge.only(PROBE)
                            .pull(11, originPull())
                            .reviews(List.of())
                            .user(user(3, "fixture-reviewer"));
            case "pull-request-of-from-forgejo" ->
                    forge.only(PROBE)
                            .repository(repository(PROBE, "main"))
                            .pulls(List.of(fromFork(3, "forker")));
            case "pull-request-opened-fork-forgejo" ->
                    forge.only(PROBE)
                            .repository(repository(PROBE, "main"))
                            .pulls(List.of(fromFork(3, "someone-else")))
                            .expect("createPull", "forker:porelo/t into main titled Fix the login")
                            .created(numbered(1L));
            case "pull-request-opened-renamed-fork-forgejo" ->
                    forge.repository(repository(PROBE, "main"))
                            .pulls(List.of(fromFork(3, "someone-else")))
                            .forks(
                                    List.of(
                                            FakeForgejo.forkOf("someone-else/probe", PROBE),
                                            FakeForgejo.forkOf("forker/probe-renamed", PROBE)))
                            .branch("porelo/t", branch(SHA, "Fix the login"))
                            .expect("createPull", "forker:porelo/t into main titled Fix the login")
                            .created(numbered(1L));
            case "pull-request-unforked-forgejo" ->
                    forge.only(PROBE)
                            .repository(repository(PROBE, "main"))
                            .pulls(List.of())
                            .forks(List.of(FakeForgejo.forkOf("someone-else/probe", PROBE)));
            case "close-pull-request-comment-forgejo" ->
                    commenting(forge).commentPosted(make(Comment.class, "body", SAID));
            case "close-pull-request-comment-lost-answer-forgejo" ->
                    commenting(forge)
                            .commentPosted(
                                    new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "close-pull-request-comment-posted-forgejo" ->
                    commenting(forge)
                            .issueComments(
                                    List.of(
                                            make(
                                                    Comment.class,
                                                    "body",
                                                    SAID,
                                                    "user",
                                                    user(3, "fixture-reviewer"))));
            case "close-pull-request-closed-comment-forgejo" ->
                    forge.user(user(3, "fixture-reviewer")).pull(11, pull("closed"));
            case "list-pull-requests-refused-forgejo" ->
                    forge.pulls(new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "list-pull-requests-missing-forgejo" ->
                    forge.pulls(new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "close-pull-request-forgejo" ->
                    forge.pull(11, pull("open")).closed(pull("closed"));
            case "close-pull-request-lost-answer-forgejo" ->
                    forge.pull(11, pull("open"))
                            .closed(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "fork-missing-forgejo" ->
                    forge.user(user(3, "fixture-reviewer"))
                            .repository(
                                    "fixture-reviewer/probe",
                                    new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .forked(new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "fork-forgejo", "fork-rate-limited-forgejo", "fork-lost-answer-forgejo" ->
                    forge.user(user(3, "fixture-reviewer"))
                            .repository(
                                    "fixture-reviewer/probe",
                                    new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .forked(
                                    switch (name) {
                                        case "fork-rate-limited-forgejo" ->
                                                delayed(FailureKind.RATE_LIMITED);
                                        case "fork-lost-answer-forgejo" ->
                                                new FakeForgejo.Failure(
                                                        FailureKind.WRITE_OUTCOME_UNKNOWN);
                                        default -> forkOf("fixture-reviewer/probe", "core/probe");
                                    });
            case "fork-existing-forgejo" ->
                    forge.user(user(3, "fixture-reviewer"))
                            .repository(
                                    "fixture-reviewer/probe",
                                    forkOf("fixture-reviewer/probe", "core/probe"));
            case "fork-renamed-forgejo" ->
                    forge.user(user(3, "fixture-reviewer"))
                            .forks(
                                    List.of(
                                            FakeForgejo.forkOf(
                                                    "fixture-reviewer/probe-renamed", PROBE)));
            case "close-pull-request-missing-forgejo" ->
                    forge.pull(11, new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "close-pull-request-already-closed-forgejo" -> forge.pull(11, pull("closed"));
            case "list-pull-requests-rate-limited-forgejo" ->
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
            case "profile-forgejo" ->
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
            case "profile-missing-forgejo" ->
                    forge.answer("profile:nobody", new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "profile-without-token-forgejo", "keys-signing-forgejo" -> {
                // Refused before any request.
            }
            case "keys-forgejo" ->
                    forge.answer("plain:octo", List.of("ssh-ed25519 " + KEY + " laptop"));
            case "keys-missing-forgejo" ->
                    forge.answer("plain:nobody", new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "membership-forgejo" -> forge.answer("permissions", permissions());
            case "membership-missing-organization-forgejo" ->
                    forge.answer("permissions", new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "membership-none-forgejo" ->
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
            case "membership-refused-forgejo" ->
                    forge.answer(
                            "permissions", new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "reach-refused-forgejo" ->
                    forge.user(new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "reach-missing-forgejo" ->
                    forge.user(user(7, "me"))
                            .answer("permissions", permissions())
                            .answer(
                                    "organization",
                                    ForgejoException.refused(
                                            403,
                                            "token does not have at least one of required"
                                                    + " scope(s): [write:organization]"))
                            .repository(repository("acme/app", "main"));
            case "profile-refused-forgejo" ->
                    forge.answer(
                            "profile:octo",
                            new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "keys-refused-forgejo" ->
                    forge.answer(
                            "keys:octo", new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "repositories-second-page-forgejo" ->
                    forge.answer("repositories", manyRepositories(51));
            case "reach-forgejo" ->
                    forge.user(user(7, "me"))
                            .answer("permissions", permissions())
                            .answer("organization", make(Organization.class))
                            .repository(repository("acme/app", "main"));
            case "reachable-forgejo", "reachable-search-forgejo" ->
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
            case "reachable-second-page-forgejo" ->
                    forge.answer(
                            "reachable",
                            java.util.stream.IntStream.rangeClosed(1, 51)
                                    .mapToObj(
                                            each ->
                                                    make(
                                                            Repository.class,
                                                            "fullName",
                                                            "acme/repo-" + each,
                                                            "cloneUrl",
                                                            "https://git.example/acme/repo-"
                                                                    + each
                                                                    + ".git",
                                                            "_private",
                                                            false))
                                    .toList());
            case "reachable-refused-forgejo" ->
                    forge.answer(
                            "reachable", new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "repositories-forgejo" ->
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
            case "repositories-missing-forgejo" ->
                    forge.answer("repositories", new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "revision-forgejo" ->
                    forge.answer(
                            "commits:fixture-org/fixture-repo",
                            List.of(make(Commit.class, "sha", SHA)));
            case "revision-empty-forgejo" ->
                    forge.answer(
                            "commits:fixture-org/fixture-repo",
                            ForgejoException.refused(409, "Git Repository is empty."));
            case "revision-missing-forgejo" ->
                    forge.answer(
                            "commits:fixture-org/fixture-repo",
                            new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "revision-rate-limited-forgejo" ->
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
            case "deploy-keys-forgejo" ->
                    forge.deployKeyPages(
                            page ->
                                    new Page<DeployKey>(
                                            page == 1 ? List.of(held(5)) : List.of(), false));
            case "deploy-keys-refused-forgejo" ->
                    forge.deployKeyPages(
                            page -> new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
            case "deploy-keys-missing-forgejo" ->
                    forge.deployKeyPages(page -> new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "deploy-keys-rate-limited-forgejo" ->
                    forge.deployKeyPages(page -> delayed(FailureKind.RATE_LIMITED));
            case "add-deploy-key-existing-forgejo" ->
                    forge.deployKeyPages(
                            page ->
                                    new Page<DeployKey>(
                                            page == 1 ? List.of(held(5)) : List.of(), false));
            case "remove-deploy-key-already-gone-forgejo" ->
                    forge.deletedKey(new FakeForgejo.Failure(FailureKind.NOT_FOUND));
            case "create-repository-existing-forgejo" -> existing(forge, true, List.of());
            case "add-deploy-key-forgejo" -> forge.addedKey(held(77));
            case "add-deploy-key-lost-answer-forgejo" ->
                    forge.addedKey(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
            case "remove-deploy-key-forgejo" -> {
                // The fake deletes any key.
            }
            case "create-repository-forgejo" ->
                    forge.repository(new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                            .createdRepository(repository("fixture-org/fixture-new", "main"), null);
            case "create-repository-other-visibility-forgejo" -> existing(forge, false, List.of());
            case "create-repository-not-empty-forgejo" ->
                    existing(forge, true, List.of(make(Commit.class, "sha", SHA)));
            case "create-repository-missing-organization-forgejo" ->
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
                owner + "/probe",
                "htmlUrl",
                "https://forge.example/" + owner + "/probe",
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
    private static PullRequest originPull() {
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
                        headRepository("core")),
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
