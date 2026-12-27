package org.fuin.porelo.build.github;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.contract.AdapterDescribeContract;
import org.fuin.porelo.build.contract.AdapterContract;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.build.contract.ServiceValues;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** Exercises GitHub's adapter as an installed executable on the fakes of each published case. */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "starts the adapter by a shell script; the native check asks the program")
class GitHubContractTest extends AdapterContract {

    /** The cases that name a pull request's address and differ in nothing else. */
    private static final Set<String> PULL_ADDRESSES =
            Set.of(
                    "close-pull-request",
                    "close-pull-request-already-closed",
                    "close-pull-request-closed-comment",
                    "close-pull-request-comment",
                    "close-pull-request-comment-lost-answer",
                    "close-pull-request-comment-posted",
                    "close-pull-request-lost-answer",
                    "close-pull-request-missing",
                    "comments-cut-off",
                    "comments-held-bidi",
                    "comments-held-zero-width",
                    "comments-lines",
                    "comments-pending",
                    "list-pull-requests",
                    "list-pull-requests-fork-gone",
                    "post-bidi",
                    "post-file",
                    "post-general",
                    "post-line",
                    "post-lost-answer",
                    "post-mention",
                    "post-other-pull-request",
                    "post-suggestion",
                    "post-zero-width",
                    "pull-request-not-approved",
                    "pull-request-of-from",
                    "pull-request-open",
                    "pull-request-opened",
                    "pull-request-opened-fork",
                    "pull-request-opened-renamed-fork",
                    "pull-request-origin",
                    "reply",
                    "reply-lost-answer",
                    "reply-outdated",
                    "reply-unknown-thread",
                    "resolve-already-resolved",
                    "resolve-lost-answer",
                    "resolve-open",
                    "resolve-unknown-complete",
                    "resolve-unknown-partial",
                    "token-error",
                    "token-refused");

    private static final String BOARD = "orgs/fixture-org/projects/1";

    /** The issue the cases name. */
    private static final String ISSUE = "fixture-repo#1";

    private static final ServiceValues PULLS = ServiceValues.of(Map.of("pulls", "pull"));

    GitHubContractTest() {
        super(GitHubFakedAdapter.class, "github");
    }

