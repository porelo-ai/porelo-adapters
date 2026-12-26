package org.fuin.porelo.issues.api;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.command.Position;
import org.fuin.porelo.issues.api.model.Author;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.Capability;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.CommentRef;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.LabelEdit;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.Priority;
import org.fuin.porelo.issues.api.model.Schema;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.model.Version;

/** One example of every case of every type of the interface, each member given. */
final class IssuesExamples {

    static final ScopeRef SCOPE = new ScopeRef("acme/app");

    static final Author AUTHOR = new Author("octo", Author.Standing.MEMBER);

    /** An issue with every member given. */
    static final Issue FULL =
            issue(
                    "acme/app#12",
                    "A **bold** titleäö ☃",
                    "Line one\nLine \"two\" \\ \t tab\nü",
                    true);

    /** An issue as small as the contract allows: every optional member absent. */
    static final Issue BARE =
            new Issue(
                    new IssueRef("app#13"),
                    "app#0000000013",
                    "#13",
                    "acme/app#13",
                    URI.create("https://tracker.example/acme/app/issues/13"),
                    SCOPE,
                    new Version("v1"),
                    Instant.parse("2026-01-02T03:04:05Z"),
                    null,
                    null,
                    "",
                    "",
                    null,
                    true,
                    null,
                    null,
                    List.of(),
                    List.of(),
                    null,
                    List.of(),
                    List.of(),
                    false,
                    false,
                    null,
                    List.of(),
                    Map.of(),
                    Map.of());

    /** Every member of what a board takes as attachments. */
    static final Schema.Attachment ATTACHMENTS =
            new Schema.Attachment(
                    java.util.Map.of("image/png", 10L, "video/mp4", 5_000_000_000L),
                    10,
                    5_000_000_001L,
                    List.of("image/png"),
                    List.of("https://tracker.example/files/"),
                    "The file stays.");

    static final Schema SCHEMA =
            new Schema(
                    List.of("Todo", "Doing", "Done"),
                    List.of(
                            new Field(new FieldName("Size"), Field.Kind.SELECT, List.of("S", "L")),
                            new Field(new FieldName("Notes"), Field.Kind.TEXT, List.of()),
                            new Field(new FieldName("Estimate"), Field.Kind.NUMBER, List.of()),
                            new Field(new FieldName("Due"), Field.Kind.DATE, List.of()),
                            new Field(new FieldName("Sprint"), Field.Kind.ITERATION, List.of())),
                    List.of("Bug", "Feature"),
                    List.of(SCOPE, new ScopeRef("acme/lib")),
                    EnumSet.allOf(Capability.class),
                    new Schema.Limits(256, 65536, 65536, 100, 50, 99, 49, ATTACHMENTS),
                    List.of("bug", "good first issue"),
                    new Priority(
                            new FieldName("Priority"), "Urgent", "High", "Medium", "Low", "Later"));

    /** A schema as small as the contract allows: every optional member absent. */
    static final Schema BARE_SCHEMA =
            new Schema(
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    Set.of(),
                    new Schema.Limits(1, 1, 1, null, null, null, null, null),
                    null,
                    null);

    /** One whose optional members are there and say none. */
    static final Schema EMPTY_SCHEMA =
            new Schema(
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    Set.of(),
                    new Schema.Limits(1, 1, 1, 0, null, null, null, null),
                    List.of(),
                    new Priority(new FieldName("Priority"), null, null, null, null, null));

    static final Comment COMMENT =
            new Comment(
                    new CommentRef("c-1"),
                    URI.create("https://tracker.example/acme/app/issues/12#c-1"),
                    AUTHOR,
                    Instant.parse("2026-03-04T05:06:07Z"),
                    "A comment");

    static final Comment BARE_COMMENT =
            new Comment(
                    new CommentRef("c-2"), null, null, Instant.parse("2026-03-04T05:06:08Z"), "");

    private IssuesExamples() {
        throw new UnsupportedOperationException("Constants");
    }

    /** An issue of the given reference with every member given. */
    static Issue issue(
            final String ref, final String title, final String body, final boolean closed) {
        return new Issue(
                new IssueRef(ref),
                "key of " + ref,
                "short name of " + ref,
                "mention-of-" + ref,
                URI.create("https://tracker.example/" + ref.replace('#', '/')),
                SCOPE,
                new Version("v7"),
                Instant.parse("2026-01-02T03:04:05.123Z"),
                Instant.parse("2025-12-30T08:09:10Z"),
                AUTHOR,
                title,
                body,
                "Bug",
                !closed,
                closed ? Instant.parse("2026-02-03T04:05:06Z") : null,
                closed ? CloseReason.NOT_PLANNED : null,
                List.of("octo", "hubot"),
                List.of("bug", "good first issue"),
                new IssueRef("acme/app#1"),
                List.of(new IssueRef("acme/app#2"), new IssueRef("acme/app#3")),
                List.of(new IssueRef("acme/lib#4")),
                true,
                true,
                "Doing",
                List.of("Todo", "Done"),
                Map.of(
                        new FieldName("Size"), new FieldValue.Option("L"),
                        new FieldName("Estimate"), new FieldValue.Number(new BigDecimal("2.50")),
                        new FieldName("Due"), new FieldValue.Date(LocalDate.parse("2026-04-05")),
                        new FieldName("Sprint"), new FieldValue.Iteration("Sprint 4"),
                        new FieldName("Notes"), new FieldValue.Text("see above")),
                Map.of(
                        Issue.COLUMN,
                        Instant.parse("2026-01-02T00:00:00Z"),
                        new FieldName("Size"),
                        Instant.parse("2026-01-01T00:00:00Z")));
    }

