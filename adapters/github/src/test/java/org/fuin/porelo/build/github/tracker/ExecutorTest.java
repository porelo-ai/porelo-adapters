package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.issues.BoardBefore;
import org.fuin.porelo.build.github.issues.BoardIssueReads;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.build.github.issues.WriteLaying;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequest;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.CommentRef;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.model.Version;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ExecutorTest {

    private static final String WEB = "https://github.com/";

    /** A token lent for one call; harmless text a leak would show. */
    private static final String TOKEN = "lent-token-exec-marker";

    private static final String REPOSITORY = "acme/app";

    private static final ScopeRef SCOPE = new ScopeRef(WEB + REPOSITORY);

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");

    private static final Instant UPDATED = Instant.parse("2026-12-09T10:00:00Z");

    private static final FieldName STATUS = new FieldName("Status");

    private static final FieldName ESTIMATE = new FieldName("Estimate");

    private static final IssueRef SEVEN = new IssueRef(REPOSITORY + "#7");

    private static final ProjectFieldsRead FIELDS =
            new ProjectFieldsRead(
                    "PVT_1",
                    UPDATED,
                    Map.of(
                            "Status",
                            new ProjectFieldsRead.Field(
                                    "F_status", 2, "SINGLE_SELECT", orderedOptions()),
                            "Estimate",
                            new ProjectFieldsRead.Field("F_estimate", 3, "NUMBER", Map.of()),
                            "Note",
                            new ProjectFieldsRead.Field("F_note", 4, "TEXT", Map.of())));

    private static final IssueModel.Board BOARD =
            new IssueModel.Board(
                    STATUS,
                    Map.of(ESTIMATE, Field.Kind.NUMBER, new FieldName("Note"), Field.Kind.TEXT),
                    List.of("Todo", "Done"));

    private static final GitHubGraphQl.PageInfo END = new GitHubGraphQl.PageInfo(false, null);

    private static Map<String, String> orderedOptions() {
        final Map<String, String> options = new LinkedHashMap<>();
        options.put("Todo", "O_todo");
        options.put("Done", "O_done");
        return options;
    }

    /** A clock the pace's waits move on, so a test neither sleeps nor depends on the hour. */
    private static final class MovingClock extends Clock {

        private Instant now = NOW;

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

        void pass(final Duration wait) {
            now = now.plus(wait);
        }
    }

    /** An issue as GitHub holds it, its parts set by a test and shown to the fake's reads. */
    private final class Held {

        final int number;

        String title = "Read the board";

        String body = "Body";

        String state = "OPEN";

        @Nullable String reason;

        @Nullable String type = "Task";

        List<String> labels = List.of();

        List<String> assignees = List.of();

        GitHubGraphQl.@Nullable IssueParent parent;

        List<GitHubGraphQl.IssueRef> blockedBy = List.of();

        List<GitHubGraphQl.IssueRef> children = List.of();

        boolean onBoard = true;

        @Nullable String status = "Todo";

        @Nullable Double estimate;

        Instant updatedAt = UPDATED;

        Held(final int number) {
            this.number = number;
            show();
        }

        String id() {
            return "I_" + number;
        }

        IssueRef ref() {
            return new IssueRef(REPOSITORY + "#" + number);
        }

        GitHubGraphQl.IssueRef link() {
            return new GitHubGraphQl.IssueRef(id(), number, number, REPOSITORY);
        }

        /** Shows the issue as it stands now to every later read. */
        Held show() {
            final GitHubGraphQl.BoardIssue issue =
                    new GitHubGraphQl.BoardIssue(
                            id(),
                            number,
                            number,
                            title,
                            body,
                            state,
                            reason,
                            updatedAt,
                            REPOSITORY,
                            labels,
                            parent,
                            new GitHubGraphQl.IssueRefs(children, END, children.size()),
                            new GitHubGraphQl.IssueRefs(blockedBy, END, blockedBy.size()),
                            END,
                            type,
                            null,
                            List.of(),
                            labels.size(),
                            assignees,
                            null,
                            "NONE");
            final List<GitHubGraphQl.ItemValue> values = new ArrayList<>();
            if (status != null) {
                values.add(
                        new GitHubGraphQl.ItemValue(
                                "F_status", "O_" + status, status, null, null, UPDATED));
            }
            if (estimate != null) {
                values.add(
                        new GitHubGraphQl.ItemValue(
                                "F_estimate", null, null, null, estimate, UPDATED));
            }
            projects.byNumber.put(
                    REPOSITORY + "#" + number,
                    new GitHubGraphQl.IssueOnBoard(
                            issue,
                            onBoard ? "ITEM_" + number : null,
                            onBoard ? values : List.of(),
                            END,
                            onBoard ? values.size() : 0,
                            false));
            return this;
        }
    }

    /** The board's time GitHub answers a write that reads its items back with. */
    private static final Instant WRITTEN = UPDATED.plusSeconds(30);

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final FakeGitHubProjects projects = new FakeGitHubProjects(rest.guard);

    private final MovingClock clock = new MovingClock();

    private final Pace pace = new Pace(clock, LimitFactors.DEFAULT, clock::pass);

    private final IssueCall call =
            new IssueCall(WEB, TOKEN, rest, readingBack(), NOW.plus(Duration.ofMinutes(10)));

    /**
     * The fake's projects, a write that reads its items back answered as {@code changeIssues}
     * scripts it, each saved change with its issue's item as the fake shows it after the write.
     */
    private GitHubProjects readingBack() {
        return (GitHubProjects)
                Proxy.newProxyInstance(
                        GitHubProjects.class.getClassLoader(),
                        new Class<?>[] {GitHubProjects.class},
                        (proxy, method, args) -> {
                            // The fake's calls one at a time: a look goes beside a read.
                            synchronized (projects) {
                                try {
                                    if (!method.getName().equals("changeIssuesReadBack")) {
                                        return method.invoke(projects, args);
                                    }
                                    @SuppressWarnings("unchecked")
                                    final List<GitHubGraphQl.ItemChange> changes =
                                            (List<GitHubGraphQl.ItemChange>) args[2];
                                    final Batch<String> saved =
                                            projects.changeIssues(
                                                    (String) args[0], (String) args[1], changes);
                                    final List<Batch.Outcome<GitHubGraphQl.ProjectItem>> items =
                                            new ArrayList<>();
                                    for (int at = 0; at < changes.size(); at++) {
                                        final Batch.Outcome<String> one = saved.outcomes().get(at);
                                        if (!one.saved()) {
                                            items.add(
                                                    new Batch.Outcome<>(
                                                            null,
                                                            java.util.Objects.requireNonNull(
                                                                    one.error()),
                                                            one.kind()));
                                            continue;
                                        }
                                        final GitHubGraphQl.@Nullable ProjectItem item =
                                                itemOf(changes.get(at));
                                        final @Nullable String named = one.value();
                                        if (item != null) {
                                            items.add(Batch.Outcome.of(item));
                                        } else if (named != null) {
                                            // An item the fake does not show yet: named alone.
                                            items.add(
                                                    Batch.Outcome.of(
                                                            new GitHubGraphQl.ProjectItem(
                                                                    named,
                                                                    false,
                                                                    java.time.Instant.parse(
                                                                            "2026-12-09T10:00:00Z"),
                                                                    null,
                                                                    List.of(),
                                                                    END,
                                                                    0)));
                                        } else {
                                            items.add(Batch.Outcome.savedWithout());
                                        }
                                    }
                                    return new GitHubGraphQl.Written(
                                            new Batch<>(
                                                    items,
                                                    saved.rateLimit(),
                                                    saved.rateLimitDelay()),
                                            WRITTEN);
                                } catch (final InvocationTargetException e) {
                                    throw e.getCause();
                                }
                            }
                        });
    }

    /** The item a change reads back, as the fake shows its issue now; none for a comment. */
    private GitHubGraphQl.@Nullable ProjectItem itemOf(final GitHubGraphQl.ItemChange change) {
        final @Nullable String node =
                switch (change) {
                    case GitHubGraphQl.ItemChange.Value value -> value.value().itemId();
                    case GitHubGraphQl.ItemChange.Text text -> text.issueId();
                    case GitHubGraphQl.ItemChange.AddBlocker add -> add.issueId();
                    case GitHubGraphQl.ItemChange.RemoveBlocker remove -> remove.issueId();
                    case GitHubGraphQl.ItemChange.AddSub add -> add.subId();
                    case GitHubGraphQl.ItemChange.RemoveSub remove -> remove.subId();
                    case GitHubGraphQl.ItemChange.Assignees assignees -> assignees.issueId();
                    case GitHubGraphQl.ItemChange.Labels labels -> labels.issueId();
                    case GitHubGraphQl.ItemChange.IssueType type -> type.issueId();
                    case GitHubGraphQl.ItemChange.SubOrder order -> order.parentId();
                    case GitHubGraphQl.ItemChange.Close close -> close.issueId();
                    case GitHubGraphQl.ItemChange.Reopen reopen -> reopen.issueId();
                    case GitHubGraphQl.ItemChange.AddToBoard add -> add.contentId();
                    case GitHubGraphQl.ItemChange.Position position -> null;
                    case GitHubGraphQl.ItemChange.Comment comment -> null;
                };
        if (node == null) {
            return null;
        }
        for (final GitHubGraphQl.IssueOnBoard on : projects.byNumber.values()) {
            final @Nullable String item = on.itemId();
            if (item != null && (node.equals(item) || node.equals(on.issue().id()))) {
                return new GitHubGraphQl.ProjectItem(
                        item,
                        false,
                        java.time.Instant.parse("2026-12-09T10:00:00Z"),
                        on.issue(),
                        on.values(),
                        on.valuesPage(),
                        on.valueCount());
            }
        }
        return null;
    }

    private int ids;

    private CommandId id() {
        return new CommandId("c" + ++ids);
    }

    private static org.fuin.porelo.issues.api.command.Batch batch(
            final String name, final Command... commands) {
        return new org.fuin.porelo.issues.api.command.Batch(new BatchId(name), List.of(commands));
    }

    private List<BatchResult> execute(final org.fuin.porelo.issues.api.command.Batch... batches) {
        return Executor.execute(call, pace, FIELDS, BOARD, List.of(batches));
    }

    /** Every request asked of GitHub, REST and GraphQL together. */
    private int requests() {
        return rest.calls.size() + projects.calls.size();
    }

    private void forget() {
        rest.calls.clear();
        projects.calls.clear();
        projects.reads.clear();
    }

    /** The version a caller read of an issue, the requests of that read forgotten. */
    private Version seen(final IssueRef ref) {
        final BoardIssueReads.Placed placed =
                java.util.Objects.requireNonNull(
                        new BoardIssueReads(pace)
                                .readBack(call, FIELDS, List.of(ref.value()))
                                .getFirst());
        forget();
        return IssueModel.of(placed.issue(), placed.itemId() != null, BOARD).version();
    }

    private static Batch<String> answer(final List<Batch.Outcome<String>> outcomes) {
        return new Batch<>(outcomes, null, Duration.ofSeconds(30));
    }

    /** Saves every change of the next {@code changeIssues}, each with the value given by it. */
    private void saving(final Function<GitHubGraphQl.ItemChange, String> value) {
        projects.changeAnswers.add(
                changes ->
                        answer(
                                changes.stream()
                                        .map(c -> Batch.Outcome.of(value.apply(c)))
                                        .toList()));
    }

    private void saving() {
        saving(change -> "saved");
    }

    private static BatchResult.Written written(final BatchResult result) {
        assertThat(result).as("the batch passed its check").isInstanceOf(BatchResult.Written.class);
        return (BatchResult.Written) result;
    }

    private List<GitHubGraphQl.ItemChange> changesSent(final int call) {
        @SuppressWarnings("unchecked")
        final List<GitHubGraphQl.ItemChange> sent =
                (List<GitHubGraphQl.ItemChange>)
                        projects.calls("changeIssues").get(call).arguments().get(1);
        return sent;
    }

    // ------------------------------------------------------------------ request budgets

    @Test
    void aMoveOfOneIssueCostsTwoRequestsAndAnswersTheIssueAsItsWriteReadItBack() {
        // Harm: a move that costs more than its budget, or answers the board as it stood before.
        final Held seven = new Held(7);
        projects.changeAnswers.add(
                changes -> {
                    seven.status = "Done";
                    seven.show();
                    return answer(List.of(Batch.Outcome.of("ITEM_7")));
                });

        final BatchResult.Written result =
                written(execute(batch("move", new Command.MoveTo(id(), SEVEN, "Done"))).getFirst());

        assertThat(requests()).as("a read and one write that reads its item back").isEqualTo(2);
        assertThat(changesSent(0))
                .as("the column set as the option's id on the issue's item")
                .containsExactly(
                        new GitHubGraphQl.ItemChange.Value(
                                GitHubGraphQl.FieldValue.option("ITEM_7", "F_status", "O_done")));
        assertThat(result.commands())
                .as("the move is done")
                .containsExactly(new CommandResult.Done(new CommandId("c1")));
        assertThat(result.issues())
                .as("the issue as GitHub holds it after the write")
                .singleElement()
                .extracting(Issue::column)
                .isEqualTo("Done");
    }

    @Test
    void aMoveLaysTheIssueAsReadBackOnTheCopyAndNamesNoneUnsure() {
        // Harm: a write the copy is not told of answers the next look from a stale copy, or
        // makes the adapter forget the copy and read the board whole.
        final Held seven = new Held(7);
        projects.changeAnswers.add(
                changes -> {
                    seven.status = "Done";
                    seven.show();
                    return answer(List.of(Batch.Outcome.of("ITEM_7")));
                });
        final List<String> laid = new java.util.ArrayList<>();
        final List<String> shown = new java.util.ArrayList<>();
        final List<String> unsure = new java.util.ArrayList<>();
        final List<@Nullable Instant> times = new java.util.ArrayList<>();
        final List<@Nullable BoardBefore> befores = new java.util.ArrayList<>();
        projects.lookAnswers.add(
                () ->
                        new GitHubGraphQl.Look(
                                UPDATED,
                                1,
                                List.of(),
                                false,
                                Map.of(),
                                Map.of(),
                                FakeGitHubProjects.COST,
                                null));

        Executor.execute(
                call,
                pace,
                FIELDS,
                BOARD,
                List.of(batch("move", new Command.MoveTo(id(), SEVEN, "Done"))),
                new WriteLaying() {
                    @Override
                    public void laid(
                            final List<String> references,
                            final List<BoardIssueReads.@Nullable Placed> placed,
                            final @Nullable ProjectFieldsRead look,
                            final @Nullable BoardBefore before) {
                        times.add(look == null ? null : look.updatedAt());
                        befores.add(before);
                        laid.addAll(references);
                        placed.forEach(
                                one ->
                                        shown.add(
                                                one == null
                                                        ? "none"
                                                        : one.issue().fields().get("Status")));
                    }

                    @Override
                    public void unsure(final List<String> references) {
                        unsure.addAll(references);
                    }
                });

        assertThat(laid).as("the moved issue is laid on the copy").containsExactly(SEVEN.value());
        assertThat(shown).as("as GitHub holds it after the write").containsExactly("Done");
        assertThat(unsure).as("nothing left to read by name").isEmpty();
        assertThat(times)
                .as("the board's time GitHub gave the write, kept as the copy's own")
                .containsExactly(WRITTEN);
        assertThat(befores)
                .as("the board as the look beside the read before found it")
                .containsExactly(new BoardBefore(UPDATED, 1));
        assertThat(requests())
                .as("the read before with a look beside it, one write, no read back of its own")
                .isEqualTo(3);
    }

    @Test
    void aFieldATitleAndABodyEachCostTwoRequestsAndACloseThree() {
        // Harm: a single edit that costs more than a read and one write, or a close by REST more
        // than a read, the update and a read back.
        new Held(7);
        final List<Command> each =
                List.of(
                        new Command.SetField(
                                id(), SEVEN, ESTIMATE, new FieldValue.Number(BigDecimal.TWO)),
                        new Command.SetTitle(id(), SEVEN, "A new title"),
                        new Command.Close(id(), SEVEN, CloseReason.COMPLETED),
                        new Command.SetBody(id(), SEVEN, "A new body"));
        for (final Command command : each) {
            forget();
            saving();

            final BatchResult result = execute(batch("one", command)).getFirst();

            assertThat(requests())
                    .as("the budget of " + command)
                    .isEqualTo(command instanceof Command.Close ? 3 : 2);
            assertThat(written(result).commands())
                    .as("the edit is done: " + command)
                    .containsExactly(new CommandResult.Done(command.id()));
        }
    }

    @Test
    void aFieldTheBoardLacksIsSetAsTheOrganizationsIssueFieldOfThatName() {
        // Harm: a story's priority refused as no field of the board, since GitHub keeps it as the
        // organization's issue field.
        new Held(7);
        new Held(8);
        rest.issueFieldsHeld.add(
                org.fuin.porelo.build.github.Models.of(
                        org.fuin.porelo.forge.github.model.IssueField.class,
                        "id",
                        31L,
                        "name",
                        "Priority",
                        "dataType",
                        org.fuin.porelo.forge.github.model.IssueField.DataTypeEnum.SINGLE_SELECT,
                        "options",
                        List.of(
                                org.fuin.porelo.build.github.Models.of(
                                        org.fuin.porelo.forge.github.model.IssueFieldOptionsInner
                                                .class,
                                        "id",
                                        1L,
                                        "name",
                                        "High"))));
        for (final int number : List.of(7, 8)) {
            rest.issuesHeld.put(
                    REPOSITORY + "#" + number,
                    org.fuin.porelo.build.github.Models.of(
                            org.fuin.porelo.forge.github.model.Issue.class,
                            "number",
                            number,
                            "nodeId",
                            "I_" + number));
        }
        saving();
        final FieldName priority = new FieldName("Priority");
        final Command seven =
                new Command.SetField(id(), SEVEN, priority, new FieldValue.Option("High"));
        final Command eight =
                new Command.SetField(
                        id(),
                        new IssueRef(REPOSITORY + "#8"),
                        priority,
                        new FieldValue.Option("High"));

        final BatchResult result = execute(batch("one", seven, eight)).getFirst();

        assertThat(written(result).commands())
                .as("both set")
                .containsExactly(
                        new CommandResult.Done(seven.id()), new CommandResult.Done(eight.id()));
        assertThat(rest.calls("issueFields"))
                .as("the organization's issue fields read once")
                .hasSize(1);
        final IssuesUpdateRequest update =
                (IssuesUpdateRequest) rest.calls("updateIssue").getFirst().arguments().get(1);
        assertThat(update.issueFieldValues())
                .as("the issue field set by its id to the option's name")
                .singleElement()
                .satisfies(
                        value -> {
                            assertThat(value.fieldId()).as("Priority's id").isEqualTo(31L);
                            assertThat(value.value()).as("the option's name").isEqualTo("High");
                        });
    }

    @Test
    void aFieldNeitherTheBoardNorTheOrganizationHoldsIsRefused() {
        // Harm: a field of no name GitHub knows sent and failing half way, or set elsewhere.
        new Held(7);
        saving();
        final Command set =
                new Command.SetField(
                        id(), SEVEN, new FieldName("Priority"), new FieldValue.Option("High"));

        final BatchResult result = execute(batch("one", set)).getFirst();

        assertThat(rest.calls("updateIssue")).as("nothing sent").isEmpty();
        assertThat(result.toString()).as("refused naming the field").contains("Priority");
    }

    @Test
    void aMoveWithACloseCostsFourRequestsTheCloseByRestTheMoveByGraphQl() {
        // Harm: a stage's move and close that cost more than four requests.
        new Held(7);
        saving();

        final BatchResult result =
                execute(
                                batch(
                                        "close",
                                        new Command.Close(id(), SEVEN, CloseReason.NOT_PLANNED),
                                        new Command.MoveTo(id(), SEVEN, "Done")))
                        .getFirst();

        assertThat(requests())
                .as("a read, a REST update, one GraphQL write, a read back")
                .isEqualTo(4);
        final IssuesUpdateRequest update =
                (IssuesUpdateRequest) rest.calls("updateIssue").getFirst().arguments().get(1);
        assertThat(update.state())
                .as("closed by the update")
                .isEqualTo(IssuesUpdateRequest.StateEnum.CLOSED);
        assertThat(update.stateReason())
                .as("with the reason given")
                .isEqualTo(IssuesUpdateRequest.StateReasonEnum.NOT_PLANNED);
        assertThat(written(result).whole()).as("both stand").isTrue();
    }

    @Test
    void eightBlockersCostThreeRequests() {
        // Harm: links written one request each, so a story's blockers cost a request apiece.
        new Held(7);
        final List<IssueId> blockers = new ArrayList<>();
        for (int number = 11; number <= 18; number++) {
            blockers.add(new Held(number).ref());
        }
        saving();

        final BatchResult result =
                execute(
                                batch(
                                        "block",
                                        new Command.SetBlockers(
                                                id(), SEVEN, new Members.Exactly<>(blockers))))
                        .getFirst();

        assertThat(requests()).as("one read of all nine, one write, one read back").isEqualTo(3);
        assertThat(changesSent(0))
                .as("each blocker added by its node id")
                .hasSize(8)
                .allMatch(change -> change instanceof GitHubGraphQl.ItemChange.AddBlocker);
        assertThat(written(result).issues())
                .as("every issue the command named, read back")
                .hasSize(9);
    }

    @Test
    void everythingAtOnceCostsFourRequests() {
        // Harm: a stage result that writes every part of an issue costs a request per part.
        new Held(7);
        new Held(1);
        new Held(2);
        new Held(3);
        saving();

        final BatchResult result =
                execute(
                                batch(
                                        "all",
                                        new Command.SetTitle(id(), SEVEN, "T"),
                                        new Command.SetBody(id(), SEVEN, "B"),
                                        new Command.SetType(id(), SEVEN, "Bug"),
                                        new Command.Close(id(), SEVEN, CloseReason.COMPLETED),
                                        new Command.SetAssignees(id(), SEVEN, Members.add("ann")),
                                        new Command.SetLabels(id(), SEVEN, Members.add("ready")),
                                        new Command.SetParent(
                                                id(), SEVEN, new IssueRef("acme/app#1")),
                                        new Command.SetBlockers(
                                                id(),
                                                SEVEN,
                                                Members.add(new IssueRef("acme/app#2"))),
                                        new Command.SetChildren(
                                                id(),
                                                SEVEN,
                                                Members.add(new IssueRef("acme/app#3"))),
                                        new Command.MoveTo(id(), SEVEN, "Done"),
                                        new Command.SetField(
                                                id(),
                                                SEVEN,
                                                ESTIMATE,
                                                new FieldValue.Number(BigDecimal.ONE)),
                                        new Command.AddComment(id(), SEVEN, "Done.")))
                        .getFirst();

        assertThat(requests())
                .as("a read, a REST update, one GraphQL call, a read back")
                .isEqualTo(4);
        assertThat(rest.calls("updateIssue")).as("one update of the issue's own parts").hasSize(1);
        assertThat(projects.calls("changeIssues")).as("one call of the rest").hasSize(1);
        assertThat(changesSent(0))
                .as("title and body in one text change")
                .filteredOn(change -> change instanceof GitHubGraphQl.ItemChange.Text)
                .containsExactly(new GitHubGraphQl.ItemChange.Text("I_7", "T", "B"));
        assertThat(written(result).whole()).as("every command stands").isTrue();
    }

    @Test
    void aStageResultOfCommentTextFieldAndColumnCostsThreeAndAnswersTheCommentsReference() {
        // Harm: a stage result costs more than three, or its comment cannot be named afterwards.
        new Held(7);
        saving(change -> change instanceof GitHubGraphQl.ItemChange.Comment ? "IC_9" : "ITEM_7");
        final Command.AddComment comment = new Command.AddComment(id(), SEVEN, "Stage done.");

        final BatchResult.Written result =
                written(
                        execute(
                                        batch(
                                                "stage",
                                                comment,
                                                new Command.SetBody(id(), SEVEN, "New body"),
                                                new Command.SetField(
                                                        id(),
                                                        SEVEN,
                                                        ESTIMATE,
                                                        new FieldValue.Number(BigDecimal.TEN)),
                                                new Command.MoveTo(id(), SEVEN, "Done")))
                                .getFirst());

        assertThat(requests()).as("a read, one write, a read back").isEqualTo(3);
        assertThat(result.comments())
                .as("the comment by the id GitHub gave it")
                .containsExactly(Map.entry(comment.id(), new CommentRef("IC_9")));
    }

    @Test
    void aCommentAloneCostsOneRequestAndAnswersItsReference() {
        // Harm: a comment costs a read and a read back it needs neither of.
        final Command.AddComment comment = new Command.AddComment(id(), SEVEN, "A note.");

        final BatchResult.Written result = written(execute(batch("note", comment)).getFirst());

        assertThat(requests()).as("the comment alone").isEqualTo(1);
        assertThat(rest.calls("createIssueComment")).as("sent by REST").hasSize(1);
        assertThat(result.comments())
                .as("the comment by GitHub's id")
                .containsExactly(Map.entry(comment.id(), new CommentRef("7000")));
    }

    @Test
    void aLabelEditCostsOneRequest() {
        // Harm: a label list change costs reads it does not need.
        final Command create =
                new Command.CreateLabel(id(), SCOPE, new Label("ready", "00ff00", "Ready"));

        final BatchResult.Written result = written(execute(batch("label", create)).getFirst());

        assertThat(requests()).as("the label made alone").isEqualTo(1);
        assertThat(result.commands())
                .as("made")
                .containsExactly(new CommandResult.Done(create.id()));
    }

    @Test
    void aCreatedIssueWithColumnAndFieldCostsFourAndMapsItsLocalIdToItsReference() {
        // Harm: a new issue the caller cannot name afterwards, or one made at a cost past its
        // budget.
        final LocalId made = new LocalId("new");
        projects.changeAnswers.add(changes -> answer(List.of(Batch.Outcome.of("ITEM_41"))));
        projects.changeAnswers.add(
                changes -> {
                    final Held shown = new Held(41);
                    shown.status = "Todo";
                    shown.show();
                    return answer(changes.stream().map(c -> Batch.Outcome.of("ITEM_41")).toList());
                });

        final BatchResult.Written result =
                written(
                        execute(
                                        batch(
                                                "create",
                                                new Command.CreateIssue(
                                                        id(), made, SCOPE, "New", "Body", "Task"),
                                                new Command.MoveTo(id(), made, "Todo"),
                                                new Command.SetField(
                                                        id(),
                                                        made,
                                                        ESTIMATE,
                                                        new FieldValue.Number(BigDecimal.ONE))))
                                .getFirst());

        assertThat(requests())
                .as("the creation, the item added, its values, a read back")
                .isEqualTo(4);
        assertThat(result.created())
                .as("the local id mapped to the issue GitHub made")
                .containsExactly(Map.entry(made, new IssueRef("acme/app#41")));
        assertThat(changesSent(1))
                .as("the values set on the item the first call made")
                .allMatch(
                        change ->
                                change instanceof GitHubGraphQl.ItemChange.Value value
                                        && value.value().itemId().equals("ITEM_41"));
        assertThat(result.issues())
                .as("the new issue read back")
                .extracting(Issue::ref)
                .containsExactly(new IssueRef("acme/app#41"));
    }

    @Test
    void aMoveToTheColumnAnIssueStandsInWritesNothingAndCostsOneRead() {
        // Harm: a write sent for nothing, which moves the issue's time and others' versions.
        new Held(7);

        final BatchResult.Written result =
                written(execute(batch("same", new Command.MoveTo(id(), SEVEN, "Todo"))).getFirst());

        assertThat(requests()).as("the read alone").isEqualTo(1);
        assertThat(result.commands())
                .as("answered unchanged")
                .containsExactly(new CommandResult.Unchanged(new CommandId("c1")));
    }

    // ------------------------------------------------------------------ the check

    @Test
    void aBatchWhoseExpectedColumnChangedWritesNothingAndAnswersThePartAndTheIssue() {
        // Harm: a write over someone else's change made since the caller read.
        final Held seven = new Held(7);
        final Version read = seen(SEVEN);
        seven.status = "Done";
        seven.updatedAt = UPDATED.plusSeconds(60);
        seven.show();

        final BatchResult result =
                execute(
                                new org.fuin.porelo.issues.api.command.Batch(
                                        new BatchId("guarded"),
                                        List.of(
                                                Expectation.unchanged(
                                                        SEVEN, read, Part.Own.COLUMN)),
                                        List.of(new Command.SetTitle(id(), SEVEN, "Mine"))))
                        .getFirst();

        assertThat(result).as("a conflict").isInstanceOf(BatchResult.Conflict.class);
        final BatchResult.Conflict conflict = (BatchResult.Conflict) result;
        assertThat(conflict.changed())
                .as("the column named as changed")
                .containsExactly(Map.entry(SEVEN, Set.of(Part.Own.COLUMN)));
        assertThat(conflict.issues())
                .as("the issue as it stands")
                .singleElement()
                .extracting(Issue::column)
                .isEqualTo("Done");
        assertThat(projects.calls("changeIssues")).as("nothing written").isEmpty();
        assertThat(rest.calls("updateIssue")).as("nothing written").isEmpty();
    }

    @Test
    void anExpectationOfAnotherPartLetsTheBatchBeWritten() {
        // Harm: a change of a part the caller did not judge on refuses a write it should let pass.
        final Held seven = new Held(7);
        final Version read = seen(SEVEN);
        seven.title = "Someone else's title";
        seven.show();
        saving();

        final BatchResult result =
                execute(
                                new org.fuin.porelo.issues.api.command.Batch(
                                        new BatchId("guarded"),
                                        List.of(
                                                Expectation.unchanged(
                                                        SEVEN, read, Part.Own.COLUMN)),
                                        List.of(new Command.MoveTo(id(), SEVEN, "Done"))))
                        .getFirst();

        assertThat(written(result).whole()).as("the move stands").isTrue();
    }

    @Test
    void twoBatchesInOneCallTheConflictingOneUnwrittenTheOtherWritten() {
        // Harm: one batch's conflict stops another, or the conflicting one is written all the same.
        final Held seven = new Held(7);
        new Held(8);
        final Version read = seen(SEVEN);
        seven.body = "Changed meanwhile";
        seven.show();
        saving();

        final List<BatchResult> results =
                execute(
                        new org.fuin.porelo.issues.api.command.Batch(
                                new BatchId("stale"),
                                List.of(Expectation.unchanged(SEVEN, read)),
                                List.of(new Command.MoveTo(id(), SEVEN, "Done"))),
                        batch(
                                "fresh",
                                new Command.MoveTo(id(), new IssueRef("acme/app#8"), "Done")));

        assertThat(results.get(0))
                .as("the stale one conflicts")
                .isInstanceOf(BatchResult.Conflict.class);
        assertThat(written(results.get(1)).whole()).as("the fresh one is written").isTrue();
        assertThat(changesSent(0))
                .as("only the fresh one's move sent")
                .containsExactly(
                        new GitHubGraphQl.ItemChange.Value(
                                GitHubGraphQl.FieldValue.option("ITEM_8", "F_status", "O_done")));
        assertThat(projects.calls("issueBoardByNumber"))
                .as("both issues read in one request before, none after: the write read its back")
                .hasSize(1);
    }

    // ------------------------------------------------------------------ outcomes

    @Test
    void aPartGitHubRefusesFailsWithGitHubsWordsAndTheRestOfTheBatchIsNotSent() {
        // Harm: a refused write reported as done, or the batch written on past it.
        new Held(7);
        projects.changeAnswers.add(
                changes -> answer(List.of(Batch.Outcome.refused("Field value is not valid"))));
        final Command.MoveTo move = new Command.MoveTo(id(), SEVEN, "Done");
        final Command.AddComment comment =
                new Command.AddComment(id(), new IssueRef("acme/app#9"), "x");

        final BatchResult.Written result =
                written(execute(batch("refused", move, comment)).getFirst());

        assertThat(result.commands().getFirst())
                .as("the move failed with GitHub's words")
                .isInstanceOfSatisfying(
                        CommandResult.Failed.class,
                        failed -> {
                            assertThat(failed.why())
                                    .as("refused, on the column")
                                    .isEqualTo(
                                            new Failure.Refused(
                                                    Part.Own.COLUMN, "Field value is not valid"));
                        });
        assertThat(result.commands().get(1))
                .as("nothing after it sent")
                .isEqualTo(new CommandResult.NotSent(comment.id()));
        assertThat(rest.calls("createIssueComment")).as("the comment never went out").isEmpty();
        assertThat(result.toString()).as("the token in no answer").doesNotContain(TOKEN);
    }

    @Test
    void aRateLimitedBatchOfWhichNothingStandsIsNotWrittenWithTheWait() {
        // Harm: a rate limit answered as a refusal, so the caller drops a write it may send again.
        new Held(7);
        projects.changeAnswers.add(
                changes -> answer(List.of(Batch.Outcome.rateLimited("API rate limit exceeded"))));

        final BatchResult result =
                execute(batch("limited", new Command.MoveTo(id(), SEVEN, "Done"))).getFirst();

        assertThat(result)
                .as("not written, with the wait")
                .isInstanceOfSatisfying(
                        BatchResult.NotWritten.class,
                        unwritten -> {
                            assertThat(unwritten.why())
                                    .as("the rate limit with GitHub's words and a wait")
                                    .isInstanceOfSatisfying(
                                            Failure.RateLimited.class,
                                            limited -> {
                                                assertThat(limited.retryAfter())
                                                        .as("a wait to keep")
                                                        .isPositive();
                                                assertThat(limited.message())
                                                        .as("GitHub's words")
                                                        .contains("API rate limit exceeded");
                                            });
                        });
    }

    @Test
    void aWriteWithoutAnswerMidCallAnswersDoneUnknownAndNotSentTruthfullyAndIsNeverSentAgain() {
        // Harm: a write whose outcome is unknown reported as failed or done, or sent a second time.
        new Held(7);
        new Held(2);
        projects.changeAnswers.add(
                changes ->
                        answer(
                                List.of(
                                        Batch.Outcome.of("ITEM_7"),
                                        Batch.Outcome.unknown("502 Bad Gateway"),
                                        Batch.Outcome.notSent("not sent after an unknown part"))));
        final Command close = new Command.Close(id(), SEVEN, CloseReason.COMPLETED);
        final Command move = new Command.MoveTo(id(), SEVEN, "Done");
        final Command field =
                new Command.SetField(id(), SEVEN, ESTIMATE, new FieldValue.Number(BigDecimal.ONE));
        final Command block =
                new Command.SetBlockers(id(), SEVEN, Members.add(new IssueRef("acme/app#2")));

        final BatchResult.Written result =
                written(execute(batch("mid", close, move, field, block)).getFirst());

        assertThat(result.commands())
                .as("each command as it stands")
                .containsExactly(
                        new CommandResult.Done(close.id()),
                        new CommandResult.Done(move.id()),
                        new CommandResult.Unknown(field.id()),
                        new CommandResult.NotSent(block.id()));
        assertThat(projects.calls("changeIssues")).as("never sent again").hasSize(1);
        assertThat(result.issues()).as("the issues read back to show what stands").isNotEmpty();
    }

    @Test
    void anIssueWithOneChangeSavedAndOneCutIsOwedToTheCopyNeverLaidFromItsReadBack() {
        // Harm: a change that may stand left out of the copy, which shows the board without it
        // while no look tells of it.
        final Held seven = new Held(7);
        projects.changeAnswers.add(
                changes -> {
                    seven.status = "Done";
                    seven.show();
                    return answer(
                            List.of(
                                    Batch.Outcome.of("ITEM_7"),
                                    Batch.Outcome.unknown("502 Bad Gateway")));
                });
        final List<String> unsure = new ArrayList<>();

        Executor.execute(
                call,
                pace,
                FIELDS,
                BOARD,
                List.of(
                        batch(
                                "cut",
                                new Command.MoveTo(id(), SEVEN, "Done"),
                                new Command.SetField(
                                        id(),
                                        SEVEN,
                                        ESTIMATE,
                                        new FieldValue.Number(BigDecimal.ONE)))),
                new WriteLaying() {
                    @Override
                    public void laid(
                            final List<String> references,
                            final List<BoardIssueReads.@Nullable Placed> placed,
                            final @Nullable ProjectFieldsRead look,
                            final @Nullable BoardBefore before) {}

                    @Override
                    public void unsure(final List<String> references) {
                        unsure.addAll(references);
                    }
                });

        assertThat(unsure).as("the issue is owed to the copy's next look").contains(SEVEN.value());
        assertThat(projects.calls("issueBoardByNumber"))
                .as("read by name after the write, not taken from the cut part's read back")
                .hasSize(2);
    }

    @Test
    void changesOfTwoIssuesWhereOneNamesTheOtherGoAsOneChainInTheirOrder() {
        // Harm: a blocker, sub-issue or rank sent beside the change of the issue it names, so
        // what GitHub holds depends on which request came first.
        new Held(7);
        final List<IssueId> blockers = new ArrayList<>();
        for (int number = 11; number <= 18; number++) {
            blockers.add(new Held(number).ref());
        }
        saving();

        final BatchResult result =
                execute(
                                batch(
                                        "linked",
                                        new Command.SetBlockers(
                                                id(), SEVEN, new Members.Exactly<>(blockers)),
                                        new Command.MoveTo(
                                                id(), new IssueRef("acme/app#11"), "Done")))
                        .getFirst();

        assertThat(projects.calls("changeIssues"))
                .as("one chain of requests, never parts sent side by side")
                .hasSize(1);
        assertThat(changesSent(0))
                .as("the blockers first, then the move of an issue they name")
                .hasSize(9)
                .last()
                .isInstanceOf(GitHubGraphQl.ItemChange.Value.class);
        assertThat(written(result).whole()).as("both stand").isTrue();
        assertThat(projects.calls("issueBoardByNumber"))
                .as("read by name after the links, never laid from an item read before one")
                .hasSize(2);
    }

    @Test
    void onlyTheChangesThatNameEachOtherAreChainedTheRestGoSideBySide() {
        // Harm: one link in a round of many moves sending the whole round one request after the
        // other, or the link sent beside the change of the issue it names.
        new Held(7);
        final List<Command> commands = new ArrayList<>();
        commands.add(
                new Command.SetBlockers(id(), SEVEN, Members.add(new IssueRef("acme/app#11"))));
        for (int number = 11; number <= 19; number++) {
            new Held(number);
        }
        for (int number = 12; number <= 19; number++) {
            commands.add(new Command.MoveTo(id(), new IssueRef("acme/app#" + number), "Done"));
        }
        commands.add(new Command.MoveTo(id(), new IssueRef("acme/app#11"), "Done"));
        saving();
        saving();

        final BatchResult result =
                execute(batch("many", commands.toArray(Command[]::new))).getFirst();

        assertThat(projects.calls("changeIssues"))
                .as("two parts side by side, never ten requests in a row")
                .hasSize(2);
        assertThat(
                        java.util.stream.IntStream.range(0, 2)
                                .mapToObj(this::changesSent)
                                .filter(
                                        sent ->
                                                sent.stream()
                                                        .anyMatch(
                                                                change ->
                                                                        change
                                                                                instanceof
                                                                                GitHubGraphQl
                                                                                        .ItemChange
                                                                                        .AddBlocker))
                                .findFirst()
                                .orElseThrow())
                .as("the blocker and the move of the issue it names in one chain, in order")
                .startsWith(
                        new GitHubGraphQl.ItemChange.AddBlocker("I_7", "I_11"),
                        new GitHubGraphQl.ItemChange.Value(
                                GitHubGraphQl.FieldValue.option("ITEM_11", "F_status", "O_done")));
        assertThat(written(result).whole()).as("every command stands").isTrue();
    }

    @Test
    void aWriteThatFailsWholeNeverThrowsAndAnswersItsPartsUnknown() {
        // Harm: execute throws for what GitHub answered and the caller loses what was written.
        new Held(7);
        projects.failingOnce.put(
                "changeIssues", GitHubException.of(FailureKind.UNAVAILABLE, "Bad Gateway", null));
        final Command move = new Command.MoveTo(id(), SEVEN, "Done");

        final BatchResult result = execute(batch("lost", move)).getFirst();

        assertThat(written(result).commands())
                .as("the move may stand")
                .containsExactly(new CommandResult.Unknown(move.id()));
    }

    @Test
    void aReadRefusedForTheRateBeforeAnyWriteAnswersEveryBatchNotWritten() {
        // Harm: a write sent unchecked when its read failed.
        new Held(7);
        projects.readFailingOnce.put(
                "issueBoardByNumber",
                GitHubException.of(
                        FailureKind.RATE_LIMITED,
                        "API rate limit exceeded",
                        Duration.ofSeconds(30)));

        final List<BatchResult> results =
                execute(
                        batch("a", new Command.MoveTo(id(), SEVEN, "Done")),
                        batch("b", new Command.SetTitle(id(), SEVEN, "x")));

        assertThat(results)
                .as("both not written, for the rate")
                .allSatisfy(
                        result ->
                                assertThat(result)
                                        .as("not written")
                                        .isInstanceOfSatisfying(
                                                BatchResult.NotWritten.class,
                                                unwritten ->
                                                        assertThat(unwritten.why())
                                                                .as("the rate limit")
                                                                .isInstanceOf(
                                                                        Failure.RateLimited
                                                                                .class)));
        assertThat(projects.calls("changeIssues")).as("nothing written").isEmpty();
    }

    @Test
    void aColumnTheBoardLacksIsRefusedBeforeAnythingIsSent() {
        // Harm: a batch written in part before a command of it is found impossible.
        new Held(7);
        final Command title = new Command.SetTitle(id(), SEVEN, "x");
        final Command move = new Command.MoveTo(id(), SEVEN, "Nowhere");

        final BatchResult result = execute(batch("bad", title, move)).getFirst();

        assertThat(result)
                .as("not written, naming the command")
                .isEqualTo(
                        new BatchResult.NotWritten(
                                new BatchId("bad"),
                                move.id(),
                                new Failure.Invalid(
                                        Part.Own.COLUMN,
                                        "The board has no column named Nowhere.")));
        assertThat(projects.calls("changeIssues")).as("nothing written").isEmpty();
    }

    @Test
    void fieldsKeptFromAnEarlierReadServeOnlyWhileTheyNameEveryColumnFieldAndOptionSet() {
        // Harm: a write sent on kept fields that lack a column or option added on GitHub since is
        // refused as invalid, though a fresh read of the board's fields would have found it.
        final List<org.fuin.porelo.issues.api.command.Batch> held =
                List.of(
                        batch(
                                "held",
                                new Command.MoveTo(id(), SEVEN, "Done"),
                                new Command.SetField(
                                        id(), SEVEN, STATUS, new FieldValue.Option("Todo")),
                                new Command.SetField(
                                        id(),
                                        SEVEN,
                                        ESTIMATE,
                                        new FieldValue.Number(BigDecimal.TWO)),
                                new Command.SetTitle(id(), SEVEN, "A title")));
        assertThat(Executor.holds(FIELDS, held))
                .as("kept fields naming every column, field and option set")
                .isTrue();
        assertThat(
                        Executor.holds(
                                FIELDS,
                                List.of(batch("column", new Command.MoveTo(id(), SEVEN, "Later")))))
                .as("kept fields without a column added since")
                .isFalse();
        assertThat(
                        Executor.holds(
                                FIELDS,
                                List.of(
                                        batch(
                                                "option",
                                                new Command.SetField(
                                                        id(),
                                                        SEVEN,
                                                        STATUS,
                                                        new FieldValue.Option("Later"))))))
                .as("kept fields without an option added since")
                .isFalse();
        assertThat(
                        Executor.holds(
                                FIELDS,
                                List.of(
                                        batch(
                                                "field",
                                                new Command.SetField(
                                                        id(),
                                                        SEVEN,
                                                        new FieldName("Risk"),
                                                        new FieldValue.Text("high"))))))
                .as("kept fields without a field added since")
                .isFalse();
    }

    @Test
    void aValueRefusedOnKeptFieldsWhoseOptionWasMadeAnewIsSentOnceMoreOnFreshFields() {
        // Harm: after an option was made anew under the same name, a write on the copy's kept
        // fields is refused on every call until a whole read of the board.
        final Held seven = new Held(7);
        final String recreated = "O_done_anew";
        // GitHub knows the option by its new id only: the kept one is refused.
        final Function<List<GitHubGraphQl.ItemChange>, Batch<String>> github =
                changes -> {
                    final GitHubGraphQl.ItemChange.Value value =
                            (GitHubGraphQl.ItemChange.Value) changes.getFirst();
                    if (!recreated.equals(value.value().optionId())) {
                        return answer(
                                List.of(
                                        Batch.Outcome.refused(
                                                "The single select option Id does not belong to"
                                                        + " the field")));
                    }
                    seven.status = "Done";
                    seven.show();
                    return answer(List.of(Batch.Outcome.of("ITEM_7")));
                };
        projects.changeAnswers.add(github::apply);
        projects.changeAnswers.add(github::apply);
        final List<ProjectFieldsRead> reads = new ArrayList<>();
        // The look finds the board's time where the kept fields were read.
        lookAt(UPDATED);
        final Laying laying = new Laying();

        final BatchResult.Written result =
                written(
                        Executor.execute(
                                        call,
                                        pace,
                                        FIELDS,
                                        BOARD,
                                        List.of(
                                                batch(
                                                        "move",
                                                        new Command.MoveTo(id(), SEVEN, "Done"))),
                                        laying,
                                        () -> {
                                            final ProjectFieldsRead fresh = withDone(recreated);
                                            reads.add(fresh);
                                            return fresh;
                                        })
                                .getFirst());

        assertThat(reads).as("the board's fields read anew once").hasSize(1);
        assertThat(projects.calls("changeIssues")).as("the move sent twice").hasSize(2);
        assertThat(changesSent(1))
                .as("sent again with the option's new id")
                .containsExactly(
                        new GitHubGraphQl.ItemChange.Value(
                                GitHubGraphQl.FieldValue.option("ITEM_7", "F_status", recreated)));
        assertThat(result.commands())
                .as("the move is done")
                .containsExactly(new CommandResult.Done(new CommandId("c1")));
        assertThat(laying.looks)
                .as("the copy laid with the fresh fields, so a later write meets the new id")
                .singleElement()
                .satisfies(
                        look ->
                                assertThat(
                                                java.util.Objects.requireNonNull(look)
                                                        .field("Status")
                                                        .options()
                                                        .get("Done"))
                                        .as("the option's id laid on the copy")
                                        .isEqualTo(recreated));
    }

    @Test
    void aValueRefusedAgainOnFreshFieldsFailsWithGitHubsWordsAndIsNotSentAThirdTime() {
        // Harm: a refusal that stands sends the write on and on, or is told in other words than
        // GitHub's.
        new Held(7);
        projects.changeAnswers.add(
                changes -> answer(List.of(Batch.Outcome.refused("Field value is not valid"))));
        projects.changeAnswers.add(
                changes ->
                        answer(List.of(Batch.Outcome.refused("Field value is still not valid"))));
        final List<ProjectFieldsRead> reads = new ArrayList<>();
        // The look finds the board's time where the kept fields were read.
        lookAt(UPDATED);
        final Laying laying = new Laying();

        final BatchResult.Written result =
                written(
                        Executor.execute(
                                        call,
                                        pace,
                                        FIELDS,
                                        BOARD,
                                        List.of(
                                                batch(
                                                        "move",
                                                        new Command.MoveTo(id(), SEVEN, "Done"))),
                                        laying,
                                        () -> {
                                            final ProjectFieldsRead fresh = withDone("O_done_anew");
                                            reads.add(fresh);
                                            return fresh;
                                        })
                                .getFirst());

        assertThat(reads).as("the board's fields read anew once").hasSize(1);
        assertThat(projects.calls("changeIssues")).as("sent twice, never a third time").hasSize(2);
        assertThat(result.commands().getFirst())
                .as("the second refusal in GitHub's words, on the column")
                .isInstanceOfSatisfying(
                        CommandResult.Failed.class,
                        failed ->
                                assertThat(failed.why())
                                        .as("refused, on the column")
                                        .isEqualTo(
                                                new Failure.Refused(
                                                        Part.Own.COLUMN,
                                                        "Field value is still not valid")));
    }

    @Test
    void keptFieldsThatNameAllTheWriteSetsServeWithoutAReadOfTheirOwn() {
        // Harm: a write on fields the copy keeps costs a read of the fields it does not need.
        new Held(7);
        saving();
        final List<ProjectFieldsRead> reads = new ArrayList<>();
        lookAt(UPDATED);

        Executor.execute(
                call,
                pace,
                FIELDS,
                BOARD,
                List.of(batch("move", new Command.MoveTo(id(), SEVEN, "Done"))),
                new Laying(),
                () -> {
                    reads.add(FIELDS);
                    return FIELDS;
                });

        assertThat(reads).as("no read of the board's fields").isEmpty();
        assertThat(changesSent(0))
                .as("the move sent on the kept option's id")
                .containsExactly(
                        new GitHubGraphQl.ItemChange.Value(
                                GitHubGraphQl.FieldValue.option("ITEM_7", "F_status", "O_done")));
    }

    @Test
    void aRefusedValueWhoseFreshReadFailedKeepsGitHubsWordsAndNamesTheReadsFailure() {
        // Harm: a value refused on stale ids is told without why it was not sent again, and the
        // caller cannot tell a refusal from a board it could not read.
        new Held(7);
        projects.changeAnswers.add(
                changes -> answer(List.of(Batch.Outcome.refused("Field value is not valid"))));
        lookAt(UPDATED);

        final BatchResult.Written result =
                written(
                        Executor.execute(
                                        call,
                                        pace,
                                        FIELDS,
                                        BOARD,
                                        List.of(
                                                batch(
                                                        "move",
                                                        new Command.MoveTo(id(), SEVEN, "Done"))),
                                        new Laying(),
                                        () -> {
                                            throw GitHubException.of(
                                                    FailureKind.UNAVAILABLE, "Bad Gateway", null);
                                        })
                                .getFirst());

        assertThat(projects.calls("changeIssues")).as("sent once").hasSize(1);
        assertThat(result.commands().getFirst())
                .as("the refusal")
                .isInstanceOfSatisfying(
                        CommandResult.Failed.class,
                        failed -> {
                            assertThat(failed.why().message())
                                    .as("GitHub's words and the fresh read's failure")
                                    .contains("Field value is not valid", "Bad Gateway")
                                    .doesNotContain(TOKEN);
                            assertThat(failed.why())
                                    .as("still a refusal")
                                    .isInstanceOf(Failure.Refused.class);
                        });
    }

    @Test
    void aMoveToAnOptionWhoseIdsGitHubGaveAnewIsSentOnceMoreToTheNewIdOfItsName() {
        // Harm: after the options were set on GitHub, which gives every option a new id and moves
        // no time of the board, a move on kept fields is refused on every call until a whole read.
        final Held seven = new Held(7);
        // Todo renamed to Backlog: GitHub gave every option a new id and knows no kept one.
        final Map<String, String> anew = new LinkedHashMap<>();
        anew.put("Backlog", "O_backlog_new");
        anew.put("Done", "O_done_new");
        final Map<String, ProjectFieldsRead.Field> fields = new LinkedHashMap<>(FIELDS.fields());
        fields.put("Status", new ProjectFieldsRead.Field("F_status", 2, "SINGLE_SELECT", anew));
        final ProjectFieldsRead renamed =
                new ProjectFieldsRead(FIELDS.projectId(), FIELDS.updatedAt(), fields);
        final Function<List<GitHubGraphQl.ItemChange>, Batch<String>> github =
                changes -> {
                    final GitHubGraphQl.ItemChange.Value value =
                            (GitHubGraphQl.ItemChange.Value) changes.getFirst();
                    if (!anew.containsValue(value.value().optionId())) {
                        return answer(
                                List.of(
                                        Batch.Outcome.refused(
                                                "The single select option Id does not belong to"
                                                        + " the field")));
                    }
                    seven.status = "Done";
                    seven.show();
                    return answer(List.of(Batch.Outcome.of("ITEM_7")));
                };
        projects.changeAnswers.add(github::apply);
        projects.changeAnswers.add(github::apply);
        final List<ProjectFieldsRead> reads = new ArrayList<>();
        lookAt(UPDATED);

        final BatchResult.Written result =
                written(
                        Executor.execute(
                                        call,
                                        pace,
                                        FIELDS,
                                        BOARD,
                                        List.of(
                                                batch(
                                                        "move",
                                                        new Command.MoveTo(id(), SEVEN, "Done"))),
                                        new Laying(),
                                        () -> {
                                            reads.add(renamed);
                                            return renamed;
                                        })
                                .getFirst());

        assertThat(reads).as("the board's fields read anew once").hasSize(1);
        assertThat(changesSent(0))
                .as("first sent on the kept id")
                .containsExactly(
                        new GitHubGraphQl.ItemChange.Value(
                                GitHubGraphQl.FieldValue.option("ITEM_7", "F_status", "O_done")));
        assertThat(changesSent(1))
                .as("sent again on the new id of the option named Done")
                .containsExactly(
                        new GitHubGraphQl.ItemChange.Value(
                                GitHubGraphQl.FieldValue.option(
                                        "ITEM_7", "F_status", "O_done_new")));
        assertThat(result.commands())
                .as("the move is done")
                .containsExactly(new CommandResult.Done(new CommandId("c1")));
    }

    @Test
    void aFailureOfTheAdaptersOwnInAWriteIsUnknownAndItsCauseLoggedWithoutTheToken() {
        // Harm: a write that broke inside the adapter is answered unknown with no line saying why,
        // and nobody can find the fault from the adapter's log.
        new Held(7);
        projects.changeAnswers.add(
                changes -> {
                    throw new IllegalStateException("no node id for an issue, asked with " + TOKEN);
                });
        final java.io.ByteArrayOutputStream logged = new java.io.ByteArrayOutputStream();
        final java.io.PrintStream before = System.err;
        final BatchResult.Written result;
        System.setErr(
                new java.io.PrintStream(logged, true, java.nio.charset.StandardCharsets.UTF_8));
        try {
            result =
                    written(
                            execute(batch("move", new Command.MoveTo(id(), SEVEN, "Done")))
                                    .getFirst());
        } finally {
            System.setErr(before);
        }

        assertThat(result.commands())
                .as("the move answered unknown")
                .containsExactly(new CommandResult.Unknown(new CommandId("c1")));
        assertThat(logged.toString(java.nio.charset.StandardCharsets.UTF_8))
                .as("a log line naming the command, the failure's class and its words")
                .contains("move/c1", "unknown", "IllegalStateException", "no node id for an issue")
                .doesNotContain(TOKEN);
    }

    /** Scripts the next look at the board to find its time at the instant given. */
    private void lookAt(final Instant at) {
        projects.lookAnswers.add(
                () ->
                        new GitHubGraphQl.Look(
                                at,
                                1,
                                List.of(),
                                false,
                                Map.of(),
                                Map.of(),
                                FakeGitHubProjects.COST,
                                null));
    }

    /** A copy's laying that keeps the fields each lay gave it. */
    private static final class Laying implements WriteLaying {

        final List<@Nullable ProjectFieldsRead> looks = new ArrayList<>();

        @Override
        public void laid(
                final List<String> references,
                final List<BoardIssueReads.@Nullable Placed> placed,
                final @Nullable ProjectFieldsRead look,
                final @Nullable BoardBefore before) {
            looks.add(look);
        }

        @Override
        public void unsure(final List<String> references) {}
    }

    /** The board's fields as a fresh read finds them after the option Done was made anew. */
    private static ProjectFieldsRead withDone(final String option) {
        final Map<String, String> options = new LinkedHashMap<>();
        options.put("Todo", "O_todo");
        options.put("Done", option);
        final Map<String, ProjectFieldsRead.Field> fields = new LinkedHashMap<>(FIELDS.fields());
        fields.put("Status", new ProjectFieldsRead.Field("F_status", 2, "SINGLE_SELECT", options));
        return new ProjectFieldsRead(FIELDS.projectId(), FIELDS.updatedAt(), fields);
    }
}
