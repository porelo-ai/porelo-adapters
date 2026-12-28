package org.fuin.porelo.build.github.issues;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.fuin.porelo.build.github.tracker.Caches;
import org.fuin.porelo.build.github.tracker.GitHubIssueTracker;
import org.fuin.porelo.build.http.Transport;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.forge.github.fake.Board;
import org.fuin.porelo.forge.github.fake.BoardGenerator;
import org.fuin.porelo.forge.github.fake.BoardShape;
import org.fuin.porelo.forge.github.fake.CostModel;
import org.fuin.porelo.forge.github.fake.Edits;
import org.fuin.porelo.forge.github.fake.FakeGitHub;
import org.fuin.porelo.forge.github.fake.Served;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.IssueTracker;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The shipped GitHub adapter's issue tracker on the real GitHub client against the forge clients'
 * fake GitHub, on a generated board of real size, with its cache file in a directory of the test's
 * own. It reads, polls and writes only through {@link IssueTracker}, as the planner does, and
 * measures what each step asked of GitHub.
 */
final class ScaleRig implements AutoCloseable {

    /** The seed every case generates its board from, so every run reads the same board. */
    static final long SEED = 1;

    static final String ORG = "fake-org";

    static final String WEB = "https://github.com/";

    static final String BOARD = WEB + "orgs/" + ORG + "/projects/1";

    static final Access ACCESS = new Access(URI.create(WEB), "fake-token-of-the-scale-test");

    static final BoardShape SHAPE = BoardShape.real();

    /** The board's repositories as scopes, named as the generator names them. */
    static final List<String> SCOPES = scopes();

    /** The status options the generator gives the board, in its order. */
    static final List<String> STATUSES =
            List.of("Backlog", "Ready", "In progress", "In review", "Blocked", "Done", "Dropped");

    /** A minute and a second: a change by someone else then lies after the adapter's last look. */
    static final Duration LATER = Duration.ofSeconds(61);

    /** The pages of a hundred items a read of every item asks. */
    static final int WHOLE_PAGES = (SHAPE.items() + 99) / 100;

    /**
     * The most pages the values of every item take when read in ranges of days, as a first opening
     * reads them: one page more for each of its six ranges but the first, since no range's last
     * page is full.
     */
    static final int MOST_RANGED_PAGES = WHOLE_PAGES + 5;

    /**
     * The most pages of a hundred issues the repositories' lists take: one page more than their
     * issues fill for each repository, since no repository's last page is full.
     */
    static final int MOST_LIST_PAGES =
            SHAPE.repositories() + (SHAPE.items() - SHAPE.drafts() + SHAPE.issuesOffBoard()) / 100;

    /**
     * The share of each charged time the fake waits, so requests sent at once overlap and its
     * longest chain is measured, not overstated; the fake's own guidance names 0.05.
     */
    static final double WAITING = 0.05;

    /** The kind of the fake's quick check. */
    static final String LOOK = "GraphQL Look";

    /** The kind of a page of items with their values. */
    static final String ITEMS = "GraphQL ProjectItemValues";

    /** The kind of a page of items with their times alone. */
    static final String STAMPS = "GraphQL ProjectItemStamps";

    /** The kind of a repository's issue list, with {@code since=} or without. */
    static final String LIST = "GET /repos/{owner}/{repo}/issues";

    /** The kind of a GraphQL write, its operation's name after it. */
    static final String MUTATION = "GraphQL mutation";

    /** Every whole answer the adapter gave in this JVM, with the log lines of its call. */
    static final List<Answered> ANSWERED = Collections.synchronizedList(new ArrayList<>());

    /** Every request the fake did not know, in this JVM. */
    static final List<String> UNKNOWN = Collections.synchronizedList(new ArrayList<>());

    final String name;

    final FakeGitHub github;

    final Board board;

    final Clock clock;

    final Path files;

    final List<String> log = Collections.synchronizedList(new ArrayList<>());

    /** The board as the planner reaches it; a new one after a restart, on the same files. */
    IssueTracker tracker;

