package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.GitHubClients;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.CursorPage;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.GitHubThreads;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.ProjectItemSummary;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reads a board of the operator's size through the adapter as the planner does, on fakes that count
 * each request and move a clock of their own by its cost, never sleeping: 1.4 s for every request,
 * a 304 included, as measured on the operator's connection, and 1 s more for each 850 KB it
 * answers, so a REST page of 100 items costs 2.4 s. Answers are sized by entry: a REST item 8.5 KB,
 * an issue 6 KB by REST or GraphQL, anything else 1 KB a response. The figures are written to
 * {@code target/simulation/board-scale.md} and bounded.
 */
class BoardScaleSimulationTest {

    private static final Instant START = Instant.parse("2026-12-08T12:00:00Z");

    private static final String WEB = IssueFixtures.WEB;

    private static final String TOKEN = IssueFixtures.TOKEN;

    private static final String ORG = IssueFixtures.ORG;

    private static final String BOARD = IssueFixtures.BOARD;

    private static final ForgeAccess ACCESS = new ForgeAccess(WEB, TOKEN);

    private static final List<String> REPOSITORIES =
            List.of(
                    "porelo-project",
                    "porelo",
                    "porelo-frontend",
                    "porelo-connections",
                    "porelo-message-sluice",
                    "porelo-message-matrix",
                    "porelo-claude-code",
                    "porelo-pi",
                    "porelo-omp",
                    "porelo-codex",
                    "porelo-agy",
                    "porelo-buildtools",
                    "porelo-parent",
                    "porelo-adapters",
                    "porelo-forge-clients",
                    "porelo-ecosystems",
                    "porelo-intellij",
                    "porelo-host",
                    "porelo-ai.github.io",
                    "porelo-mcp",
                    "porelo-planner");

    private static final int ITEMS = 3_500;

    private static final long LATENCY_MILLIS = 1_400;

    private static final long BYTES_PER_SECOND = 850_000;

    private static final long REST_ITEM = 8_500;

    private static final long ISSUE = 6_000;

    private static final long RESPONSE = 1_000;

    /** A clock the fakes move. */
    static final class Moving extends Clock {

        private Instant now = START;

