package org.fuin.porelo.build.github.tracker;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.jspecify.annotations.Nullable;

/**
 * A GitHub project on the fakes, read through {@link GitHubIssueTracker}: its fields Status (Todo,
 * Done), Estimate and Note, its items, and the issues GitHub reads by number or id.
 */
final class TrackerScene {

    static final String WEB = "https://github.com/";

    /** A token lent for the calls; harmless text a leak would show. */
    static final String TOKEN = "lent-token-9e2d-marker";

    static final String ORG = "porelo-ai";

    static final String REPOSITORY = ORG + "/app";

    static final String PROJECT_ID = "PVT_1";

    static final BoardRef BOARD = new BoardRef(WEB + "orgs/" + ORG + "/projects/1");

    static final Instant UPDATED = Instant.parse("2026-11-30T08:15:00Z");

    static final Instant SET = Instant.parse("2026-11-29T10:00:00Z");

    static final GitHubGraphQl.PageInfo END = new GitHubGraphQl.PageInfo(false, null);

    final FakeGitHub rest;

    final FakeGitHubProjects projects;

    /** The instance's web root, which the issues' addresses are on. */
    private final String web;

    final GitHubIssueTracker tracker;

    /** The calls and the pace the tracker was made with, for another process on its cache. */
    private final IssueCall.Maker calls;

    private final Pace pace;

    private final String token;

    private final String org;

    private final BoardRef board;

    /** The lines the caches logged, such as each hard refresh with its cause. */
    final List<String> logged = java.util.Collections.synchronizedList(new ArrayList<>());

    /** The folder of the board's cache. */
    private final Path cacheFolder;

    /** Repositories, as {@code owner/repo}, whose open issues GitHub does not show to the token. */
    final java.util.Set<String> hidden = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Shows the project.
     *
     * @param copies A test folder for the board's copies.
     */
    TrackerScene(final Path copies) {
        this(copies, Duration.ofMinutes(5));
    }

    /**
     * Shows the project to a tracker whose reads may take the time given.
     *
     * @param copies A test folder for the board's copies.
     * @param length How long a read may take.
     */
    TrackerScene(final Path copies, final Duration length) {
        this(copies.resolve("cache"), length, WEB, TOKEN, ORG, new FakeGitHub(WEB), null);
    }

    /**
     * Shows the project of an organization on fakes of the caller's.
     *
     * @param folder The folder of the board's cache.
     * @param length How long a read may take.
     * @param web The instance's web root.
     * @param token The token lent.
     * @param org The organization whose project 1 is shown.
     * @param rest The REST fake.
     * @param graph The GraphQL fake, or {@code null} for one of the scene's own.
     */
    TrackerScene(
            final Path folder,
            final Duration length,
            final String web,
            final String token,
            final String org,
            final FakeGitHub rest,
            final @Nullable FakeGitHubProjects graph) {
        this.rest = rest;
        this.projects = graph == null ? new FakeGitHubProjects(rest.guard) : graph;
        this.web = web;
        this.token = token;
        this.org = org;
        this.board = new BoardRef(web + "orgs/" + org + "/projects/1");
        // A look that sees the board just changed, so every poll here reads the board and lists.
        for (int look = 0; look < 64; look++) {
            projects.lookAnswers.add(() -> look(java.time.Instant.now()));
        }
        projects.projects.put(
                org + "/1",
                new GitHubGraphQl.ProjectFields(
                        PROJECT_ID,
                        "Plan",
                        UPDATED,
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
        projects.items.put(org + "/1", new ArrayList<>());
        final Object lock = new Object();
        // The pace times its waits by the system clock, so the calls' deadlines are on it too.
        final Clock clock = Clock.systemUTC();
        pace = new Pace();
        cacheFolder = folder;
        calls =
                new IssueCall.Maker(
                        at -> locked(GitHub.class, listing(rest), lock),
                        at -> locked(GitHubProjects.class, projects, lock),
                        length,
                        clock);
        tracker =
                new GitHubIssueTracker(
                        calls,
                        pace,
                        new Access(URI.create(web), token),
                        board,
                        Caches.inFolder(cacheFolder, logged::add));
    }

    /**
     * {@return a tracker of a new process on the same fakes and the same cache folder, as after a
     * restart}
     */
    GitHubIssueTracker restarted() {
        return new GitHubIssueTracker(
                calls,
                pace,
                new Access(URI.create(web), token),
                board,
                Caches.inFolder(cacheFolder, logged::add));
    }

    /** {@return a tracker of a new process on the same fakes and the caches given} */
    GitHubIssueTracker on(final Caches caches) {
        return new GitHubIssueTracker(
                calls, pace, new Access(URI.create(web), token), board, caches);
    }

    /**
     * {@return a tracker on the same fakes and the same cache folder that waits by a pace given}
     */
    GitHubIssueTracker paced(final Pace by) {
        return new GitHubIssueTracker(
                calls,
                by,
                new Access(URI.create(web), token),
                board,
                Caches.inFolder(cacheFolder, logged::add));
    }

    /** The fakes answer one request at a time, so reads made side by side are taken in turn. */
    static <T> T locked(final Class<T> type, final T target, final Object lock) {
        return type.cast(
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, arguments) -> {
                            synchronized (lock) {
                                try {
                                    final Object answer = method.invoke(target, arguments);
                                    // A client bound to a deadline is the same fake, still taken
                                    // in turn.
                                    return answer == target ? proxy : answer;
                                } catch (final InvocationTargetException e) {
                                    throw e.getCause();
                                }
                            }
                        }));
    }

