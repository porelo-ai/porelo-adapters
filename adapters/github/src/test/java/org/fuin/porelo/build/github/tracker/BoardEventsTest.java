package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.forge.github.CursorPage;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.ProjectItemSummary;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.forge.github.fake.Board;
import org.fuin.porelo.forge.github.fake.BoardGenerator;
import org.fuin.porelo.forge.github.fake.BoardShape;
import org.fuin.porelo.forge.github.fake.CostModel;
import org.fuin.porelo.forge.github.fake.Edits;
import org.fuin.porelo.forge.github.fake.FakeGitHub;
import org.fuin.porelo.forge.github.fake.Fault;
import org.fuin.porelo.forge.github.fake.Served;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the tracker tells after events on a board, through its public read and execute, on Gorge's
 * fake GitHub, and what each costs GitHub, counted by request kind.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "boards are not served there: their copy needs file modes")
class BoardEventsTest {

    private static final String ORG = "fake-org";

    private static final String WEB = "https://github.com/";

    private static final BoardRef BOARD = new BoardRef(WEB + "orgs/" + ORG + "/projects/1");

    private static final String TOKEN = "fake-token-of-the-event-test";

    /** Four pages of the board's REST item list, so a change can touch one page of several. */
    private static final BoardShape SHAPE = BoardShape.real().scaled(3, 350);

    /** The adapter's settling of a board change, 60 s, and a second: a change then marks it. */
    private static final Duration SETTLED = Duration.ofSeconds(61);

    /** The adapter's page of the REST item list. */
    private static final int PAGE = 100;

    /** The look at the board and its repositories in one request. */
    private static final String LOOK_ALL = "GraphQL Look";

    private static final String REPOSITORY_LIST = "GET /repos/{owner}/{repo}/issues";

    private static final String BY_NUMBER = "GraphQL IssueBoardByNumber";

    /** The read of the board's fields, which every poll makes once. */
    private static final String FIELDS_READ = "GraphQL ProjectFields";

    private static final String BY_ID = "GraphQL IssueBoard";

    private static final String REST_ITEMS = "GET /orgs/{org}/projectsV2/{number}/items";

    /** GitHub's GraphQL item pages, filtered or whole. */
    private static final String ITEM_PAGES = "GraphQL ProjectItemValues";

    /** GitHub's GraphQL pages of every item's time alone. */
    private static final String STAMP_PAGES = "GraphQL ProjectItemStamps";

    /** The pages GitHub's item filter answers: the day's times, or items with their values. */
    private static final Set<String> WALKS = Set.of(ITEM_PAGES, STAMP_PAGES);

    @TempDir Path files;

    private Board board;

    private FakeGitHub github;

    private Clock clock;

    private GitHubIssueTracker tracker;

    /** The caches of the tracker opened last, whose lock a test holds. */
    private Caches caches;

    /** The lines the tracker logged. */
    private final ConcurrentLinkedQueue<String> logged = new ConcurrentLinkedQueue<>();

    /** What the tracker recorded. */
    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service("test", "1", Map.of(), System.err);

    /** What each read and write of the cache's file was counted by. */
    private final ConcurrentLinkedQueue<Map<String, ?>> fileTimes = new ConcurrentLinkedQueue<>();

    /** The same lines as they may leave the machine. */
    private final ConcurrentLinkedQueue<String> exported = new ConcurrentLinkedQueue<>();

    /** The issues, by node id, whose items GitHub's reads of the project do not show yet. */
    private final Set<String> unseen = ConcurrentHashMap.newKeySet();

    /** The issues, by node id, whose items a read by id shows archived. */
    private final Set<String> archivedById = ConcurrentHashMap.newKeySet();

    /** The issues, by node id, whose items GitHub counts but no list shows yet. */
    private final Set<String> unlisted = ConcurrentHashMap.newKeySet();

    /** How far the adapter's clock was set back. */
    private volatile Duration clockBack = Duration.ZERO;

    /** Whether somebody added a field to the project on GitHub. */
    private volatile boolean fieldAdded;