        void pass(final Duration time) {
            now = now.plus(time);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** What the fakes were asked, since a mark. */
    record Figures(int rest, int graphQl, int notModified, long bytes, Duration time) {

        Figures minus(final Figures before) {
            return new Figures(
                    rest - before.rest,
                    graphQl - before.graphQl,
                    notModified - before.notModified,
                    bytes - before.bytes,
                    time.minus(before.time));
        }

        String row(final String name) {
            return String.format(
                    java.util.Locale.ROOT,
                    "| %s | %d | %d | %d | %d | %.1f MB | %.1f s |",
                    name,
                    rest + graphQl,
                    rest,
                    graphQl,
                    notModified,
                    bytes / 1_000_000.0,
                    time.toMillis() / 1000.0);
        }
    }

    private final Moving clock = new Moving();

    private int rest;

    private int graphQl;

    private int notModified;

    private long bytes;

    private Duration spent = Duration.ZERO;

    /**
     * The time of the requests of the board's REST item list read beside its walk: a chain of its
     * own, which the read waits on only where it is longer.
     */
    private Duration beside = Duration.ZERO;

    private final FakeGitHub fakeRest = new FakeGitHub(WEB);

    private final FakeGitHubProjects fakeProjects = new FakeGitHubProjects(fakeRest.guard);

    /** The board's items as REST lists them, and a version per item a change raises. */
    private final List<ProjectItemSummary> restItems = new ArrayList<>();

    private final int[] versions = new int[ITEMS];

    private final GitHub restClient = proxy(GitHub.class, fakeRest, false);

    private final GitHubProjects projectsClient = proxy(GitHubProjects.class, fakeProjects, true);

    /**
     * Where this run keeps its board copies and list tokens: never the build's shared cache, where
     * a file an earlier run left holds a board other than this run's fake and is taken on.
     */
    @TempDir static Path files;

    private final GitHubIssues reader = issues();

    /** The issues service wired as the adapter's reader wires it, on this test's fakes. */
    private GitHubIssues issues() {
        final GitHubClients made = clients();
        final Pace pace = new Pace(clock, LimitFactors.DEFAULT);
        final Path own = files.resolve(java.util.UUID.randomUUID().toString());
        return new GitHubIssues(
                new IssueCall.Maker(
                        made::forWeb,
                        made::projectsForWeb,
                        LimitFactors.DEFAULT.services(Duration.ofSeconds(300)),
                        clock),
                pace,
                new BoardChanges(pace, new ListMarkFiles(own.resolve("lists"))),
                System.err::println,
                new BoardCopyFiles(own.resolve("boards")));
    }

    private final Map<String, String> rows = new LinkedHashMap<>();

    private final Map<String, Figures> figures = new LinkedHashMap<>();

    private GitHubClients clients() {
        return new GitHubClients() {
            @Override
            public GitHub forApi(final String address) {
                return restClient;
            }

            @Override
            public GitHub forWeb(final String address) {
                return restClient;
            }

            @Override
            public GitHubThreads threadsForWeb(final String address) {
                throw new UnsupportedOperationException("threads");
            }

            @Override
            public GitHubProjects projectsForWeb(final String address) {
                return projectsClient;
            }
        };
    }

    private Figures now() {
        return new Figures(rest, graphQl, notModified, bytes, spent);
    }

    @SuppressWarnings("unchecked")
    private <T> T proxy(final Class<T> type, final Object fake, final boolean isGraphQl) {
        return (T)
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (self, method, arguments) -> {
                            final String name = method.getName();
                            if (name.equals("within") || name.equals("withMostAnswerBytes")) {
                                return self;
                            }
                            if (method.getDeclaringClass() == Object.class
                                    || name.equals("guard")) {
                                return call(method, fake, arguments);
                            }
                            Object answer = null;
                            try {
                                answer =
                                        name.equals("projectItemsIfChanged")
                                                ? items(arguments)
                                                : call(method, fake, arguments);
                                return answer;
                            } finally {
                                count(isGraphQl, answer);
                            }
                        });
    }

