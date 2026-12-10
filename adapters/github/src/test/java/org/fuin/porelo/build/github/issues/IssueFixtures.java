package org.fuin.porelo.build.github.issues;

import java.net.URI;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssuePullRequest;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.jspecify.annotations.Nullable;

/** What the read part's tests share: one call on the fakes and GitHub's records built plainly. */
final class IssueFixtures {

    static final String WEB = "https://github.com/";

    /** A token lent for one call; harmless text a leak would show. */
    static final String TOKEN = "lent-token-4a7c-marker";

    static final String ORG = "porelo-ai";

    static final String REPOSITORY = ORG + "/app";

    static final String PROJECT_ID = "PVT_1";

    static final String BOARD = WEB + "orgs/" + ORG + "/projects/1";

    static final String SCOPE = WEB + REPOSITORY;

    static final Instant UPDATED = Instant.parse("2026-11-30T08:15:00Z");

    static final Instant SET = Instant.parse("2026-11-29T10:00:00Z");

    static final GitHubGraphQl.PageInfo END = new GitHubGraphQl.PageInfo(false, null);

    private IssueFixtures() {}

    /** One call on the fakes, with its clients. */
    static final class Scene {

        final FakeGitHub rest = new FakeGitHub(WEB);

        final FakeGitHubProjects projects = new FakeGitHubProjects(rest.guard);

        {
            rest.itemList = projects::summaries;
        }

        final IssueCall call =
                new IssueCall(WEB, TOKEN, rest, projects, Instant.parse("2026-12-01T00:00:00Z"));

        /** Shows the project with its fields Status, Estimate, Note and GitHub's own Title. */
        Scene withBoard() {
            return withBoardChangedAt(UPDATED);
        }

        /** Shows the project as {@link #withBoard} does, as GitHub last changed it then. */
        Scene withBoardChangedAt(final Instant changed) {
            projects.projects.put(
                    ORG + "/1",
                    new GitHubGraphQl.ProjectFields(
                            PROJECT_ID,
                            "Plan",
                            changed,
                            List.of(
                                    new GitHubGraphQl.ProjectField(
                                            "F_title", "Title", "TITLE", List.of(), 1),
                                    new GitHubGraphQl.ProjectField(
                                            "F_status",
                                            "Status",
                                            "SINGLE_SELECT",
                                            List.of(
                                                    new GitHubGraphQl.FieldOption(
                                                            "O_todo", "Todo", null, null),
                                                    new GitHubGraphQl.FieldOption(
                                                            "O_done", "Done", null, null)),
                                            2),
                                    new GitHubGraphQl.ProjectField(
                                            "F_estimate", "Estimate", "NUMBER", List.of(), 3),
                                    new GitHubGraphQl.ProjectField(
                                            "F_note", "Note", "TEXT", List.of(), 4)),
                            END,
                            FakeGitHubProjects.COST));
            return this;
        }
    }

    /** An issue as GitHub's GraphQL reads show it, its parts set by a test. */
    static final class Built {

        String id;

        int number;

        String repository = REPOSITORY;

        Instant updatedAt = UPDATED;

        String title = "Read the board";

        @Nullable String body = "Body";

        String state = "OPEN";

        @Nullable String stateReason;

        @Nullable Instant closedAt;

        List<String> labels = List.of();

        GitHubGraphQl.PageInfo labelsPage = END;

        GitHubGraphQl.@Nullable IssueParent parent;

        List<GitHubGraphQl.IssueRef> children = List.of();

        GitHubGraphQl.PageInfo childrenPage = END;

        List<GitHubGraphQl.IssueRef> blockedBy = List.of();

        GitHubGraphQl.PageInfo blockedByPage = END;

        @Nullable String type;

        List<String> assignees = List.of();

        @Nullable String author;

        String authorAssociation = "NONE";

        List<GitHubGraphQl.IssueFieldOption> fieldOptions = List.of();

        Built(final String id, final int number) {
            this.id = id;
            this.number = number;
        }