    /** The rig's own GraphQL client, which no step counts as the adapter's. */
    private final GitHubGraphQl own;

    private final List<Step> steps = new ArrayList<>();

    private final List<Target> targets = new ArrayList<>();

    /** The adapter's repository lists asked with {@code since=} in the step measured. */
    private final AtomicInteger sinceLists = new AtomicInteger();

    /** The adapter's pages of items with values asked with a filter in the step measured. */
    private final AtomicInteger filteredValues = new AtomicInteger();

    /** The adapter's pages of items' times alone asked with a filter in the step measured. */
    private final AtomicInteger filteredTimes = new AtomicInteger();

    /** Run once right after the adapter's next quick check answered, before it goes on. */
    private final AtomicReference<@Nullable Runnable> afterLook = new AtomicReference<>();

    /**
     * The requests the rig sent itself during the step measured, by kind, left out of its count.
     */
    private final Map<String, Integer> ownRequests = Collections.synchronizedMap(new TreeMap<>());

    /** One answer of the adapter that was the board whole, and its call's log lines. */
    record Answered(String name, String what, List<String> lines) {}

    /**
     * What one step asked of GitHub.
     *
     * @param name What the step did.
     * @param kinds The requests by kind, a fault counted under its own key.
     * @param requests All requests.
     * @param bytes The answers' body bytes.
     * @param chargedMillis The time GitHub would have taken, every request added up.
     * @param elapsedMillis What the program waited for GitHub: the longest chain of requests, those
     *     sent at once side by side.
     * @param wallMillis The time the step took here.
     * @param quickChecks The quick checks: GraphQL looks at the project and its repositories.
     * @param sinceLists The repository lists asked with {@code since=}.
     * @param filteredValuePages The pages of items with values asked with a filter.
     * @param wholeValuePages The pages of items with values asked without one: of every item.
     * @param filteredTimePages The pages of items' times alone asked with a filter.
     * @param wholeTimePages The pages of items' times alone asked without one: of every item.
     */
    record Step(
            String name,
            Map<String, Integer> kinds,
            int requests,
            long bytes,
            long chargedMillis,
            long elapsedMillis,
            long wallMillis,
            int quickChecks,
            int sinceLists,
            int filteredValuePages,
            int wholeValuePages,
            int filteredTimePages,
            int wholeTimePages) {

        /** {@return the requests of a kind, faulted ones included} */
        int count(final String kind) {
            return ScaleRig.count(kinds, kind);
        }

        /** {@return the writes: GraphQL mutations and REST requests that change something} */
        int writes() {
            int count = count(MUTATION);
            for (final Map.Entry<String, Integer> entry : kinds.entrySet()) {
                final String kind = entry.getKey();
                if (kind.startsWith("POST ")
                        || kind.startsWith("PATCH ")
                        || kind.startsWith("PUT ")
                        || kind.startsWith("DELETE ")) {
                    count += entry.getValue();
                }
            }
            return count;
        }

        /** {@return the repository list pages read whole, without {@code since=}} */
        int wholeListPages() {
            return Math.max(0, count(LIST) - sinceLists);
        }

        /** {@return the reads of named issues: by node id, by number, or one issue by REST} */
        int issueReads() {
            return count("GraphQL IssueBoard")
                    + count("GraphQL IssueBoardByNumber")
                    + count("GET /repos/{owner}/{repo}/issues/{issue_number}");
        }

        /** {@return the pages of a read of every item, with values or with times alone} */
        int wholePages() {
            return wholeValuePages + wholeTimePages;
        }

        /** {@return all pages of items, filtered or whole, with values or with times alone} */
        int itemPages() {
            return wholePages() + filteredValuePages + filteredTimePages;
        }

        /**
         * {@return whether the step read the project whole, as a hard refresh does: every item's
         * time and every repository's list, the values in ranges each with a filter}
         */
        boolean hardRefresh() {
            return wholeTimePages >= WHOLE_PAGES && wholeListPages() >= SHAPE.repositories();
        }
    }

