package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.PROJECT_ID;
import static org.fuin.porelo.build.github.issues.IssueFixtures.TOKEN;
import static org.fuin.porelo.build.github.issues.IssueFixtures.WEB;
import static org.fuin.porelo.build.github.issues.IssueFixtures.offBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.restIssue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.UnlistedList;
import org.fuin.porelo.issues.api.UnlistedPage;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Several repositories' unlisted issues read in one call, their pages cut across the lists. */
@Timeout(60)
class UnlistedReadsTest {

    private final Scene scene = new Scene().withBoard();

    private final Set<String> unchanged = new HashSet<>();

    private final MarkedChanges changes = new MarkedChanges();

    private Clock clock = Clock.systemUTC();

    /** Called as a REST list is asked, outside the fakes' lock, so reads overlap as they would. */
    private volatile Consumer<String> onList = repository -> {};

    /** The change tokens: a repository's own name, unchanged for those a test names. */
    final class MarkedChanges extends BoardChanges {

        MarkedChanges() {
            super(new Pace());
        }

        @Override
        public String mark(
                final IssueCall call,
                final Key key,
                final Supplier<@Nullable Set<String>> onBoard) {
            return "mark-" + key.scope().substring(WEB.length());
        }

        @Override
        public boolean unchanged(
                final IssueCall call,
                final Key key,
                final String since,
                final Supplier<@Nullable Set<String>> onBoard) {
            return unchanged.contains(key.scope());
        }
    }

    private static String name(final int repository) {
        return ORG + "/r" + repository;
    }

    private static String scope(final int repository) {
        return WEB + name(repository);
    }

    /** Gives a repository this many open issues not on the board. */
    private void repository(final int repository, final int count) {
        final List<Issue> open = new ArrayList<>();
        for (int number = 1; number <= count; number++) {
            final String id = "I_" + repository + "_" + number;
            open.add(restIssue(id, number, "alice", AuthorAssociation.OWNER));
            final Built built = new Built(id, number);
            built.repository = name(repository);
            scene.projects.onBoard.put(PROJECT_ID + " " + id, offBoard(built.issue()));
        }
        scene.rest.openIssues.put(name(repository), open);
    }

    private UnlistedReads lists(final Pace pace) {
        return new UnlistedReads(
                pace, new BoardReads(pace, changes, new BoardReadsTest.NoCopies()), changes);
    }

    private UnlistedReads lists() {
        return lists(new Pace());
    }

    /** A call on the fakes with every request taken one at a time, as the fakes need. */
    private IssueCall call(final String token) {
        final Object lock = new Object();
        final GitHub rest = locked(GitHub.class, scene.rest, lock, true);
        final GitHubProjects projects = locked(GitHubProjects.class, scene.projects, lock, false);
        return new IssueCall(
                WEB, token, rest, projects, clock.instant().plus(Duration.ofMinutes(5)));
    }

