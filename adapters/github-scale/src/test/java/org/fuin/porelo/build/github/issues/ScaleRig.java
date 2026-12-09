package org.fuin.porelo.build.github.issues;

import java.io.IOException;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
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
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.IssueTracker;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The shipped GitHub adapter's issue tracker on the real GitHub client against the forge clients'
 * fake GitHub, on a generated board of real size, with the board copies in a directory of the
 * test's own. It reads, polls and writes only through {@link IssueTracker}, as the planner does,
 * and measures what each step asked of GitHub.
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

    /** The time that lets a change of GitHub's settle for the adapter's tokens. */
    static final Duration SETTLED = BoardChanges.SETTLING.plusSeconds(1);

    /** The pages of a hundred items a walk of the whole board asks. */
    static final int WHOLE_PAGES = (SHAPE.items() + 99) / 100;

    /**
     * The most item page requests a step asks without walking the board: what a delta asks, the
     * items its filter names. A looser line would hide a partial walk, the fault this test is
     * after.
     */
    /**
     * The share of each charged time the fake waits, so requests sent at once overlap and its
     * longest chain is measured, not overstated; the fake's own guidance names 0.05.
     */
    static final double WAITING = 0.05;

    static final int MOST_ITEM_PAGES = 3;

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

    private final List<Step> steps = new ArrayList<>();

    private final List<Target> targets = new ArrayList<>();

    /** One answer of the adapter that was the board or a list whole, and its call's log lines. */
    record Answered(String name, String what, List<String> lines) {}

    /**
     * What one step asked of GitHub.
     *
     * @param name What the step did.
     * @param kinds The requests by kind, a 304 or a fault counted under its own key.
     * @param requests All requests.
     * @param notModified The 304s.
     * @param bytes The answers' body bytes.
     * @param chargedMillis The time GitHub would have taken, every request added up.
     * @param elapsedMillis What the program waited for GitHub: the longest chain of requests, those
     *     sent at once side by side.
     * @param wallMillis The time the step took here.
     * @param itemPages The requests that read the board's items: GraphQL item and stamp pages and
     *     REST item pages answered whole.
     */
    record Step(
            String name,
            Map<String, Integer> kinds,
            int requests,
            int notModified,
            long bytes,
            long chargedMillis,
            long elapsedMillis,
            long wallMillis,
            int itemPages) {}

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
     * What a reader of the board holds between polls: the tokens in memory and the board's issues,
     * as the planner holds them.
     */
    static final class Held {
        @Nullable ChangeToken board;
        final Map<String, Issue> issues = new LinkedHashMap<>();
    }

    /** How the board's first page of a poll came out. */
    enum Answer {
        UNCHANGED,
        DELTA,
        WHOLE
    }

    /**
     * One poll's answer.
     *
     * @param answer How the board came out.
     * @param issues The board's issues it answered.
     * @param lists The repositories whose lists the answer named failed.
     */
    record Poll(Answer answer, List<Issue> issues, Map<String, Integer> lists) {}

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
     * Starts a fake on a newly generated board whose last change has settled, and an adapter on it.
     *
     * @param name The case's name, which its record is written under.
     * @param files Where the adapter keeps its board copies and list tokens.
     */
    ScaleRig(final String name, final Path files) throws IOException {
        this.name = name;
        this.files = files;
        // Made as long ago as a change takes to settle, so the board's clock then stands with the
        // system's, which the GitHub client reads a rate limit's reset against.
        this.board =
                BoardGenerator.generate(
                        ORG, 1, SHAPE, SEED, Clock.offset(Clock.systemUTC(), SETTLED.negated()));
        Edits.advance(board, SETTLED);
        this.github = FakeGitHub.start(board, CostModel.measured().waiting(WAITING));
        this.clock = new BoardClock(board);
        this.tracker = adapter();
    }

    /**
     * Stands for a restart of the adapter process: a new pace, new tokens and a new service on the
     * same files.
     */
    void restart() {
        tracker = adapter();
    }

    private IssueTracker adapter() {
        // The pace waits for a write's turn by moving the board's clock, never on real time.
        final Pace pace = new Pace(clock, LimitFactors.DEFAULT, wait -> Edits.advance(board, wait));
        final BoardChanges changes =
                new BoardChanges(pace, new ListMarkFiles(files.resolve("lists")));
        // GitHub's answers carry GitHub's clock, here the board's.
        final HttpClient http =
                new BoardDateHttpClient(
                        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                        board::now);
        final GitHub rest =
                new GitHubClient(github.base(), URI.create(WEB), http, Strictness.LENIENT)
                        .withListener(CallMeter::heard)
                        .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
        final GitHubProjects projects =
                new GitHubGraphQl(github.base(), http, Strictness.LENIENT)
                        .withListener(CallMeter::heard)
                        .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
        final IssueCall.Maker calls =
                new IssueCall.Maker(
                        web -> rest, web -> projects, Duration.ofMinutes(5), Clock.systemUTC());
        final GitHubIssues issues =
                new GitHubIssues(
                        calls,
                        pace,
                        changes,
                        log::add,
                        new BoardCopyFiles(files.resolve("boards")));
        return new GitHubIssueTracker(issues, calls, pace, ACCESS, new BoardRef(BOARD));
    }

    /**
     * Removes, as someone else on GitHub, the last item of the first page of the board's REST item
     * list, the item the next page's cursor names.
     */
    void removeLastOfFirstListPage() {
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        final GitHub rest =
                new GitHubClient(github.base(), URI.create(WEB), http, Strictness.LENIENT);
        final var first =
                java.util.Objects.requireNonNull(
                        rest.projectItemsIfChanged(ACCESS.token(), ORG, 1, null, 100, null)
                                .value());
        new GitHubGraphQl(github.base(), http, Strictness.LENIENT)
                .deleteProjectItems(
                        ACCESS.token(), board.projectId(), List.of(first.items().getLast().id()));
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
        final long started = System.nanoTime();
        @Nullable T value = null;
        @Nullable RuntimeException failure = null;
        try {
            value = work.get();
        } catch (final RuntimeException e) {
            failure = e;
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
        int notModified = 0;
        long bytes = 0;
        long charged = 0;
        int itemPages = 0;
        for (final Served one : served) {
            final String key =
                    one.kind()
                            + (one.notModified() ? " 304" : "")
                            + ("none".equals(one.fault()) ? "" : " fault " + one.fault());
            kinds.merge(key, 1, Integer::sum);
            if (one.notModified()) {
                notModified++;
            }
            bytes += one.bytes();
            charged += one.charged().toMillis();
            if (itemPage(one)) {
                itemPages++;
            }
        }
        noteUnknown(served);
        return new Step(
                step, kinds, served.size(), notModified, bytes, charged, elapsed, wall, itemPages);
    }

    private void noteUnknown(final List<Served> served) {
        for (final Served one : served) {
            if ("unknown".equals(one.kind()) || one.status() == 501) {
                UNKNOWN.add(
                        name + ": " + one.method() + " " + one.path() + " (" + one.kind() + ")");
            }
        }
    }

    private static boolean itemPage(final Served one) {
        return one.kind().equals("GraphQL ProjectItems")
                || one.kind().equals("GraphQL ProjectItemStamps")
                || (one.kind().equals("GET /orgs/{org}/projectsV2/{number}/items")
                        && one.status() == 200);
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
     * Polls as the planner's quiet poll asks: one question of what changed since its token, which
     * covers the board's items, its repositories' lists and the blockers off it; the board whole at
     * an opening.
     */
    Poll poll(final Held held) {
        final int before = log.size();
        final Answer answer;
        final List<Issue> answered;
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
            for (final IssueRef gone : changes.gone()) {
                held.issues.remove(gone.value());
            }
            changes.failed().keySet().forEach(scope -> failed.put(scope.value(), 1));
        }
        if (answer == Answer.WHOLE) {
            held.issues.clear();
            ANSWERED.add(new Answered(name, "board", lines(before)));
        }
        for (final Issue issue : answered) {
            held.issues.put(issue.ref().value(), issue);
        }
        return new Poll(answer, answered, failed);
    }

    private List<String> lines(final int from) {
        synchronized (log) {
            return List.copyOf(log.subList(from, log.size()));
        }
    }

    /** The first item of the board the reader holds. */
    static Issue firstItem(final Held held) {
        return held.issues.values().stream().filter(Issue::onBoard).findFirst().orElseThrow();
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
            json.append("}, \"notModified\": ")
                    .append(step.notModified())
                    .append(", \"bytes\": ")
                    .append(step.bytes())
                    .append(", \"chargedMillis\": ")
                    .append(step.chargedMillis())
                    .append(", \"elapsedMillis\": ")
                    .append(step.elapsedMillis())
                    .append(", \"wallMillis\": ")
                    .append(step.wallMillis())
                    .append(", \"itemPageRequests\": ")
                    .append(step.itemPages())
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
