package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.issues.ScaleRig.LATER;
import static org.fuin.porelo.build.github.issues.ScaleRig.MOST_LIST_PAGES;
import static org.fuin.porelo.build.github.issues.ScaleRig.MOST_RANGED_PAGES;
import static org.fuin.porelo.build.github.issues.ScaleRig.SCOPES;
import static org.fuin.porelo.build.github.issues.ScaleRig.SHAPE;
import static org.fuin.porelo.build.github.issues.ScaleRig.WHOLE_PAGES;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.View;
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

    /** The requests of a quiet poll: the quick check alone. */
    private static final int QUIET_POLL_REQUESTS = 1;

    /**
     * The requests of a poll after someone else's move: the quick check, the page of the times of
     * the items changed on the day, and the read of the moved one by its id.
     */
    private static final int CHANGE_POLL_REQUESTS = 3;

    /**
     * The most requests a poll after a transfer may ask: the quick check, the new repository's
     * {@code since=} list, the old one's open issue ids, the day's page of times, and two reads by
     * id, of the issue's links and of its item.
     */
    private static final int TRANSFER_POLL_REQUESTS = 6;

    /** The items changed on the day in the case of a busy day. */
    private static final int BUSY_DAY = 150;

    /** The most time a move of one issue may take. */
    private static final long ONE_MOVE_MILLIS = 2000;

    /** The most requests a move of one issue may ask: the quick check and the mutation. */
    private static final int ONE_MOVE_REQUESTS = 2;

    /**
     * The most requests a story's forty moves may take: the quick check and eight mutations of five
     * changes, the most the client sends at once.
     */
    private static final int STORY_MOVE_REQUESTS = 9;

    /** The most time a story's forty moves may take. */
    private static final long STORY_MOVE_MILLIS = 10_000;

    /** The requests of a restarted adapter's poll on an unchanged board: the quick check alone. */
    private static final int RESTART_POLL_REQUESTS = 1;

    /** The most time a restarted adapter's first poll may take. */
    private static final long RESTART_POLL_MILLIS = 2000;

    /** The requests of an organization issue field's write: the quick check and the update. */
    private static final int PRIORITY_REQUESTS = 2;

    /** The REST update of one issue. */
    private static final String ISSUE_UPDATE = "PATCH /repos/{owner}/{repo}/issues/{number}";

    /** The log line of a hard refresh, which names its cause. */
    private static final Pattern HARD_REFRESH_LINE =
            Pattern.compile(
                    "github cache: hard refresh of "
                            + Pattern.quote(ScaleRig.BOARD)
                            + " in \\d+ ms, because \\S.*");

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
        // Harm: an opening that reads the items twice, or every repository's list more than once,
        // spends GitHub's limit and the person's time on what one hard refresh already read.
        try (ScaleRig rig = new ScaleRig("aFirstOpeningReadsTheBoardWholeOnce", files)) {
            final var first = rig.measure("whole read without a cache", rig::wholeRead);
            first.get();
            final ScaleRig.Step step = first.step();
            rig.target(
                    "whole read without a cache, elapsed ms",
                    "recorded only",
                    step.elapsedMillis(),
                    true);
            rig.target(
                    "pages of every item's time",
                    String.valueOf(WHOLE_PAGES),
                    step.wholeTimePages(),
                    step.wholeTimePages() == WHOLE_PAGES);
            rig.target(
                    "pages of items with values, in ranges",
                    WHOLE_PAGES + " to " + MOST_RANGED_PAGES,
                    step.filteredValuePages(),
                    step.filteredValuePages() >= WHOLE_PAGES
                            && step.filteredValuePages() <= MOST_RANGED_PAGES);
            rig.target(
                    "repository list pages",
                    SHAPE.repositories() + " to " + MOST_LIST_PAGES,
                    step.wholeListPages(),
                    step.wholeListPages() >= SHAPE.repositories()
                            && step.wholeListPages() <= MOST_LIST_PAGES);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(step.filteredValuePages())
                    .as(
                            "pages of items with values a first opening reads in ranges: target %d"
                                    + " to %d, was %d; %s",
                            WHOLE_PAGES, MOST_RANGED_PAGES, step.filteredValuePages(), step.kinds())
                    .isBetween(WHOLE_PAGES, MOST_RANGED_PAGES);
            soft.assertThat(step.wholeValuePages() + step.filteredTimePages())
                    .as("pages with values outside a range, or of times in one: none")
                    .isZero();
            soft.assertThat(step.hardRefresh()).as("known as a hard refresh").isTrue();
            soft.assertThat(step.wholeListPages())
                    .as(
                            "repository list pages of a first opening: target %d to %d, was %d",
                            SHAPE.repositories(), MOST_LIST_PAGES, step.wholeListPages())
                    .isBetween(SHAPE.repositories(), MOST_LIST_PAGES);
            soft.assertThat(step.wholeTimePages())
                    .as(
                            "pages of every item's time, read once for the project's order: target"
                                    + " %d, was %d",
                            WHOLE_PAGES, step.wholeTimePages())
                    .isEqualTo(WHOLE_PAGES);
            soft.assertThat(step.sinceLists())
                    .as("since= reads of a first opening: target none, were %d", step.sinceLists())
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(2)
    void aQuietPollAnswersUnderOneSecond(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a poll of an unchanged board that asks GitHub more than the quick check spends
        // the limit on nothing and keeps the planner's board from showing at once.
        try (ScaleRig rig = new ScaleRig("aQuietPollAnswersUnderOneSecond", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final var poll = rig.measure("quiet poll", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final long charged = poll.step().elapsedMillis();
            final int requests = poll.step().requests();
            rig.target(
                    "board's answer to the quiet poll",
                    "unchanged",
                    answer.answer(),
                    answer.answer() == ScaleRig.Answer.UNCHANGED);
            rig.target(
                    "quiet poll, requests",
                    String.valueOf(QUIET_POLL_REQUESTS),
                    requests,
                    requests == QUIET_POLL_REQUESTS);
            rig.target(
                    "quiet poll, elapsed ms",
                    "under " + QUIET_POLL_MILLIS,
                    charged,
                    charged < QUIET_POLL_MILLIS);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(answer.answer())
                    .as("the board's answer to a quiet poll")
                    .isEqualTo(ScaleRig.Answer.UNCHANGED);
            soft.assertThat(requests)
                    .as(
                            "requests of a quiet poll: target %d, the quick check, was %d; %s",
                            QUIET_POLL_REQUESTS, requests, poll.step().kinds())
                    .isEqualTo(QUIET_POLL_REQUESTS);
            soft.assertThat(poll.step().quickChecks())
                    .as("quick checks of a quiet poll")
                    .isEqualTo(1);
            soft.assertThat(charged)
                    .as(
                            "elapsed ms of a quiet poll: target under %d, was %d (%d over)",
                            QUIET_POLL_MILLIS, charged, charged - QUIET_POLL_MILLIS + 1)
                    .isLessThan(QUIET_POLL_MILLIS);
            soft.assertAll();
        }
    }

    @Test
    @Order(3)
    void aChangeBySomeoneElseIsADeltaPoll(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a person's move of one issue that the adapter answers by reading every item costs
        // a whole read on every change; one it misses leaves the planner's board wrong.
        try (ScaleRig rig = new ScaleRig("aChangeBySomeoneElseIsADeltaPoll", files)) {
            pollAfterAMove(rig, 1);
        }
    }

    @Test
    @Order(3)
    void aChangeOnADayOfManyChangesReadsTheirTimesAndOnlyTheOneMoved(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a busy day whose items are all read with their values, or whose second page turns
        // into a read of every item, makes each poll of that day slow.
        try (ScaleRig rig =
                new ScaleRig(
                        "aChangeOnADayOfManyChangesReadsTheirTimesAndOnlyTheOneMoved",
                        files,
                        BUSY_DAY)) {
            pollAfterAMove(rig, 2);
        }
    }

    @Test
    @Order(3)
    void anItemRemovedIsFoundByTheTimesOnlyRead(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a removal someone else made is missed, since no filter answers an item that is
        // gone, or is paid for with a read of every item's values.
        try (ScaleRig rig = new ScaleRig("anItemRemovedIsFoundByTheTimesOnlyRead", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final ScaleRig.Listed removed = rig.openItems(held).getFirst();
            rig.removeItem(removed.itemId());
            rig.advance(LATER);
            final var poll = rig.measure("poll after a removal", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final ScaleRig.Step step = poll.step();
            final boolean left = leftTheBoard(held, removed.reference());
            rig.target(
                    "the removed item's issue",
                    "no longer an item",
                    String.valueOf(held.issues.get(removed.reference())),
                    left);
            rig.target(
                    "pages of items with times alone",
                    String.valueOf(WHOLE_PAGES),
                    step.wholeTimePages(),
                    step.wholeTimePages() == WHOLE_PAGES);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(answer.answer())
                    .as("answered as a delta")
                    .isEqualTo(ScaleRig.Answer.DELTA);
            soft.assertThat(left)
                    .as(
                            "the removed item's issue no longer shown as an item; held %s",
                            held.issues.get(removed.reference()))
                    .isTrue();
            soft.assertThat(step.wholeTimePages())
                    .as(
                            "pages of items with times alone, read since the count fell: target"
                                    + " %d, was %d; %s",
                            WHOLE_PAGES, step.wholeTimePages(), step.kinds())
                    .isEqualTo(WHOLE_PAGES);
            soft.assertThat(step.wholeValuePages() + step.filteredValuePages())
                    .as("pages of items with values: none, the times tell the removal")
                    .isZero();
            soft.assertThat(step.quickChecks()).as("one quick check").isEqualTo(1);
            soft.assertAll();
        }
    }

    @Test
    @Order(4)
    void aMoveOfOneIssueIsSavedWithTheQuickCheckAndOneMutation(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a move the planner saves that asks more than the quick check and its mutation
        // holds the person's board; one the next poll does not show is lost.
        try (ScaleRig rig =
                new ScaleRig("aMoveOfOneIssueIsSavedWithTheQuickCheckAndOneMutation", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = held.issues.get(rig.openItems(held).getFirst().reference());
            final String status = ScaleRig.otherStatus(issue);
            final var write =
                    rig.measure(
                            "execute of one move",
                            () ->
                                    rig.tracker.execute(
                                            moves(List.of(issue), List.of(status)),
                                            Duration.ofMinutes(5)));
            final List<String> outcomes = outcomes(write.get());
            final var poll = rig.measure("poll after the write", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final long charged = write.step().elapsedMillis();
            final int requests = write.step().requests();
            final @Nullable String shown = shownStatus(answer, ScaleRig.full(issue.ref()));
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
            soft.assertThat(write.step().quickChecks())
                    .as("quick checks before the write")
                    .isEqualTo(1);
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
            soft.assertThat(poll.step().requests())
                    .as("requests of the next poll, as after any move; %s", poll.step().kinds())
                    .isLessThanOrEqualTo(CHANGE_POLL_REQUESTS);
            soft.assertThat(poll.step().wholePages())
                    .as("pages of every item, the poll after a move: none; %s", poll.step().kinds())
                    .isZero();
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
                                                            .toList()),
                                            Duration.ofMinutes(5)));
            final List<String> outcomes = outcomes(write.get());
            final var story =
                    rig.measure(
                            "a story and five sub-issues made on the board",
                            () ->
                                    rig.tracker.execute(
                                            story(SCOPES.getFirst()), Duration.ofMinutes(5)));
            final List<String> made = made(story.get());
            final var poll = rig.measure("poll after the story", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final long charged = write.step().elapsedMillis();
            final @Nullable Issue shown =
                    made.isEmpty()
                            ? null
                            : answer.issues().stream()
                                    .filter(
                                            issue ->
                                                    ScaleRig.full(issue.ref())
                                                            .equals(made.getFirst()))
                                    .findFirst()
                                    .orElse(null);
            final List<String> children =
                    shown == null
                            ? List.of()
                            : shown.children().stream().map(ScaleRig::full).toList();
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
                    "story and five sub-issues, requests",
                    "recorded only",
                    story.step().requests(),
                    true);
            rig.target(
                    "poll after the story, requests",
                    "recorded only",
                    poll.step().requests(),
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
                            "requests of forty moves: target at most %d, was %d; %s",
                            STORY_MOVE_REQUESTS, write.step().requests(), write.step().kinds())
                    .isLessThanOrEqualTo(STORY_MOVE_REQUESTS);
            soft.assertThat(write.step().quickChecks())
                    .as("quick checks before the forty moves")
                    .isEqualTo(1);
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
                            "the children of the story the next poll answers (board answer %s, %s):"
                                    + " target %s",
                            answer.answer(),
                            shown == null ? "story not answered" : "story answered",
                            parts)
                    .containsAll(parts);
            soft.assertThat(story.step().wholePages())
                    .as("pages of every item, the story made: none; %s", story.step().kinds())
                    .isZero();
            soft.assertThat(poll.step().wholePages())
                    .as(
                            "pages of every item, the poll after the story: none; %s",
                            poll.step().kinds())
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(6)
    void aRestartedAdapterShowsTheBoardWithoutAWholeRead(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a restarted adapter that forgets its cache reads the whole project for every
        // reader after each start.
        try (ScaleRig rig =
                new ScaleRig("aRestartedAdapterShowsTheBoardWithoutAWholeRead", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = held.issues.get(rig.openItems(held).getFirst().reference());
            rig.prepare(
                    () ->
                            rig.tracker.execute(
                                    moves(List.of(issue), List.of(ScaleRig.otherStatus(issue))),
                                    Duration.ofMinutes(5)));
            // The planner's next poll comes a poll interval later, past the time GitHub's filter
            // may lag, so it takes the write's project time for good.
            rig.advance(LATER);
            rig.prepare(() -> rig.poll(held));
            rig.restart();
            final var poll =
                    rig.measure("poll after a restart, with the old token", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final ScaleRig.Step step = poll.step();
            final long charged = step.elapsedMillis();
            rig.target(
                    "board's answer",
                    "no whole read",
                    answer.answer(),
                    answer.answer() != ScaleRig.Answer.WHOLE);
            rig.target(
                    "requests",
                    String.valueOf(RESTART_POLL_REQUESTS),
                    step.requests(),
                    step.requests() == RESTART_POLL_REQUESTS);
            rig.target(
                    "poll after a restart, elapsed ms",
                    "under " + RESTART_POLL_MILLIS,
                    charged,
                    charged < RESTART_POLL_MILLIS);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(answer.answer())
                    .as("a restarted adapter's poll: target no whole read")
                    .isNotEqualTo(ScaleRig.Answer.WHOLE);
            soft.assertThat(step.requests())
                    .as(
                            "requests of a restarted adapter's poll on an unchanged board: target"
                                    + " %d, the quick check, was %d; %s",
                            RESTART_POLL_REQUESTS, step.requests(), step.kinds())
                    .isEqualTo(RESTART_POLL_REQUESTS);
            soft.assertThat(charged)
                    .as(
                            "elapsed ms of a restarted adapter's poll: target under %d, was %d (%d"
                                    + " over)",
                            RESTART_POLL_MILLIS, charged, charged - RESTART_POLL_MILLIS + 1)
                    .isLessThan(RESTART_POLL_MILLIS);
            soft.assertAll();
        }
    }

    @Test
    @Order(7)
    void aRateLimitDuringAPollKeepsTheBoard(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a rate limit that makes the adapter drop its cache turns the next poll into a
        // whole read, spending more of the limit just met.
        try (ScaleRig rig = new ScaleRig("aRateLimitDuringAPollKeepsTheBoard", files)) {
            faultedPoll(rig, Fault.RATE_LIMIT, Failure.RateLimited.class);
        }
    }

    @Test
    @Order(8)
    void aCutConnectionDuringAPollKeepsTheBoard(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a broken line that makes the adapter drop its cache turns the next poll into a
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
            final Issue issue = held.issues.get(rig.openItems(held).getFirst().reference());
            final String status = ScaleRig.otherStatus(issue);
            rig.github.faults().next(1, ScaleRig.MUTATION, Fault.CUT);
            final var write =
                    rig.measure(
                            "execute of one move, its mutation cut",
                            () ->
                                    rig.tracker.execute(
                                            moves(List.of(issue), List.of(status)),
                                            Duration.ofMinutes(5)));
            rig.github.faults().clear();
            final String outcome = outcome(write);
            final boolean cut =
                    write.step().kinds().keySet().stream()
                            .anyMatch(kind -> kind.endsWith("fault CUT"));
            final var poll = rig.measure("poll after the cut write", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final @Nullable String shown = shownStatus(answer, ScaleRig.full(issue.ref()));
            final boolean told = outcome.equals("Done") || outcome.equals("Unknown");
            rig.target("the cut met the write's mutation", "yes", write.step().kinds(), cut);
            rig.target("the write's outcome", "Done or Unknown", outcome, told);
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
                            "the outcome of a write whose mutation was cut: target Done or Unknown,"
                                    + " never a failure, was %s",
                            outcome)
                    .isIn("Done", "Unknown");
            soft.assertThat(write.step().quickChecks())
                    .as("quick checks before the cut write")
                    .isEqualTo(1);
            if (outcome.equals("Done")) {
                soft.assertThat(shown)
                        .as("the status the next poll shows for a write answered Done")
                        .isEqualTo(status);
            }
            soft.assertThat(answer.answer())
                    .as(
                            "the next poll's board answer: target no whole read, was %s",
                            answer.answer())
                    .isNotEqualTo(ScaleRig.Answer.WHOLE);
            soft.assertThat(write.step().wholePages())
                    .as("pages of every item, the cut write: none; %s", write.step().kinds())
                    .isZero();
            soft.assertThat(poll.step().wholePages())
                    .as("pages of every item, the poll after it: none; %s", poll.step().kinds())
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(10)
    void aWriteAfterTheOptionsWereSetAnewSendsTheValueOnItsNewId(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a value sent on an option id that no longer exists is refused, or sent twice,
        // and the move the person made is lost.
        try (ScaleRig rig =
                new ScaleRig("aWriteAfterTheOptionsWereSetAnewSendsTheValueOnItsNewId", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = held.issues.get(rig.openItems(held).getFirst().reference());
            final String status = ScaleRig.otherStatus(issue);
            rig.prepare(
                    () -> {
                        rig.setStatusOptionsAnew();
                        return Boolean.TRUE;
                    });
            rig.advance(LATER);
            final var write =
                    rig.measure(
                            "execute of one move after the options were set anew",
                            () ->
                                    rig.tracker.execute(
                                            moves(List.of(issue), List.of(status)),
                                            Duration.ofMinutes(5)));
            final List<String> outcomes = outcomes(write.get());
            final var poll = rig.measure("poll after the write", () -> rig.poll(held));
            final @Nullable String shown = shownStatus(poll.get(), ScaleRig.full(issue.ref()));
            final ScaleRig.Step step = write.step();
            rig.target("the write's outcome", "Done", outcomes, outcomes.equals(List.of("Done")));
            rig.target("writes sent", "1", step.writes(), step.writes() == 1);
            rig.target(
                    "pages of every item with values",
                    String.valueOf(WHOLE_PAGES),
                    step.wholeValuePages(),
                    step.wholeValuePages() == WHOLE_PAGES);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(outcomes).as("the write's outcome").containsExactly("Done");
            soft.assertThat(step.writes())
                    .as(
                            "writes sent: target 1, on the new option id, was %d; %s",
                            step.writes(), step.kinds())
                    .isEqualTo(1);
            soft.assertThat(step.quickChecks()).as("quick checks before the write").isEqualTo(1);
            soft.assertThat(step.wholeValuePages())
                    .as(
                            "pages of every item with values, read since the fields changed:"
                                    + " target %d, was %d",
                            WHOLE_PAGES, step.wholeValuePages())
                    .isEqualTo(WHOLE_PAGES);
            soft.assertThat(shown).as("the status the next poll shows").isEqualTo(status);
            soft.assertThat(step.itemPages() - step.wholeValuePages())
                    .as("pages of items beside those: none; %s", step.kinds())
                    .isZero();
            soft.assertThat(poll.step().wholePages())
                    .as(
                            "pages of every item, the poll after the write: none; %s",
                            poll.step().kinds())
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(11)
    void aWriteExpectingAValueSomeoneElseChangedIsAConflictAndSendsNothing(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a change made on GitHub since the planner's last poll overwritten in silence.
        try (ScaleRig rig =
                new ScaleRig(
                        "aWriteExpectingAValueSomeoneElseChangedIsAConflictAndSendsNothing",
                        files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final ScaleRig.Listed item = rig.openItems(held).getFirst();
            final Issue issue = held.issues.get(item.reference());
            final String theirs = ScaleRig.otherStatus(issue);
            final String mine =
                    ScaleRig.STATUSES.stream()
                            .filter(s -> !s.equals(theirs) && !s.equals(issue.column()))
                            .findFirst()
                            .orElseThrow();
            Edits.move(rig.board, item.itemId(), theirs);
            rig.advance(LATER);
            final Batch guarded =
                    new Batch(
                            new BatchId("guarded"),
                            List.of(
                                    Expectation.unchanged(
                                            issue.ref(), issue.version(), Part.Own.COLUMN)),
                            List.of(new Command.MoveTo(new CommandId("move"), issue.ref(), mine)));
            final var write =
                    rig.measure(
                            "execute of a move expecting the old status",
                            () -> rig.tracker.execute(List.of(guarded), Duration.ofMinutes(5)));
            final List<String> outcomes = outcomes(write.get());
            final ScaleRig.Step step = write.step();
            final boolean conflict =
                    outcomes.size() == 1 && outcomes.getFirst().startsWith("Conflict");
            rig.target("the batch's outcome", "Conflict", outcomes, conflict);
            rig.target("writes sent", "0", step.writes(), step.writes() == 0);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(conflict).as("the batch answered Conflict; was %s", outcomes).isTrue();
            soft.assertThat(step.writes())
                    .as("writes sent for a conflict: none; requests were %s", step.kinds())
                    .isZero();
            soft.assertThat(step.quickChecks()).as("quick checks before the check").isEqualTo(1);
            soft.assertThat(step.requests())
                    .as("requests: those of a poll after a move; %s", step.kinds())
                    .isEqualTo(CHANGE_POLL_REQUESTS);
            soft.assertThat(step.wholePages())
                    .as("pages of every item: none, only what moved is read; %s", step.kinds())
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(12)
    void aValueGitHubRefusesIsAnsweredFailedAndSentOnce(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a refused value sent again on its own reads anew what the next poll brings, or
        // answered as done, shows the person a move GitHub never took.
        try (ScaleRig rig = new ScaleRig("aValueGitHubRefusesIsAnsweredFailedAndSentOnce", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = held.issues.get(rig.openItems(held).getFirst().reference());
            final String status = ScaleRig.otherStatus(issue);
            // Someone sets the options anew in the second between the quick check and the write.
            rig.afterNextLook(rig::setStatusOptionsAnew);
            final var write =
                    rig.measure(
                            "execute of one move whose option is gone",
                            () ->
                                    rig.tracker.execute(
                                            moves(List.of(issue), List.of(status)),
                                            Duration.ofMinutes(5)));
            final List<String> outcomes = outcomes(write.get());
            final ScaleRig.Step step = write.step();
            rig.target(
                    "the command's outcome",
                    "Failed",
                    outcomes,
                    outcomes.equals(List.of("Failed")));
            rig.target("writes sent", "1", step.writes(), step.writes() == 1);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(outcomes).as("the refused command's outcome").containsExactly("Failed");
            soft.assertThat(step.writes())
                    .as("writes sent: target 1, never again; requests were %s", step.kinds())
                    .isEqualTo(1);
            soft.assertThat(step.quickChecks()).as("quick checks before the write").isEqualTo(1);
            soft.assertThat(step.count("GraphQL ProjectFields") + step.itemPages())
                    .as("fields, items or item times read anew after the refusal: none")
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(13)
    void aCutMutationIsSettledByOneReRead(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: an unclear write answered Unknown when one read of the issue would have told,
        // or settled by reading the whole board.
        try (ScaleRig rig = new ScaleRig("aCutMutationIsSettledByOneReRead", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = held.issues.get(rig.openItems(held).getFirst().reference());
            final String status = ScaleRig.otherStatus(issue);
            rig.github.faults().next(1, ScaleRig.MUTATION, Fault.CUT);
            final var write =
                    rig.measure(
                            "execute of one move, its mutation cut",
                            () ->
                                    rig.tracker.execute(
                                            moves(List.of(issue), List.of(status)),
                                            Duration.ofMinutes(5)));
            rig.github.faults().clear();
            final String outcome = outcome(write);
            final ScaleRig.Step step = write.step();
            final var poll = rig.measure("poll after the settled write", () -> rig.poll(held));
            final @Nullable String shown = shownStatus(poll.get(), ScaleRig.full(issue.ref()));
            rig.target("the write's outcome", "Done", outcome, outcome.equals("Done"));
            rig.target("reads of the issue", "1", step.issueReads(), step.issueReads() == 1);
            rig.target(
                    "mutations",
                    "2: the cut one and the missing part",
                    step.count(ScaleRig.MUTATION),
                    step.count(ScaleRig.MUTATION) == 2);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(outcome)
                    .as("the outcome of a cut mutation settled by a re-read")
                    .isEqualTo("Done");
            soft.assertThat(step.issueReads())
                    .as("reads of the issue after the cut: target 1, was %s", step.kinds())
                    .isEqualTo(1);
            soft.assertThat(step.count(ScaleRig.MUTATION))
                    .as("mutations: the cut one and the one sending what was missing")
                    .isEqualTo(2);
            soft.assertThat(step.itemPages() + step.wholeListPages())
                    .as("whole reads or item times to settle the cut: none")
                    .isZero();
            soft.assertThat(shown).as("the status the next poll shows").isEqualTo(status);
            soft.assertAll();
        }
    }

    @Test
    @Order(14)
    void aRestartedAdapterAnswersFromItsCacheFileWithoutAWholeRead(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a restart that reads the whole project before its first answer makes every
        // start of the adapter as slow as the first opening.
        try (ScaleRig rig =
                new ScaleRig("aRestartedAdapterAnswersFromItsCacheFileWithoutAWholeRead", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final boolean kept = rig.cacheFileKept();
            final ScaleRig.Listed item = rig.openItems(held).getFirst();
            final String status = ScaleRig.otherStatus(held.issues.get(item.reference()));
            rig.restart();
            final var schema =
                    rig.measure(
                            "schema read after a restart",
                            () -> rig.tracker.read(new View.BoardSchema()));
            schema.get();
            Edits.move(rig.board, item.itemId(), status);
            rig.advance(LATER);
            final var poll = rig.measure("poll after a restart and a change", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final @Nullable String shown = shownStatus(answer, item.reference());
            rig.target("cache file kept", "yes", kept, kept);
            rig.target(
                    "schema read after a restart, requests",
                    "0",
                    schema.step().requests(),
                    schema.step().requests() == 0);
            rig.target(
                    "poll after the restart",
                    "delta with the moved issue",
                    answer.answer() + " " + shown,
                    answer.answer() == ScaleRig.Answer.DELTA && status.equals(shown));
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(kept).as("a cache file kept under the adapter's folder").isTrue();
            soft.assertThat(schema.step().requests())
                    .as(
                            "requests of a schema read right after a restart: none, the cache file"
                                    + " answers; were %s",
                            schema.step().kinds())
                    .isZero();
            soft.assertThat(answer.answer())
                    .as("the poll after a restart and a change")
                    .isEqualTo(ScaleRig.Answer.DELTA);
            soft.assertThat(shown).as("the moved issue's status").isEqualTo(status);
            soft.assertThat(poll.step().hardRefresh())
                    .as("the poll after a restart reads the project whole; %s", poll.step().kinds())
                    .isFalse();
            soft.assertThat(poll.step().requests())
                    .as("requests: those of a poll after a move; %s", poll.step().kinds())
                    .isEqualTo(CHANGE_POLL_REQUESTS);
            soft.assertThat(poll.step().wholePages())
                    .as(
                            "pages of every item, the poll after a restart: none; %s",
                            poll.step().kinds())
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(15)
    void aTransferredIssueIsAnsweredChangedUnderItsNewReferenceAndGoneUnderItsOld(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a transferred issue shown twice, or under a reference GitHub no longer knows,
        // so the planner writes to an issue that is not there.
        try (ScaleRig rig =
                new ScaleRig(
                        "aTransferredIssueIsAnsweredChangedUnderItsNewReferenceAndGoneUnderItsOld",
                        files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final ScaleRig.Listed item = rig.openItems(held).getFirst();
            final String first = ScaleRig.ORG + "/repo-01";
            final String to =
                    item.reference().startsWith(first + "#") ? ScaleRig.ORG + "/repo-02" : first;
            final String moved = Edits.transfer(rig.board, item.reference(), to);
            rig.advance(LATER);
            final var poll = rig.measure("poll after a transfer", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final List<String> changed =
                    answer.issues().stream().map(i -> ScaleRig.full(i.ref())).toList();
            rig.target("new reference answered changed", moved, changed, changed.contains(moved));
            rig.target(
                    "old reference answered gone",
                    item.reference(),
                    answer.gone(),
                    answer.gone().contains(item.reference()));
            rig.target(
                    "poll after a transfer, requests",
                    "at most " + TRANSFER_POLL_REQUESTS,
                    poll.step().requests(),
                    poll.step().requests() <= TRANSFER_POLL_REQUESTS);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(answer.answer())
                    .as("the poll after a transfer")
                    .isEqualTo(ScaleRig.Answer.DELTA);
            soft.assertThat(changed)
                    .as("the issues answered changed hold the new reference %s", moved)
                    .contains(moved);
            soft.assertThat(answer.gone())
                    .as("the issues answered gone hold the old reference")
                    .contains(item.reference());
            soft.assertThat(held.issues)
                    .as("the reader holds the old reference no more")
                    .doesNotContainKey(item.reference());
            soft.assertThat(poll.step().hardRefresh())
                    .as("the poll reads the project whole; %s", poll.step().kinds())
                    .isFalse();
            soft.assertThat(poll.step().requests())
                    .as(
                            "requests of the poll after a transfer: target at most %d; were %s",
                            TRANSFER_POLL_REQUESTS, poll.step().kinds())
                    .isLessThanOrEqualTo(TRANSFER_POLL_REQUESTS);
            soft.assertThat(poll.step().filteredTimePages())
                    .as("pages of the times of the items changed on the day")
                    .isEqualTo(1);
            soft.assertThat(poll.step().wholePages())
                    .as(
                            "pages of every item, the poll after a transfer: none; %s",
                            poll.step().kinds())
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(16)
    void anArchivedItemAndARemovedItemLeaveTheBoardAtTheNextPoll(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: an item archived or taken off the project that the planner still shows on its
        // board, since no filtered read answers an item that left.
        try (ScaleRig rig =
                new ScaleRig("anArchivedItemAndARemovedItemLeaveTheBoardAtTheNextPoll", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final List<ScaleRig.Listed> open = rig.openItems(held);
            final ScaleRig.Listed archived = open.get(0);
            final ScaleRig.Listed removed = open.get(1);
            Edits.archive(rig.board, archived.itemId(), true);
            rig.removeItem(removed.itemId());
            rig.advance(LATER);
            final var poll =
                    rig.measure("poll after an archive and a removal", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final ScaleRig.Step step = poll.step();
            final boolean archivedLeft = leftTheBoard(held, archived.reference());
            final boolean removedLeft = leftTheBoard(held, removed.reference());
            rig.target(
                    "archived item's issue",
                    "no longer an item",
                    String.valueOf(held.issues.get(archived.reference())),
                    archivedLeft);
            rig.target(
                    "removed item's issue",
                    "no longer an item",
                    String.valueOf(held.issues.get(removed.reference())),
                    removedLeft);
            rig.target(
                    "pages of items with times alone",
                    String.valueOf(WHOLE_PAGES),
                    step.wholeTimePages(),
                    step.wholeTimePages() == WHOLE_PAGES);
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(answer.answer())
                    .as("the poll after an archive and a removal")
                    .isEqualTo(ScaleRig.Answer.DELTA);
            soft.assertThat(archivedLeft)
                    .as(
                            "the archived item no longer shown as an item; held %s",
                            held.issues.get(archived.reference()))
                    .isTrue();
            soft.assertThat(removedLeft)
                    .as(
                            "the removed item no longer shown as an item; held %s",
                            held.issues.get(removed.reference()))
                    .isTrue();
            soft.assertThat(step.wholeTimePages())
                    .as("pages of items with times alone: target %d; %s", WHOLE_PAGES, step.kinds())
                    .isEqualTo(WHOLE_PAGES);
            soft.assertThat(step.wholeValuePages() + step.filteredValuePages())
                    .as("pages of items with values: none")
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(17)
    void aSoftRefreshMoreThanAWeekAfterTheLastComparisonReadsTheItemsTimesOnly(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a filter on a day more than a week back answers most items with their values,
        // a read of the whole board in all but name.
        try (ScaleRig rig =
                new ScaleRig(
                        "aSoftRefreshMoreThanAWeekAfterTheLastComparisonReadsTheItemsTimesOnly",
                        files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final ScaleRig.Listed item = rig.openItems(held).getFirst();
            final String status = ScaleRig.otherStatus(held.issues.get(item.reference()));
            rig.advance(Duration.ofDays(8));
            Edits.move(rig.board, item.itemId(), status);
            rig.advance(LATER);
            final var poll = rig.measure("poll eight days on", () -> rig.poll(held));
            final ScaleRig.Poll answer = poll.get();
            final ScaleRig.Step step = poll.step();
            final @Nullable String shown = shownStatus(answer, item.reference());
            rig.target(
                    "pages of items with times alone",
                    String.valueOf(WHOLE_PAGES),
                    step.wholeTimePages(),
                    step.wholeTimePages() == WHOLE_PAGES);
            rig.target(
                    "filtered item pages",
                    "0",
                    step.filteredTimePages() + step.filteredValuePages(),
                    step.filteredTimePages() + step.filteredValuePages() == 0);
            rig.target("moved issue's status", status, String.valueOf(shown), status.equals(shown));
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(answer.answer())
                    .as("the poll eight days on")
                    .isEqualTo(ScaleRig.Answer.DELTA);
            soft.assertThat(shown).as("the moved issue's status").isEqualTo(status);
            soft.assertThat(step.wholeTimePages())
                    .as("pages of items with times alone: target %d; %s", WHOLE_PAGES, step.kinds())
                    .isEqualTo(WHOLE_PAGES);
            soft.assertThat(step.filteredTimePages() + step.filteredValuePages())
                    .as("filtered item pages on a day more than a week back: none")
                    .isZero();
            soft.assertThat(step.wholeValuePages())
                    .as("pages of every item with values: none")
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(18)
    void aPriorityWriteSendsOneUpdateWithNoReadBeforeIt(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: an organization issue field's write that reads the issue or the field definitions
        // first doubles every such write's time; one the next poll does not show is lost.
        try (ScaleRig rig = new ScaleRig("aPriorityWriteSendsOneUpdateWithNoReadBeforeIt", files)) {
            final ScaleRig.Held held = rig.prepare(rig::wholeRead);
            final Issue issue = held.issues.get(rig.openItems(held).getFirst().reference());
            final FieldName priority = new FieldName("Priority");
            // An option the issue does not hold yet, so the next poll can only show it if saved.
            final FieldValue high =
                    new FieldValue.Option(
                            new FieldValue.Option("High").equals(issue.fields().get(priority))
                                    ? "Urgent"
                                    : "High");
            final Batch batch =
                    new Batch(
                            new BatchId("priority"),
                            List.of(
                                    new Command.SetField(
                                            new CommandId("priority"),
                                            issue.ref(),
                                            priority,
                                            high)));
            final var write =
                    rig.measure(
                            "execute of one Priority",
                            () -> rig.tracker.execute(List.of(batch), Duration.ofMinutes(5)));
            final List<String> outcomes = outcomes(write.get());
            final ScaleRig.Step step = write.step();
            final var poll = rig.measure("poll after the write", () -> rig.poll(held));
            final @Nullable Issue shown =
                    poll.get().issues().stream()
                            .filter(one -> one.ref().equals(issue.ref()))
                            .findFirst()
                            .orElse(null);
            final @Nullable FieldValue value = shown == null ? null : shown.fields().get(priority);
            rig.target("the write's outcome", "Done", outcomes, outcomes.equals(List.of("Done")));
            rig.target(
                    "requests",
                    String.valueOf(PRIORITY_REQUESTS),
                    step.requests(),
                    step.requests() == PRIORITY_REQUESTS);
            rig.target(
                    "Priority shown",
                    String.valueOf(high),
                    String.valueOf(value),
                    high.equals(value));
            final SoftAssertions soft = new SoftAssertions();
            soft.assertThat(outcomes).as("the write's outcome").containsExactly("Done");
            soft.assertThat(step.requests())
                    .as(
                            "requests of a Priority write: target %d, the quick check and the"
                                    + " update, was %d; %s",
                            PRIORITY_REQUESTS, step.requests(), step.kinds())
                    .isEqualTo(PRIORITY_REQUESTS);
            soft.assertThat(step.count(ISSUE_UPDATE)).as("the issue's REST update").isEqualTo(1);
            soft.assertThat(step.count("GET /orgs/{org}/issue-fields") + step.issueReads())
                    .as("reads of the field definitions or the issue before the write: none")
                    .isZero();
            soft.assertThat(value).as("the Priority the next poll shows").isEqualTo(high);
            soft.assertThat(poll.step().wholePages())
                    .as(
                            "pages of every item, the poll after the write: none; %s",
                            poll.step().kinds())
                    .isZero();
            soft.assertAll();
        }
    }

    @Test
    @Order(100)
    void everyHardRefreshIsLoggedWithItsCause(@TempDir(factory = OnDisk.class) final Path files)
            throws IOException {
        // Harm: a hard refresh whose log says no cause cannot be told from a needed one, so a
        // fault that reads the whole project on every poll goes unseen.
        try (ScaleRig rig = new ScaleRig("everyHardRefreshIsLoggedWithItsCause", files)) {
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
                if (one.lines().stream()
                        .noneMatch(line -> HARD_REFRESH_LINE.matcher(line).find())) {
                    silent.add(one.name() + " " + one.what() + ": " + one.lines());
                }
            }
            rig.target(
                    "whole answers whose log names no hard refresh and cause",
                    "none of " + answered.size(),
                    silent.size(),
                    silent.isEmpty());
            assertThat(silent)
                    .as(
                            "whole answers whose log line names no hard refresh and cause: target"
                                    + " none, were %d of %d",
                            silent.size(), answered.size())
                    .isEmpty();
        }
    }

    /**
     * Plans a fault on the poll's first GraphQL request, its quick check, polls into it, then moves
     * the clock past the wait the refusal named and polls again.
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
        final ScaleRig.Step firstStep = first.step();
        // A poll that answers in place of its refusal is as good, unless it read every item.
        final boolean firstKept =
                refused != null
                        ? expected.isInstance(refused)
                        : first.failure() == null
                                && firstStep.itemPages() == 0
                                && first.get().answer() != ScaleRig.Answer.WHOLE;
        rig.advance(
                refused instanceof Failure.RateLimited limited
                        ? limited.retryAfter().plusSeconds(1)
                        : Duration.ZERO);
        final var second = rig.measure("poll past the wait", () -> rig.poll(held));
        final ScaleRig.Poll answer = second.get();
        rig.target("the fault met the quick check", "yes", firstStep.kinds(), met);
        rig.target(
                "the first poll's outcome",
                expected.getSimpleName() + ", or an answer that read no item",
                refusal + ", " + firstStep.kinds(),
                firstKept);
        rig.target(
                "second poll's requests",
                "1, the quick check, the token standing",
                second.step().requests(),
                second.step().requests() == 1);
        final SoftAssertions soft = new SoftAssertions();
        soft.assertThat(met)
                .as(
                        "the planned %s met a GraphQL request of the poll; requests were %s",
                        fault, firstStep.kinds())
                .isTrue();
        soft.assertThat(firstKept)
                .as(
                        "the outcome of a poll into a %s: target %s, or an answer that read no"
                                + " item; was %s with %s",
                        fault, expected.getSimpleName(), refusal, firstStep.kinds())
                .isTrue();
        soft.assertThat(answer.answer())
                .as(
                        "the board's answer to the poll after a %s: target no whole read, was %s",
                        fault, answer.answer())
                .isNotEqualTo(ScaleRig.Answer.WHOLE);
        soft.assertThat(second.step().requests())
                .as(
                        "requests of the poll after a %s on an unchanged board: target 1, was %s",
                        fault, second.step().kinds())
                .isEqualTo(1);
        soft.assertAll();
    }

    /** Moves one issue as someone else on GitHub and polls: the day's times and that one read. */
    private static void pollAfterAMove(final ScaleRig rig, final int dayPages) {
        final int requests = CHANGE_POLL_REQUESTS + dayPages - 1;
        final ScaleRig.Held held = rig.prepare(rig::wholeRead);
        Edits.move(rig.board, 0, "Dropped");
        rig.advance(LATER);
        final var poll = rig.measure("poll after a person's move", () -> rig.poll(held));
        final ScaleRig.Poll answer = poll.get();
        final List<Issue> changed = answer.issues();
        final ScaleRig.Step step = poll.step();
        rig.target(
                "poll after a person's move, elapsed ms",
                "recorded only",
                step.elapsedMillis(),
                true);
        rig.target(
                "board's answer",
                "delta",
                answer.answer(),
                answer.answer() == ScaleRig.Answer.DELTA);
        rig.target(
                "issues answered that changed at the move",
                "the moved one, in Dropped",
                changed.stream().map(i -> ScaleRig.full(i.ref()) + " " + i.column()).toList(),
                changed.size() == 1 && "Dropped".equals(changed.getFirst().column()));
        rig.target(
                "requests", String.valueOf(requests), step.requests(), step.requests() == requests);
        final SoftAssertions soft = new SoftAssertions();
        soft.assertThat(answer.answer())
                .as(
                        "the board's answer to a poll after one move: target DELTA, was %s"
                                + " with %d issues",
                        answer.answer(), answer.issues().size())
                .isEqualTo(ScaleRig.Answer.DELTA);
        soft.assertThat(changed.stream().map(Issue::column).toList())
                .as(
                        "the statuses of the issues answered that changed at the move: target"
                                + " the one moved, in Dropped; were %s",
                        changed.stream().map(issue -> ScaleRig.full(issue.ref())).toList())
                .containsExactly("Dropped");
        soft.assertThat(step.requests())
                .as(
                        "requests of a poll after one move: target %d, was %d; %s",
                        requests, step.requests(), step.kinds())
                .isEqualTo(requests);
        soft.assertThat(step.filteredTimePages())
                .as("pages of the times of the items changed on the day; %s", step.kinds())
                .isEqualTo(dayPages);
        soft.assertThat(step.issueReads())
                .as("reads by id: the moved one; %s", step.kinds())
                .isEqualTo(1);
        soft.assertThat(step.wholePages())
                .as("pages of every item of a poll after one move: none; %s", step.kinds())
                .isZero();
        soft.assertAll();
    }

    /** Whether the reader holds an issue no longer as an item of the board. */
    private static boolean leftTheBoard(final ScaleRig.Held held, final String reference) {
        final @Nullable Issue now = held.issues.get(reference);
        return now == null || !now.onBoard() || now.archived();
    }

    /** The status a poll shows for an issue, or null when it answers no such issue. */
    private static @Nullable String shownStatus(final ScaleRig.Poll poll, final String reference) {
        return poll.issues().stream()
                .filter(issue -> ScaleRig.full(issue.ref()).equals(reference))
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
                    made.add(ScaleRig.full(ref));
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