    /**
     * Reading, opening, a reply, a new thread, resolving, listing, closing and forking pull
     * requests, never approving or merging; every directory read but an organization's
     * repositories, which GitHub's client does not list; deploy keys and repository creation.
     */
    @Override
    protected AdapterDescription declared() {
        return AdapterDescription.of(
                        "github",
                        List.of(
                                "https://<host>/",
                                "ssh://git@<host>/",
                                "https://github.com/",
                                "ssh://git@github.com/"),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "open",
                                "comment",
                                "thread-open",
                                "thread-resolve",
                                "account",
                                "sign-in",
                                "list",
                                "close",
                                "fork"),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"),
                        AdapterDescription.Service.of(
                                ForgeContracts.DIRECTORY,
                                List.of("token"),
                                "profile",
                                "keys",
                                "membership",
                                "reach",
                                "reachable",
                                "installation",
                                "revision",
                                "host-keys"),
                        AdapterDescription.Service.of(
                                ForgeContracts.ADMIN,
                                List.of("token"),
                                "deploy-keys",
                                "repository-create"),
                        AdapterDescription.Service.of(
                                IssuesContract.CONTRACT,
                                List.of("token"),
                                "read",
                                "unlisted",
                                "comments",
                                "labels",
                                "execute",
                                "attachments"))
                .withFacts(
                        new ForgeFacts(
                                List.of(".github/workflows/", ".github/actions/"),
                                List.of(new ForgeFacts.ApiAlias("github.com", "api.github.com")),
                                new ForgeFacts.RevocationHints(
                                        Map.of(
                                                "Iv",
                                                "on GitHub under Settings \u2192 Applications \u2192 Authorized GitHub Apps",
                                                "Ov",
                                                "on GitHub under Settings \u2192 Applications \u2192 Authorized OAuth Apps"),
                                        "on GitHub under Settings \u2192 Applications \u2192 Authorized GitHub Apps, or Authorized OAuth Apps"),
                                "settings/keys",
                                List.of(
                                        new ForgeFacts.KnownHost(
                                                "githubusercontent.com", "GitHub")),
                                "<login>.keys",
                                "<owner>/<repository>/settings/keys",
                                "refs/pull/<number>/head",
                                "x-access-token",
                                "GitHub"));
    }

    @Override
    protected ServiceValues serviceValues(final String name) {
        return switch (name) {
            case "keys-signing" -> ServiceValues.NONE.outcome("answered");
            case "profile-without-token" -> ServiceValues.NONE.outcome("open");
            // GitHub reads both without the token, so one it would refuse changes nothing.
            case "profile-refused", "keys-refused" -> ServiceValues.NONE.outcome("token-unused");
            case "reachable", "reachable-search" -> ServiceValues.NONE.outcome("named");
            case "comments-span" -> PULLS.outcome("lines");
            case "comments-outside-profile" -> PULLS.outcome("left-out");
            case "comments-outdated" -> PULLS.outcome("marked");
            case "post-lines" -> PULLS.outcome("written");
            case "sign-in", "sign-in-no-client" ->
                    ServiceValues.of(Map.of("authorization", "login/device/code", "scopes", ""))
                            .outcome("device");
            case "sign-in-refused" -> ServiceValues.of(Map.of("api", "api/v3"));
            case "reach", "reach-missing" ->
                    ServiceValues.of(
                            Map.of(
                                    "members", "Members: Read",
                                    "administration", "Administration: Read and write",
                                    "contents", "Contents: Read and write",
                                    "workflows", "Workflows: Read and write"));
            case "issues-schema" ->
                    ServiceValues.of(
                                    Map.of(
                                            "board",
                                            BOARD,
                                            "capabilities",
                                            List.of(
                                                    "issueTypes",
                                                    "severalAssignees",
                                                    "closeReasons",
                                                    "parents",
                                                    "childOrder",
                                                    "blockers",
                                                    "rank",
                                                    "unlisted",
                                                    "labelList",
                                                    "labelEdit"),
                                            "limits",
                                            Map.of(
                                                    "title", 256,
                                                    "body", 65_536,
                                                    "comment", 65_536,
                                                    "children", 100,
                                                    "blockers", 50,
                                                    "labels", 100,
                                                    "labelName", 50),
                                            "defaultLabels",
                                            List.of(
                                                    "accessibility",
                                                    "bug",
                                                    "documentation",
                                                    "duplicate",
                                                    "enhancement",
                                                    "good first issue",
                                                    "help wanted",
                                                    "invalid",
                                                    "question",
                                                    "wontfix"),
                                            "priority",
                                            Map.of(
                                                    "field",
                                                    "Priority",
                                                    "options",
                                                    Map.of(
                                                            "highest", "Urgent",
                                                            "high", "High",
                                                            "medium", "Medium",
                                                            "low", "Low"))))
                            .outcome("priority");
            case "reply-unknown-thread" -> PULLS.outcome("sent");
            case "issues-comments" ->
                    ServiceValues.of(
                            Map.of(
                                    "board",
                                    BOARD,
                                    "issue",
                                    ISSUE,
                                    "comment",
                                    FakedCase.WEB
                                            + "fixture-org/fixture-repo/issues/1#issuecomment-7"));
            // The fakes stand for an instance of its own, and only github.com takes attachments.
            case "issues-attach" ->
                    ServiceValues.of(
                                    Map.of(
                                            "board",
                                            BOARD,
                                            "issue",
                                            ISSUE,
                                            "file",
                                            "nowhere/plan.png"))
                            .outcome("unsupported");
            case "issues-fetch" ->
                    ServiceValues.of(
                                    Map.of(
                                            "board",
                                            BOARD,
                                            "issue",
                                            ISSUE,
                                            "attachment",
                                            "user-attachments/files/17/plan.png",
                                            "file",
                                            "nowhere/plan.png"))
                            .outcome("unsupported");
            case "issues-comments-refused", "issues-execute-refused" ->
                    ServiceValues.of(Map.of("board", BOARD, "issue", ISSUE));
            case "issues-named-missing" ->
                    ServiceValues.of(Map.of("board", BOARD, "missingIssue", "fixture-repo#99"));
            case "issues-named", "issues-execute", "issues-execute-conflict" ->
                    ServiceValues.of(names(Map.of("board", BOARD), "issue", 1));
            case "issues-unlisted" ->
                    ServiceValues.of(names(Map.of("board", BOARD), "otherIssue", 2));
            case "issues-whole-board", "issues-reload", "issues-changed-since" ->
                    ServiceValues.of(
                            names(names(Map.of("board", BOARD), "issue", 1), "otherIssue", 2));
            case String issues when issues.startsWith("issues-") ->
                    ServiceValues.of(Map.of("board", BOARD));
            default -> PULL_ADDRESSES.contains(name) ? PULLS : ServiceValues.NONE;
        };
    }

    /** Adds the four names an issue of the scene has on GitHub. */
    private static Map<String, Object> names(
            final Map<String, Object> values, final String issue, final int number) {
        final Map<String, Object> all = new java.util.HashMap<>(values);
        all.put(issue, "fixture-repo#" + number);
        all.put(issue + "SortKey", "fixture-repo#000000000" + number);
        all.put(issue + "ShortName", "#" + number);
        all.put(issue + "Mention", "fixture-org/fixture-repo#" + number);
        return all;
    }

    /** The answer the case's scene holds. */
    @Override
    protected @Nullable Object expectedBuildAnswer(final String name) {
        return GitHubScenes.scene(name, null).expected();
    }

    /**
     * Holds the describe, by the describe mode and over the socket, to {@link #declared()}, and
     * every function it leaves out to the typed answer, through the build API's describe contract.
     */
    @Test
    void theDescribeIsTheDeclaredOne() throws Exception {
        Files.createDirectories(Path.of("target"));
        final Path scratch = Files.createTempDirectory(Path.of("target"), "d-");
        try {
            AdapterDescribeContract.check(
                    JavaExecutable.write(scratch, GitHubReader.class),
                    declared(),
                    scratch,
                    List.of(IssuesContract.CONTRACT));
        } finally {
            try (Stream<Path> paths = Files.walk(scratch)) {
                for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }
}