    /** A target a case asserts, with the value measured. */
    record Target(String figure, String target, String value, boolean met) {}

    /** The answer of a step, or the failure it threw. */
    record Outcome<T>(@Nullable T value, @Nullable RuntimeException failure, Step step) {

        /** {@return the answer; the failure is thrown again when the step failed} */
        T get() {
            if (failure != null) {
                throw failure;
            }
            if (value == null) {
                throw new IllegalStateException("the step " + step.name() + " answered nothing");
            }
            return value;
        }
    }

    /**
     * What a reader of the board holds between polls: the token in memory and the board's issues,
     * as the planner holds them.
     */
    static final class Held {
        @Nullable ChangeToken board;
        final Map<String, Issue> issues = new LinkedHashMap<>();
    }

    /** How the board came out of a poll. */
    enum Answer {
        UNCHANGED,
        DELTA,
        WHOLE
    }

    /**
     * One poll's answer.
     *
     * @param answer How the board came out.
     * @param issues The board's issues it answered as changed.
     * @param gone The issues it answered as gone.
     * @param lists The repositories whose lists the answer named failed.
     */
    record Poll(Answer answer, List<Issue> issues, List<String> gone, Map<String, Integer> lists) {}

    /**
     * An item of the board as the rig reads it with its own client.
     *
     * @param itemId The item's node id.
     * @param reference Its issue's reference, {@code owner/name#number}.
     * @param open Whether its issue is open.
     */
    record Listed(String itemId, String reference, boolean open) {}

