package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.forge.github.fake.Board;
import org.fuin.porelo.forge.github.fake.BoardGenerator;
import org.fuin.porelo.forge.github.fake.BoardShape;
import org.fuin.porelo.forge.github.fake.CostModel;
import org.fuin.porelo.forge.github.fake.Edits;
import org.fuin.porelo.forge.github.fake.FakeGitHub;
import org.fuin.porelo.forge.github.fake.Fault;
import org.fuin.porelo.forge.github.fake.Served;
import org.fuin.porelo.forge.github.model.IssuesCreateRequest;
import org.fuin.porelo.forge.github.model.PublicUser;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.command.Position;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * What becomes of a write whose answer GitHub never gave, for each kind of command the adapter
 * looks up, on Gorge's fake GitHub; and that an answer is never older than its write.
 */
class UnclearWriteTest {

    private static final String ORG = "fake-org";

    private static final String WEB = "https://github.com/";

    private static final BoardRef BOARD = new BoardRef(WEB + "orgs/fake-org/projects/1");

    private static final int ITEMS = 60;

    private static final Duration SETTLED = Duration.ofSeconds(61);

    private static final Duration LIMIT = Duration.ofMinutes(5);

    /** When the answer of a write is lost. */
    private enum Lost {
        /** Before GitHub took the write. */
        BEFORE,
        /** After GitHub saved it. */
        AFTER
    }

    @TempDir Path files;

    private Board board;

    private FakeGitHub github;

    private GitHubIssueTracker tracker;

    /** How the next REST writes that make something lose their answers, the first one first. */
    private final java.util.Deque<Lost> losing = new java.util.ArrayDeque<>();

    /** How many lists of issues or comments still show nothing new, as GitHub's may lag. */
    private final AtomicInteger lagging = new AtomicInteger();

    /** What happens on GitHub while a create whose answer is lost is on its way. */
    private Runnable meanwhile = () -> {};

