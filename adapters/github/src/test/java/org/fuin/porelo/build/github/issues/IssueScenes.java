package org.fuin.porelo.build.github.issues;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.build.github.FakeClients;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.forge.github.model.SimpleUser;

/** The issues service's contract cases on GitHub, as the fakes show them. */
public final class IssueScenes {

    private static final String ORG = "fixture-org";

    private static final String REPOSITORY = ORG + "/fixture-repo";

    private static final Instant UPDATED = Instant.parse("2026-11-30T08:15:00Z");

    private static final GitHubGraphQl.PageInfo END = new GitHubGraphQl.PageInfo(false, null);

    private IssueScenes() {}

    /**
     * Sets up the fakes of an issues service case.
     *
     * @param name The case's name.
     * @param clients The scene's fakes.
     * @return Whether the case is one of the issues service's.
     */
    public static boolean apply(final String name, final FakeClients clients) {
        switch (name) {
            case "issue-github" -> {
                clients.rest.issuesHeld.put(REPOSITORY + "#7", restIssue(FakedCase.WEB, 7));
                clients.projects.onBoard.put("I_7", offBoard(boardIssue("I_7", 7)));
            }
            case "issue-missing-github" -> {
                // GitHub knows no issue 404 in the repository.
            }
            case "issue-rate-limited-github" ->
                    clients.rest.failing.put(
                            "issue",
                            GitHubException.of(
                                    FailureKind.RATE_LIMITED,
                                    "the fake fails with RATE_LIMITED",
                                    Duration.ofSeconds(30)));
            case "labels-github",
                    "delete-label-github",
                    "delete-label-missing-github",
                    "update-label-github" ->
                    clients.rest.labelsHeld.add(
                            Models.of(
                                    Label.class,
                                    "name",
                                    "bug",
                                    "color",
                                    "d73a4a",
                                    "description",
                                    "Something is wrong"));
            case "board-github" -> {
                clients.projects.projects.put(ORG + "/1", fields());
                clients.projects.items.put(
                        ORG + "/1",
                        List.of(
                                new GitHubGraphQl.ProjectItem(
                                        "ITEM_I_7",
                                        false,
                                        boardIssue("I_7", 7),
                                        List.of(
                                                new GitHubGraphQl.ItemValue(
                                                        "F_status",
                                                        "O_todo",
                                                        "Todo",
                                                        null,
                                                        null,
                                                        UPDATED)),
                                        END,
                                        1)));
            }
            case "unlisted-github" -> {
                // The board holds nothing; the repository's one open issue is not on it.
                clients.projects.projects.put(ORG + "/1", fields());
                clients.projects.items.put(ORG + "/1", List.of());
                clients.rest.openIssues.put(REPOSITORY, List.of(restIssue(FakedCase.WEB, 8)));
                clients.projects.onBoard.put("PVT_1 I_8", offBoard(boardIssue("I_8", 8)));
            }
            case "board-issues-github" -> {
                clients.projects.projects.put(ORG + "/1", fields());
                clients.projects.byNumber.put(
                        REPOSITORY + "#7",
                        new GitHubGraphQl.IssueOnBoard(
                                boardIssue("I_7", 7),
                                "ITEM_I_7",
                                List.of(
                                        new GitHubGraphQl.ItemValue(
                                                "F_status", "O_todo", "Todo", null, null, UPDATED)),
                                END,
                                1,
                                false));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private static GitHubGraphQl.ProjectFields fields() {
        return new GitHubGraphQl.ProjectFields(
                "PVT_1",
                "Plan",
                UPDATED,
                List.of(
                        new GitHubGraphQl.ProjectField(
                                "F_status",
                                "Status",
                                "SINGLE_SELECT",
                                List.of(
                                        new GitHubGraphQl.FieldOption("O_todo", "Todo", null, null),
                                        new GitHubGraphQl.FieldOption(
                                                "O_done", "Done", null, null)),
                                2)),
                END,
                FakeGitHubProjects.COST);
    }

    private static GitHubGraphQl.BoardIssue boardIssue(final String id, final int number) {
        return new GitHubGraphQl.BoardIssue(
                id,
                number,
                number,
                "Read the board",
                "Body",
                "OPEN",
                null,
                UPDATED,
                REPOSITORY,
                List.of("bug"),
                null,
                new GitHubGraphQl.IssueRefs(List.of(), END, 0),
                new GitHubGraphQl.IssueRefs(List.of(), END, 0),
                END,
                "Task",
                null,
                List.of(),
                1,
                List.of("fixture-reviewer"),
                "fixture-reviewer",
                "MEMBER");
    }

    private static GitHubGraphQl.IssueOnBoard offBoard(final GitHubGraphQl.BoardIssue issue) {
        return new GitHubGraphQl.IssueOnBoard(issue, null, List.of(), END, 0, false);
    }

    private static Issue restIssue(final String web, final int number) {
        return Models.of(
                Issue.class,
                "nodeId",
                "I_" + number,
                "number",
                number,
                "htmlUrl",
                URI.create(web + REPOSITORY + "/issues/" + number),
                "state",
                "open",
                "title",
                "Read the board",
                "body",
                "Body",
                "updatedAt",
                OffsetDateTime.ofInstant(UPDATED, ZoneOffset.UTC),
                "user",
                Models.of(SimpleUser.class, "login", "fixture-reviewer"),
                "authorAssociation",
                AuthorAssociation.MEMBER);
    }
}