    /** The pages read of every item's time, without GitHub's filter. */
    private final AtomicInteger wholePages = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        // Made as long ago as a change takes to settle, so the board's clock then stands with the
        // system's, which the GitHub client reads a rate limit's reset against.
        board =
                BoardGenerator.generate(
                        ORG, 1, SHAPE, 7, Clock.offset(Clock.systemUTC(), SETTLED.negated()));
        Edits.advance(board, SETTLED);
        github = FakeGitHub.start(board, CostModel.measured().waiting(0.0));
        clock = new BoardClock(board);
        tracker = opened();
    }

    @AfterEach
    void stop() {
        github.close();
    }

    @Test
    void aMoveGitHubAppliedBeforeItCutTheAnswerIsDoneAfterOneReadAndNotSentAgain() {
        // Harm: a move that stands answered unknown makes the planner send it again or ask the
        // person; sent again blindly, a change that is no set would be written twice.
        final BoardContent whole = whole();
        final Issue issue = onBoard(whole, 4);
        final String column = otherColumn(whole, issue);
        settle();
        github.clearServed();
        github.faults().next(1, "GraphQL mutation", Fault.BAD_GATEWAY);
        final List<BatchResult> written =
                tracker.execute(move(issue, column), Duration.ofMinutes(5));
        github.faults().clear();
        final Map<String, Integer> asked = kinds();
        assertThat(commands(written))
                .as("the move that stands, settled by a read")
                .allMatch(each -> each instanceof CommandResult.Done);
        assertThat(mutations(asked)).as("mutations: the cut one alone").isEqualTo(1);
        assertThat(asked.getOrDefault(BY_NUMBER, 0) + asked.getOrDefault(BY_ID, 0))
                .as("reads of the issue after the cut")
                .isEqualTo(1);
        assertThat(answered(written).get(issue.ref()).column())
                .as("the issue answered in its new column")
                .isEqualTo(column);
    }

    @Test
    void aMoveCutOnTheLineBeforeGitHubTookItIsSentOnceMoreAfterOneRead() {
        // Harm: a move GitHub never took answered unknown leaves the board unchanged while the
        // planner waits on an outcome nobody settles.
        final BoardContent whole = whole();
        final Issue issue = onBoard(whole, 4);
        final String column = otherColumn(whole, issue);
        settle();
        github.clearServed();
        github.faults().next(1, "GraphQL mutation", Fault.CUT);
        final List<BatchResult> written =
                tracker.execute(move(issue, column), Duration.ofMinutes(5));
        github.faults().clear();
        final Map<String, Integer> asked = kinds();
        assertThat(commands(written))
                .as("the move sent once more")
                .allMatch(each -> each instanceof CommandResult.Done);
        assertThat(mutations(asked))
                .as("mutations: the cut one and the one sending what was missing")
                .isEqualTo(2);
        assertThat(asked.getOrDefault(BY_NUMBER, 0) + asked.getOrDefault(BY_ID, 0))
                .as("reads of the issue after the cut")
                .isEqualTo(1);
        final Changes changes = poll(whole.token());
        assertThat(changes.changed().stream().filter(each -> each.ref().equals(issue.ref())))
                .as("the issue as the board holds it after the write")
                .extracting(Issue::column)
                .containsExactly(column);
    }

    @Test
    void aWriteThatWaitedForAnotherCallTellsItsWaitApartFromItsWork() throws Exception {
        // Harm: a write that stood in the queue behind a refresh reads as a slow GitHub, and the
        // fault is looked for in the wrong place.
        final BoardContent whole = whole();
        final Issue issue = onBoard(whole, 4);
        settle();
        final FutureTask<List<BatchResult>> write =
                new FutureTask<>(
                        () ->
                                tracker.execute(
                                        move(issue, otherColumn(whole, issue)),
                                        Duration.ofMinutes(5)));
        final Thread writer = new Thread(write, "waiting-write");
        final Object refreshing = caches.cache(new Caches.Key(WEB, ORG, 1, TOKEN)).refreshing();
        final long held;
        synchronized (refreshing) {
            writer.start();
            while (writer.getState() != Thread.State.BLOCKED) {
                assertThat(writer.isAlive()).as("the write, while the lock is held").isTrue();
                Thread.onSpinWait();
            }
            final long blocked = System.nanoTime();
            // The lock held for a measurable time: the line must show at least this much.
            while (System.nanoTime() - blocked < Duration.ofMillis(20).toNanos()) {
                Thread.onSpinWait();
            }
            held = Duration.ofNanos(System.nanoTime() - blocked).toMillis();
        }
        assertThat(commands(write.get()))
                .as("the move written")
                .allMatch(each -> each instanceof CommandResult.Done);

        final WriteTimes line = writeLine();

        assertThat(line.waited())
                .as("the wait for the lock, in " + line)
                .isGreaterThanOrEqualTo(held);
        assertThat(line.batches() + " " + line.commands()).as("what was sent").isEqualTo("1 1");
        assertEveryAnswerCounted(line, "200 x" + total());
    }

    @Test
    void aWriteThatLookedUpAnUnclearAnswerTellsItsLookupAndTheRequestWithoutAnswer() {
        // Harm: a write slowed by an answer that never came looks like a slow mutation, and the
        // request GitHub never answered is in no count.
        final BoardContent whole = whole();
        final Issue issue = onBoard(whole, 4);
        settle();
        github.clearServed();
        // Each answer takes a twentieth of its measured time, so the lookup lasts some time.
        github.cost(CostModel.measured().waiting(0.05));
        github.faults().next(1, "GraphQL mutation", Fault.CUT);
        final List<BatchResult> written =
                tracker.execute(move(issue, otherColumn(whole, issue)), Duration.ofMinutes(5));
        github.faults().clear();
        assertThat(commands(written))
                .as("the move sent once more")
                .allMatch(each -> each instanceof CommandResult.Done);

        final WriteTimes line = writeLine();

        assertThat(line.lookup())
                .as("the read of the unclear issue and the move sent again, in " + line)
                .isGreaterThanOrEqualTo(40);
        assertThat(line.look()).as("the look for changes, in " + line).isPositive();
        assertEveryAnswerCounted(line, "none x1, 200 x" + (total() - 1));
    }

    @Test
    void aWriteGitHubRefusedForItsRateTellsTheStatusAndTheOneAfterItSentNothing() {
        // Harm: a write refused for the rate leaves no trace of GitHub's refusal, and one refused
        // before its first request leaves no trace at all.
        final BoardContent whole = whole();
        final Issue issue = onBoard(whole, 4);
        settle();
        github.clearServed();
        github.faults().next(1, "GraphQL mutation", Fault.RATE_LIMIT);
        final List<BatchResult> first =
                tracker.execute(move(issue, otherColumn(whole, issue)), Duration.ofMinutes(5));
        github.faults().clear();

        assertEveryAnswerCounted(writeLine(), "200 x" + (total() - 1) + ", 403 x1");

        assertThat(first)
                .as("the write GitHub refused")
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.NotWritten.class,
                        not ->
                                assertThat(not.why())
                                        .isInstanceOfSatisfying(
                                                Failure.RateLimited.class,
                                                limited ->
                                                        Edits.advance(
                                                                board,
                                                                limited.retryAfter()
                                                                        .plusSeconds(1))));
        logged.clear();
        github.clearServed();
        github.faults().next(1, LOOK_ALL, Fault.RATE_LIMIT);
        tracker.execute(move(issue, otherColumn(whole, issue)), Duration.ofMinutes(5));
        github.faults().clear();

        assertEveryAnswerCounted(writeLine(), "403 x1");

        logged.clear();
        github.clearServed();
        final List<BatchResult> refused =
                tracker.execute(move(issue, otherColumn(whole, issue)), Duration.ofMinutes(5));

        assertThat(refused)
                .as("the write while the limit is spent")
                .allMatch(each -> each instanceof BatchResult.NotWritten);
        assertEveryAnswerCounted(writeLine(), "-");
    }

    @Test
    void restWritesAreCountedAndTheirWaitForThePaceIsToldApart() {
        // Harm: the status of a REST write is in no count, and a write the adapter held back
        // itself reads as a slow GitHub.
        final BoardContent whole = whole();
        final List<Command> labels = new ArrayList<>();
        whole.issues().stream()
                .filter(each -> each.onBoard() && each.open())
                .limit(6)
                .forEach(
                        each ->
                                labels.add(
                                        new Command.SetLabels(
                                                new CommandId("l" + labels.size()),
                                                each.ref(),
                                                new Members.Exactly<>(List.of("paced")))));
        settle();
        github.clearServed();
        final List<BatchResult> written =
                tracker.execute(
                        List.of(new Batch(new BatchId("labels"), labels)), Duration.ofMinutes(5));
        assertThat(commands(written))
                .as("the labels written")
                .allMatch(each -> each instanceof CommandResult.Done);

        final WriteTimes line = writeLine();

        assertThat(mutations(kinds())).as("every write by REST").isZero();
        assertThat(line.commands()).as("commands, in " + line).isEqualTo(6);
        assertThat(line.paced())
                .as("the sixth write's wait for its turn, a second after the burst, in " + line)
                .isBetween(1L, 1000L);
        assertEveryAnswerCounted(line, "200 x" + total());
    }

    @Test
    void theLineOfAWriteHoldsNoTextOfTheCommandsAndNoToken() {
        // Harm: an issue's words or a token end in a log that is shown or sent to others.
        final Issue issue = onBoard(whole(), 4);
        final GitHubIssueTracker named =
                opened(
                        new BoardRef(
                                "https://marker-user:marker-secret@github.com/orgs/"
                                        + ORG
                                        + "/projects/1"));
        exported.clear();
        logged.clear();
        // The board's file answers a whole read, so only a reload makes the refresh whose line
        // counts.
        named.read(new View.Reload());
        assertThat(logged)
                .as("the hard refresh's line, the board named by its address alone")
                .filteredOn(each -> each.contains("hard refresh"))
                .singleElement()
                .asString()
                .contains(" " + BOARD.value() + " ")
                .doesNotContain("marker");
        logged.clear();
        named.execute(
                List.of(
                        new Batch(
                                new BatchId("marker-batch"),
                                List.of(
                                        new Command.SetTitle(
                                                new CommandId("marker-command"),
                                                issue.ref(),
                                                "marker-title"),
                                        new Command.SetBody(
                                                new CommandId("body"), issue.ref(), "marker-body"),
                                        new Command.AddComment(
                                                new CommandId("comment"),
                                                issue.ref(),
                                                "marker-comment")))),
                Duration.ofMinutes(5));

        final String line = writeLine().line();

        assertThat(line)
                .as("the board named by its address alone")
                .contains(" " + BOARD.value() + ", 1 batches, 3 commands")
                .doesNotContain("marker")
                .doesNotContain(TOKEN)
                .doesNotContain(issue.ref().value());
        assertThat(exported)
                .as("the lines of the refresh and the write as they may leave the machine")
                .anyMatch(each -> each.startsWith("github cache: hard refresh of a board in "))
                .anyMatch(each -> each.startsWith("github write: 1 batches, 3 commands, "))
                .noneMatch(each -> each.contains("marker"))
                .noneMatch(each -> each.contains("github.com"))
                .noneMatch(each -> each.contains(ORG))
                .noneMatch(each -> each.contains(TOKEN));
    }

    @Test
    void eachHardRefreshIsRecordedWithItsCauseAndWhatItCostAtGitHub() {
        // Harm: a slow start of the board shows no reason, or the cost of another call.
        tracker.read(new View.WholeBoard());
        final int first = total();
        github.clearServed();
        tracker.read(new View.Reload());

        assertThat(refreshes())
                .as("the read of an empty cache and the person's reload")
                .extracting(
                        each -> each.attributes().get("porelo.cache.cause"),
                        each -> each.attributes().get("porelo.board"),
                        each -> each.attributes().get("porelo.cache.requests"),
                        TelemetryInMemory.FinishedSpan::failed)
                .containsExactly(
                        tuple("empty", ORG + "/1", (long) first, false),
                        tuple("reload", ORG + "/1", (long) total(), false));
        assertThat(refreshes())
                .as("GitHub's bytes and points of each")
                .allSatisfy(
                        each ->
                                assertThat(each.attributes())
                                        .containsEntry("porelo.cache.refresh", "hard")
                                        .containsEntry("porelo.cache.not_modified", 0L)
                                        .hasEntrySatisfying(
                                                "porelo.cache.bytes",
                                                bytes ->
                                                        assertThat((Long) bytes)
                                                                .isGreaterThan(1_000L))
                                        .hasEntrySatisfying(
                                                "porelo.graphql.cost",
                                                cost -> assertThat((Long) cost).isPositive()));
        assertThat(telemetry.measures())
                .as("the length of a refresh by its kind and cause")
                .filteredOn(each -> each.name().equals("porelo.cache.refresh.duration"))
                .extracting(TelemetryInMemory.Measured::attributes)
                .containsExactlyInAnyOrder(
                        Map.of("porelo.cache.refresh", "hard", "porelo.cache.cause", "empty"),
                        Map.of("porelo.cache.refresh", "hard", "porelo.cache.cause", "reload"));
        assertThat(fileTimes)
                .as("the reads and writes of the cache's file")
                .contains(
                        Map.of("porelo.cache.file", "read"), Map.of("porelo.cache.file", "write"));
    }

    @Test
    void theSoftRefreshOfAWriteCountsNothingTheWriteItselfAsked() {
        // Harm: the write's own requests are taken for the refresh's, so the wrong one is tuned.
        final BoardContent whole = whole();
        final Issue issue = onBoard(whole, 4);
        settle();
        github.clearServed();
        tracker.execute(move(issue, otherColumn(whole, issue)), Duration.ofMinutes(5));
        final List<TelemetryInMemory.FinishedSpan> made = refreshes();
        final TelemetryInMemory.FinishedSpan soft = made.getLast();

        assertThat(soft.attributes())
                .as("the refresh before the write")
                .containsEntry("porelo.cache.refresh", "soft")
                .containsEntry("porelo.board", ORG + "/1")
                .doesNotContainKey("porelo.cache.cause");
        assertThat(total()).as("requests of the write with its mutation").isGreaterThan(1);
        assertThat((Long) soft.attributes().get("porelo.cache.requests"))
                .as("requests of the refresh alone, the mutation not among them")
                .isBetween(1L, (long) total() - mutations(kinds()));
    }

    @Test
    void aBoardGitHubDoesNotKnowIsRecordedAsUnknown() {
        // Harm: a name somebody mistyped or guessed leaves the machine as a board's.
        final GitHubIssueTracker other =
                opened(new BoardRef(WEB + "orgs/" + ORG + "/projects/4711"));

        assertThatThrownBy(() -> other.read(new View.WholeBoard()))
                .as("the read of a project that is not there")
                .isInstanceOf(TrackerException.class);

        assertThat(refreshes())
                .as("the refresh that failed")
                .singleElement()
                .satisfies(
                        each -> {
                            assertThat(each.failed()).isTrue();
                            assertThat(each.attributes())
                                    .containsEntry("porelo.board", "unknown")
                                    .containsKey("error.type");
                        });
        assertThat(telemetry.spans().toString()).as("all spans").doesNotContain("4711");
    }

    private List<TelemetryInMemory.FinishedSpan> refreshes() {
        return telemetry.spans().stream()
                .filter(each -> each.attributes().containsKey("porelo.cache.refresh"))
                .toList();
    }

    /** The parts of the one line a write left in the log, its times in milliseconds. */
    private record WriteTimes(
            String line,
            long batches,
            long commands,
            long waited,
            long look,
            long write,
            long paced,
            long lookup,
            long rest,
            long total,
            long requests,
            String statuses) {

        private static final Pattern LINE =
                Pattern.compile(
                        "github write: \\S+, (\\d+) batches, (\\d+) commands, waited (\\d+) ms,"
                                + " look (\\d+) ms, write (\\d+) ms \\(paced (\\d+) ms\\),"
                                + " lookup (\\d+) ms, rest (\\d+) ms, total (\\d+) ms,"
                                + " requests (\\d+), statuses (.+)");

        static WriteTimes of(final String line) {
            final Matcher match = LINE.matcher(line);
            assertThat(match.matches()).as("the shape of: " + line).isTrue();
            final long[] numbers = new long[10];
            for (int at = 0; at < numbers.length; at++) {
                numbers[at] = Long.parseLong(match.group(at + 1));
            }
            return new WriteTimes(
                    line,
                    numbers[0],
                    numbers[1],
                    numbers[2],
                    numbers[3],
                    numbers[4],
                    numbers[5],
                    numbers[6],
                    numbers[7],
                    numbers[8],
                    numbers[9],
                    match.group(11));
        }
    }

    /** {@return the one line of a write among the lines logged} */
    private WriteTimes writeLine() {
        final List<String> lines =
                logged.stream().filter(each -> each.startsWith("github write: ")).toList();
        assertThat(lines).as("lines of a write, among " + logged).hasSize(1);
        return WriteTimes.of(lines.getFirst());
    }

    /** The statuses as told, one for each request GitHub was asked, and the times add up. */
    private void assertEveryAnswerCounted(final WriteTimes line, final String statuses) {
        assertThat(line.statuses()).as("the statuses, in " + line).isEqualTo(statuses);
        assertThat(line.requests()).as("the requests, in " + line).isEqualTo(total());
        assertThat(line.waited() + line.look() + line.write() + line.lookup() + line.rest())
                .as("the parts' sum, in " + line)
                .isEqualTo(line.total());
        // The rest is what the parts leave, so one counted twice shows only as a negative part.
        assertThat(List.of(line.waited(), line.look(), line.write(), line.lookup(), line.rest()))
                .as("each part, in " + line)
                .allMatch(part -> part >= 0);
    }

    /** How the adapter puts an issue on the board. */
    private enum Placed {
        MADE,
        MADE_WITH_A_COMMENT,
        THERE_BEFORE
    }

    @ParameterizedTest
    @EnumSource
    void aWriteAfterAnIssueTheAdapterPutOnTheBoardReadsNotEveryItemsTime(final Placed how) {
        // Harm: the first write after each new issue walks the whole board, seconds on a large one.
        final BoardContent whole = whole();
        settle();
        final IssueRef made =
                switch (how) {
                    case MADE -> made(whole, false);
                    case MADE_WITH_A_COMMENT -> made(whole, true);
                    case THERE_BEFORE -> put(whole);
                };
        // GitHub's count shows the item at once, its filter only later.
        final String node = nodeOf(made);
        unlisted.add(node);
        final Issue other = onBoard(whole, 4);

        assertThat(
                        commands(
                                tracker.execute(
                                        move(other, otherColumn(whole, other)),
                                        Duration.ofMinutes(5))))
                .as("the move after it")
                .allMatch(each -> each instanceof CommandResult.Done);
        final ChangeToken token = poll(whole.token()).token();
        unlisted.remove(node);
        settle();
        poll(token);

        assertThat(wholePages).as("pages of every item's time").hasValue(0);
        assertThat(isItem(made)).as("the new issue is an item").isTrue();
    }

    @Test
    void aCountThatLagsBehindTheAdaptersOwnItemWalksNothingAndDropsNothing() {
        // Harm: GitHub's count, not caught up with a create, makes the new issue leave the board.
        final BoardContent whole = whole();
        settle();
        final IssueRef made = made(whole, false);
        final String node = nodeOf(made);
        unseen.add(node);
        final Issue other = onBoard(whole, 4);

        tracker.execute(move(other, otherColumn(whole, other)), Duration.ofMinutes(5));

        assertThat(isItem(made)).as("the new issue while GitHub lags").isTrue();
        unseen.remove(node);
        settle();
        poll(whole.token());
        assertThat(isItem(made)).as("the new issue once GitHub shows it").isTrue();
        assertThat(wholePages).as("pages of every item's time").hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCountBehindTheListThatShowsTheAdaptersOwnItemCostsNoWalk(final boolean reloaded) {
        // Harm: each issue made is followed by one or two reads of every item of the board.
        final BoardContent whole = whole();
        settle();
        final IssueRef made = made(whole, false);
        countBehind = 1;
        ChangeToken token = whole.token();
        if (reloaded) {
            token = tracker.read(new View.Reload()).token();
            wholePages.set(0);
        }
        token = poll(token).token();
        countBehind = 0;
        Edits.advance(board, Duration.ofSeconds(5));

        poll(token);

        assertThat(wholePages).as("pages of every item's time").hasValue(0);
        assertThat(isItem(made)).as("the new issue").isTrue();
        assertCountIsGitHubs();
    }

    @Test
    void aWalkThatLagsBehindTheAdaptersOwnItemDropsOnlyWhatOthersRemoved() {
        // Harm: a walk for someone else's removals takes the issue just made off the board.
        final BoardContent whole = whole();
        settle();
        final List<Issue> removed = List.of(openOnBoard(whole, 1), openOnBoard(whole, 2));
        final IssueRef made = made(whole, false);
        final String node = nodeOf(made);
        unseen.add(node);
        removed.forEach(this::removeItemOf);

        poll(whole.token());

        assertThat(wholePages.get()).as("pages of every item's time").isPositive();
        assertThat(isItem(made)).as("the new issue").isTrue();
        assertThat(removed)
                .as("the items two others removed")
                .noneMatch(each -> isItem(each.ref()));
        unseen.remove(node);
        settle();
        poll(whole.token());
        assertThat(isItem(made)).as("the new issue once GitHub shows it").isTrue();
    }

    @Test
    void aReadByIdThatLagsBehindTheAdaptersOwnItemDropsItNot() {
        // Harm: the new issue leaves the board though GitHub counts it, so nothing looks again.
        final BoardContent whole = whole();
        settle();
        final IssueRef made = made(whole, false);
        final Issue issue = byName(made);
        final String column = otherColumn(whole, issue);
        final String node = nodeOf(made);
        unseen.add(node);
        // A move with a comment reads no item back, so the issue is read by its id next.
        tracker.execute(
                List.of(
                        new Batch(
                                new BatchId("move"),
                                List.of(
                                        new Command.MoveTo(new CommandId("m1"), made, column),
                                        new Command.AddComment(
                                                new CommandId("m2"), made, "Moved")))),
                Duration.ofMinutes(5));
        poll(whole.token());
        assertThat(isItem(made)).as("the new issue while GitHub lags").isTrue();
        unseen.remove(node);
        settle();

        poll(whole.token());

        assertThat(isItem(made)).as("the new issue is an item").isTrue();
        assertThat(cached(made).orElseThrow().column())
                .as("in the column it was moved to")
                .isEqualTo(column);
    }

    @Test
    void aWholeReadAfterAFieldChangeThatLagsBehindTheAdaptersOwnItemDropsItNot() {
        // Harm: a field added on GitHub makes the issue just made leave the planner's board.
        final BoardContent whole = whole();
        settle();
        final IssueRef made = made(whole, false);
        final String node = nodeOf(made);
        unseen.add(node);
        fieldAdded = true;

        poll(whole.token());

        assertThat(tracker.read(new View.BoardSchema()).fields())
                .as("the fields, read anew with every item")
                .anyMatch(field -> field.name().value().equals("Added"));
        assertThat(isItem(made)).as("the new issue while GitHub lags").isTrue();
        unseen.remove(node);
        settle();
        poll(whole.token());
        assertThat(isItem(made)).as("the new issue once GitHub shows it").isTrue();
    }

    @Test
    void anItemSomebodyElseAddedBesideTheAdaptersOwnIsFoundWithoutAWalk() {
        // Harm: the adapter's own item taken for someone else's hides theirs.
        final BoardContent whole = whole();
        settle();
        put(whole);
        final String added = Edits.newIssue(board, firstRepository(), "Made by another", true);
        final Issue other = onBoard(whole, 4);

        tracker.execute(move(other, otherColumn(whole, other)), Duration.ofMinutes(5));

        assertThat(isItem(seen(added))).as("the other's item").isTrue();
        assertThat(refs(poll(whole.token()).changed()))
                .as("issues told changed")
                .contains(seen(added));
        assertThat(wholePages).as("pages of every item's time").hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anItemSomebodyElseRemovedInTheWindowOfACreateIsFoundAfterIt(final boolean own) {
        // Harm: a removal taken for GitHub's lag leaves the item on the planner's board for good.
        final BoardContent whole = whole();
        settle();
        final IssueRef made = made(whole, false);
        final Issue removed = own ? byName(made) : openOnBoard(whole, 1);
        final String node = nodeOf(made);
        unlisted.add(node);
        removeItemOf(removed);
        final ChangeToken token = poll(whole.token()).token();
        unlisted.remove(node);
        settle();

        poll(token);

        assertThat(isItem(removed.ref())).as("the issue removed").isFalse();
        assertThat(isItem(made)).as("the new issue").isEqualTo(!own);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRemovalAfterGitHubCountedTheAdaptersOwnItemIsFoundAtTheNextPoll(final boolean lists) {
        // Harm: a removal hidden as lag though GitHub had caught up stays on the board.
        final BoardContent whole = whole();
        settle();
        final IssueRef made = made(whole, false);
        if (!lists) {
            unlisted.add(nodeOf(made));
        }
        final ChangeToken token = poll(whole.token()).token();
        final Issue removed = openOnBoard(whole, 1);
        removeItemOf(removed);

        poll(token);

        assertThat(isItem(removed.ref())).as("the issue removed").isFalse();
        assertThat(isItem(made)).as("the new issue").isTrue();
    }

    @Test
    void aRemovalIsFoundWhileTheAdapterGoesOnMakingIssues() {
        // Harm: issues made less than a minute apart hide a removal for as long as they go on.
        final BoardContent whole = whole();
        settle();
        made(whole, false);
        final Issue removed = openOnBoard(whole, 1);
        removeItemOf(removed);

        for (int more = 0; more < 4; more++) {
            Edits.advance(board, Duration.ofSeconds(30));
            made(whole, false);
        }

        assertThat(isItem(removed.ref())).as("the issue removed").isFalse();
        assertCountIsGitHubs();
    }

    @Test
    void aRemovalBesideAnAddInTheWindowOfACreateIsFound() {
        // Harm: one item added by others hides another they removed, as the count stays.
        final BoardContent whole = whole();
        settle();
        final IssueRef made = made(whole, false);
        final String added = Edits.newIssue(board, firstRepository(), "Made by another", true);
        final Issue removed = openOnBoard(whole, 1);
        removeItemOf(removed);

        poll(whole.token());

        assertThat(isItem(removed.ref())).as("the issue removed").isFalse();
        assertThat(isItem(seen(added))).as("the other's item").isTrue();
        assertThat(isItem(made)).as("the new issue").isTrue();
    }

    @Test
    void aWalkWhoseListLacksACountedItemKeepsGitHubsCount() {
        // Harm: a count kept one too high walks the board again and again.
        final BoardContent whole = whole();
        settle();
        final String node = nodeOf(made(whole, false));
        unlisted.add(node);
        removeItemOf(openOnBoard(whole, 1));
        removeItemOf(openOnBoard(whole, 2));

        final ChangeToken token = poll(whole.token()).token();

        assertThat(wholePages.get()).as("pages of every item's time").isPositive();
        assertCountIsGitHubs();
        wholePages.set(0);
        unlisted.remove(node);
        settle();
        poll(token);
        assertThat(wholePages).as("pages of every item's time after the window").hasValue(0);
        assertCountIsGitHubs();
    }

    @Test
    void aReloadThatLagsBehindTheAdaptersOwnItemDropsItNot() {
        // Harm: a person's reload right after a create shows the board without the new issue.
        final BoardContent whole = whole();
        settle();
        final IssueRef made = made(whole, false);
        final String node = nodeOf(made);
        unseen.add(node);

        final ChangeToken token = tracker.read(new View.Reload()).token();

        assertThat(isItem(made)).as("the new issue while GitHub lags").isTrue();
        unseen.remove(node);
        settle();
        poll(token);
        assertThat(isItem(made)).as("the new issue once GitHub shows it").isTrue();
        assertCountIsGitHubs();
    }

    @Test
    void anItemSomebodyElseAddedFirstIsCountedOnceAfterTheWindow() {
        // Harm: an item GitHub's count held already, counted once more, walks the board for good.
        final BoardContent whole = whole();
        settle();
        final Issue off =
                whole.issues().stream()
                        .filter(each -> !each.onBoard() && each.open())
                        .findFirst()
                        .orElseThrow();
        final String node = nodeOf(off.ref());
        unlisted.add(node);
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        new GitHubGraphQl(github.base(), new Http(http, HttpObserver.NONE), Strictness.LENIENT)
                .addProjectItems("someone-elses-token", board.projectId(), List.of(node));
        final Command move =
                new Command.MoveTo(new CommandId("m1"), off.ref(), otherColumn(whole, off));

        assertThat(
                        commands(
                                tracker.execute(
                                        List.of(new Batch(new BatchId("m"), List.of(move))),
                                        Duration.ofMinutes(5))))
                .allMatch(each -> each instanceof CommandResult.Done);

        assertThat(isItem(off.ref())).as("the item moved").isTrue();
        unlisted.remove(node);
        settle();
        final ChangeToken token = poll(whole.token()).token();
        assertThat(isItem(off.ref())).as("the item moved, after a poll").isTrue();
        assertCountIsGitHubs();
        wholePages.set(0);
        poll(token);
        assertThat(wholePages).as("pages of every item's time in a later poll").hasValue(0);
    }

    @Test
    void aClockSetBackEndsTheWindowInsteadOfMakingItLonger() {
        // Harm: a clock set back an hour hides a removal for that hour.
        final BoardContent whole = whole();
        settle();
        unlisted.add(nodeOf(made(whole, false)));
        final Issue removed = openOnBoard(whole, 1);
        removeItemOf(removed);
        clockBack = Duration.ofHours(1);

        poll(whole.token());

        assertThat(isItem(removed.ref())).as("the issue removed").isFalse();
    }

    /** The count the cache keeps is the one GitHub answers now. */
    private void assertCountIsGitHubs() {
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        assertThat(caches.cache(new Caches.Key(WEB, ORG, 1, TOKEN)).itemCount())
                .as("the count of items kept")
                .isEqualTo(
                        new GitHubGraphQl(
                                        github.base(),
                                        new Http(http, HttpObserver.NONE),
                                        Strictness.LENIENT)
                                .look(
                                        "someone-elses-token",
                                        board.projectId(),
                                        List.of(),
                                        List.of())
                                .itemCount());
    }

    /** Makes an issue in a column of the board, with a comment when asked. */
    private IssueRef made(final BoardContent whole, final boolean comment) {
        final Issue like = openOnBoard(whole, 0);
        final LocalId made = new LocalId("made");
        final List<Command> commands = new ArrayList<>();
        commands.add(
                new Command.CreateIssue(
                        new CommandId("c1"), made, like.scope(), "Made here", "Body", null));
        commands.add(
                new Command.MoveTo(
                        new CommandId("c2"), made, Objects.requireNonNull(like.column())));
        if (comment) {
            // Put there and commented in one mutation, which answers no item.
            commands.set(1, new Command.PutOnBoard(new CommandId("c2"), made));
            commands.add(new Command.AddComment(new CommandId("c3"), made, "First comment"));
        }
        final List<BatchResult> written =
                tracker.execute(
                        List.of(new Batch(new BatchId("create"), commands)), Duration.ofMinutes(5));
        assertThat(commands(written))
                .as("the create")
                .allMatch(each -> each instanceof CommandResult.Done);
        return Objects.requireNonNull(
                ((BatchResult.Written) written.getFirst()).created().get(made));
    }

    /** Puts an open issue on the board that is none of its items. */
    private IssueRef put(final BoardContent whole) {
        final IssueRef off =
                whole.issues().stream()
                        .filter(each -> !each.onBoard() && each.open())
                        .findFirst()
                        .orElseThrow()
                        .ref();
        final Command put = new Command.PutOnBoard(new CommandId("p1"), off);
        assertThat(
                        commands(
                                tracker.execute(
                                        List.of(new Batch(new BatchId("put"), List.of(put))),
                                        Duration.ofMinutes(5))))
                .as("the issue put on the board")
                .allMatch(each -> each instanceof CommandResult.Done);
        return off;
    }

    /** {@return an issue as the cache answers it, GitHub not asked} */
    private Optional<Issue> cached(final IssueRef ref) {
        return tracker.read(new View.WholeBoard()).issues().stream()
                .filter(each -> each.ref().equals(ref))
                .findFirst();
    }

    private boolean isItem(final IssueRef ref) {
        return cached(ref).filter(Issue::onBoard).isPresent();
    }

    private static Issue openOnBoard(final BoardContent whole, final int index) {
        return whole.issues().stream()
                .filter(each -> each.onBoard() && each.open() && each.column() != null)
                .skip(index)
                .findFirst()
                .orElseThrow();
    }

    private static int mutations(final Map<String, Integer> asked) {
        return asked.entrySet().stream()
                .filter(each -> each.getKey().startsWith("GraphQL mutation"))
                .mapToInt(Map.Entry::getValue)
                .sum();
    }

    @Test
    void aLabelWriteChangesNoIssueAndKeepsTheCopyFile() throws IOException {
        // Harm: a label write that drops the board copy's file costs the next restart a whole walk
        // of the board, and one that the next poll tells as changed issues sends the planner
        // updates for nothing.
        final ScopeRef scope = new ScopeRef(WEB + firstRepository());
        final ChangeToken token = whole().token();
        final List<Path> before = copyFiles();
        settle();
        final Command label =
                new Command.CreateLabel(
                        new CommandId("l1"), scope, new Label("event-test", "d73a4a", null));
        final List<BatchResult> written =
                measured(
                        "label write",
                        () ->
                                tracker.execute(
                                        List.of(new Batch(new BatchId("label"), List.of(label))),
                                        Duration.ofMinutes(5)));
        assertThat(commands(written))
                .as("the label written")
                .allMatch(each -> each instanceof CommandResult.Done);
        assertThat(copyFiles()).as("the board copy files after the label write").isEqualTo(before);
        final Changes changes = poll(token);
        assertThat(changes.changed()).as("issues told changed by a label write").isEmpty();
        assertThat(changes.gone()).as("issues told gone by a label write").isEmpty();
        // A label is no issue and moves no time of the board: the poll is the quiet one.
        assertThat(kinds()).as("requests of the poll after a label write").isEqualTo(quiet());
    }

    @Test
    void aCommentThroughExecuteChangesNoVersionAndCostsAtMostItsListAndItsPage() {
        // Harm: a comment the planner wrote moves the issue's version unseen, or is told as a
        // change, or costs the board's whole item list.
        final ChangeToken primed = primed();
        final Issue before = byName(onBoard(whole(), 0).ref());
        final List<BatchResult> written =
                measured(
                        "comment",
                        () ->
                                tracker.execute(
                                        List.of(
                                                new Batch(
                                                        new BatchId("comment"),
                                                        List.of(
                                                                new Command.AddComment(
                                                                        new CommandId("c1"),
                                                                        before.ref(),
                                                                        "A comment of the event"
                                                                                + " test")))),
                                        Duration.ofMinutes(5)));
        assertThat(commands(written))
                .as("the comment written")
                .allMatch(each -> each instanceof CommandResult.Done);
        settle();
        assertNothingToldAfterAComment(primed, before, true);
    }

    @Test
    void someoneElsesCommentOnABoardIssueChangesNoVersionAndCostsAtMostItsListAndItsPage() {
        // Harm: a comment written on GitHub outside Porelo moves the issue's version unseen, or is
        // told as a change, or costs the board's whole item list.
        final ChangeToken primed = primed();
        final Issue before = byName(onBoard(whole(), 0).ref());
        Edits.comment(board, plain(before.ref()), "A comment by someone else");
        settle();
        assertNothingToldAfterAComment(primed, before, true);
    }

    @Test
    void someoneElsesCommentOnAnOffBoardIssueChangesNoVersionAndCostsAtMostItsList() {
        // Harm: a comment on an open issue off the board is told as a change, or costs the board's
        // item pages.
        final ChangeToken primed = primed();
        final Issue before =
                byName(
                        whole().issues().stream()
                                .filter(each -> !each.onBoard() && each.open())
                                .findFirst()
                                .orElseThrow()
                                .ref());
        Edits.comment(board, plain(before.ref()), "A comment by someone else");
        settle();
        assertNothingToldAfterAComment(primed, before, false);
    }

    /**
     * Polls after a comment on one issue: nothing is told, since the version is content alone, and
     * the poll costs at most what GitHub moves for a comment: the issue's update time, so its
     * repository's list of open issues and the look's newest time of that repository, and the one
     * item page holding it, if it is on the board.
     */
    private void assertNothingToldAfterAComment(
            final ChangeToken primed, final Issue before, final boolean onBoard) {
        final Changes changes = poll(primed);
        final Map<String, Integer> polled = kinds();
        final Issue now = byName(before.ref());
        assertThat(now.updated())
                .as("GitHub's update time, which the comment moved")
                .isAfter(before.updated());
        // A comment is no part of the issue's content; the Comments view reads comments.
        assertThat(now.version())
                .as("the issue's version after a comment on it")
                .isEqualTo(before.version());
        assertThat(refs(changes.changed())).as("issues told changed after a comment").isEmpty();
        assertThat(changes.gone()).as("issues told gone after a comment").isEmpty();
        // The costs are upper bounds: the version stands, so a poll that reads nothing anew for
        // the comment is right; what is guarded is a request too many.
        assertThat(polled.getOrDefault(LOOK_ALL, 0)).as("looks of the poll").isLessThanOrEqualTo(1);
        // At most the commented issue's repository moved: its list read anew, the rest 304 or
        // standing on their marks.
        assertThat(polled.getOrDefault(REPOSITORY_LIST, 0))
                .as("repository lists answered anew")
                .isLessThanOrEqualTo(1);
        // A comment moves the project's time for an item: the filter's pages, asked at most twice.
        assertThat(walked())
                .as("item pages read by the filter")
                .isLessThanOrEqualTo(onBoard ? 2 : 0);
        assertThat(wholePages).as("pages of every item's time").hasValue(0);
        // At most the commented issue is read by name, which proves its version stands.
        assertThat(polled.getOrDefault(BY_NUMBER, 0) + polled.getOrDefault(BY_ID, 0))
                .as("issues read by name")
                .isLessThanOrEqualTo(1);
        // The quick check carries the board's fields: a poll reads them no more.
        assertThat(polled.getOrDefault(FIELDS_READ, 0)).as("reads of the board's fields").isZero();
        assertThat(polled.keySet())
                .as("the kinds of request of the poll")
                .isSubsetOf(LOOK_ALL, REPOSITORY_LIST, ITEM_PAGES, STAMP_PAGES, BY_NUMBER, BY_ID);
    }

    /** Reads one issue by name, the record emptied after. */
    private Issue byName(final IssueRef ref) {
        try {
            return tracker.read(new View.Issues(List.of(ref), Set.of())).issues().get(ref);
        } finally {
            github.clearServed();
        }
    }

    @Test
    void aRestartAfterAWriteTellsExactlyTheWrittenIssuesWithoutAWalk() {
        // Harm: a restarted adapter walks the whole board, or tells a move it made before the
        // restart not at all, and the planner's board stays as it was.
        final BoardContent whole = whole();
        final Issue issue = onBoard(whole, 3);
        settle();
        final List<BatchResult> written =
                tracker.execute(move(issue, otherColumn(whole, issue)), Duration.ofMinutes(5));
        assertThat(commands(written))
                .as("the move written")
                .allMatch(each -> each instanceof CommandResult.Done);
        tracker = opened();
        final Changes changes = poll(whole.token());
        assertThat(changes.whole()).as("answered whole after the restart").isFalse();
        assertThat(refs(changes.changed()))
                .as("issues told changed after the restart")
                .containsExactly(issue.ref());
        // Our own write moved the project: its filter's page is read, asked at most twice.
        assertThat(walked())
                .as("item pages read by the filter after the restart")
                .isLessThanOrEqualTo(2);
        assertThat(wholePages).as("pages of every item's time").hasValue(0);
        assertThat(kinds().getOrDefault(ITEM_PAGES, 0)).as("no item page with values").isZero();
        // Every poll reads the board's fields once, a restarted adapter's first poll too.
        assertThat(kinds().getOrDefault(FIELDS_READ, 0))
                .as("reads of the board's fields by the poll after the restart")
                .isLessThanOrEqualTo(1);
        assertThat(pagesAnew())
                .as("REST item pages answered anew: at most the one holding the moved issue")
                .isLessThanOrEqualTo(1);
        assertThat(listsRead())
                .as("repository lists read: only that of the moved issue")
                .isSubsetOf(repositoryOf(issue.ref()));
        settle();
        assertSettledThenQuiet(changes.token(), Set.of(repositoryOf(issue.ref())));
    }

    @Test
    void anIssueCreatedUnderAStoryAsTheCacheShowsItIsWrittenNotRefused() {
        // Harm: every new issue placed in an existing story is refused as a conflict, because
        // the cache and GitHub list the story's children in different orders.
        final BoardContent whole = whole();
        final Issue story =
                whole.issues().stream()
                        .filter(one -> one.onBoard() && one.children().size() > 1)
                        .findFirst()
                        .orElseThrow();
        settle();
        final LocalId made = new LocalId("new");
        final List<BatchResult> written =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("under"),
                                        List.of(
                                                new org.fuin.porelo.issues.api.command.Expectation(
                                                        story.ref(), story.version(), Set.of())),
                                        List.of(
                                                new Command.CreateIssue(
                                                        new CommandId("create"),
                                                        made,
                                                        story.scope(),
                                                        "New",
                                                        "Body",
                                                        null),
                                                new Command.SetChildren(
                                                        new CommandId("children"),
                                                        story.ref(),
                                                        new Members.Changed<IssueId>(
                                                                List.of(made), List.of()))))),
                        Duration.ofMinutes(5));
        assertThat(refs(poll(whole.token()).changed()))
                .as("issues told changed, the story its new sub-issue moved among them")
                .contains(story.ref());
        assertThat(written.getFirst())
                .as("the batch under a story whose version came from the cache")
                .isInstanceOf(BatchResult.Written.class);
        assertThat(commands(written))
                .as("the create and the link written")
                .allMatch(each -> each instanceof CommandResult.Done);
    }

    @Test
    void aWholeReadOnAnEmptyCacheReadsTheProjectOnceAndItsSchemaAfterReadsNothing() {
        // Harm: the planner's whole read and its schema read a project of thousands of issues
        // from GitHub twice, minutes each, and meet GitHub's limits.
        github.clearServed();
        tracker.read(new View.WholeBoard());
        assertThat(listsRead())
                .as("the whole read on an empty cache reads every repository")
                .isNotEmpty();
        github.clearServed();
        tracker.read(new View.BoardSchema());
        final BoardContent whole = tracker.read(new View.WholeBoard());
        assertThat(whole.issues()).as("the board answered").isNotEmpty();
        assertThat(listsRead())
                .as("repository lists the whole read after it asks: none, it was just read")
                .isEmpty();
        assertThat(walked() + pagesAnew())
                .as("item pages the whole read after it asks: none")
                .isZero();
        // A person's reload reads GitHub anew.
        github.clearServed();
        tracker.read(new View.Reload());
        assertThat(listsRead()).as("a reload reads the repositories anew").isNotEmpty();
    }

    @Test
    void aTokenOfAWholeReadBeforeARestartIsAnsweredByTheQuickCheckAlone() {
        // Harm: a planner restarted with its token gets the whole board again, read from GitHub
        // for minutes, instead of what changed.
        final BoardContent whole = tracker.read(new View.WholeBoard());
        tracker.read(new View.BoardSchema());
        settle();
        tracker = opened();
        final Changes changes = poll(whole.token());
        assertThat(changes.whole()).as("answered whole after the restart").isFalse();
        assertThat(changes.changed()).as("issues told changed on a quiet board").isEmpty();
        assertThat(kinds())
                .as("requests of the first poll after the restart: a quiet board's")
                .isEqualTo(quiet());
    }

    @Test
    void aWholeReadOutlastsOneReadGitHubDidNotAnswer() {
        // Harm: one dropped connection or one 502 of GitHub's among hundreds of reads throws a
        // whole read of minutes away, and the project is left out of the planner's board.
        github.faults().next(1, REPOSITORY_LIST, Fault.CUT);
        github.faults().next(1, ITEM_PAGES, Fault.BAD_GATEWAY);
        final BoardContent whole = tracker.read(new View.WholeBoard());
        github.faults().clear();
        assertThat(whole.issues()).as("the board answered").isNotEmpty();
        assertThat(kinds())
                .as("the reads GitHub did not answer, each asked again")
                .containsEntry(REPOSITORY_LIST + " fault CUT", 1)
                .containsEntry(ITEM_PAGES + " fault BAD_GATEWAY", 1);
    }

    @Test
    void aReadGitHubKeepsFailingEndsTheWholeReadUnreachable() {
        // Harm: a read tried again without end keeps the planner waiting on a GitHub that is down.
        github.faults().next(100, REPOSITORY_LIST, Fault.BAD_GATEWAY);
        final Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(
                        () -> tracker.read(new View.WholeBoard()));
        github.faults().clear();
        assertThat(thrown).as("the whole read refused").isInstanceOf(TrackerException.class);
        assertThat(((TrackerException) thrown).failure())
                .as("as GitHub unreachable")
                .isInstanceOf(Failure.Unreachable.class);
        // Three tries of each list read that was running when the first gave up, four at once.
        assertThat(kinds().getOrDefault(REPOSITORY_LIST + " fault BAD_GATEWAY", 0))
                .as("tries of the failing reads")
                .isBetween(3, 12);
    }

    @Test
    void aSecondWriteAfterARateLimitHoldIsToldWithTheFirstExactly() {
        // Harm: a write cut by the rate limit is told as written or forgotten, and the copy then
        // holds a board GitHub does not show.
        final BoardContent whole = whole();
        final Issue first = onBoard(whole, 1);
        final Issue second = onBoard(whole, 2);
        final ScopeRef scope = first.scope();
        settle();
        // The create goes by REST before the item changes' mutation, which the limit refuses:
        // the batch is cut in its middle.
        github.faults().next(1, "GraphQL mutation", Fault.RATE_LIMIT);
        final List<BatchResult> cut =
                measured(
                        "cut write",
                        () ->
                                tracker.execute(
                                        List.of(
                                                new Batch(
                                                        new BatchId("cut"),
                                                        List.of(
                                                                new Command.CreateIssue(
                                                                        new CommandId("create"),
                                                                        new LocalId("new"),
                                                                        scope,
                                                                        "Made before the limit",
                                                                        "Body",
                                                                        null),
                                                                new Command.MoveTo(
                                                                        new CommandId("move"),
                                                                        first.ref(),
                                                                        otherColumn(
                                                                                whole, first))))),
                                        Duration.ofMinutes(5)));
        github.faults().clear();
        System.out.println("cut write answered: " + cut + " first held " + first.column());
        final List<CommandResult> told = commands(cut);
        assertThat(told.get(0))
                .as("the create, sent by REST before the mutation")
                .isInstanceOf(CommandResult.Done.class);
        assertThat(told.get(1))
                .as("the move, refused by the rate limit")
                .isInstanceOfAny(CommandResult.Failed.class, CommandResult.NotSent.class);
        Edits.advance(board, held(told.get(1)).plusSeconds(1));
        final List<BatchResult> later =
                measured(
                        "write after the hold",
                        () ->
                                tracker.execute(
                                        move(second, otherColumn(whole, second)),
                                        Duration.ofMinutes(5)));
        assertThat(commands(later))
                .as("the second write after the hold")
                .allMatch(each -> each instanceof CommandResult.Done);
        final Changes changes = poll(whole.token());
        // The refused move left the first as it was; the issue the cut write made is told as new,
        // since the write's answer never reached the caller.
        assertThat(changes.changed())
                .as(
                        "issues told changed: the one moved after the hold and the one the cut write made")
                .hasSize(2)
                .allMatch(
                        each ->
                                each.ref().equals(second.ref())
                                        || "Made before the limit".equals(each.title()))
                .extracting(Issue::ref)
                .contains(second.ref());
        // Our own writes moved the project: its filter's page is read, asked at most twice.
        assertThat(walked())
                .as("item pages read by the filter after both writes")
                .isLessThanOrEqualTo(2);
        assertThat(wholePages).as("pages of every item's time").hasValue(0);
        assertThat(kinds().getOrDefault(ITEM_PAGES, 0)).as("no item page with values").isZero();
        assertThat(pagesAnew())
                .as("REST item pages answered anew: at most the one holding the moved issue")
                .isLessThanOrEqualTo(1);
        assertThat(listsRead())
                .as("repository lists read: only those of the issues the writes touched")
                .isSubsetOf(
                        changes.changed().stream()
                                .map(each -> repositoryOf(each.ref()))
                                .collect(Collectors.toSet()));
        settle();
        assertSettledThenQuiet(
                changes.token(),
                changes.changed().stream()
                        .map(each -> repositoryOf(each.ref()))
                        .collect(Collectors.toSet()));
    }

    @Test
    void anIssueAddedToTheBoardAfterItWasMadeCostsOneItemPage() {
        // Harm: an existing issue added to the board on GitHub outside Porelo costs the whole item
        // list, or is not told.
        final String repository = firstRepository();
        final String added = Edits.newIssue(board, repository, "Made off the board", false);
        // Making the issue moves its repository's open issue count on every page; the priming
        // poll reads those pages anew, so the add below is measured alone.
        final ChangeToken primed = primed();
        addToBoard(added);
        settle();
        final Changes changes = poll(primed);
        assertThat(refs(changes.changed()))
                .as("issues told changed: the one added")
                .containsExactly(seen(added));
        // An add moves the project and the new item: the filter finds it, asked at most twice.
        assertThat(walked()).as("item pages read by the filter").isBetween(1, 2);
        assertThat(wholePages).as("pages of every item's time").hasValue(0);
        assertThat(kinds().getOrDefault(ITEM_PAGES, 0)).as("no item page with values").isZero();
    }

    @Test
    void anIssueMadeOnTheBoardCostsThePagesOfItsRepositoryAndOneReadByName() {
        // Harm: an issue made on the board on GitHub outside Porelo costs the whole item list read
        // again by name, or is not told.
        final ChangeToken primed = primed();
        final String repository = firstRepository();
        final String added = Edits.newIssue(board, repository, "Made on the board", true);
        settle();
        final Changes changes = poll(primed);
        assertThat(refs(changes.changed()))
                .as("issues told changed: the one made")
                .containsExactly(seen(added));
        // The repository's list since its newest time, and the filter's item pages.
        assertThat(kinds().getOrDefault(REPOSITORY_LIST, 0))
                .as("pages of the repository's list since its newest time")
                .isEqualTo(1);
        assertThat(walked()).as("item pages read by the filter").isBetween(1, 2);
        assertThat(wholePages).as("pages of every item's time").hasValue(0);
        assertThat(kinds().getOrDefault(ITEM_PAGES, 0)).as("no item page with values").isZero();
    }

    @Test
    void anIssueMadeInARepositoryNewToTheBoardIsAnsweredWithItsPriorityAndReadOnFromThen() {
        // Harm: the first issue of a repository is shown without the priority its caller set, and
        // a later change of it at GitHub is never told, until a person reloads the board.
        final BoardContent whole = wholeWithout(thirdRepository());
        final IssueRef made = madeWithPriority(whole, WEB + emptied);

        final Changes first = poll(whole.token());
        Edits.title(board, plain(made), "Titled at GitHub");
        settle();
        final Changes second = poll(first.token());

        assertThat(told(first, made).fields())
                .as("the fields of the issue made")
                .containsEntry(new FieldName("Priority"), new FieldValue.Option("High"));
        assertThat(told(second, made).title())
                .as("the title changed at GitHub")
                .isEqualTo("Titled at GitHub");
    }

    @Test
    void anIssueMadeWithAPriorityAndThenReadByNameIsWrittenWithItsPriorityGuarded() {
        // Harm: a second save of an issue just made is refused as changed elsewhere on its
        // Priority, though nobody touched it.
        final BoardContent whole = whole();
        final IssueRef made = madeWithPriority(whole, openOnBoard(whole, 0).scope().value());

        final Issue named = tracker.read(new View.Issues(made)).issue(made).orElseThrow();
        poll(whole.token());
        final Issue held = cached(made).orElseThrow();
        final List<BatchResult> written =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("second"),
                                        List.of(
                                                Expectation.unchanged(
                                                        made,
                                                        named.version(),
                                                        new Part.BoardField(
                                                                new FieldName("Priority")))),
                                        List.of(
                                                new Command.SetTitle(
                                                        new CommandId("t"), made, "Made anew")))),
                        Duration.ofMinutes(5));

        assertThat(named.fields())
                .as("the fields read by name")
                .containsEntry(new FieldName("Priority"), new FieldValue.Option("High"));
        assertThat(named.version()).as("one version in both").isEqualTo(held.version());
        assertThat(commands(written))
                .as("the write guarding Priority")
                .allMatch(each -> each instanceof CommandResult.Done);
    }

    @Test
    void theCacheHoldsThePriorityOfAnIssueMadeWithItBeforeAnyRead() {
        // Harm: the cache keeps the issue as written without its Priority, takes each right read
        // of the same second for one that lags, and refuses the next write as a conflict.
        final BoardContent whole = whole();
        final IssueRef made = madeWithPriority(whole, openOnBoard(whole, 0).scope().value());

        assertThat(cached(made).orElseThrow().fields())
                .as("the fields the cache holds right after the write")
                .containsEntry(new FieldName("Priority"), new FieldValue.Option("High"));
    }

    @Test
    void aCacheFileThatLacksARepositoryOfTheBoardMendsItselfAtItsFirstRefresh() {
        // Harm: a cache written before stays wrong for good after the adapter was updated.
        final BoardContent whole = wholeWithout(thirdRepository());
        final IssueRef made = madeWithPriority(whole, WEB + emptied);
        tracker = opened();

        final Changes first = poll(whole.token());

        assertThat(listsRead()).as("repository lists read").contains(emptied);
        assertThat(told(first, made).fields())
                .as("the fields of the issue made")
                .containsEntry(new FieldName("Priority"), new FieldValue.Option("High"));
    }

    @Test
    void anIssueHeldAsOneOutsideThatIsPutOnTheBoardBringsItsRepository() {
        // Harm: a parent in a foreign repository becomes an item, and the other open issues of its
        // repository are never shown.
        final String repository = thirdRepository();
        final BoardContent without = wholeWithout(repository);
        final String outside = Edits.newIssue(board, repository, "The parent outside", false);
        final Issue child =
                without.issues().stream()
                        .filter(each -> each.onBoard() && each.open() && each.parent() == null)
                        .findFirst()
                        .orElseThrow();
        Edits.link(board, outside, plain(child.ref()));
        settle();
        final BoardContent whole = wholeAnew();
        final String other = Edits.newIssue(board, repository, "Another of it", false);
        addToBoard(outside);
        settle();

        final ChangeToken joined = poll(whole.token()).token();
        poll(joined);

        assertThat(cached(seen(other)))
                .as("another open issue of the repository, off the board")
                .isPresent();
    }

    @Test
    void aRepositoryWrittenInOtherLetterCaseIsNotReadTwice() {
        // Harm: a caller's spelling makes every poll read one repository's whole list twice.
        final BoardContent whole = whole();
        final Issue like = openOnBoard(whole, 0);
        final String repository = repositoryOf(like.ref());
        final IssueRef made =
                madeWithPriority(whole, WEB + repository.toUpperCase(java.util.Locale.ROOT));

        poll(whole.token());

        assertThat(repositoryOf(made)).as("the issue's one name").isEqualTo(repository);
        assertThat(caches.cache(new Caches.Key(WEB, ORG, 1, TOKEN)).repositories().keySet())
                .as("the repositories the cache reads")
                .filteredOn(repository::equalsIgnoreCase)
                .hasSize(1);
    }

    @Test
    void aNewRepositoryWrittenInOtherLetterCaseIsReadUnderGitHubsName() {
        // Harm: every issue of the repository has one reference until a reload and another after,
        // and none finds its parent, which GitHub names in its own spelling.
        final BoardContent whole = wholeWithout(thirdRepository());
        final IssueRef made =
                madeWithPriority(whole, WEB + emptied.toUpperCase(java.util.Locale.ROOT));
        final String number = made.value().substring(made.value().indexOf('#'));

        final Changes changes = poll(whole.token());

        assertThat(told(changes, seen(emptied + number)).fields())
                .as("the fields of the issue under GitHub's name")
                .containsEntry(new FieldName("Priority"), new FieldValue.Option("High"));
    }

    @Test
    void aSubIssueOfARepositoryNewToTheBoardKeepsItsParentWhicheverOfThemChangedLast() {
        // Harm: a story of the new repository is shown without its sub-issues until a reload,
        // since GitHub lists the issue changed last first.
        final BoardContent whole = wholeWithout(thirdRepository());
        final String story = Edits.newIssue(board, emptied, "The story", false);
        final String child = Edits.newIssue(board, emptied, "Its sub-issue", false);
        Edits.link(board, story, child);
        settle();
        Edits.title(board, child, "Its sub-issue, changed last");
        settle();
        // Only another issue is an item, so the list alone brings the story into the cache.
        addToBoard(Edits.newIssue(board, emptied, "On the board", false));
        settle();

        poll(poll(whole.token()).token());

        assertThat(cached(seen(child)).orElseThrow().parent())
                .as("the sub-issue's parent")
                .isEqualTo(seen(story));
        assertThat(cached(seen(story)).orElseThrow().children())
                .as("the story's sub-issues")
                .containsExactly(seen(child));
    }

    @Test
    void anItemArchivedBetweenTwoRequestsOfARefreshIsNoItem() {
        // Harm: an open issue whose item is archived just then is shown neither on the board nor
        // beside it, and a closed one is answered as on the board.
        final BoardContent whole = whole();
        final String repository = repositoryOf(openOnBoard(whole, 0).ref());
        final String placed = Edits.newIssue(board, repository, "Archived at once", false);
        addToBoard(placed);
        archivedById.add(nodeOf(seen(placed)));
        settle();

        poll(whole.token());

        assertThat(cached(seen(placed)).map(Issue::onBoard))
                .as("the open issue, answered as no item")
                .contains(false);
    }

    /** The repository of the board that holds the fewest of its issues. */
    private String thirdRepository() {
        final Map<String, Long> counts =
                whole().issues().stream()
                        .collect(
                                Collectors.groupingBy(
                                        each -> repositoryOf(each.ref()), Collectors.counting()));
        return counts.entrySet().stream().min(Map.Entry.comparingByValue()).orElseThrow().getKey();
    }

    /** The repository {@link #wholeWithout} emptied. */
    private String emptied = "";

    /** Deletes a repository's issues at GitHub and reads the board whole, so it is new to it. */
    private BoardContent wholeWithout(final String repository) {
        for (final Issue each : whole().issues()) {
            if (repository.equals(repositoryOf(each.ref()))) {
                Edits.delete(board, plain(each.ref()));
            }
        }
        emptied = repository;
        settle();
        return wholeAnew();
    }

    /** Makes an issue with a priority on the board through one batch. */
    private IssueRef madeWithPriority(final BoardContent whole, final String scope) {
        final LocalId made = new LocalId("made");
        final List<BatchResult> written =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("create"),
                                        List.of(
                                                new Command.CreateIssue(
                                                        new CommandId("c1"),
                                                        made,
                                                        new ScopeRef(scope),
                                                        "Made here",
                                                        "Body",
                                                        null),
                                                new Command.MoveTo(
                                                        new CommandId("c2"),
                                                        made,
                                                        Objects.requireNonNull(
                                                                openOnBoard(whole, 0).column())),
                                                new Command.SetField(
                                                        new CommandId("c3"),
                                                        made,
                                                        new FieldName("Priority"),
                                                        new FieldValue.Option("High"))))),
                        Duration.ofMinutes(5));
        assertThat(commands(written))
                .as("the create")
                .allMatch(each -> each instanceof CommandResult.Done);
        return Objects.requireNonNull(
                ((BatchResult.Written) written.getFirst()).created().get(made));
    }

    private static Issue told(final Changes changes, final IssueRef ref) {
        return changes.changed().stream()
                .filter(each -> each.ref().equals(ref))
                .findFirst()
                .orElseThrow(() -> new AssertionError(ref + " not told in " + changes.changed()));
    }

    /** A reference as the board's edits take it: owner, name and number. */
    private static String plain(final IssueRef ref) {
        return repositoryOf(ref) + ref.value().substring(ref.value().indexOf('#'));
    }

    @Test
    void anItemRemovedBySomeoneElseCostsOneItemPage() {
        // Harm: an item removed on GitHub outside Porelo costs the whole item list, or stays on
        // the planner's board.
        final BoardContent whole = whole();
        final Issue removed = onBoard(whole, 0);
        final ChangeToken primed = primed();
        removeItemOf(removed);
        settle();
        final Changes changes = poll(primed);
        // An open issue stays on the board as one that is no item; a closed one leaves it.
        assertThat(
                        changes.gone().contains(removed.ref())
                                || changes.changed().stream()
                                        .anyMatch(
                                                i -> i.ref().equals(removed.ref()) && !i.onBoard()))
                .as("the issue told as no item any more")
                .isTrue();
        // The item count fell: every item's time is read once, no item page with its values.
        assertThat(kinds().getOrDefault(STAMP_PAGES, 0))
                .as("pages of every item's time")
                .isBetween(1, pagesOf(whole().issues().size()));
        assertThat(kinds().getOrDefault(ITEM_PAGES, 0)).as("item pages with their values").isZero();
    }

    /**
     * Reads the board whole, then lets a first change on GitHub make the copy walk the item list
     * once and keep its pages' tags.
     *
     * @return The token of the poll that kept them.
     */
    @Test
    void aMoveOnABoardTheCopyHoldsCostsItsReadItsLookAndItsMutationAndNoFieldRead() {
        // Harm: every write reads the board's fields the copy already holds, one request more
        // than a move needs, and forty moves miss their bound.
        final BoardContent whole = whole();
        final Issue issue = onBoard(whole, 4);
        settle();
        github.clearServed();
        final List<BatchResult> written =
                tracker.execute(move(issue, otherColumn(whole, issue)), Duration.ofMinutes(5));
        final Map<String, Integer> asked = kinds();
        assertThat(commands(written))
                .as("the move written")
                .allMatch(each -> each instanceof CommandResult.Done);
        assertThat(asked)
                .as("requests of a move on a held board: no read of the board's fields")
                .doesNotContainKey("GraphQL ProjectFields");
        assertThat(asked.values().stream().mapToInt(Integer::intValue).sum())
                .as("requests of a move on a held board: the read, the look and the mutation")
                .isLessThanOrEqualTo(3);
    }

    /** Three open items on the board without parent or children, one of each repository. */
    private List<Issue> oneOfEachRepository(final BoardContent whole) {
        final Map<String, Issue> byRepository = new TreeMap<>();
        for (final Issue each : whole.issues()) {
            if (each.onBoard()
                    && each.open()
                    && each.parent() == null
                    && each.children().isEmpty()) {
                byRepository.putIfAbsent(repositoryOf(each.ref()), each);
            }
        }
        assertThat(byRepository).as("an open item in each of the board's repositories").hasSize(3);
        return List.copyOf(byRepository.values());
    }

    @Test
    void aStorysChildrenAreAnsweredInGitHubsOrderOnEveryRead() {
        // Harm: the planner shows a story's issues in another order than GitHub's, sorted by
        // their references, and a reorder written from that order moves the wrong issues.
        final List<Issue> one = oneOfEachRepository(whole());
        final Issue story = one.get(0);
        final IssueRef first = one.get(2).ref();
        final IssueRef second = one.get(1).ref();
        assertThat(first.value())
                .as("GitHub's order runs against the references' order")
                .isGreaterThan(second.value());
        Edits.link(board, plain(story.ref()), plain(first));
        Edits.link(board, plain(story.ref()), plain(second));
        settle();
        final BoardContent anew = wholeAnew();
        assertThat(
                        anew.issues().stream()
                                .filter(each -> each.ref().equals(story.ref()))
                                .findFirst()
                                .orElseThrow()
                                .children())
                .as("a whole read")
                .containsExactly(first, second);
        assertThat(byName(story.ref()).children())
                .as("read by name from the cache")
                .containsExactly(first, second);
        final List<BatchResult> written =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("reorder"),
                                        List.of(
                                                new Command.SetChildren(
                                                        new CommandId("order"),
                                                        story.ref(),
                                                        new Members.Exactly<IssueId>(
                                                                List.of(second, first)))))),
                        Duration.ofMinutes(5));
        assertThat(commands(written))
                .as("the reorder written")
                .allMatch(each -> each instanceof CommandResult.Done);
        assertThat(byName(story.ref()).children())
                .as("read by name right after the reorder")
                .containsExactly(second, first);
    }

    @Test
    void writesAcrossTheBoardsRepositoriesAreEachAnsweredAndNeverLeftUnknown() {
        // Harm: a move, a create or a blocker of an issue in another repository than the first
        // comes back Unknown with nothing written, and the planner can neither tell nor retry.
        final BoardContent whole = whole();
        final Map<String, Issue> byRepository = new TreeMap<>();
        for (final Issue each : whole.issues()) {
            if (each.onBoard() && each.open() && each.parent() == null) {
                byRepository.putIfAbsent(repositoryOf(each.ref()), each);
            }
        }
        assertThat(byRepository).as("an open item in each of the board's repositories").hasSize(3);
        final List<Issue> one = List.copyOf(byRepository.values());
        final Issue own = one.get(0);
        final Issue lib = one.get(1);
        final Issue app = one.get(2);
        // The story in the first repository holds the others as sub-issues; app waits on lib.
        Edits.link(board, plain(own.ref()), plain(lib.ref()));
        Edits.link(board, plain(own.ref()), plain(app.ref()));
        settle();
        final List<List<Batch>> writes =
                List.of(
                        List.of(
                                new Batch(
                                        new BatchId("moves"),
                                        List.of(
                                                new Command.MoveTo(
                                                        new CommandId("m1"),
                                                        lib.ref(),
                                                        otherColumn(whole, lib)),
                                                new Command.MoveTo(
                                                        new CommandId("m2"),
                                                        app.ref(),
                                                        otherColumn(whole, app))))),
                        List.of(
                                new Batch(
                                        new BatchId("create"),
                                        List.of(
                                                new Command.CreateIssue(
                                                        new CommandId("c1"),
                                                        new LocalId("made"),
                                                        app.scope(),
                                                        "Made in the third repository",
                                                        "Body",
                                                        null),
                                                new Command.SetParent(
                                                        new CommandId("c2"),
                                                        new LocalId("made"),
                                                        own.ref())))),
                        List.of(
                                new Batch(
                                        new BatchId("blocker"),
                                        List.of(
                                                new Command.SetBlockers(
                                                        new CommandId("b1"),
                                                        own.ref(),
                                                        Members.add(lib.ref()))))));
        for (final List<Batch> write : writes) {
            final List<BatchResult> results = tracker.execute(write, Duration.ofMinutes(5));
            System.out.println("cross-repository write: " + results);
            assertThat(commands(results))
                    .as("each command of " + write.getFirst().id() + " answered as written")
                    .allMatch(each -> each instanceof CommandResult.Done);
            settle();
        }
    }

    @Test
    void writesOfIssuesOffTheBoardAreEachAnsweredAndNeverLeftUnknown() {
        // Harm: a move of an open issue off the board, a create, a blocker off the board or a
        // parent of a new issue comes back Unknown with nothing written.
        final List<String> repositories =
                whole().issues().stream()
                        .map(each -> repositoryOf(each.ref()))
                        .distinct()
                        .sorted()
                        .toList();
        assertThat(repositories).as("the board's repositories").hasSize(3);
        final IssueRef lib = seen(Edits.newIssue(board, repositories.get(1), "Off lib", false));
        final IssueRef app = seen(Edits.newIssue(board, repositories.get(2), "Off app", false));
        settle();
        final BoardContent whole = wholeAnew();
        final Issue own =
                whole.issues().stream()
                        .filter(each -> each.onBoard() && each.open() && each.parent() == null)
                        .filter(each -> repositoryOf(each.ref()).equals(repositories.get(0)))
                        .findFirst()
                        .orElseThrow();
        final Issue appIssue =
                whole.issues().stream()
                        .filter(each -> each.ref().equals(app))
                        .findFirst()
                        .orElseThrow();
        assertThat(appIssue.onBoard()).as("the app issue is off the board").isFalse();
        final List<List<Batch>> writes =
                List.of(
                        List.of(
                                new Batch(
                                        new BatchId("moves"),
                                        List.of(
                                                new Command.MoveTo(
                                                        new CommandId("m1"),
                                                        lib,
                                                        otherColumn(whole, own)),
                                                new Command.MoveTo(
                                                        new CommandId("m2"),
                                                        app,
                                                        otherColumn(whole, own))))),
                        List.of(
                                new Batch(
                                        new BatchId("create"),
                                        List.of(
                                                new Command.CreateIssue(
                                                        new CommandId("c1"),
                                                        new LocalId("made"),
                                                        appIssue.scope(),
                                                        "Made off the board",
                                                        "Body",
                                                        null),
                                                new Command.MoveTo(
                                                        new CommandId("c2"),
                                                        new LocalId("made"),
                                                        otherColumn(whole, own)),
                                                new Command.SetParent(
                                                        new CommandId("c3"),
                                                        new LocalId("made"),
                                                        own.ref())))),
                        List.of(
                                new Batch(
                                        new BatchId("blocker"),
                                        List.of(
                                                new Command.SetBlockers(
                                                        new CommandId("b1"),
                                                        own.ref(),
                                                        Members.add(lib))))));
        for (final List<Batch> write : writes) {
            final List<BatchResult> results = tracker.execute(write, Duration.ofMinutes(5));
            System.out.println("off-board write: " + results);
            assertThat(commands(results))
                    .as("each command of " + write.getFirst().id() + " answered as written")
                    .allMatch(each -> each instanceof CommandResult.Done);
            settle();
        }
    }

    @Test
    void aChildTakenOutOfAListAndAParentMovedAreInTheAnswerAsTheyStandAfterTheWrite() {
        // Harm: the answer holds only the issue the command named, so the planner keeps a child
        // whose parent the write cleared, or an old parent with a child it lost, at their old
        // versions until it reads them again.
        final BoardContent whole = whole();
        final List<Issue> top =
                whole.issues().stream()
                        .filter(each -> each.onBoard() && each.open() && each.parent() == null)
                        .filter(each -> each.children().isEmpty())
                        .limit(3)
                        .toList();
        assertThat(top).as("three open items without parent or children").hasSize(3);
        final Issue story = top.get(0);
        final Issue child = top.get(1);
        final Issue other = top.get(2);
        Edits.link(board, plain(story.ref()), plain(child.ref()));
        Edits.link(board, plain(story.ref()), plain(other.ref()));
        settle();

        final List<BatchResult> taken =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("out"),
                                        List.of(
                                                new Command.SetChildren(
                                                        new CommandId("s1"),
                                                        story.ref(),
                                                        new Members.Exactly<IssueId>(
                                                                List.of(other.ref())))))),
                        Duration.ofMinutes(5));
        assertThat(commands(taken))
                .as("the list set")
                .allMatch(CommandResult.Done.class::isInstance);
        final Map<IssueRef, Issue> answered = answered(taken);
        assertThat(answered)
                .as("the answer holds the story and the child that left its list")
                .containsKeys(story.ref(), child.ref());
        assertThat(answered.get(child.ref()).parent())
                .as("the child taken out has no parent")
                .isNull();
        settle();

        final List<BatchResult> moved =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("moved"),
                                        List.of(
                                                new Command.SetParent(
                                                        new CommandId("p1"),
                                                        other.ref(),
                                                        child.ref())))),
                        Duration.ofMinutes(5));
        assertThat(commands(moved))
                .as("the parent set")
                .allMatch(CommandResult.Done.class::isInstance);
        final Map<IssueRef, Issue> after = answered(moved);
        assertThat(after)
                .as("the answer holds the issue, its old parent and its new parent")
                .containsKeys(other.ref(), story.ref(), child.ref());
        assertThat(after.get(story.ref()).children())
                .as("the old parent no longer lists the issue")
                .doesNotContain(other.ref());
    }

    @Test
    void theStoryAChildLeftForAWholeListIsInTheAnswerAsTheWriteLeftIt() {
        // Harm: the answer holds the list that took the child, never the story the child left, so
        // the planner keeps that story's children at its old version, and its next save that
        // takes another of them is refused as changed elsewhere.
        final Story story = story();
        final Issue taker = story.free();
        assertLeftAnswered(
                story,
                new Command.SetChildren(
                        new CommandId("e1"),
                        taker.ref(),
                        new Members.Exactly<IssueId>(List.of(story.first().ref()))),
                List.of(story.second().ref()));
    }

    @Test
    void theStoryAChildLeftForAnAddedChildIsInTheAnswerAsTheWriteLeftIt() {
        // Harm: as for a whole list, the story a child added elsewhere left stays at its old
        // version in the planner, which refuses the story's next save.
        final Story story = story();
        final Issue taker = story.free();
        assertLeftAnswered(
                story,
                new Command.SetChildren(
                        new CommandId("a1"), taker.ref(), Members.add(story.second().ref())),
                List.of(story.first().ref()));
    }

    /** A story of two children as the planner writes it, and one free issue beside it. */
    private record Story(Issue story, Issue first, Issue second, Issue free) {}

    private Story story() {
        final List<Issue> top =
                whole().issues().stream()
                        .filter(each -> each.onBoard() && each.open() && each.parent() == null)
                        .filter(each -> each.children().isEmpty())
                        .limit(4)
                        .toList();
        assertThat(top).as("four open items without parent or children").hasSize(4);
        // The story's list as the planner writes it, through the adapter, so the cache holds it.
        final List<BatchResult> set =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("story"),
                                        List.of(
                                                new Command.SetChildren(
                                                        new CommandId("s1"),
                                                        top.get(0).ref(),
                                                        new Members.Exactly<IssueId>(
                                                                List.of(
                                                                        top.get(1).ref(),
                                                                        top.get(2).ref())))))),
                        Duration.ofMinutes(5));
        assertThat(commands(set))
                .as("the story's list set")
                .allMatch(CommandResult.Done.class::isInstance);
        settle();
        return new Story(
                Objects.requireNonNull(answered(set).get(top.get(0).ref())),
                top.get(1),
                top.get(2),
                top.get(3));
    }

    private void assertLeftAnswered(
            final Story story, final Command.SetChildren take, final List<IssueRef> stays) {
        final List<BatchResult> taken =
                tracker.execute(
                        List.of(new Batch(new BatchId("take"), List.of(take))),
                        Duration.ofMinutes(5));
        assertThat(commands(taken))
                .as("the list set")
                .allMatch(CommandResult.Done.class::isInstance);
        final Map<IssueRef, Issue> answered = answered(taken);
        assertThat(answered)
                .as("the answer holds the story the child left")
                .containsKey(story.story().ref());
        final Issue left = answered.get(story.story().ref());
        assertThat(left.children()).as("the story as the write left it").isEqualTo(stays);
        assertThat(left.version())
                .as("the story's version moved with the write")
                .isNotEqualTo(story.story().version());
        settle();
        // Read anew: whole() keeps the board it read first.
        final Issue read =
                tracker.read(new View.WholeBoard()).issues().stream()
                        .filter(each -> each.ref().equals(story.story().ref()))
                        .findFirst()
                        .orElseThrow();
        assertThat(left.version())
                .as("the story's version as a read after the write gives it")
                .isEqualTo(read.version());
    }

    private static Map<IssueRef, Issue> answered(final List<BatchResult> results) {
        final Map<IssueRef, Issue> answered = new java.util.HashMap<>();
        for (final BatchResult each : results) {
            if (each instanceof BatchResult.Written written) {
                for (final Issue issue : written.issues()) {
                    answered.put(issue.ref(), issue);
                }
            }
        }
        return answered;
    }

    private ChangeToken primed() {
        final BoardContent whole = whole();
        Edits.move(board, 5, "Done");
        settle();
        final ChangeToken primed = poll(whole.token()).token();
        settle();
        return primed;
    }

    /** The pages of the board's REST item list answered anew, not 304. */
    private int pagesAnew() {
        return kinds().getOrDefault(REST_ITEMS, 0);
    }

    // ---------------------------------------------------------------- the rig

    /** Opens the tracker anew on the same files, as a restarted adapter does. */
    private GitHubIssueTracker opened() {
        return opened(BOARD);
    }

    /** Opens a tracker of the board under the address given. */
    private GitHubIssueTracker opened(final BoardRef address) {
        // The pace waits by moving the board's clock, never on real time.
        final Pace pace =
                new Pace(
                        clock, LimitFactors.DEFAULT, wait -> Edits.advance(board, wait), telemetry);
        // The fake's answers carry the board's clock in their Date, as GitHub's carry GitHub's.
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        final GitHubClient rest =
                new GitHubClient(
                                github.base(),
                                URI.create(WEB),
                                new Http(http, HttpObserver.NONE),
                                Strictness.LENIENT)
                        .withListener(CallMeter::heard);
        final GitHubProjects projects =
                behind(
                        new GitHubGraphQl(
                                        github.base(),
                                        new Http(http, HttpObserver.NONE),
                                        Strictness.LENIENT)
                                .withListener(CallMeter::heard));
        final IssueCall.Maker calls =
                new IssueCall.Maker(
                        web -> rest, web -> projects, Duration.ofMinutes(5), Clock.systemUTC());
        caches =
                Caches.inFolder(
                        files.resolve("cache"),
                        clock,
                        (whole, own) -> {
                            logged.add(whole);
                            exported.add(own);
                        },
                        (took, by) -> fileTimes.add(by));
        return new GitHubIssueTracker(
                calls, pace, new Access(URI.create(WEB), TOKEN), address, caches);
    }

    /** A client whose reads of the project leave out the items unseen, as GitHub's lag does. */
    private GitHubProjects behind(final GitHubProjects target) {
        return (GitHubProjects)
                Proxy.newProxyInstance(
                        GitHubProjects.class.getClassLoader(),
                        new Class<?>[] {GitHubProjects.class},
                        (proxy, method, arguments) -> {
                            final Object answer;
                            try {
                                answer = method.invoke(target, arguments);
                            } catch (final InvocationTargetException e) {
                                throw e.getCause();
                            }
                            if (method.getName().equals("projectItemStamps")
                                    && arguments[5] == null) {
                                wholePages.incrementAndGet();
                            }
                            return switch (answer) {
                                case GitHubProjects bound -> behind(bound);
                                case GitHubGraphQl.Look look -> behind(look);
                                case GitHubGraphQl.ItemStamps stamps ->
                                        new GitHubGraphQl.ItemStamps(
                                                stamps.items().stream()
                                                        .filter(i -> !hidden(i.issueId()))
                                                        .toList(),
                                                stamps.pageInfo(),
                                                stamps.cost(),
                                                stamps.totalCount());
                                case GitHubGraphQl.ProjectItemValues values ->
                                        new GitHubGraphQl.ProjectItemValues(
                                                values.items().stream()
                                                        .filter(i -> !hidden(i.issueId()))
                                                        .toList(),
                                                values.pageInfo(),
                                                values.cost(),
                                                values.totalCount());
                                case GitHubGraphQl.IssueBoard read -> behind(read);
                                case null, default -> answer;
                            };
                        });
    }

    /** How many items GitHub's count lacks though its lists show them. */
    private int countBehind;

    private boolean hidden(final @Nullable String issue) {
        return unseen(issue) || issue != null && unlisted.contains(issue);
    }

    private boolean unseen(final @Nullable String issue) {
        return issue != null && unseen.contains(issue);
    }

    private GitHubGraphQl.Look behind(final GitHubGraphQl.Look look) {
        final List<GitHubGraphQl.ProjectField> fields = new ArrayList<>(look.fields());
        if (fieldAdded) {
            fields.add(
                    new GitHubGraphQl.ProjectField("F_added", "Added", "TEXT", List.of(), 999_999));
        }
        return new GitHubGraphQl.Look(
                look.projectUpdatedAt(),
                look.itemCount() - unseen.size() - countBehind,
                fields,
                look.moreFields(),
                look.repositories(),
                look.issues(),
                look.cost(),
                look.answeredAt());
    }

    private GitHubGraphQl.IssueBoard behind(final GitHubGraphQl.IssueBoard read) {
        final List<GitHubGraphQl.@Nullable IssueOnBoard> issues = new ArrayList<>();
        for (final GitHubGraphQl.@Nullable IssueOnBoard one : read.issues()) {
            if (one != null && archivedById.contains(one.issue().id())) {
                issues.add(
                        new GitHubGraphQl.IssueOnBoard(
                                one.issue(),
                                one.itemId(),
                                one.values(),
                                one.valuesPage(),
                                one.valueCount(),
                                true));
                continue;
            }
            issues.add(
                    one == null || !unseen(one.issue().id())
                            ? one
                            : new GitHubGraphQl.IssueOnBoard(
                                    one.issue(),
                                    null,
                                    List.of(),
                                    new GitHubGraphQl.PageInfo(false, null),
                                    0,
                                    false));
        }
        return new GitHubGraphQl.IssueBoard(issues, read.cost());
    }

    /** The board as the test's one whole read answered it; null before. */
    private @Nullable BoardContent held;

    /** A person's reload: the board read anew, the cache thrown away. */
    private BoardContent wholeAnew() {
        try {
            final BoardContent read = tracker.read(new View.Reload());
            held = read;
            return read;
        } finally {
            github.clearServed();
        }
    }

    /** Reads the board whole once, and empties the record after; a later call answers that read. */
    private BoardContent whole() {
        final BoardContent before = held;
        if (before != null) {
            return before;
        }
        try {
            final BoardContent read = tracker.read(new View.WholeBoard());
            held = read;
            return read;
        } finally {
            github.clearServed();
            wholePages.set(0);
        }
    }

    /** Polls with a token, the record emptied before so it holds the poll alone. */
    private Changes poll(final ChangeToken token) {
        github.clearServed();
        final Changes changes = tracker.read(new View.ChangedSince(token));
        System.out.println(
                "poll: "
                        + kinds()
                        + " "
                        + changes.changed().stream()
                                .map(each -> each.ref().value() + " " + each.column())
                                .toList()
                        + " gone "
                        + changes.gone());
        return changes;
    }

    private <T> T measured(final String step, final Supplier<T> work) {
        github.clearServed();
        try {
            return work.get();
        } finally {
            System.out.println(step + ": " + kinds());
            github.clearServed();
        }
    }

    /** Moves the board's clock past a settling, so its last change marks it. */
    private void settle() {
        Edits.advance(board, SETTLED);
    }

    private Map<String, Integer> kinds() {
        final Map<String, Integer> kinds = new TreeMap<>();
        for (final Served one : github.served()) {
            kinds.merge(
                    one.kind()
                            + (one.notModified() ? " 304" : "")
                            + ("none".equals(one.fault()) ? "" : " fault " + one.fault()),
                    1,
                    Integer::sum);
        }
        return kinds;
    }

    /**
     * The requests of a poll that finds nothing, the first after a whole read too: the look at the
     * board and its repositories in one request. A whole read's token holds each repository's count
     * and newest time as a look saw them right after its lists, so no list is asked. The look
     * carries the board's fields too, since no change of a field moves the board's time.
     */
    private Map<String, Integer> quiet() {
        return Map.of(LOOK_ALL, 1);
    }

    /**
     * Polls once the board settled, on the token the poll after our writes gave, and once more on
     * the token that poll gave.
     */
    private void assertSettledThenQuiet(final ChangeToken token, final Set<String> written) {
        // Our own write moved the project's time: the first poll after it asks the filter once.
        final Changes settled = poll(token);
        assertThat(settled.changed()).as("issues told once the board settled").isEmpty();
        assertThat(kinds().keySet())
                .as("kinds of request of the poll once the board settled")
                .isSubsetOf(
                        LOOK_ALL,
                        FIELDS_READ,
                        ITEM_PAGES,
                        STAMP_PAGES,
                        BY_ID,
                        REPOSITORY_LIST,
                        REPOSITORY_LIST + " 304");
        assertThat(kinds().getOrDefault(FIELDS_READ, 0))
                .as("reads of the board's fields once the board settled")
                .isLessThanOrEqualTo(1);
        assertThat(listsRead())
                .as("repository lists read once the board settled: only those written")
                .isSubsetOf(written);
        assertThat(walked()).as("filter pages read once the board settled").isLessThanOrEqualTo(1);
        assertThat(wholePages).as("pages of every item's time").hasValue(0);
        assertThat(pagesAnew()).as("REST item pages read once the board settled").isZero();
        assertThat(total())
                .as("requests of the poll once the board settled")
                .isLessThanOrEqualTo(3);
        final Changes quiet = poll(settled.token());
        assertThat(quiet.changed()).as("issues told by the next poll").isEmpty();
        // No change of the board's fields moves its time, as measured: the quiet poll reads them.
        assertThat(kinds()).as("requests of the next poll: a quiet board's").isEqualTo(quiet());
    }

    /** The repositories whose list of open issues was asked, answered anew or 304. */
    private Set<String> listsRead() {
        final Set<String> read = new TreeSet<>();
        for (final Served one : github.served()) {
            if (REPOSITORY_LIST.equals(one.kind())) {
                final String path = one.path();
                final int from = path.indexOf("/repos/") + "/repos/".length();
                read.add(path.substring(from, path.indexOf("/issues", from)));
            }
        }
        return read;
    }

    /** An issue's repository as a list's path names it: its owner and name. */
    /** The issue GitHub names in full, as the tracker names it on this board. */
    private static IssueRef seen(final String full) {
        assertThat(full).as("GitHub's full name").startsWith(ORG + "/");
        return new IssueRef(full.substring(ORG.length() + 1));
    }

    private static String repositoryOf(final IssueRef ref) {
        final String value = ref.value();
        return ORG + "/" + value.substring(0, value.indexOf('#'));
    }

    private int total() {
        return github.served().size();
    }

    /** The item pages read: GraphQL walks and REST pages answered anew. */
    /** {@return how many pages of a hundred hold a count} */
    private static int pagesOf(final int count) {
        return Math.max(1, (count + 99) / 100);
    }

    private int walked() {
        int pages = 0;
        for (final Served one : github.served()) {
            if (WALKS.contains(one.kind())) {
                pages++;
            }
        }
        return pages;
    }

    private List<Path> copyFiles() throws IOException {
        try (Stream<Path> listed = Files.list(files.resolve("cache"))) {
            return listed.sorted().toList();
        }
    }

    private String firstRepository() {
        return whole().issues().stream()
                .map(each -> repositoryOf(each.ref()))
                .findFirst()
                .orElseThrow();
    }

    private static Issue onBoard(final BoardContent whole, final int index) {
        return whole.issues().stream().filter(Issue::onBoard).skip(index).findFirst().orElseThrow();
    }

    private static String otherColumn(final BoardContent whole, final Issue issue) {
        return whole.issues().stream()
                .map(Issue::column)
                .filter(each -> each != null && !each.equals(issue.column()))
                .findFirst()
                .orElseThrow();
    }

    private static List<Batch> move(final Issue issue, final String column) {
        return List.of(
                new Batch(
                        new BatchId("move"),
                        List.of(new Command.MoveTo(new CommandId("m1"), issue.ref(), column))));
    }

    private static List<CommandResult> commands(final List<BatchResult> results) {
        final List<CommandResult> commands = new ArrayList<>();
        for (final BatchResult each : results) {
            if (each instanceof BatchResult.Written written) {
                commands.addAll(written.commands());
            } else {
                throw new AssertionError("A batch not written: " + each);
            }
        }
        return commands;
    }

    private static List<IssueRef> refs(final List<Issue> issues) {
        return issues.stream().map(Issue::ref).collect(Collectors.toList());
    }

    /** How long GitHub's rate limit holds, as the refused command says. */
    private static Duration held(final CommandResult refused) {
        if (refused instanceof CommandResult.Failed failed
                && failed.why() instanceof Failure.RateLimited limited) {
            return limited.retryAfter();
        }
        return Duration.ofMinutes(1);
    }

    /** Adds an issue made off the board to it, as someone else on GitHub does. */
    private void addToBoard(final String reference) {
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        new GitHubGraphQl(github.base(), new Http(http, HttpObserver.NONE), Strictness.LENIENT)
                .addProjectItems(
                        "someone-elses-token", board.projectId(), List.of(nodeOf(seen(reference))));
        github.clearServed();
    }

    /** {@return an issue's node id, read by a client of its own} */
    private String nodeOf(final IssueRef ref) {
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        final int hash = ref.value().indexOf('#');
        final String[] repository = repositoryOf(ref).split("/");
        return Objects.requireNonNull(
                new GitHubClient(
                                github.base(),
                                URI.create(WEB),
                                new Http(http, HttpObserver.NONE),
                                Strictness.LENIENT)
                        .issue(
                                "someone-elses-token",
                                repository[0],
                                repository[1],
                                Long.parseLong(ref.value().substring(hash + 1)))
                        .nodeId());
    }

    /**
     * Counts the pages of the board's REST item list, as the adapter pages it, that hold an item of
     * a repository; read by a client of its own, the record emptied after.
     */
    private int pagesHolding(final String repository) {
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        final GitHubClient other =
                new GitHubClient(
                        github.base(),
                        URI.create(WEB),
                        new Http(http, HttpObserver.NONE),
                        Strictness.LENIENT);
        int holding = 0;
        @Nullable String after = null;
        do {
            final CursorPage<ProjectItemSummary> page =
                    other.projectItemsIfChanged("someone-elses-token", ORG, 1, after, PAGE, null)
                            .value();
            if (page.items().stream()
                    .anyMatch(
                            item ->
                                    item.issue() != null
                                            && item.issue().repository().endsWith(repository))) {
                holding++;
            }
            after = page.after();
        } while (after != null);
        github.clearServed();
        return holding;
    }

    /** Takes an issue's item off the board as someone else on GitHub does, by its own client. */
    private void removeItemOf(final Issue issue) {
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        final GitHubGraphQl other =
                new GitHubGraphQl(
                        github.base(), new Http(http, HttpObserver.NONE), Strictness.LENIENT);
        final String number = issue.ref().value().substring(issue.ref().value().indexOf('#') + 1);
        @Nullable String after = null;
        while (true) {
            final GitHubGraphQl.ProjectItems page =
                    other.projectItems("someone-elses-token", ORG, 1, after);
            for (final GitHubGraphQl.ProjectItem item : page.items()) {
                if (item.issue() != null
                        && String.valueOf(item.issue().number()).equals(number)
                        && repositoryOf(issue.ref()).equals(item.issue().repository())) {
                    other.deleteProjectItems(
                            "someone-elses-token", board.projectId(), List.of(item.id()));
                    github.clearServed();
                    return;
                }
            }
            if (!page.pageInfo().hasNextPage()) {
                throw new IllegalStateException("No item of " + issue.ref());
            }
            after = page.pageInfo().endCursor();
        }
    }

    /** The board's clock, so the adapter's time is the time the fake's board shows. */
    private final class BoardClock extends Clock {

        private final Board board;

        BoardClock(final Board board) {
            this.board = board;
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
            return board.now().minus(clockBack);
        }
    }
}