    /** The REST writes sent that make something. */
    private final AtomicInteger sent = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        board =
                BoardGenerator.generate(
                        "fake-org",
                        1,
                        BoardShape.real().scaled(2, ITEMS),
                        7,
                        Clock.offset(Clock.systemUTC(), SETTLED.negated()));
        Edits.advance(board, SETTLED);
        github = FakeGitHub.start(board, CostModel.measured().waiting(0.0));
        tracker = opened("cache");
    }

    @AfterEach
    void stop() {
        github.close();
    }

    @ParameterizedTest
    @EnumSource
    void aParentWhoseAnswerIsLostIsSetOnce(final Lost lost) {
        // Harm: a link that stands told unknown, or sent again and refused as already there.
        final List<Issue> two = plain(2);
        final IssueRef child = two.get(0).ref();
        loseMutation(lost);

        assertDone(execute(new Command.SetParent(new CommandId("p"), child, two.get(1).ref())));

        assertThat(fresh(child).parent()).as("the parent on GitHub").isEqualTo(two.get(1).ref());
    }

    @ParameterizedTest
    @EnumSource
    void childrenWhoseAnswerIsLostAreSetOnce(final Lost lost) {
        // Harm: as with a parent, and of two children the second lost with the first.
        final List<Issue> three = plain(3);
        final IssueRef story = three.get(0).ref();
        final List<IssueRef> children = List.of(three.get(1).ref(), three.get(2).ref());
        loseMutation(lost);

        assertDone(
                execute(
                        new Command.SetChildren(
                                new CommandId("c"),
                                story,
                                new Members.Exactly<IssueId>(List.copyOf(children)))));

        assertThat(fresh(story).children())
                .as("the children on GitHub, in order")
                .isEqualTo(children);
    }

    @ParameterizedTest
    @EnumSource
    void aBlockerWhoseAnswerIsLostIsSetOnce(final Lost lost) {
        // Harm: as with a parent.
        final List<Issue> two = plain(2);
        final IssueRef blocked = two.get(0).ref();
        loseMutation(lost);

        assertDone(
                execute(
                        new Command.SetBlockers(
                                new CommandId("b"), blocked, Members.add(two.get(1).ref()))));

        assertThat(fresh(blocked).blockedBy())
                .as("the blockers on GitHub")
                .contains(two.get(1).ref());
    }

    @ParameterizedTest
    @EnumSource
    void aPlaceOnTheBoardWhoseAnswerIsLostIsTaken(final Lost lost) {
        // Harm: an issue put on the board told unknown, so a person has to look.
        final String repository = repositoryOf(plain(1).getFirst().ref());
        final IssueRef off = seen(Edits.newIssue(board, repository, "Off board", false));
        settle();
        tracker.read(new View.Reload());
        loseMutation(lost);

        assertDone(execute(new Command.PutOnBoard(new CommandId("o"), off)));

        assertThat(fresh(off).onBoard()).as("on the board on GitHub").isTrue();
    }

    @ParameterizedTest
    @EnumSource
    void aRankWhoseAnswerIsLostIsSetAgain(final Lost lost) {
        // Harm: a place among the others, which no read of the issue tells, left unknown.
        final List<Issue> two = plain(2);
        loseMutation(lost);

        assertDone(
                execute(
                        new Command.Rank(
                                new CommandId("r"),
                                two.get(0).ref(),
                                new Position.After(two.get(1).ref()))));

        assertThat(kind("GraphQL mutation")).as("the rank sent once more").isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource
    void aCommentWhoseAnswerIsLostIsMadeOnceAndAnsweredByItsReference(final Lost lost) {
        // Harm: a comment told unknown and written a second time by a person or the planner.
        final IssueRef issue = plain(1).getFirst().ref();
        losing.add(lost);

        final BatchResult.Written written =
                execute(new Command.AddComment(new CommandId("a"), issue, "One\r\ncomment"));

        assertDone(written);
        assertThat(commentsOf(issue, "One\ncomment")).as("comments on GitHub").isEqualTo(1);
        assertThat(written.comments()).as("the comment's reference").hasSize(1);
    }

    @ParameterizedTest
    @EnumSource
    void aCommentSentWithAMoveWhoseAnswerIsLostIsMadeOnceAndTheMoveStands(final Lost lost) {
        // Harm: one mutation lost leaves a comment missing or twice, or the move undone.
        final Issue issue = plain(1).getFirst();
        final String column = otherColumn(issue);
        loseMutation(lost);

        assertDone(
                execute(
                        new Command.AddComment(new CommandId("a"), issue.ref(), "With a move"),
                        new Command.MoveTo(new CommandId("m"), issue.ref(), column)));

        assertThat(commentsOf(issue.ref(), "With a move")).as("comments").isEqualTo(1);
        assertThat(fresh(issue.ref()).column()).as("the column on GitHub").isEqualTo(column);
    }

    @ParameterizedTest
    @EnumSource
    void anIssueWhoseAnswerIsLostIsMadeOnceAndTheRestOfItsBatchGoesOn(final Lost lost) {
        // Harm: an issue made twice, or one that stands told unknown and its column never set.
        final Issue like = plain(1).getFirst();
        losing.add(lost);

        final BatchResult.Written written = create(like, "Made once");

        assertDone(written);
        assertThat(titled("Made once")).as("issues on GitHub").isEqualTo(1);
        final IssueRef made = Objects.requireNonNull(written.created().get(new LocalId("new")));
        assertThat(fresh(made).column()).as("its column on GitHub").isEqualTo(like.column());
    }

    @Test
    void anIssueGitHubsListShowsOnlyLaterIsNotMadeAgain() {
        // Harm: a list that lags behind the create makes the adapter send it a second time.
        losing.add(Lost.AFTER);
        lagging.set(1);

        assertDone(create(plain(1).getFirst(), "Shown later"));

        assertThat(sent).as("creates sent").hasValue(1);
    }

    @Test
    void twoIssuesThatMatchALostCreateAreLeftToAPersonWithBothReferences() {
        // Harm: one of two picked by chance, or a third one made.
        final Issue like = plain(1).getFirst();
        // Made once the create is on its way: one the board showed before is never the lost one.
        final java.util.concurrent.atomic.AtomicReference<IssueRef> other =
                new java.util.concurrent.atomic.AtomicReference<>();
        meanwhile = () -> other.set(madeElsewhere(repositoryOf(like.ref()), "Made twice"));
        losing.add(Lost.AFTER);

        final BatchResult.Written written =
                execute(
                        new Command.CreateIssue(
                                new CommandId("c"),
                                new LocalId("new"),
                                like.scope(),
                                "Made twice",
                                "",
                                null));

        assertThat(written.commands())
                .singleElement()
                .isInstanceOfSatisfying(
                        CommandResult.Unknown.class,
                        unknown -> {
                            assertThat(unknown.lookedUp()).as("looked up to the end").isTrue();
                            assertThat(unknown.matches())
                                    .as("both references")
                                    .hasSize(2)
                                    .contains(other.get().value());
                            assertThat(unknown.why().message()).as("the reason").isNotBlank();
                        });
        assertThat(sent).as("creates sent").hasValue(1);
    }

    @Test
    void aMatchOfNobodyKnownIsLeftToAPerson() {
        // Harm: somebody else's comment of the same text taken as the lost one, which is missing.
        final IssueRef issue = plain(1).getFirst().ref();
        known = false;
        losing.add(Lost.AFTER);

        final BatchResult.Written written =
                execute(new Command.AddComment(new CommandId("a"), issue, "Whose"));

        assertThat(written.commands())
                .singleElement()
                .isInstanceOfSatisfying(
                        CommandResult.Unknown.class,
                        unknown -> {
                            assertThat(unknown.lookedUp()).as("looked up to the end").isTrue();
                            assertThat(unknown.matches()).as("the comment found").hasSize(1);
                        });
        assertThat(sent).as("comments sent").hasValue(1);
    }

    @Test
    void whatAnEqualUnclearCreateMayHaveMadeIsNotTakenForTheNextOne() {
        // Harm: two equal issues asked, one made, and the second told done with the first's.
        final Issue like = plain(1).getFirst();
        losing.addAll(List.of(Lost.AFTER, Lost.BEFORE, Lost.BEFORE));
        // Both looks of the first create and its last one show nothing yet.
        lagging.set(3);
        final List<Batch> equal = new java.util.ArrayList<>();
        for (final String id : List.of("one", "two")) {
            equal.add(
                    new Batch(
                            new BatchId(id),
                            List.of(
                                    new Command.CreateIssue(
                                            new CommandId("c"),
                                            new LocalId("new"),
                                            like.scope(),
                                            "Equal pair",
                                            "",
                                            null))));
        }

        final List<BatchResult> written = tracker.execute(equal, LIMIT);

        assertThat(written)
                .as("neither told done, as nobody knows whose the one issue is")
                .allMatch(
                        each ->
                                ((BatchResult.Written) each).commands().getFirst()
                                        instanceof CommandResult.Unknown);
        assertThat(titled("Equal pair")).as("issues on GitHub").isEqualTo(1);
    }

    @Test
    void aCreateLostTwiceIsLookedUpToTheEndAndNeverSentAThirdTime() {
        // Harm: a create sent again and again while GitHub does not answer.
        losing.addAll(List.of(Lost.BEFORE, Lost.BEFORE));

        final BatchResult.Written written = create(plain(1).getFirst(), "Never made");

        assertThat(written.commands().getFirst())
                .isInstanceOfSatisfying(
                        CommandResult.Unknown.class,
                        unknown -> assertThat(unknown.lookedUp()).as("to the end").isTrue());
        assertThat(written.commands().get(1))
                .as("what depends on it")
                .isInstanceOf(CommandResult.NotSent.class);
        assertThat(sent).as("creates sent").hasValue(2);
    }

    @Test
    void aLostCreateWithNoTimeLeftToLookSaysItWasNotLookedUp() {
        // Harm: a caller told that the lookup ended never looks itself, and the issue is lost.
        losing.add(Lost.BEFORE);
        final Issue like = plain(1).getFirst();

        final BatchResult.Written written =
                (BatchResult.Written)
                        tracker.execute(
                                new Batch(
                                        new BatchId("b"),
                                        List.of(
                                                new Command.CreateIssue(
                                                        new CommandId("c"),
                                                        new LocalId("new"),
                                                        like.scope(),
                                                        "No time",
                                                        "",
                                                        null))),
                                Duration.ofSeconds(15));

        assertThat(written.commands())
                .singleElement()
                .isInstanceOfSatisfying(
                        CommandResult.Unknown.class,
                        unknown -> assertThat(unknown.lookedUp()).as("looked up").isFalse());
        assertThat(sent).as("creates sent").hasValue(1);
    }

    @Test
    void theLineOfALookupThatFailedLeavesTheMachineWithoutTheCallersIds() {
        // Harm: an id a caller chose, or GitHub's words of an issue, is exported with the log.
        final Issue like = plain(1).getFirst();
        losing.add(Lost.AFTER);
        meanwhile = () -> github.faults().next(50, "", Fault.RATE_LIMIT);

        tracker.execute(
                new Batch(
                        new BatchId("planted-batch"),
                        List.of(
                                new Command.CreateIssue(
                                        new CommandId("planted-command"),
                                        new LocalId("new"),
                                        like.scope(),
                                        "planted-title",
                                        "",
                                        null))),
                Duration.ofMinutes(5));

        assertThat(telemetry.lines())
                .as("the exported lines")
                .extracting(TelemetryInMemory.ExportedLine::text)
                .anyMatch(each -> each.startsWith("github write: a command not looked up: "))
                .noneMatch(each -> each.contains("planted"));
    }

    @Test
    void ofTwoEqualCommentsOneLostEachIsMadeOnce() {
        // Harm: the comment that arrived taken for the lost one, which is then missing.
        final IssueRef issue = plain(1).getFirst().ref();
        losing.add(Lost.BEFORE);

        final List<BatchResult> written =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("one"),
                                        List.of(
                                                new Command.AddComment(
                                                        new CommandId("a"), issue, "Same"))),
                                new Batch(
                                        new BatchId("two"),
                                        List.of(
                                                new Command.AddComment(
                                                        new CommandId("a"), issue, "Same")))),
                        LIMIT);

        written.forEach(each -> assertDone((BatchResult.Written) each));
        assertThat(commentsOf(issue, "Same")).as("comments on GitHub").isEqualTo(2);
    }

    @Test
    void anIssueAnotherBoardMadeIsNeverTakenForTheLostOne() {
        // Harm: two boards make equal issues, one answer is lost, and both are told the same one.
        final Issue like = plain(1).getFirst();
        final GitHubIssueTracker other = opened("other");
        other.read(new View.WholeBoard());
        final Command.CreateIssue create =
                new Command.CreateIssue(
                        new CommandId("c"), new LocalId("new"), like.scope(), "Equal", "", null);
        final Batch batch = new Batch(new BatchId("b"), List.of(create));
        final BatchResult first = other.execute(batch, LIMIT);
        losing.add(Lost.BEFORE);

        final BatchResult second = tracker.execute(batch, LIMIT);

        assertThat(((BatchResult.Written) second).created().values())
                .as("the issue each was told")
                .isNotEmpty()
                .doesNotContainAnyElementsOf(((BatchResult.Written) first).created().values());
        assertThat(titled("Equal")).as("issues on GitHub").isEqualTo(2);
    }

    @Test
    void anAnswerWithACommentInItsBatchShowsTheColumnAndStateJustWritten() {
        // Harm: the planner shows the column from before its own write and writes it again.
        final Issue issue = plain(1).getFirst();
        final String column = otherColumn(issue);

        final BatchResult.Written written =
                execute(
                        new Command.MoveTo(new CommandId("m"), issue.ref(), column),
                        new Command.Close(new CommandId("x"), issue.ref(), CloseReason.COMPLETED),
                        new Command.AddComment(new CommandId("a"), issue.ref(), "Done"));

        assertDone(written);
        final Issue answered =
                written.issues().stream()
                        .filter(each -> each.ref().equals(issue.ref()))
                        .findFirst()
                        .orElseThrow();
        assertThat(answered.column()).as("the column answered").isEqualTo(column);
        assertThat(answered.open()).as("open in the answer").isFalse();
        assertThat(kind("GraphQL mutation")).as("one mutation").isEqualTo(1);
    }

    // ---------------------------------------------------------------- the scene

    private void loseMutation(final Lost lost) {
        github.clearServed();
        github.faults()
                .next(1, "GraphQL mutation", lost == Lost.BEFORE ? Fault.CUT : Fault.BAD_GATEWAY);
    }

    private BatchResult.Written create(final Issue like, final String title) {
        final LocalId made = new LocalId("new");
        return execute(
                new Command.CreateIssue(
                        new CommandId("c"), made, like.scope(), title, "A body\r\nof two", null),
                new Command.MoveTo(
                        new CommandId("m"), made, Objects.requireNonNull(like.column())));
    }

    private BatchResult.Written execute(final Command... commands) {
        return (BatchResult.Written)
                tracker.execute(new Batch(new BatchId("b"), List.of(commands)), LIMIT);
    }

    private static void assertDone(final BatchResult.Written written) {
        assertThat(written.commands())
                .as("every command done")
                .allMatch(each -> each instanceof CommandResult.Done);
    }

    /** New issues in a column of the board, in one repository and without a link. */
    private List<Issue> plain(final int count) {
        final String repository =
                repositoryOf(
                        // Read beside, since the tracker's own first read is what it answers from.
                        opened("beside").read(new View.WholeBoard()).issues().getFirst().ref());
        final java.util.Set<String> made = new java.util.HashSet<>();
        for (int one = 0; one < count; one++) {
            made.add(seen(Edits.newIssue(board, repository, "Plain " + one, true)).value());
            Edits.move(board, ITEMS + one, "Ready");
        }
        settle();
        final List<Issue> found =
                tracker.read(new View.WholeBoard()).issues().stream()
                        .filter(each -> made.contains(each.ref().value()))
                        .toList();
        assertThat(found).as("the test's own issues").hasSize(count);
        github.clearServed();
        return found;
    }

    private String otherColumn(final Issue issue) {
        return tracker.read(new View.WholeBoard()).issues().stream()
                .map(Issue::column)
                .filter(each -> each != null && !each.equals(issue.column()))
                .findFirst()
                .orElseThrow();
    }

    /** The issue GitHub names in full, as the tracker names it on this board. */
    private static IssueRef seen(final String full) {
        assertThat(full).as("GitHub's full name").startsWith(ORG + "/");
        return new IssueRef(full.substring(ORG.length() + 1));
    }

    private static String repositoryOf(final IssueRef ref) {
        return ORG + "/" + ref.value().substring(0, ref.value().indexOf('#'));
    }

    private void settle() {
        Edits.advance(board, SETTLED);
    }

    /** An issue as GitHub holds it, read by a tracker that has no copy yet. */
    private Issue fresh(final IssueRef ref) {
        github.faults().clear();
        settle();
        return opened("fresh" + System.nanoTime()).read(new View.WholeBoard()).issues().stream()
                .filter(each -> each.ref().equals(ref))
                .findFirst()
                .orElseThrow();
    }

    private long titled(final String title) {
        return opened("titled" + System.nanoTime()).read(new View.WholeBoard()).issues().stream()
                .filter(each -> each.title().equals(title))
                .count();
    }

    private long commentsOf(final IssueRef issue, final String text) {
        return tracker.read(new View.Comments(issue)).stream()
                .filter(each -> each.text().replace("\r\n", "\n").equals(text))
                .count();
    }

    private long kind(final String prefix) {
        return github.served().stream()
                .map(Served::kind)
                .filter(each -> each.startsWith(prefix))
                .count();
    }

    private GitHubIssueTracker opened(final String cache) {
        return new GitHubIssueTracker(
                calls(),
                pace(),
                new Access(URI.create(WEB), "fake-token-of-the-unclear-test"),
                BOARD,
                Caches.inFolder(files.resolve(cache), line -> {}, new BoardClock()));
    }

    /** Whether GitHub tells whose token it is, as it does not for an app's. */
    private boolean known = true;

    private Pace shared;

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service("test", "1", Map.of(), System.err);

    /** One pace for every tracker, as the adapter's one process has. */
    private Pace pace() {
        if (shared == null) {
            shared =
                    new Pace(
                            new BoardClock(),
                            LimitFactors.DEFAULT,
                            wait -> Edits.advance(board, wait),
                            telemetry);
        }
        return shared;
    }

    private IssueCall.Maker calls() {
        final HttpClient http =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        final GitHub rest =
                losing(
                        new GitHubClient(
                                        github.base(),
                                        URI.create(WEB),
                                        new Http(http, HttpObserver.NONE),
                                        Strictness.LENIENT)
                                .withListener(CallMeter::heard));
        final GitHubGraphQl projects =
                new GitHubGraphQl(
                                github.base(),
                                new Http(http, HttpObserver.NONE),
                                Strictness.LENIENT)
                        .withListener(CallMeter::heard);
        return new IssueCall.Maker(web -> rest, web -> projects, LIMIT, new BoardClock());
    }

    /** The REST client whose creates lose their answers and whose lists lag as a test says. */
    private GitHub losing(final GitHub target) {
        return (GitHub)
                Proxy.newProxyInstance(
                        GitHub.class.getClassLoader(),
                        new Class<?>[] {GitHub.class},
                        (proxy, method, arguments) -> {
                            if (method.getName().equals("user")) {
                                if (!known) {
                                    throw GitHubException.of(
                                            FailureKind.REFUSED,
                                            "Resource not accessible by integration",
                                            null);
                                }
                                return writer();
                            }
                            final boolean makes =
                                    method.getName().equals("createIssue")
                                            || method.getName().equals("createIssueComment");
                            final Lost lost = makes ? losing.poll() : null;
                            if (makes) {
                                sent.incrementAndGet();
                            }
                            if (lost == Lost.BEFORE) {
                                throw unanswered();
                            }
                            final Object answer;
                            try {
                                answer = method.invoke(target, arguments);
                            } catch (final InvocationTargetException e) {
                                throw e.getCause();
                            }
                            if (lost == Lost.AFTER) {
                                meanwhile.run();
                                throw unanswered();
                            }
                            if (method.getName().equals("issues")
                                    && lagging.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                                return new Page<>(List.of(), false);
                            }
                            return answer instanceof GitHub bound ? losing(bound) : answer;
                        });
    }

    /** An issue the same account makes without this adapter. */
    private IssueRef madeElsewhere(final String repository, final String title) {
        final String[] named = repository.split("/");
        final Integer number =
                new GitHubClient(
                                github.base(),
                                URI.create(WEB),
                                new Http(HttpClient.newHttpClient(), HttpObserver.NONE),
                                Strictness.LENIENT)
                        .createIssue(
                                "fake-token-elsewhere",
                                named[0],
                                named[1],
                                new IssuesCreateRequest(
                                        title, "", null, null, null, null, null, null))
                        .number();
        return seen(repository + "#" + number);
    }

    /** The account the fake makes every issue and comment as; the fake has no route for it. */
    private static PublicUser writer() throws ReflectiveOperationException {
        final java.lang.reflect.RecordComponent[] parts = PublicUser.class.getRecordComponents();
        final Object[] values = new Object[parts.length];
        final Class<?>[] types = new Class<?>[parts.length];
        for (int at = 0; at < parts.length; at++) {
            types[at] = parts[at].getType();
            final Class<?> type = types[at];
            values[at] =
                    type == String.class
                            ? "fake-writer"
                            : type == Long.class
                                    ? (Object) 1L
                                    : type == Integer.class
                                            ? (Object) 1
                                            : type == Boolean.class
                                                    ? (Object) false
                                                    : type == URI.class
                                                            ? URI.create(WEB)
                                                            : type == java.time.OffsetDateTime.class
                                                                    ? java.time.OffsetDateTime.MIN
                                                                    : null;
        }
        return PublicUser.class.getDeclaredConstructor(types).newInstance(values);
    }

    private static GitHubException unanswered() {
        return GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "The line broke", null);
    }

    /** The board's own time, on which the pace's waits pass. */
    private final class BoardClock extends Clock {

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
}
