package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.Related;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The cache's times and answers: a change that enters the cache after an answer is never lost to
 * the next ChangedSince, whatever the clock does.
 */
class CacheTest {

    /** A clock the test sets. */
    static final class Clock implements InstantSource {

        final AtomicLong millis = new AtomicLong(1_000_000);

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }

    static final List<Cached.Field> FIELDS =
            List.of(
                    new Cached.Field(
                            "F1",
                            1,
                            "Status",
                            "SINGLE_SELECT",
                            List.of("Todo", "Done"),
                            List.of("o1", "o2")));

    static Cached.Issue issue(final String id, final int number, final String state) {
        return new Cached.Issue(
                id,
                "acme/app",
                number,
                100 + number,
                "https://github.com/acme/app/issues/" + number,
                "Issue " + number,
                "",
                state,
                null,
                null,
                List.of(),
                List.of(),
                "ann",
                "MEMBER",
                "2026-12-09T10:00:00Z",
                "2026-12-01T09:00:00Z",
                "open".equals(state) ? null : "2026-12-09T11:00:00Z",
                0,
                List.of(),
                null,
                List.of(),
                List.of(),
                0,
                0,
                false,
                0);
    }

    static Cached.Item item(final String issue, final String option) {
        return new Cached.Item(
                "I-" + issue,
                issue,
                false,
                "2026-12-09T10:00:00Z",
                List.of(new Cached.Value("F1", option, option, null, "2026-12-09T10:00:00Z")));
    }