    private static @Nullable Object call(
            final Method method, final Object fake, final @Nullable Object[] arguments)
            throws Throwable {
        try {
            return method.invoke(fake, arguments);
        } catch (final InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private synchronized void count(final boolean isGraphQl, final @Nullable Object answer) {
        if (isGraphQl) {
            graphQl++;
        } else {
            rest++;
        }
        if (answer instanceof Conditional<?> conditional && !conditional.changed()) {
            notModified++;
        }
        final long size = size(answer);
        bytes += size;
        final Duration cost = Duration.ofMillis(LATENCY_MILLIS + size * 1000 / BYTES_PER_SECOND);
        if (!BoardCopies.LIST_THREAD.equals(Thread.currentThread().getName())) {
            spent = spent.plus(cost);
            clock.pass(cost);
        } else {
            beside = beside.plus(cost);
        }
    }

    private static long size(final @Nullable Object answer) {
        if (answer instanceof Conditional<?> conditional) {
            return conditional.changed() ? size(conditional.value()) : 0;
        }
        final List<?> entries;
        if (answer instanceof CursorPage<?> page) {
            entries = page.items();
        } else if (answer instanceof Page<?> page) {
            entries = page.items();
        } else if (answer instanceof GitHubGraphQl.ProjectItems page) {
            entries = page.items();
        } else if (answer instanceof GitHubGraphQl.IssueBoard board) {
            entries = board.issues();
        } else if (answer instanceof GitHubGraphQl.ListPage<?> page) {
            entries = page.nodes();
        } else if (answer instanceof List<?> list) {
            entries = list;
        } else {
            return RESPONSE;
        }
        long size = RESPONSE;
        for (final Object entry : entries) {
            size +=
                    entry instanceof ProjectItemSummary
                            ? REST_ITEM
                            : entry instanceof Issue
                                            || entry instanceof GitHubGraphQl.ProjectItem
                                            || entry instanceof GitHubGraphQl.IssueOnBoard
                                    ? ISSUE
                                    : 500;
        }
        return size;
    }

    /** Answers a page of the board's REST items, tagged by the versions of the items on it. */
    private Conditional<CursorPage<ProjectItemSummary>> items(final @Nullable Object[] arguments) {
        final String after = (String) arguments[3];
        final int perPage = (Integer) arguments[4];
        final String etag = (String) arguments[arguments.length - 1];
        final int from = after == null ? 0 : Integer.parseInt(after.substring(1));
        final int to = Math.min(restItems.size(), from + perPage);
        int version = 0;
        for (int at = from; at < to; at++) {
            version += versions[at];
        }
        final String tag = "W/\"items-" + from + "-" + to + "-v" + version + "\"";
        if (tag.equals(etag)) {
            return new Conditional<>(null, etag, false, null, null);
        }
        return new Conditional<>(
                new CursorPage<>(
                        List.copyOf(restItems.subList(from, to)),
                        to < restItems.size() ? "c" + to : null),
                tag,
                true,
                null,
                null);
    }

    /** The open issues of each repository, all on the board, as many as the board's spread. */
    private static int open(final int repository) {
        return switch (repository) {
            case 0 -> 120;
            case 1 -> 100;
            case 2 -> 60;
            default -> 18;
        };
    }

    /** Shows the board's fields as GitHub last changed the board at the time given. */
    private void fields(final Instant changed) {
        fakeProjects.projects.put(
                ORG + "/1",
                new GitHubGraphQl.ProjectFields(
                        IssueFixtures.PROJECT_ID,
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
                                        "F_estimate", "Estimate", "NUMBER", List.of(), 3)),
                        IssueFixtures.END,
                        FakeGitHubProjects.COST));
    }

    /** {@return how many pages of a hundred the board's items fill} */
    private static int itemPages() {
        return (ITEMS + 99) / 100;
    }

    /** {@return how many pages the board's REST item list fills, as its delta walks it} */
    private static int listPages() {
        return (ITEMS + BoardDeltas.PAGE - 1) / BoardDeltas.PAGE;
    }

    /** How many pages the repositories' open issues fill, all together. */
    private int openPages;

    private void board() {
        new IssueFixtures.Scene(); // the fixtures' constants
        fields(IssueFixtures.UPDATED);
        final List<GitHubGraphQl.ProjectItem> graphQlItems = new ArrayList<>();
        final int perRepository = ITEMS / REPOSITORIES.size();
        for (int repository = 0; repository < REPOSITORIES.size(); repository++) {
            final String name = ORG + "/" + REPOSITORIES.get(repository);
            final int count =
                    repository == REPOSITORIES.size() - 1
                            ? ITEMS - perRepository * repository
                            : perRepository;
            final List<Issue> open = new ArrayList<>();
            for (int number = 1; number <= count; number++) {
                final String id = "I_" + repository + "_" + number;
                final boolean isOpen = number <= open(repository);
                final IssueFixtures.Built built = new IssueFixtures.Built(id, number);
                built.state = isOpen ? "OPEN" : "CLOSED";
                final GitHubGraphQl.BoardIssue issue = built.issue();
                final List<GitHubGraphQl.ItemValue> values =
                        List.of(IssueFixtures.option("F_status", isOpen ? "Todo" : "Done"));
                graphQlItems.add(IssueFixtures.item(issue, values));
                fakeProjects.onBoard.put(id, IssueFixtures.onBoard(issue, values));
                restItems.add(
                        new ProjectItemSummary(
                                "ITEM_" + id,
                                IssueFixtures.UPDATED,
                                false,
                                "Issue",
                                new ProjectItemSummary.IssueSummary(
                                        id,
                                        name,
                                        number,
                                        IssueFixtures.UPDATED,
                                        isOpen ? "open" : "closed",
                                        0,
                                        0),
                                List.of()));
                if (isOpen) {
                    open.add(IssueFixtures.restIssue(id, number, "someone", null));
                }
            }
            fakeRest.openIssues.put(name, open);
            final List<FakeGitHub.TaggedPage> pages = new ArrayList<>();
            for (int page = 0; page * 100 < open.size(); page++) {
                pages.add(
                        new FakeGitHub.TaggedPage(
                                "W/\"open-" + repository + "-" + page + "\"",
                                Math.min(100, open.size() - page * 100)));
            }
            fakeRest.openIssuePages.put(name, pages);
            openPages += pages.size();
        }
        fakeProjects.items.put(ORG + "/1", graphQlItems);
    }

