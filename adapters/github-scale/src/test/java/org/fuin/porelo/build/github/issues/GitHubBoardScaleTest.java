package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.issues.ScaleRig.MOST_ITEM_PAGES;
import static org.fuin.porelo.build.github.issues.ScaleRig.SCOPES;
import static org.fuin.porelo.build.github.issues.ScaleRig.SETTLED;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assertj.core.api.SoftAssertions;
import org.fuin.porelo.forge.github.fake.Edits;
import org.fuin.porelo.forge.github.fake.Fault;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

/**
 * The GitHub adapter's board path on a board of real size, reached only through its issue tracker,
 * measured by the requests GitHub would be asked and the time it would take. Each case starts its
 * own fake and adapter, reads what it needs first and then measures only its step; a case that
 * misses its target fails saying by how much, and every case writes its figures to {@code
 * target/performance/<case>.json}.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GitHubBoardScaleTest {

    /** The most time a quiet poll may take, so the planner shows a board at once. */
    private static final long QUIET_POLL_MILLIS = 1000;

    /** The most time a move of one issue may take. */
    private static final long ONE_MOVE_MILLIS = 2000;

    /** The most requests a move of one issue may ask. */
    private static final int ONE_MOVE_REQUESTS = 3;

    /**
     * The most requests a story's forty moves may take: the read by name, the look beside it, and
     * eight mutations of five read-back changes, the most the client sends whole.
     */
    private static final int STORY_MOVE_REQUESTS = 10;

    /** The most time a story's forty moves may take. */
    private static final long STORY_MOVE_MILLIS = 10_000;

    /** The most time a restarted adapter's first poll may take. */
    private static final long RESTART_POLL_MILLIS = 2000;

    /** A log line that names a whole answer and why it was whole. */
    private static final Pattern WHOLE_WITH_CAUSE =
            Pattern.compile("(?i)\\bwhole\\b.*\\b(because|cause)\\b");

    /** Writes the requests the fake did not know, for its maintainer; an empty file for none. */
    @AfterAll
    static void writeUnknownCalls() throws IOException {
        final Path directory = Files.createDirectories(Path.of("target", "performance"));
        synchronized (ScaleRig.UNKNOWN) {
            Files.write(directory.resolve("unknown.txt"), ScaleRig.UNKNOWN, StandardCharsets.UTF_8);
        }
    }

    @Test
    @Order(1)
    void aFirstOpeningReadsTheBoardWholeOnce(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a reader that opens the board twice walks every item page twice, spending
        // GitHub's limit and the person's time on what the adapter already holds.
        try (ScaleRig rig = new ScaleRig("aFirstOpeningReadsTheBoardWholeOnce", files)) {
            final var first = rig.measure("whole read without a copy", rig::wholeRead);
            first.get();
            rig.target(
                    "whole read without a copy, elapsed ms",
                    "recorded only",
                    first.step().elapsedMillis(),
                    true);
            final var second = rig.measure("second whole read right after", rig::wholeRead);
            second.get();
            final int pages = second.step().itemPages();
            rig.target(
                    "item page requests of a second whole read",
                    "at most " + MOST_ITEM_PAGES,
                    pages,
                    pages <= MOST_ITEM_PAGES);
            assertThat(pages)
                    .as(
                            "item page requests of a second whole read right after the first:"
                                    + " target at most %d, was %d (%d over)",
                            MOST_ITEM_PAGES, pages, pages - MOST_ITEM_PAGES)
                    .isLessThanOrEqualTo(MOST_ITEM_PAGES);
        }
    }

    @Test
    @Order(2)
    void aQuietPollAnswersUnderOneSecond(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a poll of an unchanged board that waits on GitHub keeps the planner's board from
        // showing for seconds every time it looks.
        try (ScaleRig rig = new ScaleRig("aQuietPollAnswersUnderOneSecond", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final var poll = rig.measure("quiet poll", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final long charged = poll.step().elapsedMillis();
            rig.target("board's answer to the quiet poll", "unchanged", answer.answer(), true);
            rig.target(
                    "quiet poll, elapsed ms",
                    "under " + QUIET_POLL_MILLIS,
                    charged,
                    charged < QUIET_POLL_MILLIS);
            assertThat(charged)
                    .as(
                            "elapsed ms of a quiet poll: target under %d, was %d (%d over)",
                            QUIET_POLL_MILLIS, charged, charged - QUIET_POLL_MILLIS + 1)
                    .isLessThan(QUIET_POLL_MILLIS);
        }
    }

    @Test
    @Order(3)
    void aChangeBySomeoneElseIsADeltaPoll(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a person's move of one issue that the adapter answers by walking the whole board
        // costs a whole read on every change; one it misses leaves the planner's board wrong.
        try (ScaleRig rig = new ScaleRig("aChangeBySomeoneElseIsADeltaPoll", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Instant moved = rig.board.now().truncatedTo(ChronoUnit.SECONDS);
            Edits.move(rig.board, 0, "Dropped");
            rig.advance(SETTLED);
            final var poll = rig.measure("poll after a person's move", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final List<Issue> changed =
                    answer.issues().stream()
                            .filter(issue -> !issue.updated().isBefore(moved))
                            .toList();
            final int pages = poll.step().itemPages();
            rig.target(
                    "poll after a person's move, elapsed ms",
                    "recorded only",
                    poll.step().elapsedMillis(),
                    true);
            rig.target(
                    "board's answer",
                    "delta",
                    answer.answer(),
                    answer.answer() == ScaleRig.Answer.DELTA);
            rig.target(
                    "issues answered that changed at the move",
                    "the moved one, in Dropped",
                    changed.stream().map(i -> i.ref().value() + " " + i.column()).toList(),
                    changed.size() == 1 && "Dropped".equals(changed.getFirst().column()));
            rig.target(
                    "item page requests",
                    "at most " + MOST_ITEM_PAGES,
                    pages,
                    pages <= MOST_ITEM_PAGES);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(answer.answer())
                    .as(
                            "the board's answer to a poll after one move: target DELTA, was %s with %d issues",
                            answer.answer(), answer.issues().size())
                    .isEqualTo(ScaleRig.Answer.DELTA);
            soft.assertThat(changed.stream().map(Issue::column).toList())
                    .as(
                            "the statuses of the issues answered that changed at the move: target"
                                    + " the one moved, in Dropped; were %s",
                            changed.stream().map(issue -> issue.ref().value()).toList())
                    .containsExactly("Dropped");
            soft.assertThat(pages)
                    .as(
                            "item page requests of a poll after one move: target at most %d, was %d",
                            MOST_ITEM_PAGES, pages)
                    .isLessThanOrEqualTo(MOST_ITEM_PAGES);
            soft.assertAll();
        }
    }

    @Test
    @Order(3)
    void anItemRemovedAtTheEndOfAListPageIsToldGoneForThatOnePage(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a removal someone else made at the end of an item list page missed, or paid for
        // with a walk of every page, as the next page's kept cursor names the item gone.
        try (ScaleRig rig = new ScaleRig("anItemRemovedAtTheEndOfAListPage", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final int before = held.issues.size();
            rig.removeLastOfFirstListPage();
            rig.advance(SETTLED);
            final var poll = rig.measure("poll after a removal", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final String list = "GET /orgs/{org}/projectsV2/{number}/items";
            final int listed = poll.step().kinds().getOrDefault(list, 0);
            final int unchanged = poll.step().kinds().getOrDefault(list + " 304", 0);
            final int listPages = ScaleRig.WHOLE_PAGES;
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(answer.answer())
                    .as("answered as a delta")
                    .isEqualTo(ScaleRig.Answer.DELTA);
            soft.assertThat(held.issues)
                    .as("the removed item's issue told gone, every other issue kept")
                    .hasSize(before - 1);
            soft.assertThat(listed)
                    .as("the item list's pages answered 200: the removed item's page alone")
                    .isEqualTo(1);
            soft.assertThat(unchanged)
                    .as("every other page of the item list answered 304")
                    .isEqualTo(listPages - 1);
            soft.assertThat(poll.step().requests())
                    .as("the look, the list's pages, and five; was %s", poll.step().kinds())
                    .isLessThanOrEqualTo(1 + listPages + 5);
            soft.assertAll();
        }
    }

    @Test
    @Order(4)
    void aMoveOfOneIssueIsSavedUnderTwoSecondsWithAtMostThreeRequests(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a move the planner saves that takes seconds and many requests holds the person's
        // board; one the next poll does not show, or shows only by a whole read, is lost or costly.
        try (ScaleRig rig =
                new ScaleRig(
                        "aMoveOfOneIssueIsSavedUnderTwoSecondsWithAtMostThreeRequests", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = ScaleRig.firstItem(held);
            final String status = ScaleRig.otherStatus(issue);
            final var write =
                    rig.measure(
                            "execute of one move",
                            () -> rig.tracker.execute(moves(List.of(issue), List.of(status))));
            final List<String> outcomes = outcomes(write.get());
            final var poll = rig.measure("poll after the write", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final long charged = write.step().elapsedMillis();
            final int requests = write.step().requests();
            final @Nullable String shown = shownStatus(answer, issue.ref().value());
            rig.target(
                    "write, elapsed ms",
                    "under " + ONE_MOVE_MILLIS,
                    charged,
                    charged < ONE_MOVE_MILLIS);
            rig.target(
                    "write, GitHub requests",
                    "at most " + ONE_MOVE_REQUESTS,
                    requests,
                    requests <= ONE_MOVE_REQUESTS);
            rig.target(
                    "next poll's board answer",
                    "no whole read",
                    answer.answer(),
                    answer.answer() != ScaleRig.Answer.WHOLE);
            rig.target(
                    "next poll shows the new status",
                    status,
                    String.valueOf(shown),
                    status.equals(shown));
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(outcomes).as("the write's outcome").containsExactly("Done");
            soft.assertThat(charged)
                    .as(
                            "elapsed ms of one move: target under %d, was %d (%d over)",
                            ONE_MOVE_MILLIS, charged, charged - ONE_MOVE_MILLIS + 1)
                    .isLessThan(ONE_MOVE_MILLIS);
            soft.assertThat(requests)
                    .as(
                            "GitHub requests of one move: target at most %d, was %d (%d over); %s",
                            ONE_MOVE_REQUESTS,
                            requests,
                            requests - ONE_MOVE_REQUESTS,
                            write.step().kinds())
                    .isLessThanOrEqualTo(ONE_MOVE_REQUESTS);
            soft.assertThat(answer.answer())
                    .as(
                            "the next poll's board answer: target no whole read, was %s",
                            answer.answer())
                    .isNotEqualTo(ScaleRig.Answer.WHOLE);
            soft.assertThat(shown)
                    .as(
                            "the status the next poll shows for the moved issue: target %s, was %s",
                            status, shown)
                    .isEqualTo(status);
            soft.assertAll();
        }
    }

    @Test
    @Order(5)
    void aStoryOfFortyIssuesIsSavedUnderTenSeconds(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a story's moves that take longer than the planner waits are cut off half saved;
        // a story made through the adapter that the next poll does not show is lost to the board.
        try (ScaleRig rig = new ScaleRig("aStoryOfFortyIssuesIsSavedUnderTenSeconds", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final List<Issue> forty =
                    held.issues.values().stream().filter(Issue::onBoard).limit(40).toList();
            final var write =
                    rig.measure(
                            "execute of forty moves",
                            () ->
                                    rig.tracker.execute(
                                            moves(
                                                    forty,
                                                    forty.stream()
                                                            .map(ScaleRig::otherStatus)
                                                            .toList())));
            final List<String> outcomes = outcomes(write.get());
            final var story =
                    rig.measure(
                            "a story and five sub-issues made on the board",
                            () -> rig.tracker.execute(story(SCOPES.getFirst())));
            final List<String> made = made(story.get());
            final var poll = rig.measure("poll after the story", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final long charged = write.step().elapsedMillis();
            final @Nullable Issue shown =
                    made.isEmpty()
                            ? null
                            : answer.issues().stream()
                                    .filter(issue -> issue.ref().value().equals(made.getFirst()))
                                    .findFirst()
                                    .orElse(null);
            final List<String> children =
                    shown == null
                            ? List.of()
                            : shown.children().stream().map(IssueRef::value).toList();
            final List<String> parts = made.size() < 6 ? List.of("all five") : made.subList(1, 6);
            rig.target(
                    "forty moves, elapsed ms",
                    "under " + STORY_MOVE_MILLIS,
                    charged,
                    charged < STORY_MOVE_MILLIS);
            rig.target(
                    "forty moves, GitHub requests",
                    "at most " + STORY_MOVE_REQUESTS,
                    write.step().requests(),
                    write.step().requests() <= STORY_MOVE_REQUESTS);
            rig.target(
                    "story and five sub-issues, elapsed ms",
                    "recorded only",
                    story.step().elapsedMillis(),
                    true);
            rig.target(
                    "next poll shows the story with its five children",
                    parts.toString(),
                    shown == null
                            ? "story not answered (" + answer.answer() + ")"
                            : children.toString(),
                    children.containsAll(parts));
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(outcomes).as("the forty moves' outcomes").containsOnly("Done");
            soft.assertThat(write.step().requests())
                    .as(
                            "requests of forty moves: target at most %d, was %d",
                            STORY_MOVE_REQUESTS, write.step().requests())
                    .isLessThanOrEqualTo(STORY_MOVE_REQUESTS);
            soft.assertThat(made)
                    .as("the story and its five sub-issues made, by reference")
                    .hasSize(6);
            soft.assertThat(charged)
                    .as(
                            "elapsed ms of forty moves: target under %d, was %d (%d over)",
                            STORY_MOVE_MILLIS, charged, charged - STORY_MOVE_MILLIS + 1)
                    .isLessThan(STORY_MOVE_MILLIS);
            soft.assertThat(children)
                    .as(
                            "the children of the story the next poll answers (board answer %s, %s): target %s",
                            answer.answer(),
                            shown == null ? "story not answered" : "story answered",
                            parts)
                    .containsAll(parts);
            soft.assertAll();
        }
    }

    @Test
    @Order(6)
    void aRestartedAdapterShowsTheBoardWithoutAWholeRead(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a restarted adapter that forgets its copy walks the whole board for every reader
        // after each start.
        try (ScaleRig rig =
                new ScaleRig("aRestartedAdapterShowsTheBoardWithoutAWholeRead", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = ScaleRig.firstItem(held);
            rig.prepare(
                    () ->
                            rig.tracker.execute(
                                    moves(List.of(issue), List.of(ScaleRig.otherStatus(issue)))));
            rig.restart();
            final var poll =
                    rig.measure("poll after a restart, with the old token", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final long charged = poll.step().elapsedMillis();
            final int pages = poll.step().itemPages();
            rig.target(
                    "board's answer",
                    "no whole read",
                    answer.answer(),
                    answer.answer() != ScaleRig.Answer.WHOLE);
            rig.target(
                    "item page requests",
                    "at most " + MOST_ITEM_PAGES,
                    pages,
                    pages <= MOST_ITEM_PAGES);
            rig.target(
                    "poll after a restart, elapsed ms",
                    "under " + RESTART_POLL_MILLIS,
                    charged,
                    charged < RESTART_POLL_MILLIS);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(pages)
                    .as(
                            "item page requests of a restarted adapter's poll (board answer %s): target at most %d, was %d",
                            answer.answer(), MOST_ITEM_PAGES, pages)
                    .isLessThanOrEqualTo(MOST_ITEM_PAGES);
            soft.assertThat(charged)
                    .as(
                            "elapsed ms of a restarted adapter's poll: target under %d, was %d (%d over)",
                            RESTART_POLL_MILLIS, charged, charged - RESTART_POLL_MILLIS + 1)
                    .isLessThan(RESTART_POLL_MILLIS);
            soft.assertAll();
        }
    }

    @Test
    @Order(7)
    void aRateLimitDuringAPollKeepsTheBoard(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a rate limit that makes the adapter drop its copy turns the next poll into a
        // whole read, spending more of the limit just met.
        try (ScaleRig rig = new ScaleRig("aRateLimitDuringAPollKeepsTheBoard", files)) {
            faultedPoll(rig, Fault.RATE_LIMIT, Failure.RateLimited.class);
        }
    }

    @Test
    @Order(8)
    void aCutConnectionDuringAPollKeepsTheBoard(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a broken line that makes the adapter drop its copy turns the next poll into a
        // whole read.
        try (ScaleRig rig = new ScaleRig("aCutConnectionDuringAPollKeepsTheBoard", files)) {
            faultedPoll(rig, Fault.CUT, Failure.Unreachable.class);
        }
    }

    @Test
    @Order(9)
    void aCutConnectionDuringAWriteNeverLosesItsOutcome(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a write cut on the line that is answered as not written may stand on GitHub all
        // the same, and the planner then writes it twice or shows the board wrong.
        try (ScaleRig rig = new ScaleRig("aCutConnectionDuringAWriteNeverLosesItsOutcome", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = ScaleRig.firstItem(held);
            rig.github.faults().next(1, "GraphQL mutation", Fault.CUT);
            final var write =
                    rig.measure(
                            "execute of one move, its mutation cut",
                            () ->
                                    rig.tracker.execute(
                                            moves(
                                                    List.of(issue),
                                                    List.of(ScaleRig.otherStatus(issue)))));
            rig.github.faults().clear();
            final String outcome = outcome(write);
            final boolean cut =
                    write.step().kinds().keySet().stream()
                            .anyMatch(kind -> kind.endsWith("fault CUT"));
            final var poll = rig.measure("poll after the cut write", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            rig.target("the cut met the write's mutation", "yes", write.step().kinds(), cut);
            rig.target("the write's outcome", "Unknown", outcome, outcome.equals("Unknown"));
            rig.target(
                    "next poll's board answer",
                    "no whole read",
                    answer.answer(),
                    answer.answer() != ScaleRig.Answer.WHOLE);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(cut)
                    .as(
                            "the planned cut met the write's mutation; requests were %s",
                            write.step().kinds())
                    .isTrue();
            soft.assertThat(outcome)
                    .as(
                            "the outcome of a write whose mutation was cut: target Unknown, was %s",
                            outcome)
                    .isEqualTo("Unknown");
            soft.assertThat(answer.answer())
                    .as(
                            "the next poll's board answer: target no whole read, was %s",
                            answer.answer())
                    .isNotEqualTo(ScaleRig.Answer.WHOLE);
            soft.assertAll();
        }
    }

    @Test
    @Order(10)
    void everyWholeReadIsLogged(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a whole read whose log says no cause cannot be told from a needed one, so a fault
        // that walks the board on every poll goes unseen.
        try (ScaleRig rig = new ScaleRig("everyWholeReadIsLogged", files)) {
            if (ScaleRig.ANSWERED.isEmpty()) {
                // Run alone, the case makes the one whole answer it can be sure of.
                rig.prepare(rig::wholeRead);
            }
            final List<ScaleRig.Answered> answered;
            synchronized (ScaleRig.ANSWERED) {
                answered = List.copyOf(ScaleRig.ANSWERED);
            }
            final List<String> silent = new ArrayList<>();
            for (final ScaleRig.Answered one : answered) {
                if (one.lines().stream().noneMatch(line -> WHOLE_WITH_CAUSE.matcher(line).find())) {
                    silent.add(one.name() + " " + one.what() + ": " + one.lines());
                }
            }
            rig.target(
                    "whole answers whose log names no cause",
                    "none of " + answered.size(),
                    silent.size(),
                    silent.isEmpty());
            assertThat(silent)
                    .as(
                            "whole answers whose log line names no cause: target none, were %d of %d",
                            silent.size(), answered.size())
                    .isEmpty();
        }
    }

    /**
     * Plans a fault on the next GraphQL request, polls into it, then moves the clock past the wait
     * the refusal named and polls again.
     */
    private static void faultedPoll(
            final ScaleRig rig, final Fault fault, final Class<? extends Failure> expected) {
        final ScaleRig.Held held = rig.prepare(rig::wholeRead);
        rig.github.faults().next(1, "GraphQL", fault);
        final var first = rig.measure("poll into a " + fault, () -> rig.poll(held));
        rig.github.faults().clear();
        final boolean met =
                first.step().kinds().keySet().stream()
                        .anyMatch(kind -> kind.endsWith("fault " + fault));
        final @Nullable Failure refused =
                first.failure() instanceof TrackerException one ? one.failure() : null;
        final String refusal =
                refused != null
                        ? refused.getClass().getSimpleName()
                        : first.failure() == null
                                ? "none, answered " + first.get().answer()
                                : first.failure().toString();
        final int firstPages = first.step().itemPages();
        // A poll that answers in place of its refusal is as good, unless it walked the board to.
        final boolean firstKept =
                refused != null
                        ? expected.isInstance(refused)
                        : first.failure() == null && firstPages <= MOST_ITEM_PAGES;
        rig.advance(
                refused instanceof Failure.RateLimited limited
                        ? limited.retryAfter().plusSeconds(1)
                        : Duration.ZERO);
        final var second = rig.measure("poll past the wait", () -> rig.poll(held));
        final ScaleRig.Poll answer = second.get();
        rig.target("the fault met a request of the poll", "yes", first.step().kinds(), met);
        rig.target(
                "the first poll's outcome",
                expected.getSimpleName()
                        + ", or an answer without an item page walk (at most "
                        + MOST_ITEM_PAGES
                        + " item page requests)",
                refusal + ", " + firstPages + " item page requests",
                firstKept);
        rig.target(
                "second poll's board answer",
                "no whole read",
                answer.answer(),
                answer.answer() != ScaleRig.Answer.WHOLE);
        final SoftAssertions soft = new SoftAssertions();
        soft.assertThat(met)
                .as(
                        "the planned %s met a GraphQL request of the poll; requests were %s",
                        fault, first.step().kinds())
                .isTrue();
        soft.assertThat(firstKept)
                .as(
                        "the outcome of a poll into a %s: target %s, or an answer with at most %d"
                                + " item page requests; was %s with %d item page requests (%d"
                                + " elapsed ms)",
                        fault,
                        expected.getSimpleName(),
                        MOST_ITEM_PAGES,
                        refusal,
                        firstPages,
                        first.step().elapsedMillis())
                .isTrue();
        soft.assertThat(answer.answer())
                .as(
                        "the board's answer to the poll after a %s: target no whole read, was %s",
                        fault, answer.answer())
                .isNotEqualTo(ScaleRig.Answer.WHOLE);
        soft.assertAll();
    }

    /** The status a poll shows for an issue, or null when it answers no such issue. */
    private static @Nullable String shownStatus(final ScaleRig.Poll poll, final String reference) {
        return poll.issues().stream()
                .filter(issue -> issue.ref().value().equals(reference))
                .map(Issue::column)
                .findFirst()
                .orElse(null);
    }

    /** One batch that moves each issue to the status named for it, as the planner saves a move. */
    private static List<Batch> moves(final List<Issue> issues, final List<String> statuses) {
        final List<Command> commands = new ArrayList<>();
        for (int at = 0; at < issues.size(); at++) {
            commands.add(
                    new Command.MoveTo(
                            new CommandId("move-" + at), issues.get(at).ref(), statuses.get(at)));
        }
        return List.of(new Batch(new BatchId("moves"), commands));
    }

    /** One batch that makes a story on the board and five sub-issues of it, on the board too. */
    private static List<Batch> story(final String scope) {
        final List<Command> commands = new ArrayList<>();
        final LocalId story = new LocalId("story");
        commands.add(
                new Command.CreateIssue(
                        new CommandId("story"), story, new ScopeRef(scope), "Story", "", null));
        commands.add(new Command.PutOnBoard(new CommandId("story-on-board"), story));
        for (int index = 1; index <= 5; index++) {
            final LocalId part = new LocalId("part-" + index);
            commands.add(
                    new Command.CreateIssue(
                            new CommandId("part-" + index),
                            part,
                            new ScopeRef(scope),
                            "Part " + index,
                            "",
                            null));
            commands.add(new Command.SetParent(new CommandId("parent-" + index), part, story));
            commands.add(new Command.PutOnBoard(new CommandId("on-board-" + index), part));
        }
        return List.of(new Batch(new BatchId("story"), commands));
    }

    /** The story's reference and then its five parts', as far as the batch made them. */
    private static List<String> made(final List<BatchResult> results) {
        final List<String> made = new ArrayList<>();
        if (results.size() == 1 && results.getFirst() instanceof BatchResult.Written written) {
            for (final String local :
                    List.of("story", "part-1", "part-2", "part-3", "part-4", "part-5")) {
                final @Nullable IssueRef ref = written.created().get(new LocalId(local));
                if (ref != null) {
                    made.add(ref.value());
                }
            }
        }
        return made;
    }

    /**
     * Each command's result by name; a batch not written or in conflict as that, so a target that
     * asks for results never passes on an answer that wrote nothing.
     */
    private static List<String> outcomes(final List<BatchResult> results) {
        final List<String> outcomes = new ArrayList<>();
        for (final BatchResult result : results) {
            switch (result) {
                case BatchResult.Written written -> {
                    for (final CommandResult command : written.commands()) {
                        outcomes.add(command.getClass().getSimpleName());
                    }
                }
                case BatchResult.NotWritten not -> outcomes.add("NotWritten: " + not.why());
                case BatchResult.Conflict conflict ->
                        outcomes.add("Conflict: " + conflict.changed());
            }
        }
        return outcomes;
    }

    /** A write's outcome for its one command, or what it threw, by name. */
    private static String outcome(final ScaleRig.Outcome<List<BatchResult>> write) {
        if (write.failure() != null) {
            return write.failure().toString();
        }
        final @Nullable List<BatchResult> results = write.value();
        final List<String> outcomes = results == null ? List.of() : outcomes(results);
        return outcomes.isEmpty() ? "no outcome" : outcomes.getFirst();
    }
}