    /** The board's clock, so the adapter's time is the time the fake's board shows. */
    private static final class BoardClock extends Clock {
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
            return board.now();
        }
    }

    /**
     * Starts a fake on a newly generated board whose last change lies a minute back, none of its
     * items changed on that day, and an adapter on it.
     *
     * @param name The case's name, which its record is written under.
     * @param files Where the adapter keeps its cache file.
     */
    ScaleRig(final String name, final Path files) throws IOException {
        this(name, files, 0);
    }

    /**
     * Starts a fake on a newly generated board whose last change lies a minute back, and an adapter
     * on it. The items changed on the day of that change are set, since the adapter's filter takes
     * whole days: the generated times put more of them on it the later in a day a case runs.
     *
     * @param name The case's name, which its record is written under.
     * @param files Where the adapter keeps its cache file.
     * @param ofTheDay How many items, the first in the project's order, changed on that day.
     */
    ScaleRig(final String name, final Path files, final int ofTheDay) throws IOException {
        this(name, files, SHAPE, CostModel.measured().waiting(WAITING), null);
        final Instant day = board.now().minus(LATER).truncatedTo(ChronoUnit.DAYS);
        board.retime((index, old) -> index < ofTheDay ? day : old.minus(Duration.ofDays(2)));
    }

    /**
     * Starts a fake on a newly generated board of the shape given, its items' times set anew when a
     * function is given, and an adapter on it.
     *
     * @param name The case's name, which its record is written under.
     * @param files Where the adapter keeps its cache file.
     * @param shape The board's shape.
     * @param model The time GitHub takes for each request, and the share of it the fake waits.
     * @param retime Each item's new time by its place in the project's order and its old time; null
     *     to keep the generated times.
     */
    ScaleRig(
            final String name,
            final Path files,
            final BoardShape shape,
            final CostModel model,
            final @Nullable BiFunction<Integer, Instant, Instant> retime)
            throws IOException {
        this.name = name;
        this.files = files;
        // Made a minute ago, so the board's clock then stands with the system's, which the
        // GitHub client reads a rate limit's reset against.
        this.board =
                BoardGenerator.generate(
                        ORG,
                        1,
                        shape,
                        SEED,
                        // Whole seconds, so two runs' times lie the same distance from the start.
                        Clock.tick(
                                Clock.offset(Clock.systemUTC(), LATER.negated()),
                                Duration.ofSeconds(1)));
        if (retime != null) {
            board.retime(retime);
        }
        Edits.advance(board, LATER);
        this.github = FakeGitHub.start(board, model);
        this.clock = new BoardClock(board);
        this.own =
                new GitHubGraphQl(
                        github.base(),
                        new Http(
                                HttpClient.newBuilder()
                                        .followRedirects(HttpClient.Redirect.NEVER)
                                        .build(),
                                HttpObserver.NONE),
                        Strictness.LENIENT);
        this.tracker = adapter();
    }

    /**
     * Stands for a restart of the adapter process: a new pace, new caches read from their file and
     * a new service on the same files.
     */
    void restart() {
        tracker = adapter();
    }

    private IssueTracker adapter() {
        // The pace and the caches run on the board's clock: a write's turn is waited by moving
        // it, and a week between comparisons passes when the fake's clock moves on.
        final Pace pace = new Pace(clock, LimitFactors.DEFAULT, wait -> Edits.advance(board, wait));
        // The fake's answers carry the board's clock in their Date, as GitHub's carry GitHub's.
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        final Retry again = ReadTries.of(LimitFactors.DEFAULT, Telemetry.off());
        final GitHub rest =
                counted(
                        GitHub.class,
                        new GitHubClient(
                                        github.base(),
                                        URI.create(WEB),
                                        new Http(http, HttpObserver.NONE),
                                        Strictness.LENIENT)
                                .withListener(CallMeter::heard)
                                .withRetry(again)
                                .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES));
        final GitHubProjects projects =
                counted(
                        GitHubProjects.class,
                        new GitHubGraphQl(
                                        github.base(),
                                        new Http(http, HttpObserver.NONE),
                                        Strictness.LENIENT)
                                .withListener(CallMeter::heard)
                                .withRetry(again)
                                .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES));
        final IssueCall.Maker calls =
                new IssueCall.Maker(
                        web -> rest, web -> projects, Duration.ofMinutes(5), Clock.systemUTC());
        return new GitHubIssueTracker(
                calls,
                pace,
                ACCESS,
                new BoardRef(BOARD),
                Caches.inFolder(files.resolve("cache"), log::add, clock));
    }

    /**
     * Wraps a client so the rig learns what the fake's record cannot tell: which repository lists
     * were asked with {@code since=} and which pages of items with a filter. Every call goes on to
     * the client unchanged; a client it answers is wrapped as well.
     */
    private <C> C counted(final Class<C> type, final C client) {
        final InvocationHandler handler =
                (proxy, method, arguments) -> {
                    final Object[] given = arguments == null ? new Object[0] : arguments;
                    note(method, given);
                    final Object answer;
                    try {
                        answer = method.invoke(client, given);
                    } catch (final InvocationTargetException e) {
                        throw e.getCause();
                    }
                    if ("look".equals(method.getName())) {
                        final @Nullable Runnable then = afterLook.getAndSet(null);
                        if (then != null) {
                            then.run();
                        }
                    }
                    return type.isInstance(answer) ? counted(type, type.cast(answer)) : answer;
                };
        return type.cast(
                Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private void note(final Method method, final Object[] given) {
        final Class<?>[] types = method.getParameterTypes();
        if ("issues".equals(method.getName())) {
            for (int at = 0; at < types.length; at++) {
                if (types[at] == Instant.class && given[at] != null) {
                    sinceLists.incrementAndGet();
                }
            }
        }
        if ("projectItemValues".equals(method.getName()) && filtered(method, given, 6)) {
            filteredValues.incrementAndGet();
        }
        if ("projectItemStamps".equals(method.getName()) && filtered(method, given, 5)) {
            filteredTimes.incrementAndGet();
        }
    }

    /**
     * {@return whether a page of items is asked with a filter}
     *
     * @param at The place of the filter among the arguments, the last text of them.
     */
    private static boolean filtered(final Method method, final Object[] given, final int at) {
        final Class<?>[] types = method.getParameterTypes();
        if (types.length <= at
                || types[at] != String.class
                || List.of(types).lastIndexOf(String.class) != at) {
            // Counted wrong in silence, a whole read would pass for a filtered one.
            throw new IllegalStateException("No filter in place " + at + " of " + method);
        }
        return given[at] instanceof String filter && !filter.isBlank();
    }

    /** Runs a change of someone else's right after the adapter's next quick check answered. */
    void afterNextLook(final Runnable change) {
        afterLook.set(change);
    }

    /** GitHub's full name of an issue the tracker named, which the rig and its edits use. */
    static String full(final IssueRef ref) {
        return ORG + "/" + ref.value();
    }

    /** The first page of the board's items, read with the rig's own client; drafts left out. */
    List<Listed> listed() {
        return prepare(
                () -> {
                    final List<Listed> listed = new ArrayList<>();
                    for (final GitHubGraphQl.ProjectItem item :
                            own.projectItems(ACCESS.token(), ORG, 1, null, 100).items()) {
                        final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
                        if (issue != null && !item.archived()) {
                            listed.add(
                                    new Listed(
                                            item.id(),
                                            issue.repository() + "#" + issue.number(),
                                            "OPEN".equalsIgnoreCase(issue.state())));
                        }
                    }
                    return listed;
                });
    }

    /** The open items of the board's first page the reader holds, as the rig lists them. */
    List<Listed> openItems(final Held held) {
        return listed().stream()
                .filter(Listed::open)
                .filter(item -> held.issues.containsKey(item.reference()))
                .toList();
    }

    /** Removes an item from the board, as someone else on GitHub. */
    void removeItem(final String itemId) {
        prepare(() -> own.deleteProjectItems(ACCESS.token(), board.projectId(), List.of(itemId)));
    }

    /**
     * Sets the Status field's options anew, as someone else on GitHub: the same names on new ids,
     * every item's status emptied. Sent in a step, its requests are left out of the step's count.
     */
    void setStatusOptionsAnew() {
        final GitHubGraphQl.ProjectField status =
                own.projectFields(ACCESS.token(), ORG, 1, null).fields().stream()
                        .filter(field -> "Status".equals(field.name()))
                        .findFirst()
                        .orElseThrow();
        final List<GitHubGraphQl.NewOption> options = new ArrayList<>();
        for (final GitHubGraphQl.FieldOption option : status.options()) {
            final @Nullable String color = option.color();
            final @Nullable String description = option.description();
            options.add(
                    new GitHubGraphQl.NewOption(
                            option.name(),
                            color == null ? "GRAY" : color,
                            description == null ? "" : description));
        }
        own.setFieldOptions(ACCESS.token(), status.id(), options);
        ownRequests.merge("GraphQL ProjectFields", 1, Integer::sum);
        ownRequests.merge(MUTATION + " SetFieldOptions", 1, Integer::sum);
    }

    /** {@return whether the adapter keeps a cache file under the rig's folder} */
    boolean cacheFileKept() throws IOException {
        final Path folder = files.resolve("cache");
        if (!Files.isDirectory(folder)) {
            return false;
        }
        try (Stream<Path> walk = Files.walk(folder)) {
            return walk.anyMatch(Files::isRegularFile);
        }
    }

    /** Moves the board's clock on. */
    void advance(final Duration time) {
        Edits.advance(board, time);
    }

    /**
     * Runs a step with the record emptied before it, keeping what it asked of GitHub.
     *
     * @param step What the step does.
     * @param work The step.
     * @return Its answer or failure, and its figures.
     */
    <T> Outcome<T> measure(final String step, final Supplier<T> work) {
        github.clearServed();
        sinceLists.set(0);
        filteredValues.set(0);
        filteredTimes.set(0);
        ownRequests.clear();
        final long started = System.nanoTime();
        @Nullable T value = null;
        @Nullable RuntimeException failure = null;
        try {
            value = work.get();
        } catch (final RuntimeException e) {
            failure = e;
        } finally {
            afterLook.set(null);
        }
        final long wall = (System.nanoTime() - started) / 1_000_000;
        final Step figures = figures(step, github.served(), github.elapsed().toMillis(), wall);
        steps.add(figures);
        return new Outcome<>(value, failure, figures);
    }

    /** Runs a step without measuring it, the record emptied after it. */
    <T> T prepare(final Supplier<T> work) {
        try {
            return work.get();
        } finally {
            noteUnknown(github.served());
            github.clearServed();
        }
    }

    private Step figures(
            final String step, final List<Served> served, final long elapsed, final long wall) {
        final Map<String, Integer> kinds = new TreeMap<>();
        long bytes = 0;
        long charged = 0;
        for (final Served one : served) {
            final String key =
                    one.kind() + ("none".equals(one.fault()) ? "" : " fault " + one.fault());
            kinds.merge(key, 1, Integer::sum);
            bytes += one.bytes();
            charged += one.charged().toMillis();
        }
        int requests = served.size();
        synchronized (ownRequests) {
            for (final Map.Entry<String, Integer> mine : ownRequests.entrySet()) {
                final int seen = kinds.getOrDefault(mine.getKey(), 0);
                requests -= Math.min(mine.getValue(), seen);
                if (seen > mine.getValue()) {
                    kinds.put(mine.getKey(), seen - mine.getValue());
                } else {
                    kinds.remove(mine.getKey());
                }
            }
        }
        noteUnknown(served);
        final int values = count(kinds, ITEMS);
        final int ofValues = Math.min(filteredValues.get(), values);
        final int times = count(kinds, STAMPS);
        final int ofTimes = Math.min(filteredTimes.get(), times);
        return new Step(
                step,
                kinds,
                requests,
                bytes,
                charged,
                elapsed,
                wall,
                count(kinds, LOOK),
                sinceLists.get(),
                ofValues,
                values - ofValues,
                ofTimes,
                times - ofTimes);
    }

    private static int count(final Map<String, Integer> kinds, final String kind) {
        int count = 0;
        for (final Map.Entry<String, Integer> entry : kinds.entrySet()) {
            // A mutation's kind names its operation after it, a fault its kind after it.
            if (entry.getKey().equals(kind) || entry.getKey().startsWith(kind + " ")) {
                count += entry.getValue();
            }
        }
        return count;
    }

    private void noteUnknown(final List<Served> served) {
        for (final Served one : served) {
            if ("unknown".equals(one.kind()) || one.status() == 501) {
                UNKNOWN.add(
                        name + ": " + one.method() + " " + one.path() + " (" + one.kind() + ")");
            }
        }
    }

    /**
     * Notes a target and whether it was met, for the case's record.
     *
     * @return Whether it was met.
     */
    boolean target(
            final String figure, final String target, final Object value, final boolean met) {
        targets.add(new Target(figure, target, String.valueOf(value), met));
        return met;
    }

    /**
     * Opens the board as a reader with no token does: the board whole, which covers its items, the
     * open issues of its repositories that are no items and the issues off it an item waits on.
     */
    Held wholeRead() {
        final Held held = new Held();
        poll(held);
        return held;
    }

    /**
     * Polls as the planner's quiet poll asks: what changed since its token; the board whole at an
     * opening.
     */
    Poll poll(final Held held) {
        final int before = log.size();
        final Answer answer;
        final List<Issue> answered;
        final List<String> gone = new ArrayList<>();
        final Map<String, Integer> failed = new TreeMap<>();
        final @Nullable ChangeToken since = held.board;
        if (since == null) {
            final BoardContent whole = tracker.read(new View.WholeBoard());
            answer = Answer.WHOLE;
            answered = whole.issues();
            held.board = whole.token();
        } else {
            final Changes changes = tracker.read(new View.ChangedSince(since));
            answer =
                    changes.whole()
                            ? Answer.WHOLE
                            : changes.changed().isEmpty() && changes.gone().isEmpty()
                                    ? Answer.UNCHANGED
                                    : Answer.DELTA;
            answered = changes.changed();
            held.board = changes.token();
            for (final IssueRef one : changes.gone()) {
                held.issues.remove(full(one));
                gone.add(full(one));
            }
            changes.failed().keySet().forEach(scope -> failed.put(scope.value(), 1));
        }
        if (answer == Answer.WHOLE) {
            held.issues.clear();
            ANSWERED.add(new Answered(name, "board", lines(before)));
        }
        for (final Issue issue : answered) {
            held.issues.put(full(issue.ref()), issue);
        }
        return new Poll(answer, answered, gone, failed);
    }

    private List<String> lines(final int from) {
        synchronized (log) {
            return List.copyOf(log.subList(from, log.size()));
        }
    }

    /** A status other than the one the issue has. */
    static String otherStatus(final Issue issue) {
        final @Nullable String now = issue.column();
        return STATUSES.stream().filter(status -> !status.equals(now)).findFirst().orElseThrow();
    }

    /** Writes the case's record to {@code target/performance/<case>.json}. */
    void write() throws IOException {
        final StringBuilder json = new StringBuilder();
        json.append("{\n  \"case\": ").append(text(name)).append(",\n  \"steps\": [");
        for (int at = 0; at < steps.size(); at++) {
            final Step step = steps.get(at);
            json.append(at == 0 ? "\n" : ",\n")
                    .append("    {\"step\": ")
                    .append(text(step.name()))
                    .append(", \"requests\": ")
                    .append(step.requests())
                    .append(", \"byKind\": {");
            int kind = 0;
            for (final Map.Entry<String, Integer> entry : step.kinds().entrySet()) {
                json.append(kind++ == 0 ? "" : ", ")
                        .append(text(entry.getKey()))
                        .append(": ")
                        .append(entry.getValue());
            }
            json.append("}, \"bytes\": ")
                    .append(step.bytes())
                    .append(", \"chargedMillis\": ")
                    .append(step.chargedMillis())
                    .append(", \"elapsedMillis\": ")
                    .append(step.elapsedMillis())
                    .append(", \"wallMillis\": ")
                    .append(step.wallMillis())
                    .append(", \"quickChecks\": ")
                    .append(step.quickChecks())
                    .append(", \"sinceLists\": ")
                    .append(step.sinceLists())
                    .append(", \"filteredValuePages\": ")
                    .append(step.filteredValuePages())
                    .append(", \"wholeValuePages\": ")
                    .append(step.wholeValuePages())
                    .append(", \"filteredTimePages\": ")
                    .append(step.filteredTimePages())
                    .append(", \"wholeTimePages\": ")
                    .append(step.wholeTimePages())
                    .append('}');
        }
        json.append("\n  ],\n  \"targets\": [");
        for (int at = 0; at < targets.size(); at++) {
            final Target target = targets.get(at);
            json.append(at == 0 ? "\n" : ",\n")
                    .append("    {\"figure\": ")
                    .append(text(target.figure()))
                    .append(", \"target\": ")
                    .append(text(target.target()))
                    .append(", \"value\": ")
                    .append(text(target.value()))
                    .append(", \"met\": ")
                    .append(target.met())
                    .append('}');
        }
        json.append("\n  ]\n}\n");
        final Path directory = Path.of("target", "performance");
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(name + ".json"), json, StandardCharsets.UTF_8);
    }

    private static String text(final String value) {
        final StringBuilder out = new StringBuilder("\"");
        for (final char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private static List<String> scopes() {
        final List<String> scopes = new ArrayList<>();
        for (int index = 1; index <= SHAPE.repositories(); index++) {
            scopes.add(String.format(Locale.ROOT, "%s%s/repo-%02d", WEB, ORG, index));
        }
        return List.copyOf(scopes);
    }

    @Override
    public void close() throws IOException {
        try {
            write();
            // The adapter's lines beside the record, for a reader asking why a case came out so.
            synchronized (log) {
                Files.write(
                        Path.of("target", "performance", name + ".log"),
                        log,
                        StandardCharsets.UTF_8);
            }
        } finally {
            github.close();
        }
    }
}