    private static String scope(final int repository) {
        return WEB + ORG + "/" + REPOSITORIES.get(repository);
    }

    /** Reads one side of the board to its last page; answers the token of its last page. */
    private @Nullable String read(
            final String scope,
            final BoardSide which,
            final @Nullable String since,
            final @Nullable IssuePage first) {
        IssuePage page =
                first != null
                        ? first
                        : reader.board(
                                ACCESS,
                                scope,
                                which,
                                which == BoardSide.BOARD ? null : BOARD,
                                null,
                                since);
        while (page.cursor() != null) {
            page =
                    reader.board(
                            ACCESS,
                            scope,
                            which,
                            which == BoardSide.BOARD ? null : BOARD,
                            page.cursor(),
                            null);
        }
        return page.changes();
    }

    private void measure(final String name, final Runnable run) {
        final Figures before = now();
        final Duration besideBefore = beside;
        String outcome = "";
        try {
            run.run();
        } catch (final RuntimeException e) {
            outcome = " (refused: " + e.getClass().getSimpleName() + ")";
        }
        final Figures counted = now().minus(before);
        final Duration aside = beside.minus(besideBefore);
        // The two chains run side by side: the read takes the longer.
        final Figures after =
                new Figures(
                        counted.rest(),
                        counted.graphQl(),
                        counted.notModified(),
                        counted.bytes(),
                        aside.compareTo(counted.time()) > 0 ? aside : counted.time());
        figures.put(name, after);
        rows.put(name, after.row(name + outcome));
    }

    @Test
    void aBoardOfTheOperatorsSizeIsReadAndPolledWithinItsBounds() throws IOException {
        board();
        final Map<Integer, String> held = new LinkedHashMap<>();
        final String[] boardToken = new String[1];

        measure(
                "Whole read: 21 x Board UNLISTED (no token), then Board BOARD (no token)",
                () -> {
                    for (int repository = 0; repository < REPOSITORIES.size(); repository++) {
                        held.put(
                                repository,
                                read(scope(repository), BoardSide.UNLISTED, null, null));
                    }
                    boardToken[0] = read(BOARD, BoardSide.BOARD, null, null);
                });
        clock.pass(Duration.ofMinutes(5));
        measure(
                "Poll, nothing changed: Board BOARD (token), 21 x Board UNLISTED (token)",
                () -> {
                    final IssuePage probe =
                            reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, boardToken[0]);
                    assertThat(probe.unchanged()).as("the board unchanged").isTrue();
                    for (int repository = 0; repository < REPOSITORIES.size(); repository++) {
                        final IssuePage page =
                                reader.board(
                                        ACCESS,
                                        scope(repository),
                                        BoardSide.UNLISTED,
                                        BOARD,
                                        null,
                                        held.get(repository));
                        assertThat(page.unchanged())
                                .as(REPOSITORIES.get(repository) + " unchanged")
                                .isTrue();
                    }
                });
        // Within the ten minutes after the whole read's check, so the change alone is measured.
        clock.pass(Duration.ofMinutes(2));
        // One Status set: its item page's tag, the item's and the board's time move, as GitHub
        // moves them all.
        versions[1_234]++;
        final List<GitHubGraphQl.ProjectItem> onBoard = fakeProjects.items.get(ORG + "/1");
        final GitHubGraphQl.ProjectItem set = onBoard.get(1_234);
        onBoard.set(
                1_234,
                new GitHubGraphQl.ProjectItem(
                        set.id(),
                        set.archived(),
                        java.time.Instant.parse("2026-12-09T10:00:00Z"),
                        set.issue(),
                        List.of(
                                new GitHubGraphQl.ItemValue(
                                        "F_status", "O_Done", "Done", null, null, clock.instant())),
                        set.valuesPage(),
                        set.valueCount()));
        fakeProjects.itemUpdatedAt.put(set.id(), clock.instant());
        final ProjectItemSummary listed = restItems.get(1_234);
        restItems.set(
                1_234,
                new ProjectItemSummary(
                        listed.id(),
                        clock.instant(),
                        listed.archived(),
                        listed.contentType(),
                        listed.issue(),
                        List.of(
                                new ProjectItemSummary.ValueSummary(
                                        1, "single_select", "O_Done", null, null))));
        fields(clock.instant());
        measure(
                "Poll, one Status changed: Board BOARD (token) changed, 21 x UNLISTED (token),"
                        + " rest of BOARD",
                () -> {
                    final IssuePage probe =
                            reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, boardToken[0]);
                    assertThat(probe.unchanged()).as("the board changed").isFalse();
                    for (int repository = 0; repository < REPOSITORIES.size(); repository++) {
                        held.put(
                                repository,
                                read(
                                        scope(repository),
                                        BoardSide.UNLISTED,
                                        held.get(repository),
                                        null));
                    }
                    boardToken[0] = read(BOARD, BoardSide.BOARD, null, probe);
                });