    static Cache filled(final Clock clock) {
        final Cache cache = new Cache(Cached.State.empty(), clock);
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", 2, "2026-12-09T10:00:00Z")),
                List.of(issue("A", 1, "open"), issue("B", 2, "open")),
                List.of(item("A", "Todo")));
        return cache;
    }

    private static List<String> refs(final List<Issue> issues) {
        return issues.stream().map(i -> i.ref().value()).toList();
    }

    @Test
    void aHardRefreshGivesEveryIssueOneTime() {
        final Cache cache = filled(new Clock());

        assertThat(cache.issue("A").at())
                .as("every issue of one hard refresh carries the same cache time")
                .isEqualTo(cache.issue("B").at())
                .isPositive();
    }

    @Test
    void theBoardAnswersItemsThenOpenIssuesThatAreNoItemsWithNoRead() {
        final BoardContent board = filled(new Clock()).board();

        assertThat(refs(board.issues()))
                .as("the item first, then the open issue that is no item")
                .containsExactly("acme/app#1", "acme/app#2");
        assertThat(board.issues().get(0).column())
                .as("the item's Status value is its column")
                .isEqualTo("Todo");
    }

    @Test
    void anArchivedItemOfAnOlderFileIsNoItemAndToldAsAChange() {
        // Harm: an archived issue is answered as on the board for as long as the file lasts.
        final Clock clock = new Clock();
        final Cache before = filled(clock);
        final Cached.Item live = item("A", "Todo");
        before.putItem(new Cached.Item(live.id(), "A", true, live.updatedAt(), live.values()));
        final ChangeToken token = before.board().token();
        clock.millis.addAndGet(10);

        final Cache after = new Cache(before.state(), clock);

        assertThat(after.changedSince(token).changed())
                .as("the open issue, told as no item")
                .singleElement()
                .satisfies(
                        issue -> {
                            assertThat(issue.ref().value()).isEqualTo("acme/app#1");
                            assertThat(issue.onBoard()).isFalse();
                        });
    }

    @Test
    void aChangeAfterAnAnswerIsAnsweredByTheNextChangedSince() {
        final Clock clock = new Clock();
        final Cache cache = filled(clock);
        final ChangeToken token = cache.board().token();

        clock.millis.addAndGet(10);
        cache.putItem(item("A", "Done"));
        final Changes changes = cache.changedSince(token);

        assertThat(changes.whole()).as("a token of this cache is placed").isFalse();
        assertThat(refs(changes.changed()))
                .as("only the issue that changed after the token")
                .containsExactly("acme/app#1");
        assertThat(changes.changed().get(0).column()).isEqualTo("Done");
        assertThat(cache.changedSince(changes.token()).none())
                .as("nothing changed after the second token")
                .isTrue();
    }

    @Test
    void aClockThatStandsStillOrGoesBackNeverGivesAChangeATimeAlreadyHandedOut() {
        final Clock clock = new Clock();
        final Cache cache = filled(clock);
        final ChangeToken token = cache.board().token();

        clock.millis.addAndGet(-60_000);
        cache.put(issue("B", 2, "open"), null);
        final Changes changes = cache.changedSince(token);

        assertThat(refs(changes.changed()))
                .as("a change taken with the clock set back still lies after the token")
                .containsExactly("acme/app#2");
    }

    @Test
    void aTokenFromBeforeTheLastHardRefreshOrOfAnotherFormIsAnsweredWhole() {
        final Clock clock = new Clock();
        final Cache cache = filled(clock);
        final ChangeToken old = cache.board().token();
        clock.millis.addAndGet(10);
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(),
                List.of(issue("A", 1, "open")),
                List.of(item("A", "Todo")));

        assertThat(cache.changedSince(old).whole())
                .as("a token from before the hard refresh")
                .isTrue();
        assertThat(cache.changedSince(new ChangeToken("x")).whole())
                .as("a token this cache never gave")
                .isTrue();
        assertThat(cache.changedSince(new ChangeToken("t1:999999999999")).whole())
                .as("a token later than any this cache handed out")
                .isTrue();
    }

    @Test
    void anIssueThatLeftIsAnsweredGoneAfterItsTimeAndDroppedByTheNextHardRefresh() {
        final Clock clock = new Clock();
        final Cache cache = filled(clock);
        final ChangeToken token = cache.board().token();

        cache.leave("B");
        final Changes changes = cache.changedSince(token);

        assertThat(changes.gone())
                .as("the issue that left after the token")
                .containsExactly(new IssueRef("acme/app#2"));
        assertThat(cache.changedSince(changes.token()).gone())
                .as("not again after the next token")
                .isEmpty();
        cache.hardRefresh(
                "P1", "2026-12-09T10:00:00Z", FIELDS, List.of(), List.of(), List.of(), List.of());
        assertThat(cache.state().left()).as("a hard refresh forgets what left").isEmpty();
    }

    @Test
    void anIssueClosedThatIsNoItemLeavesTheView() {
        final Clock clock = new Clock();
        final Cache cache = filled(clock);
        final ChangeToken token = cache.board().token();

        cache.put(issue("B", 2, "closed"), null);
        final Changes changes = cache.changedSince(token);

        assertThat(changes.gone())
                .as("a closed issue that is no item is no part of the board's view")
                .containsExactly(new IssueRef("acme/app#2"));
        assertThat(cache.unlisted().issues()).as("nor of the unlisted ones").isEmpty();
    }

    @Test
    void aBlockerAddedToAListHeldOnlyInPartKeepsTheCountOfAllOfThem() {
        // Harm: a write that adds one blocker to an issue with more blockers than its first page
        // holds lowers the count, and the planner shows the issue as less blocked than it is.
        final Cached.Issue base = issue("A", 1, "open");
        final Cached.Issue blocked =
                new Cached.Issue(
                        base.id(),
                        base.repository(),
                        base.number(),
                        base.databaseId(),
                        base.url(),
                        base.title(),
                        base.body(),
                        base.state(),
                        base.stateReason(),
                        base.type(),
                        base.labels(),
                        base.assignees(),
                        base.author(),
                        base.authorStanding(),
                        base.updatedAt(),
                        base.createdAt(),
                        base.closedAt(),
                        base.comments(),
                        base.own(),
                        null,
                        List.of("X1", "X2", "X3"),
                        List.of(),
                        0,
                        5,
                        false,
                        0);
        final Cache cache = new Cache(Cached.State.empty(), new Clock());
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", 2, "2026-12-09T10:00:00Z")),
                List.of(blocked, issue("B", 2, "open")),
                List.of(item("A", "Todo")));

        cache.layBlockers("A", List.of("X1", "X2", "X3", "B"));

        assertThat(Objects.requireNonNull(cache.issue("A")).blockers())
                .as("the count of blockers: five held, one added")
                .isEqualTo(6);
        cache.layBlockers("A", List.of("X1", "B"));
        assertThat(Objects.requireNonNull(cache.issue("A")).blockers())
                .as("the count of blockers: two of the list taken away")
                .isEqualTo(4);
    }

    private static Cached.Issue withParent(final Cached.Issue issue, final String parent) {
        return new Cached.Issue(
                issue.id(),
                issue.repository(),
                issue.number(),
                issue.databaseId(),
                issue.url(),
                issue.title(),
                issue.body(),
                issue.state(),
                issue.stateReason(),
                issue.type(),
                issue.labels(),
                issue.assignees(),
                issue.author(),
                issue.authorStanding(),
                issue.updatedAt(),
                issue.createdAt(),
                issue.closedAt(),
                issue.comments(),
                issue.own(),
                parent,
                issue.blockedBy(),
                issue.children(),
                issue.subIssues(),
                issue.blockers(),
                issue.outside(),
                issue.at());
    }

    @Test
    void aSubIssueGivenAParentGoesLastAndOneTheOrderDoesNotNameFollowsByReference() {
        final Cache cache = new Cache(Cached.State.empty(), new Clock());
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(),
                List.of(
                        Cache.withChildren(issue("A", 1, "open"), List.of("D")),
                        issue("B", 2, "open"),
                        withParent(issue("C", 3, "open"), "A"),
                        withParent(issue("D", 4, "open"), "A"),
                        issue("E", 5, "open")),
                List.of());

        cache.layParent("B", "A");
        cache.layParent("E", "A");
        cache.layParent("D", null);
        cache.layParent("D", "A");

        assertThat(childrenOf(cache, "acme/app#1"))
                .as("appended as GitHub appends; C, never ordered, after them")
                .containsExactly(
                        new IssueRef("acme/app#2"),
                        new IssueRef("acme/app#5"),
                        new IssueRef("acme/app#4"),
                        new IssueRef("acme/app#3"));
    }

    private static List<IssueRef> childrenOf(final Cache cache, final String ref) {
        return cache.board().issues().stream()
                .filter(i -> i.ref().value().equals(ref))
                .findFirst()
                .orElseThrow()
                .children();
    }

    @Test
    void aSubIssueThatMovesToAnotherParentChangesBothParentsAnswers() {
        final Clock clock = new Clock();
        final Cache cache = new Cache(Cached.State.empty(), clock);
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(),
                List.of(
                        issue("A", 1, "open"),
                        issue("B", 2, "open"),
                        withParent(issue("C", 3, "open"), "A")),
                List.of());
        final ChangeToken token = cache.board().token();

        cache.put(withParent(issue("C", 3, "open"), "B"), null);
        final Changes changes = cache.changedSince(token);

        assertThat(refs(changes.changed()))
                .as("the old parent loses the sub-issue and the new one gains it")
                .containsExactlyInAnyOrder("acme/app#1", "acme/app#2", "acme/app#3");
        assertThat(
                        changes.changed().stream()
                                .filter(i -> i.ref().value().equals("acme/app#2"))
                                .findFirst()
                                .orElseThrow()
                                .children())
                .as("the new parent names its sub-issue")
                .containsExactly(new IssueRef("acme/app#3"));
    }

    @Test
    void aClosedSubIssueThatIsNoItemIsLeftOutOfItsParentsSubIssues() {
        // Harm: a story names a sub-issue whose item was archived, which no answer holds, and the
        // planner warns that it lies outside the project.
        final Cache cache = new Cache(Cached.State.empty(), new Clock());
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(),
                List.of(
                        issue("A", 1, "open"),
                        withParent(issue("B", 2, "open"), "A"),
                        withParent(issue("C", 3, "closed"), "A"),
                        withParent(issue("D", 4, "closed"), "A"),
                        withParent(issue("E", 5, "open"), "A")),
                List.of(item("A", "Todo"), item("B", "Todo"), item("C", "Done")));
        cache.layBlockers("A", List.of("B", "D"));

        assertThat(childrenOf(cache, "acme/app#1"))
                .as("the open item, the closed item and the open issue that is no item, not D")
                .containsExactly(
                        new IssueRef("acme/app#2"),
                        new IssueRef("acme/app#3"),
                        new IssueRef("acme/app#5"));
        assertThat(
                        cache.board().issues().stream()
                                .filter(i -> i.ref().value().equals("acme/app#1"))
                                .findFirst()
                                .orElseThrow()
                                .blockedBy())
                .as("nor is D named among its blockers")
                .containsExactly(new IssueRef("acme/app#2"));
    }

    @Test
    void aSubIssueClosedThatIsNoItemChangesItsParentsAnswer() {
        // Harm: the planner keeps a story naming a sub-issue that left every answer, and warns
        // that it lies outside the project.
        final Cache cache = new Cache(Cached.State.empty(), new Clock());
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(),
                List.of(issue("A", 1, "open"), withParent(issue("B", 2, "open"), "A")),
                List.of(item("A", "Todo")));
        final ChangeToken token = cache.board().token();

        cache.put(withParent(issue("B", 2, "closed"), "A"), null);
        final Changes changes = cache.changedSince(token);

        assertThat(changes.changed())
                .as("the story, now without its sub-issue")
                .singleElement()
                .matches(i -> i.ref().value().equals("acme/app#1") && i.children().isEmpty());
    }

    @Test
    void aChangeOfTheProjectsFieldsChangesEveryItemsAnswer() {
        final Clock clock = new Clock();
        final Cache cache = filled(clock);
        final ChangeToken token = cache.board().token();

        cache.project(
                "2026-12-09T11:00:00Z",
                1,
                List.of(
                        new Cached.Field(
                                "F1",
                                1,
                                "Status",
                                "SINGLE_SELECT",
                                List.of("Todo", "Doing", "Done"),
                                List.of("o1", "o3", "o2"))));
        final Changes changes = cache.changedSince(token);

        assertThat(refs(changes.changed()))
                .as("the item, whose column choices moved")
                .containsExactly("acme/app#1");
        assertThat(changes.changed().get(0).movesTo()).contains("Doing");
    }

    @Test
    void aTokenOfAnotherCacheIsAnsweredWhole() {
        final Clock clock = new Clock();
        final ChangeToken other = filled(clock).board().token();
        final Cache cache = filled(clock);
        cache.board();

        assertThat(cache.changedSince(other).whole())
                .as("a token of a cache read anew is never placed in this one")
                .isTrue();
    }

    @Test
    void anIssueReadAgainAsTheCacheHoldsItLeavesNothingToWrite() {
        final Cache cache = filled(new Clock());
        cache.takeDirty();

        cache.keep(Objects.requireNonNull(cache.issue("A")));

        assertThat(cache.takeDirty())
                .as("an issue read again unchanged gives the file nothing new to hold")
                .isFalse();

        cache.keep(withParent(Objects.requireNonNull(cache.issue("A")), "B"));

        assertThat(cache.takeDirty()).as("an issue read again changed is written").isTrue();
    }

    @Test
    void anUnchangedIssueIsAnsweredByTheModelBuiltBeforeAndAChangedOneAnew() {
        final Cache cache = filled(new Clock());
        final List<Issue> first = cache.board().issues();

        cache.put(withParent(Objects.requireNonNull(cache.issue("A")), "X"), null);
        final List<Issue> second = cache.board().issues();

        assertThat(second.get(1))
                .as("B, untouched, is answered by its model as built before, not built anew")
                .isSameAs(first.get(1));
        assertThat(second.get(0)).as("A, changed, is built anew").isNotSameAs(first.get(0));
    }

    @Test
    void aMovedProjectTimeOrRepositoryMarkIsWrittenAndTheSameOnesAreNot() {
        // Harm: after a restart the adapter starts from older marks and reads again what it saw.
        final Cache cache = filled(new Clock());
        cache.takeDirty();

        cache.project(cache.projectUpdatedAt(), cache.itemCount(), null);
        assertThat(cache.takeDirty()).as("the same project time, nothing to write").isFalse();
        cache.project("2026-12-09T11:00:00Z", cache.itemCount(), null);
        assertThat(cache.takeDirty()).as("a moved project time is written").isTrue();
        final Cached.Repository mark = new Cached.Repository("acme/app", 2, "2026-12-09T11:00:00Z");
        cache.repository(mark);
        assertThat(cache.takeDirty()).as("a new repository mark is written").isTrue();
        cache.repository(mark);
        assertThat(cache.takeDirty()).as("the same mark, nothing to write").isFalse();
        cache.itemsCompared();
        assertThat(cache.takeDirty()).as("a whole comparison of the items is written").isTrue();
    }

    @Test
    void theIssuesAroundANamedOneFollowAChildThatEntersAfterAnAnswer() {
        // Harm: a story's sub-issues or siblings answered as they stood before a change.
        final Cache cache = filled(new Clock());
        final Set<Related> around = Set.of(Related.CHILDREN, Related.SIBLINGS);
        Objects.requireNonNull(cache.named(List.of(new IssueRef("acme/app#1")), around));

        cache.put(issue("C", 3, "open"), null);
        cache.put(withParent(Objects.requireNonNull(cache.issue("C")), "A"), null);
        final IssueSet children =
                Objects.requireNonNull(cache.named(List.of(new IssueRef("acme/app#1")), around));
        cache.put(withParent(Objects.requireNonNull(cache.issue("B")), "A"), null);
        final IssueSet siblings =
                Objects.requireNonNull(cache.named(List.of(new IssueRef("acme/app#3")), around));

        assertThat(children.issues().keySet())
                .as("the child that entered after the first answer")
                .contains(new IssueRef("acme/app#3"));
        assertThat(siblings.issues().keySet())
                .as("the sibling given the same parent after it")
                .contains(new IssueRef("acme/app#2"));
    }

    @Test
    void aReadWithoutACreationTimeKeepsTheOneTheCacheHolds() {
        // Harm: a GraphQL read, which carries no creation time, wipes the one held, and a caller
        // can no longer tell an issue it created from an older one of the same title.
        final Clock clock = new Clock();
        final Cache cache = filled(clock);
        final Instant made = Instant.parse("2026-12-01T09:00:00Z");
        final Cached.Issue changed =
                uncreated(retitled(issue("A", 1, "open"), "Changed", "2026-12-09T12:00:00Z"));

        cache.put(changed, null);
        assertThat(created(cache, "acme/app#1")).as("after a change taken").isEqualTo(made);

        cache.keep(changed);
        assertThat(created(cache, "acme/app#1")).as("after a read kept").isEqualTo(made);

        clock.millis.addAndGet(10);
        cache.hardRefresh(
                "P1",
                "2026-12-09T13:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", 2, "2026-12-09T13:00:00Z")),
                List.of(changed, uncreated(issue("B", 2, "open"))),
                List.of(item("A", "Todo")));
        assertThat(created(cache, "acme/app#1"))
                .as("the item after a hard refresh")
                .isEqualTo(made);
        assertThat(created(cache, "acme/app#2"))
                .as("the issue that is no item after a hard refresh")
                .isEqualTo(made);
    }

    private static @Nullable Instant created(final Cache cache, final String reference) {
        return cache.board().issues().stream()
                .filter(i -> i.ref().value().equals(reference))
                .findFirst()
                .orElseThrow()
                .created();
    }

    private static Cached.Issue uncreated(final Cached.Issue issue) {
        return new Cached.Issue(
                issue.id(),
                issue.repository(),
                issue.number(),
                issue.databaseId(),
                issue.url(),
                issue.title(),
                issue.body(),
                issue.state(),
                issue.stateReason(),
                issue.type(),
                issue.labels(),
                issue.assignees(),
                issue.author(),
                issue.authorStanding(),
                issue.updatedAt(),
                null,
                issue.closedAt(),
                issue.comments(),
                issue.own(),
                issue.parent(),
                issue.blockedBy(),
                issue.children(),
                issue.subIssues(),
                issue.blockers(),
                issue.outside(),
                issue.at());
    }

    private static Cached.Issue retitled(
            final Cached.Issue issue, final String title, final String updatedAt) {
        return new Cached.Issue(
                issue.id(),
                issue.repository(),
                issue.number(),
                issue.databaseId(),
                issue.url(),
                title,
                issue.body(),
                issue.state(),
                issue.stateReason(),
                issue.type(),
                issue.labels(),
                issue.assignees(),
                issue.author(),
                issue.authorStanding(),
                updatedAt,
                issue.createdAt(),
                issue.closedAt(),
                issue.comments(),
                issue.own(),
                issue.parent(),
                issue.blockedBy(),
                issue.children(),
                issue.subIssues(),
                issue.blockers(),
                issue.outside(),
                issue.at());
    }

    private static Cached.Item moved(final String issue, final String option, final String at) {
        return new Cached.Item(
                "I-" + issue,
                issue,
                false,
                at,
                List.of(new Cached.Value("F1", option, option, null, at)));
    }

    private static final String WRITTEN_AT = "2026-12-09T12:00:00Z";

    /** A cache that took the adapter's own answered write of A: its title and column. */
    private static Cache written() {
        final Cache cache = filled(new Clock());
        cache.put(
                retitled(Objects.requireNonNull(cache.issue("A")), "Written", WRITTEN_AT),
                moved("A", "Done", WRITTEN_AT));
        return cache;
    }

    @Test
    void aSoftReadThatLagsBehindTheAdaptersOwnWriteNeverPutsTheStateBeforeItBack() {
        // Harm: a planner that trusts every read after its write shows the state before it.
        final Cache cache = written();
        final Cached.Issue before =
                retitled(issue("A", 1, "open"), "Issue 1", "2026-12-09T10:00:00Z");

        cache.put(before, item("A", "Todo"));
        cache.keep(before);
        cache.putItem(item("A", "Todo"));

        assertThat(Objects.requireNonNull(cache.issue("A")).title())
                .as("the written title stays")
                .isEqualTo("Written");
        assertThat(Objects.requireNonNull(cache.item("A")).values().getFirst().optionId())
                .as("the written column stays")
                .isEqualTo("Done");
        cache.put(retitled(before, "Later", "2026-12-09T13:00:00Z"), null);
        assertThat(Objects.requireNonNull(cache.issue("A")).title())
                .as("a later change is taken")
                .isEqualTo("Later");
    }

    /** A hard refresh that reads the board as {@link #filled} made it: GitHub before any write. */
    private static void refreshedAsBefore(final Cache cache) {
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", 2, "2026-12-09T10:00:00Z")),
                List.of(issue("A", 1, "open"), issue("B", 2, "open")),
                List.of(item("A", "Todo")));
    }

    @Test
    void aReadThatLagsBehindTheAdaptersOwnRestWriteAtTheSameTimeIsRefusedUntilItsWindowEnds() {
        // Harm: a REST write leaves GitHub's time as it was, so a lagging read carrying that time
        // reopens an issue the planner closed.
        final Clock clock = new Clock();
        final Cache cache = filled(clock);
        cache.layRest("A", "closed", "completed", null, null, null);

        cache.put(issue("A", 1, "open"), null);
        cache.keep(issue("A", 1, "open"));
        refreshedAsBefore(cache);

        assertThat(Objects.requireNonNull(cache.issue("A")).state())
                .as("the written close stays through a soft and a hard read")
                .isEqualTo("closed");
        cache.put(issue("A", 1, "open"), null);
        assertThat(cache.readAgain())
                .as("a refused read is read again by the next poll, until the window ends")
                .contains("A");
        clock.millis.addAndGet(Cache.WRITE_WINDOW.toMillis() + 1);
        cache.put(issue("A", 1, "open"), null);
        assertThat(Objects.requireNonNull(cache.issue("A")).state())
                .as("after the window, GitHub's read is taken")
                .isEqualTo("open");
        assertThat(cache.readAgain()).as("and read again no more").doesNotContain("A");
    }

    @Test
    void aReadOfTheAdaptersOwnTextWriteIsTakenAtOnceWhenItIsLaterOrShowsTheWrite() {
        // Harm: a window that refused every read would hide another person's later change, or
        // keep refusing once GitHub showed the write.
        final Cache cache = filled(new Clock());
        cache.layText("A", "Written", null);

        cache.put(retitled(issue("A", 1, "open"), "Issue 1", "2026-12-09T10:00:00Z"), null);
        assertThat(Objects.requireNonNull(cache.issue("A")).title())
                .as("a lagging read at the same time is refused")
                .isEqualTo("Written");
        cache.put(retitled(issue("A", 1, "open"), "Written", "2026-12-09T10:00:00Z"), null);
        cache.put(retitled(issue("A", 1, "open"), "Issue 1", "2026-12-09T10:00:00Z"), null);
        assertThat(Objects.requireNonNull(cache.issue("A")).title())
                .as("a read that showed the write ended its window")
                .isEqualTo("Issue 1");
        cache.layText("A", "Again", null);
        cache.put(retitled(issue("A", 1, "open"), "Other", "2026-12-09T10:00:01Z"), null);
        assertThat(Objects.requireNonNull(cache.issue("A")).title())
                .as("a read with a later time is taken at once")
                .isEqualTo("Other");
    }

    @Test
    void aReadThatLagsBehindTheAdaptersOwnLinkWritesKeepsTheWrittenLinks() {
        // Harm: a link write moves no time on GitHub, so a lagging read drops a blocker or a
        // parent the planner just set.
        final Cache cache = filled(new Clock());
        cache.layBlockers("A", List.of("B"));
        cache.layParent("B", "A");

        cache.put(issue("A", 1, "open"), null);
        cache.put(issue("B", 2, "open"), null);
        assertThat(Objects.requireNonNull(cache.issue("A")).blockedBy())
                .as("the written blocker, after a soft read")
                .containsExactly("B");
        assertThat(Objects.requireNonNull(cache.issue("B")).parent())
                .as("the written parent, after a soft read")
                .isEqualTo("A");
        refreshedAsBefore(cache);
        assertThat(Objects.requireNonNull(cache.issue("A")).blockedBy())
                .as("the written blocker, after a hard read")
                .containsExactly("B");
        assertThat(Objects.requireNonNull(cache.issue("B")).parent())
                .as("the written parent, after a hard read")
                .isEqualTo("A");
    }

    @Test
    void aHardRefreshThatLagsBehindTheAdaptersOwnWriteKeepsTheWrittenCopies() {
        // Harm: a reload right after a write shows the state before it.
        final Cache cache = written();

        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", 2, "2026-12-09T10:00:00Z")),
                List.of(issue("A", 1, "open"), issue("B", 2, "open")),
                List.of(item("A", "Todo")));

        assertThat(Objects.requireNonNull(cache.issue("A")).title())
                .as("the written title stays")
                .isEqualTo("Written");
        assertThat(Objects.requireNonNull(cache.item("A")).values().getFirst().optionId())
                .as("the written column stays")
                .isEqualTo("Done");
        assertThat(Objects.requireNonNull(cache.issue("B")).title())
                .as("the others as read")
                .isEqualTo("Issue 2");
    }

    /** An issue as {@link #issue} makes it, on an Enterprise Server's host. */
    private static Cached.Issue onEnterprise(final String id, final int number) {
        return onEnterprise(id, number, "acme/app");
    }

    /** As {@link #onEnterprise(String, int)}, its repository named as a caller wrote it. */
    private static Cached.Issue onEnterprise(
            final String id, final int number, final String repository) {
        final Cached.Issue on = issue(id, number, "open");
        return new Cached.Issue(
                on.id(),
                repository,
                on.number(),
                on.databaseId(),
                "https://ghe.example.org/acme/app/issues/" + number,
                on.title(),
                on.body(),
                on.state(),
                on.stateReason(),
                on.type(),
                on.labels(),
                on.assignees(),
                on.author(),
                on.authorStanding(),
                on.updatedAt(),
                on.createdAt(),
                on.closedAt(),
                on.comments(),
                on.own(),
                on.parent(),
                on.blockedBy(),
                on.children(),
                on.subIssues(),
                on.blockers(),
                on.outside(),
                on.at());
    }

    @Test
    void aBoardOnAnEnterpriseServerNamesItsIssuesScopesOnThatServer() {
        // Harm: scopes named on github.com put every item of an Enterprise Server's board outside
        // its project, so the planner shows none of them.
        final Cache cache = new Cache(Cached.State.empty(), new Clock());
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", 2, "2026-12-09T10:00:00Z")),
                List.of(onEnterprise("A", 1), onEnterprise("B", 2)),
                List.of(item("A", "Todo")));

        assertThat(cache.board().issues())
                .as("each issue's scope, on the board's own server")
                .extracting(each -> each.scope().value())
                .containsOnly("https://ghe.example.org/acme/app");
        assertThat(cache.schema(true).scopes())
                .as("the board's scopes")
                .extracting(ScopeRef::value)
                .containsExactly("https://ghe.example.org/acme/app");
    }

    @Test
    void anIssueKeptUnderAnotherCaseOfItsRepositoryIsAnsweredOnGitHubsOwnName() {
        // Harm: an issue created through a scope typed in another case than GitHub's name would
        // fail every later read of the whole board.
        final Cache cache = new Cache(Cached.State.empty(), new Clock());
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", 2, "2026-12-09T10:00:00Z")),
                List.of(onEnterprise("A", 1), onEnterprise("B", 2, "Acme/App")),
                List.of(item("A", "Todo"), item("B", "Todo")));

        assertThat(cache.board().issues())
                .as("each issue's scope, as GitHub names its repository")
                .extracting(each -> each.scope().value())
                .containsOnly("https://ghe.example.org/acme/app");
    }

    @Test
    void anIssueThatEntersAfterAnAnswerIsFoundByItsReference() {
        final Cache cache = filled(new Clock());
        cache.board();

        cache.put(issue("C", 3, "open"), null);

        assertThat(cache.idOf("acme/app#3", null))
                .as("the index of references is built anew once the issues changed")
                .isEqualTo("C");
        assertThat(cache.knownFor("ACME/app#3"))
                .as("found by its reference in any case")
                .isNotNull();
        assertThat(cache.childrenOf("B")).as("no child named yet").isEmpty();

        cache.put(withParent(Objects.requireNonNull(cache.issue("C")), "B"), null);

        assertThat(cache.childrenOf("B"))
                .as("a child given its parent after an answer is found as its child")
                .containsExactly("C");
    }

    /** An issue at a time, with a parent and blockers. */
    private static Cached.Issue linked(
            final Cached.Issue issue,
            final String updatedAt,
            final @Nullable String parent,
            final List<String> blockedBy) {
        return new Cached.Issue(
                issue.id(),
                issue.repository(),
                issue.number(),
                issue.databaseId(),
                issue.url(),
                issue.title(),
                issue.body(),
                issue.state(),
                issue.stateReason(),
                issue.type(),
                issue.labels(),
                issue.assignees(),
                issue.author(),
                issue.authorStanding(),
                updatedAt,
                issue.createdAt(),
                issue.closedAt(),
                issue.comments(),
                issue.own(),
                parent,
                blockedBy,
                issue.children(),
                issue.subIssues(),
                issue.blockers(),
                issue.outside(),
                issue.at());
    }

    /** A cache holding the issues given, A and those named being items. */
    private static Cache holding(
            final Clock clock, final List<Cached.Issue> issues, final List<String> items) {
        final Cache cache = new Cache(Cached.State.empty(), clock);
        cache.hardRefresh(
                "P1",
                "2026-12-09T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", 2, "2026-12-09T10:00:00Z")),
                issues,
                items.stream().map(id -> item(id, "Todo")).toList());
        return cache;
    }

    private static Issue told(final Changes changes, final String ref) {
        return changes.changed().stream()
                .filter(each -> each.ref().value().equals(ref))
                .findFirst()
                .orElseThrow(() -> new AssertionError(ref + " not told in " + changes.changed()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aClosedSubIssueWhoseItemComesBackIsToldWithItsParent(final boolean archived) {
        // Harm: a story shows without a sub-issue that is on the board again, and a save of its
        // sub-issues then drops it.
        final Clock clock = new Clock();
        final Cached.Issue child =
                linked(issue("C", 3, "closed"), "2026-12-09T10:00:00Z", "A", List.of());
        final Cache cache =
                holding(clock, List.of(issue("A", 1, "open"), child), List.of("A", "C"));
        final Cached.Item live = item("C", "Todo");
        if (archived) {
            cache.putItem(new Cached.Item(live.id(), "C", true, live.updatedAt(), live.values()));
        } else {
            cache.dropItem("C");
        }
        final BoardContent without = cache.board();
        clock.millis.addAndGet(10);

        cache.putItem(
                new Cached.Item(live.id(), "C", false, "2026-12-09T12:00:00Z", live.values()));

        assertThat(without.issues().getFirst().children())
                .as("the parent's sub-issues while the closed one is no item")
                .isEmpty();
        assertThat(told(cache.changedSince(without.token()), "acme/app#1").children())
                .as("the parent's sub-issues once the item is back")
                .containsExactly(new IssueRef("acme/app#3"));
    }

    @Test
    void anIssueBlockedByOneThatClosesWhileItIsNoItemIsToldWithoutIt() {
        // Harm: an issue goes on showing as blocked by an issue that is done.
        final Clock clock = new Clock();
        final Cache cache =
                holding(
                        clock,
                        List.of(
                                linked(
                                        issue("A", 1, "open"),
                                        "2026-12-09T10:00:00Z",
                                        null,
                                        List.of("B")),
                                issue("B", 2, "open")),
                        List.of("A"));
        final BoardContent before = cache.board();
        clock.millis.addAndGet(10);

        cache.put(linked(issue("B", 2, "closed"), "2026-12-09T12:00:00Z", null, List.of()), null);

        assertThat(before.issues().getFirst().blockedBy())
                .as("the blockers while the other is open")
                .containsExactly(new IssueRef("acme/app#2"));
        assertThat(told(cache.changedSince(before.token()), "acme/app#1").blockedBy())
                .as("the blockers once the other is closed and no item")
                .isEmpty();
    }
}