    /** The REST fake, refusing the open issues of a hidden repository as GitHub does. */
    private GitHub listing(final GitHub target) {
        return (GitHub)
                Proxy.newProxyInstance(
                        GitHub.class.getClassLoader(),
                        new Class<?>[] {GitHub.class},
                        (proxy, method, arguments) -> {
                            if ((method.getName().equals("issues")
                                            || method.getName().equals("issuesIfChanged"))
                                    && hidden.contains(arguments[1] + "/" + arguments[2])) {
                                throw GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null);
                            }
                            try {
                                final Object answer = method.invoke(target, arguments);
                                return answer == target ? proxy : answer;
                            } catch (final InvocationTargetException e) {
                                throw e.getCause();
                            }
                        });
    }

    /**
     * Makes the quick check answer as GitHub would for a board that does not change: the project's
     * time, item count and fields as the scene holds them, and each repository's newest issue time
     * and open count.
     */
    void quiet() {
        projects.lookAnswers.clear();
        for (int look = 0; look < 64; look++) {
            projects.lookAnswers.add(this::quietLook);
        }
    }

    private GitHubGraphQl.Look quietLook() {
        return look(UPDATED);
    }

    /**
     * {@return the quick check's answer with the project's time given, its item count and fields as
     * the scene holds them, and each repository's newest issue time and open count}
     */
    private GitHubGraphQl.Look look(final java.time.Instant projectTime) {
        final Map<String, GitHubGraphQl.RepositoryMark> marks = new java.util.HashMap<>();
        rest.openIssues.forEach(
                (repository, issues) ->
                        marks.put(
                                repository,
                                new GitHubGraphQl.RepositoryMark(
                                        issues.stream()
                                                .map(i -> i.updatedAt().toInstant())
                                                .max(java.time.Instant::compareTo)
                                                .orElse(null),
                                        (int)
                                                issues.stream()
                                                        .filter(i -> "open".equals(i.state()))
                                                        .count())));
        return new GitHubGraphQl.Look(
                projectTime,
                projects.items.get(org + "/1").size(),
                projects.projects.get(org + "/1").fields(),
                false,
                marks,
                Map.of(),
                FakeGitHubProjects.COST,
                java.time.Instant.now());
    }

    /** Every request the fakes were asked, REST and GraphQL. */
    int requests() {
        return projects.calls.size() + rest.calls.size();
    }

    /** An issue as GitHub's GraphQL reads show it, its parts set by a test. */
    static final class Built {

        final String id;

        final int number;

        String repository = REPOSITORY;

        String title = "Read the board";

        String state = "OPEN";

        String body = "Body";

        List<String> labels = List.of();

        GitHubGraphQl.@Nullable IssueParent parent;

        List<GitHubGraphQl.IssueRef> children = List.of();

        /** Where GitHub's first page of its sub-issues ends, and how many it has in all. */
        GitHubGraphQl.PageInfo childrenPage = END;

        int childrenTotal = -1;

        List<GitHubGraphQl.IssueRef> blockedBy = List.of();

        /** Where GitHub's first page of its blockers ends, and how many it has in all. */
        GitHubGraphQl.PageInfo blockedByPage = END;

        int blockedByTotal = -1;

        @Nullable String type = "Task";

        List<String> assignees = List.of();

        java.time.Instant updated = UPDATED;

        /** When GitHub made it, as its REST reads give it. */
        java.time.Instant created = Instant.parse("2026-11-20T07:45:00Z");

        /** The organization's issue field values the issue holds, as GitHub's REST lists them. */
        List<org.fuin.porelo.forge.github.model.IssueFieldValue> own = List.of();

        /** The options of those that are selects, as GitHub's GraphQL reads show them. */
        List<GitHubGraphQl.IssueFieldOption> options = List.of();

        Built(final int number) {
            this.id = "I_" + number;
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
                    null,
                    updated,
                    repository,
                    labels,
                    parent,
                    new GitHubGraphQl.IssueRefs(
                            children,
                            childrenPage,
                            childrenTotal < 0 ? children.size() : childrenTotal),
                    new GitHubGraphQl.IssueRefs(
                            blockedBy,
                            blockedByPage,
                            blockedByTotal < 0 ? blockedBy.size() : blockedByTotal),
                    END,
                    type,
                    null,
                    options,
                    labels.size(),
                    assignees,
                    "alice",
                    "OWNER");
        }
    }

    static GitHubGraphQl.IssueRef ref(final int number) {
        return new GitHubGraphQl.IssueRef("I_" + number, number, number, REPOSITORY);
    }

    static GitHubGraphQl.ItemValue option(final String fieldId, final String name) {
        return new GitHubGraphQl.ItemValue(fieldId, "O_" + name, name, null, null, SET);
    }

    static GitHubGraphQl.ItemValue number(final String fieldId, final double number) {
        return new GitHubGraphQl.ItemValue(fieldId, null, null, null, number, SET);
    }

    /** {@return an issue's item with its values, as a page of the board shows it} */
    static GitHubGraphQl.ProjectItem item(
            final Built built, final GitHubGraphQl.ItemValue... values) {
        final GitHubGraphQl.BoardIssue issue = built.issue();
        return new GitHubGraphQl.ProjectItem(
                "ITEM_" + issue.id(),
                false,
                java.time.Instant.parse("2026-12-09T10:00:00Z"),
                issue,
                List.of(values),
                END,
                values.length);
    }

    /** Puts an issue on the board with its values, where every read of GitHub finds it. */
    void onBoard(final Built built, final GitHubGraphQl.ItemValue... values) {
        final GitHubGraphQl.BoardIssue issue = built.issue();
        projects.items.get(org + "/1").add(item(built, values));
        final GitHubGraphQl.IssueOnBoard on =
                new GitHubGraphQl.IssueOnBoard(
                        issue, "ITEM_" + issue.id(), List.of(values), END, values.length, false);
        projects.byNumber.put(built.repository + "#" + built.number, on);
        projects.onBoard.put(PROJECT_ID + " " + issue.id(), on);
        // GitHub lists every issue of a repository, an item's among them.
        rest.openIssues
                .computeIfAbsent(built.repository, r -> new ArrayList<>())
                .add(restIssue(built, web));
    }

    /** Keeps an issue off the board, open in its repository, where every read finds it. */
    void offBoard(final Built built) {
        final GitHubGraphQl.BoardIssue issue = built.issue();
        final GitHubGraphQl.IssueOnBoard off =
                new GitHubGraphQl.IssueOnBoard(issue, null, List.of(), END, 0, false);
        projects.byNumber.put(built.repository + "#" + built.number, off);
        projects.onBoard.put(PROJECT_ID + " " + issue.id(), off);
        rest.openIssues
                .computeIfAbsent(built.repository, r -> new ArrayList<>())
                .add(restIssue(built, web));
    }

    /** Opens a repository's list of open issues, with none yet. */
    void openList(final String repository) {
        rest.openIssues.computeIfAbsent(repository, r -> new ArrayList<>());
    }

    static org.fuin.porelo.forge.github.model.Issue restIssue(final Built built) {
        return restIssue(built, WEB);
    }

    private static org.fuin.porelo.forge.github.model.Issue restIssue(
            final Built built, final String web) {
        final GitHubGraphQl.@Nullable IssueParent parent = built.parent;
        final String type = built.type;
        return Models.of(
                org.fuin.porelo.forge.github.model.Issue.class,
                "type",
                type == null
                        ? null
                        : Models.of(
                                org.fuin.porelo.forge.github.model.IssueType.class,
                                "id",
                                1L,
                                "nodeId",
                                "IT_1",
                                "name",
                                type),
                "parentIssueUrl",
                parent == null
                        ? null
                        : URI.create(
                                "https://api.github.com/repos/"
                                        + parent.repository()
                                        + "/issues/"
                                        + parent.number()),
                "subIssuesSummary",
                Models.of(
                        org.fuin.porelo.forge.github.model.SubIssuesSummary.class,
                        "total",
                        built.children.size(),
                        "completed",
                        0,
                        "percentCompleted",
                        0),
                "issueDependenciesSummary",
                Models.of(
                        org.fuin.porelo.forge.github.model.IssueDependenciesSummary.class,
                        "blockedBy",
                        built.blockedBy.size(),
                        "blocking",
                        0,
                        "totalBlockedBy",
                        built.blockedBy.size()),
                "state",
                "OPEN".equals(built.state) ? "open" : "closed",
                "labels",
                built.labels.stream()
                        .map(
                                name ->
                                        Models.of(
                                                org.fuin.porelo.forge.github.model.IssueLabelsInner
                                                        .class,
                                                "name",
                                                name))
                        .toList(),
                "nodeId",
                built.id,
                "number",
                built.number,
                "htmlUrl",
                URI.create(web + built.repository + "/issues/" + built.number),
                "title",
                built.title,
                "body",
                built.body,
                "comments",
                0,
                "id",
                (long) built.number,
                "updatedAt",
                OffsetDateTime.ofInstant(built.updated, ZoneOffset.UTC),
                "createdAt",
                OffsetDateTime.ofInstant(built.created, ZoneOffset.UTC),
                "user",
                Models.of(SimpleUser.class, "login", "alice"),
                "authorAssociation",
                AuthorAssociation.OWNER,
                "issueFieldValues",
                built.own);
    }
}