        // Each function once, on the same process, five minutes after the call before it.
        clock.pass(Duration.ofMinutes(5));
        measure("board BOARD, no token, all pages", () -> read(BOARD, BoardSide.BOARD, null, null));
        clock.pass(Duration.ofMinutes(5));
        measure(
                "board BOARD, token, unchanged",
                () -> reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, boardToken[0]));
        clock.pass(Duration.ofMinutes(5));
        measure(
                "board UNLISTED porelo-project, no token, all pages",
                () -> read(scope(0), BoardSide.UNLISTED, null, null));
        clock.pass(Duration.ofMinutes(5));
        measure(
                "board UNLISTED porelo-project, token, unchanged",
                () -> reader.board(ACCESS, scope(0), BoardSide.UNLISTED, BOARD, null, held.get(0)));
        functions();

        final StringBuilder table = new StringBuilder();
        table.append("| Case | Requests | REST | GraphQL | of them 304 | From GitHub | Time |\n");
        table.append("|---|---|---|---|---|---|---|\n");
        rows.values().forEach(row -> table.append(row).append('\n'));
        final Path out = Path.of("target", "simulation", "board-scale.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, table, StandardCharsets.UTF_8);

        assertThat(figures.get(rows.keySet().iterator().next()))
                .as("a whole read: the board's items walked once, each repository's issues once")
                .satisfies(
                        whole -> {
                            assertThat(whole.time()).isLessThan(Duration.ofSeconds(130));
                            // The item pages, the REST item list's pages read beside them for
                            // the tags of later deltas, each repository's open issues' pages,
                            // and five.
                            assertThat(whole.rest() + whole.graphQl())
                                    .isLessThanOrEqualTo(itemPages() + listPages() + openPages + 5);
                        });
        assertThat(
                        figures.get(
                                "Poll, one Status changed: Board BOARD (token) changed, 21 x"
                                        + " UNLISTED (token), rest of BOARD"))
                .as(
                        "a poll with one change: what each look costs, the item list's pages"
                                + " asked by their tags, and five")
                .satisfies(
                        change ->
                                assertThat(change.rest() + change.graphQl())
                                        .isLessThanOrEqualTo(
                                                1 + listPages() + REPOSITORIES.size() + 5));
        assertThat(figures.get("board BOARD, token, unchanged"))
                .as("a poll whose copy is due for its check: the stamps' pages, the look, and five")
                .satisfies(
                        due ->
                                assertThat(due.rest() + due.graphQl())
                                        .isLessThanOrEqualTo(itemPages() + 1 + 5));
        assertThat(figures.get("board BOARD, no token, all pages"))
                .as(
                        "a whole read after a change, whose copy was made before the board's time"
                                + " settled: at most a whole read's item pages, and five")
                .satisfies(
                        read ->
                                assertThat(read.rest() + read.graphQl())
                                        .isLessThanOrEqualTo(itemPages() + 5));
        assertThat(
                        figures.get(
                                "Poll, nothing changed: Board BOARD (token), 21 x Board UNLISTED"
                                        + " (token)"))
                .as("a poll with nothing changed")
                .satisfies(
                        poll -> {
                            assertThat(poll.time()).isLessThan(Duration.ofSeconds(35));
                            // The board's fields once, and each repository's open issues once.
                            assertThat(poll.rest() + poll.graphQl()).isLessThanOrEqualTo(25);
                            assertThat(poll.bytes()).isLessThan(1_000_000);
                        });
    }

    /** Every other function the planner calls, once each on a repository and the board. */
    private void functions() {
        final String app = IssueFixtures.REPOSITORY;
        final String reference = app + "#7";
        fakeRest.issuesHeld.put(reference, IssueFixtures.restIssue("I_app_7", 7, "someone", null));
        final GitHubGraphQl.BoardIssue seven = new IssueFixtures.Built("I_app_7", 7).issue();
        fakeProjects.onBoard.put("I_app_7", IssueFixtures.offBoard(seven));
        for (int index = 0; index < 30; index++) {
            fakeRest.labelsHeld.add(
                    Models.of(Label.class, "name", "label-" + index, "color", "d73a4a"));
        }
        for (int index = 0; index < 40; index++) {
            fakeRest.issueComments.add(
                    Models.of(IssueComment.class, "id", 1000L + index, "body", "comment"));
        }
        run("issue", () -> reader.issue(ACCESS, reference));
        run(
                "boardIssues (10 references)",
                () -> {
                    final List<String> references = new ArrayList<>();
                    for (int number = 1; number <= 10; number++) {
                        references.add(ORG + "/" + REPOSITORIES.get(0) + "#" + number);
                    }
                    return reader.boardIssues(ACCESS, BOARD, references);
                });
        run(
                "create",
                () ->
                        reader.create(
                                ACCESS,
                                WEB + app,
                                new NewIssue(
                                        "A title", "A body", null, List.of(), List.of(), Map.of(),
                                        null, List.of(), null)));
        run(
                "edit",
                () -> {
                    final TrackerIssue issue = reader.issue(ACCESS, reference);
                    return reader.edit(
                            ACCESS,
                            reference,
                            new IssueChanges(
                                    "Another title",
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null),
                            issue.version());
                });
        run("comment", () -> reader.comment(ACCESS, reference, "A comment"));
        run("issueComments", () -> reader.issueComments(ACCESS, reference, null));
        run(
                "boardWrite (one Status)",
                () ->
                        reader.boardWrite(
                                ACCESS,
                                BOARD,
                                List.of(
                                        new BoardChange(
                                                ORG + "/" + REPOSITORIES.get(0) + "#1",
                                                BoardChange.Place.KEEP,
                                                Map.of("Status", "Done")))));
        run("labels", () -> reader.labels(ACCESS, WEB + app));
        run(
                "addLabel",
                () -> reader.addLabel(ACCESS, WEB + app, new IssueLabel("new", "ffffff", null)));
        run("deleteLabel", () -> reader.deleteLabel(ACCESS, WEB + app, "label-1"));
        run(
                "updateLabel",
                () ->
                        reader.updateLabel(
                                ACCESS,
                                WEB + app,
                                "label-2",
                                new LabelChanges(null, "000000", null)));
        run("account", () -> reader.account(ACCESS));
    }

    private void run(final String name, final Supplier<?> call) {
        clock.pass(Duration.ofMinutes(5));
        measure(name, call::get);
    }
}