    /**
     * An issue of the given number and a body of the given length, for a board too long for one
     * reply.
     */
    static Issue sized(final int number, final int bodyLength) {
        return issue(
                "acme/app#" + number, "Issue " + number, "x".repeat(bodyLength), number % 2 == 0);
    }

    static final CommandId C = new CommandId("c1");

    static final IssueRef REF = new IssueRef("acme/app#12");

    static final LocalId LOCAL = new LocalId("new-1");

    /** At least one of every case of {@link Command}, and each member shape of it. */
    static List<Command> commands() {
        final List<Command> commands = new ArrayList<>();
        commands.add(new Command.CreateIssue(C, LOCAL, SCOPE, "Title", "Body", "Bug"));
        commands.add(new Command.CreateIssue(C, LOCAL, SCOPE, "Title", "", null));
        commands.add(new Command.SetTitle(C, REF, "New title"));
        commands.add(new Command.SetBody(C, LOCAL, "New body"));
        commands.add(new Command.SetType(C, REF, "Feature"));
        commands.add(new Command.Close(C, REF, CloseReason.COMPLETED));
        commands.add(new Command.Close(C, REF, CloseReason.NOT_PLANNED));
        commands.add(new Command.Reopen(C, REF));
        commands.add(new Command.SetAssignees(C, REF, new Members.Exactly<>(List.of("a", "b"))));
        commands.add(new Command.SetAssignees(C, REF, Members.add("a")));
        commands.add(new Command.SetLabels(C, REF, new Members.Exactly<>(List.of())));
        commands.add(
                new Command.SetLabels(C, REF, new Members.Changed<>(List.of("x"), List.of("y"))));
        commands.add(new Command.SetParent(C, REF, new IssueRef("acme/app#1")));
        commands.add(new Command.SetParent(C, LOCAL, LOCAL));
        commands.add(new Command.SetParent(C, REF, null));
        commands.add(
                new Command.SetChildren(
                        C, REF, new Members.Exactly<IssueId>(List.of(new IssueRef("a#1"), LOCAL))));
        commands.add(new Command.SetChildren(C, REF, Members.<IssueId>remove(LOCAL)));
        commands.add(
                new Command.SetBlockers(
                        C, REF, new Members.Changed<IssueId>(List.of(LOCAL), List.of(REF))));
        commands.add(new Command.SetBlockers(C, REF, new Members.Exactly<IssueId>(List.of())));
        commands.add(new Command.PutOnBoard(C, REF));
        commands.add(new Command.MoveTo(C, REF, "Done"));
        for (final Position position : positions()) {
            commands.add(new Command.Rank(C, REF, position));
        }
        commands.add(
                new Command.SetField(C, REF, new FieldName("Size"), new FieldValue.Option("L")));
        commands.add(new Command.SetField(C, REF, new FieldName("Size"), null));
        commands.add(new Command.AddComment(C, REF, "A comment"));
        commands.add(new Command.CreateLabel(C, SCOPE, new Label("bug", "d73a4a", "Broken")));
        commands.add(new Command.CreateLabel(C, SCOPE, new Label("plain", null, null)));
        commands.add(
                new Command.UpdateLabel(C, SCOPE, "bug", new LabelEdit("defect", "ff0000", "")));
        commands.add(new Command.UpdateLabel(C, SCOPE, "bug", new LabelEdit(null, null, null)));
        commands.add(new Command.DeleteLabel(C, SCOPE, "bug"));
        return commands;
    }

    static List<Position> positions() {
        return List.of(
                new Position.First(),
                new Position.Last(),
                new Position.Before(REF),
                new Position.After(LOCAL));
    }

    /** Every failure case, and each member shape of it. */
    static List<Failure> failures() {
        return List.of(
                new Failure.RateLimited(Duration.ofSeconds(30), "Slow down"),
                new Failure.CredentialRefused("The token was refused"),
                new Failure.NotFound("acme/nowhere", "No such board"),
                new Failure.NotSupported(Capability.LABEL_EDIT, "No label edit"),
                new Failure.Invalid(null, "A bad value"),
                new Failure.Invalid(new Part.BoardField(new FieldName("Size")), "No such option"),
                new Failure.Refused(null, "Not allowed"),
                new Failure.Refused(Part.Own.RANK, "No rank here"),
                new Failure.Unreachable("Down"),
                new Failure.NotLoaded("Read the board whole first"),
                new Failure.Internal("Broken"));
    }