    private <T> T locked(
            final Class<T> type, final T target, final Object lock, final boolean listing) {
        return type.cast(
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, arguments) -> {
                            if (listing && method.getName().equals("issues")) {
                                onList.accept(arguments[1] + "/" + arguments[2]);
                            }
                            synchronized (lock) {
                                try {
                                    return method.invoke(target, arguments);
                                } catch (final InvocationTargetException e) {
                                    throw e.getCause();
                                }
                            }
                        }));
    }

    private static List<String> scopes(final int... repositories) {
        final List<String> scopes = new ArrayList<>();
        for (final int repository : repositories) {
            scopes.add(scope(repository));
        }
        return scopes;
    }

    @Test
    void oneListUnchangedOneWholeAndOneRefusedAreAnsweredEachOnItsOwn() {
        // Harm: one repository GitHub does not show fails the others' lists too.
        repository(1, 2);
        repository(2, 3);
        unchanged.add(scope(1));

        final UnlistedPage page =
                lists().page(call(TOKEN), BOARD, scopes(2, 3, 1), Map.of(scope(1), "old"), null);

        assertThat(page.lists())
                .as("each list in the order asked, the missing repository refused alone")
                .containsExactly(
                        new UnlistedList(
                                scope(2), false, false, List.of(), "mark-" + name(2), null),
                        new UnlistedList(scope(3), false, false, List.of(), null, "NO_SUCH_SCOPE"),
                        new UnlistedList(scope(1), true, false, List.of(), "old", null));
        assertThat(page.issues())
                .as("only the whole list's issues are answered")
                .extracting(TrackerIssue::reference)
                .containsExactly(name(2) + "#1", name(2) + "#2", name(2) + "#3");
        assertThat(page.cursor()).as("one page holds them").isNull();
    }

    @Test
    void theListsAndTheirIssuesComeInTheOrderAskedWhicheverRepositoryEndsFirst() {
        // Harm: a caller pairs a list's token with the wrong repository when reads end out of
        // order.
        for (int repository = 1; repository <= 3; repository++) {
            repository(repository, 1);
        }
        onList =
                repository -> {
                    if (repository.equals(name(3))) {
                        sleep(300);
                    }
                };

        final UnlistedPage page = lists().page(call(TOKEN), BOARD, scopes(3, 1, 2), Map.of(), null);

        assertThat(page.lists())
                .as("the lists in the order asked, the slowest first, each with its own token")
                .extracting(UnlistedList::scope, UnlistedList::changes)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(scope(3), "mark-" + name(3)),
                        org.assertj.core.groups.Tuple.tuple(scope(1), "mark-" + name(1)),
                        org.assertj.core.groups.Tuple.tuple(scope(2), "mark-" + name(2)));
        assertThat(page.issues())
                .as("the issues in the order of the scopes asked")
                .extracting(TrackerIssue::reference)
                .containsExactly(name(3) + "#1", name(1) + "#1", name(2) + "#1");
    }

    @Test
    void moreThanAHundredIssuesAcrossListsComeInPagesEachIssueOnce() {
        // Harm: a page over the contract's 100, or an issue lost or answered twice between pages.
        repository(1, 60);
        repository(2, 60);
        repository(3, 30);
        final UnlistedReads reads = lists();
        final IssueCall call = call(TOKEN);

        final UnlistedPage first = reads.page(call, BOARD, scopes(1, 2, 3), Map.of(), null);
        final UnlistedPage second =
                reads.page(call, BOARD, scopes(1, 2, 3), Map.of(), first.cursor());

        assertThat(first.issues()).as("a full page").hasSize(100);
        assertThat(first.lists()).as("no lists before the last page").isEmpty();
        assertThat(first.cursor()).as("a cursor within the contract's bound").isNotNull();
        assertThat(first.cursor().length()).isLessThanOrEqualTo(256);
        assertThat(second.cursor()).as("the read ends on its second page").isNull();
        assertThat(second.lists()).as("the lists on the last page").hasSize(3);
        final List<String> all = new ArrayList<>();
        first.issues().forEach(issue -> all.add(issue.reference()));
        second.issues().forEach(issue -> all.add(issue.reference()));
        assertThat(all).as("each of the 150 issues once").hasSize(150).doesNotHaveDuplicates();
        assertThat(all.get(60)).as("in the order of the scopes").isEqualTo(name(2) + "#1");
    }

    @Test
    void aCursorOfAnotherCredentialOrAnUnknownOneIsRefused() {
        // Harm: one credential reads another's held issues.
        repository(1, 101);
        final UnlistedReads reads = lists();
        final UnlistedPage first = reads.page(call(TOKEN), BOARD, scopes(1), Map.of(), null);

        final IllegalArgumentException other =
                catchThrowableOfType(
                        IllegalArgumentException.class,
                        () ->
                                reads.page(
                                        call("another-token"),
                                        BOARD,
                                        scopes(1),
                                        Map.of(),
                                        first.cursor()));
        final IllegalArgumentException unknown =
                catchThrowableOfType(
                        IllegalArgumentException.class,
                        () ->
                                reads.page(
                                        call(TOKEN),
                                        BOARD,
                                        scopes(1),
                                        Map.of(),
                                        "l|" + "0".repeat(32) + "|100"));

        assertThat(other)
                .as("another credential's cursor")
                .hasMessage("cursor is no cursor of this read");
        assertThat(unknown)
                .as("a cursor of no read held")
                .hasMessage("cursor is no cursor of this read");
    }

    @Test
    void aReadHeldPastItsAgeIsGone() {
        // Harm: held reads stay in memory for good.
        repository(1, 101);
        final MutableClock now = new MutableClock();
        clock = now;
        final UnlistedReads reads = lists(new Pace(now, LimitFactors.DEFAULT));
        final UnlistedPage old = reads.page(call(TOKEN), BOARD, scopes(1), Map.of(), null);
        now.advance(Duration.ofMinutes(4));
        final UnlistedPage young =
                reads.page(call(TOKEN), BOARD, scopes(1), Map.of(), old.cursor());
        now.advance(Duration.ofMinutes(2));

        final Throwable aged =
                org.assertj.core.api.Assertions.catchThrowable(
                        () -> reads.page(call(TOKEN), BOARD, scopes(1), Map.of(), old.cursor()));

        assertThat(young.issues()).as("still there just before its age").hasSize(1);
        assertThat(aged).as("a read past its age").isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theOldestReadIsPushedOutBeyondTheMostHeld() {
        // Harm: held reads pile up in memory without a bound.
        repository(1, 101);
        final UnlistedReads reads = lists();
        final UnlistedPage oldest = reads.page(call(TOKEN), BOARD, scopes(1), Map.of(), null);
        final List<String> cursors = new ArrayList<>();
        for (int more = 0; more < 8; more++) {
            cursors.add(reads.page(call(TOKEN), BOARD, scopes(1), Map.of(), null).cursor());
        }

        final Throwable pushedOut =
                org.assertj.core.api.Assertions.catchThrowable(
                        () -> reads.page(call(TOKEN), BOARD, scopes(1), Map.of(), oldest.cursor()));

        assertThat(pushedOut)
                .as("the oldest read pushed out by newer ones")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(reads.page(call(TOKEN), BOARD, scopes(1), Map.of(), cursors.getLast()).issues())
                .as("the newest read is still there")
                .hasSize(1);
    }

    @Test
    void atMostTheBoundOfRepositoriesAreReadAtOnce() {
        // Harm: more concurrent requests than GitHub's secondary limit takes.
        final int bound = UnlistedReads.MOST_AT_ONCE;
        final int[] all = new int[2 * bound];
        for (int repository = 1; repository <= all.length; repository++) {
            repository(repository, 1);
            all[repository - 1] = repository;
        }
        final CountDownLatch four = new CountDownLatch(bound);
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();
        onList =
                repository -> {
                    most.accumulateAndGet(active.incrementAndGet(), Math::max);
                    four.countDown();
                    try {
                        four.await(5, TimeUnit.SECONDS);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    sleep(150);
                    active.decrementAndGet();
                };

        final UnlistedPage page = lists().page(call(TOKEN), BOARD, scopes(all), Map.of(), null);

        assertThat(page.lists()).as("all read").hasSize(all.length);
        assertThat(most.get()).as("the bound at once, never one more").isEqualTo(bound);
    }

    @Test
    void aSecondaryLimitFailsTheCallWithGitHubsWaitAndNoListWaitsOrIsReadAgain() {
        // Harm: a second gate beside the pace waits and trickles the lists one by one, so the
        // poll hangs past the wait the caller was to obey.
        final int bound = UnlistedReads.MOST_AT_ONCE;
        final int[] all = new int[bound + 2];
        for (int repository = 1; repository <= all.length; repository++) {
            repository(repository, 1);
            all[repository - 1] = repository;
        }
        scene.rest.failingOnce.put(
                "issues",
                GitHubException.of(
                        FailureKind.RATE_LIMITED,
                        "You have exceeded a secondary rate limit",
                        Duration.ofMillis(50)));
        final Map<String, AtomicInteger> asked = new java.util.concurrent.ConcurrentHashMap<>();
        onList =
                repository ->
                        asked.computeIfAbsent(repository, r -> new AtomicInteger())
                                .incrementAndGet();

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> lists().page(call(TOKEN), BOARD, scopes(all), Map.of(), null));

        assertThat(refused.reason())
                .as("the call fails with the limit")
                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
        assertThat(refused.retryAfterSeconds())
                .as("GitHub's wait, rounded up to a second")
                .isEqualTo(1);
        assertThat(asked.values())
                .as("no list asked twice, the limited one neither")
                .isNotEmpty()
                .allSatisfy(times -> assertThat(times.get()).isEqualTo(1));
    }

    @Test
    void aListGitHubAnswersMalformedIsThatListRefusedAndTheOthersStand() {
        // Harm: one repository whose answer GitHub always breaks fails every poll for good, with
        // the same token, so no change of any other repository reaches the caller again.
        repository(1, 1);
        repository(2, 1);
        scene.rest.failingOnce.put(
                "issues",
                GitHubException.of(FailureKind.MALFORMED, "unexpected end of answer", null));

        final UnlistedPage page = lists().page(call(TOKEN), BOARD, scopes(1, 2), Map.of(), null);

        assertThat(page.lists())
                .as("one list refused with GitHub's words, the other answered")
                .extracting(UnlistedList::refused)
                .filteredOn(java.util.Objects::nonNull)
                .singleElement()
                .asString()
                .contains("unexpected end of answer")
                .doesNotContain(TOKEN);
        assertThat(page.lists()).as("both lists told").hasSize(2);
    }

    @Test
    void aListGitHubDidNotAnswerFailsTheCallNeverARefusedList() {
        // Harm: a cut connection on one list answered as that list refused, so the caller shows
        // the scope as failed and drops nothing it should, or keeps a mark it should not.
        repository(1, 1);
        repository(2, 1);
        scene.rest.failing.put(
                "issues", GitHubException.of(FailureKind.UNAVAILABLE, "connection reset", null));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> lists().page(call(TOKEN), BOARD, scopes(1, 2), Map.of(), null));

        assertThat(refused.reason())
                .as("the call fails, GitHub not reached")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aRateLimitFailsTheWholeCall() {
        // Harm: a limit that hits every list is answered as lists refused, and retried at once.
        repository(1, 1);
        repository(2, 1);
        scene.rest.failing.put(
                "issues",
                GitHubException.of(FailureKind.RATE_LIMITED, "limit", Duration.ofSeconds(30)));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> lists().page(call(TOKEN), BOARD, scopes(1, 2), Map.of(), null));

        assertThat(refused.reason())
                .as("the call fails with the limit")
                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
    }

    private static void await(final CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleep(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A clock a test moves. */
    private static final class MutableClock extends Clock {

        private volatile Instant now = Instant.now();

        void advance(final Duration by) {
            now = now.plus(by);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