        GitHubGraphQl.BoardIssue issue() {
            return new GitHubGraphQl.BoardIssue(
                    id,
                    number,
                    number,
                    title,
                    body,
                    state,
                    stateReason,
                    updatedAt,
                    repository,
                    labels,
                    parent,
                    new GitHubGraphQl.IssueRefs(children, childrenPage, children.size()),
                    new GitHubGraphQl.IssueRefs(blockedBy, blockedByPage, blockedBy.size()),
                    labelsPage,
                    type,
                    closedAt,
                    fieldOptions,
                    labels.size(),
                    assignees,
                    author,
                    authorAssociation);
        }
    }

    static GitHubGraphQl.IssueRef ref(final String id, final int number) {
        return new GitHubGraphQl.IssueRef(id, number, number, REPOSITORY);
    }

    static GitHubGraphQl.PageInfo more(final String cursor) {
        return new GitHubGraphQl.PageInfo(true, cursor);
    }

    static GitHubGraphQl.ItemValue option(final String fieldId, final String name) {
        return new GitHubGraphQl.ItemValue(fieldId, "O_" + name, name, null, null, SET);
    }

    static GitHubGraphQl.ItemValue number(final String fieldId, final double number) {
        return new GitHubGraphQl.ItemValue(fieldId, null, null, null, number, SET);
    }

    static GitHubGraphQl.ItemValue text(final String fieldId, final String text) {
        return new GitHubGraphQl.ItemValue(fieldId, null, null, text, null, SET);
    }

    static <T> GitHubGraphQl.ListPage<T> rest(final List<T> nodes) {
        return new GitHubGraphQl.ListPage<>(nodes, END, FakeGitHubProjects.COST);
    }

    static GitHubGraphQl.ProjectItem item(
            final GitHubGraphQl.BoardIssue issue, final List<GitHubGraphQl.ItemValue> values) {
        return new GitHubGraphQl.ProjectItem(
                "ITEM_" + issue.id(),
                false,
                java.time.Instant.parse("2026-12-09T10:00:00Z"),
                issue,
                values,
                END,
                values.size());
    }

    static GitHubGraphQl.IssueOnBoard onBoard(
            final GitHubGraphQl.BoardIssue issue, final List<GitHubGraphQl.ItemValue> values) {
        return new GitHubGraphQl.IssueOnBoard(
                issue, "ITEM_" + issue.id(), values, END, values.size(), false);
    }

    static GitHubGraphQl.IssueOnBoard offBoard(final GitHubGraphQl.BoardIssue issue) {
        return new GitHubGraphQl.IssueOnBoard(issue, null, List.of(), END, 0, false);
    }

    /** Builds a page's worth of items, each its own issue. */
    static List<GitHubGraphQl.ProjectItem> items(final int count) {
        final List<GitHubGraphQl.ProjectItem> items = new ArrayList<>();
        for (int number = 1; number <= count; number++) {
            items.add(item(new Built("I_" + number, number).issue(), List.of()));
        }
        return items;
    }

    /** An issue as REST reads it, opened by the login given. */
    static Issue restIssue(
            final String nodeId,
            final int number,
            final String author,
            final @Nullable AuthorAssociation association) {
        return Models.of(
                Issue.class,
                "nodeId",
                nodeId,
                "number",
                number,
                "htmlUrl",
                URI.create(WEB + REPOSITORY + "/issues/" + number),
                "state",
                "open",
                "title",
                "Read the board",
                "updatedAt",
                OffsetDateTime.ofInstant(UPDATED, ZoneOffset.UTC),
                "user",
                Models.of(SimpleUser.class, "login", author),
                "authorAssociation",
                association);
    }

    /** A pull request as REST lists it among a repository's issues. */
    static Issue restPull(final String nodeId, final int number) {
        return Models.of(
                Issue.class,
                "nodeId",
                nodeId,
                "number",
                number,
                "pullRequest",
                Models.of(IssuePullRequest.class));
    }
}