    static List<Part> parts() {
        final List<Part> parts = new ArrayList<>(List.of(Part.Own.values()));
        parts.add(new Part.BoardField(new FieldName("Size")));
        return parts;
    }

    static List<CommandResult> commandResults() {
        final Failure why = new Failure.Refused(Part.Own.TITLE, "Not allowed");
        return List.of(
                new CommandResult.Done(new CommandId("c1")),
                new CommandResult.Unchanged(new CommandId("c2")),
                new CommandResult.Partly(new CommandId("c3"), why),
                new CommandResult.Failed(new CommandId("c4"), why),
                new CommandResult.Unknown(new CommandId("c5"), why),
                new CommandResult.Unknown(
                        new CommandId("c7"), why, true, List.of("acme/app#15", "acme/app#16")),
                new CommandResult.NotSent(new CommandId("c6")));
    }

    /** A batch every kind of result of which {@link #batchResults()} holds. */
    static List<BatchResult> batchResults() {
        return List.of(
                new BatchResult.Written(
                        new BatchId("b1"),
                        commandResults(),
                        Map.of(LOCAL, new IssueRef("acme/app#13")),
                        Map.of(new CommandId("c9"), new CommentRef("c-9")),
                        List.of(FULL)),
                new BatchResult.Written(
                        new BatchId("b2"), List.of(), Map.of(), Map.of(), List.of()),
                new BatchResult.Conflict(
                        new BatchId("b3"),
                        Map.of(
                                REF,
                                Set.of(Part.Own.TITLE, new Part.BoardField(new FieldName("Size"))),
                                new IssueRef("acme/app#14"),
                                Set.of()),
                        List.of(FULL, BARE)),
                new BatchResult.NotWritten(
                        new BatchId("b4"),
                        new CommandId("c2"),
                        new Failure.Invalid(Part.Own.COLUMN, "No such column")),
                new BatchResult.NotWritten(
                        new BatchId("b5"), null, new Failure.CredentialRefused("Refused")));
    }

    static List<Expectation> expectations() {
        return List.of(
                Expectation.unchanged(REF, new Version("v7")),
                Expectation.unchanged(
                        REF,
                        new Version("v7"),
                        Part.Own.TITLE,
                        Part.Own.LABELS,
                        new Part.BoardField(new FieldName("Size"))));
    }

    /** A batch holding a command of every case that may stand in one. */
    static Batch batch(final String id) {
        final List<Command> commands = new ArrayList<>();
        int number = 0;
        final List<Command> all = commands();
        commands.add(new Command.CreateIssue(new CommandId("c0"), LOCAL, SCOPE, "T", "B", null));
        for (final Command each : all) {
            if (each instanceof Command.CreateIssue) {
                continue;
            }
            commands.add(renamed(each, "c" + ++number));
        }
        return new Batch(new BatchId(id), expectations(), commands);
    }

    private static Command renamed(final Command command, final String id) {
        final CommandId name = new CommandId(id);
        return switch (command) {
            case Command.CreateIssue c ->
                    new Command.CreateIssue(name, c.as(), c.scope(), c.title(), c.body(), c.type());
            case Command.SetTitle c -> new Command.SetTitle(name, c.issue(), c.title());
            case Command.SetBody c -> new Command.SetBody(name, c.issue(), c.body());
            case Command.SetType c -> new Command.SetType(name, c.issue(), c.type());
            case Command.Close c -> new Command.Close(name, c.issue(), c.reason());
            case Command.Reopen c -> new Command.Reopen(name, c.issue());
            case Command.SetAssignees c -> new Command.SetAssignees(name, c.issue(), c.assignees());
            case Command.SetLabels c -> new Command.SetLabels(name, c.issue(), c.labels());
            case Command.SetParent c -> new Command.SetParent(name, c.issue(), c.parent());
            case Command.SetChildren c -> new Command.SetChildren(name, c.issue(), c.children());
            case Command.SetBlockers c -> new Command.SetBlockers(name, c.issue(), c.blockedBy());
            case Command.PutOnBoard c -> new Command.PutOnBoard(name, c.issue());
            case Command.MoveTo c -> new Command.MoveTo(name, c.issue(), c.column());
            case Command.Rank c -> new Command.Rank(name, c.issue(), c.position());
            case Command.SetField c -> new Command.SetField(name, c.issue(), c.field(), c.value());
            case Command.AddComment c -> new Command.AddComment(name, c.issue(), c.text());
            case Command.CreateLabel c -> new Command.CreateLabel(name, c.scope(), c.label());
            case Command.UpdateLabel c ->
                    new Command.UpdateLabel(name, c.scope(), c.name(), c.edit());
            case Command.DeleteLabel c -> new Command.DeleteLabel(name, c.scope(), c.name());
        };
    }
}
