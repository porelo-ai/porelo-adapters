package org.fuin.porelo.issues.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.InstalledIssuesReader;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.IssueComment;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerComment;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The stub's issues answers, asked through the real client. */
class StubIssuesTest {

    private static final String API = "https://forge.example/";

    private static final ForgeAccess ACCESS = new ForgeAccess(API, "marker");

    private static final String REPOSITORY = "https://forge.example/acme/app";

    private static final String BOARD = "https://forge.example/orgs/acme/projects/1";

    private static final String ISSUE =
            """
            {"reference": "T-1", "url": "https://forge.example/acme/app/issues/1", "title": "Read an issue",
             "body": "The body.", "state": "open", "transitions": ["completed", "not planned"], "type": "Feature",
             "labels": ["core"], "assignees": ["alice"], "fields": {"Size": "L"}, "parent": "T-0",
             "children": ["T-2"], "blockedBy": [], "version": "v1", "updated": "2026-01-01T00:00:00Z",
             "author": "alice", "authorStanding": "member", "archived": false,
             "fieldsSet": {"Size": "2026-01-01T00:00:00Z"}, "scope": "https://forge.example/acme/app", "number": 1}
            """;

    private static final String ANSWERS =
            """
            {"token": "marker",
             "issues": {"T-1": %s,
                        "T-2": {"reference": "T-2", "url": "https://forge.example/acme/app/issues/2", "title": "Two",
                                "body": "", "state": "open", "transitions": [], "labels": [], "assignees": [],
                                "fields": {}, "children": [], "blockedBy": [], "version": "v1",
                                "updated": "2026-01-01T00:00:00Z", "fieldsSet": {}, "scope": "https://forge.example/acme/app"}},
             "issueComments": {"T-1": [{"id": "c1", "body": "First.", "author": "alice", "created": "2026-01-01T00:00:00Z"}]},
             "boards": {"https://forge.example/orgs/acme/projects/1": ["T-1"]},
             "unlisted": {"https://forge.example/acme/app": ["T-2"]},
             "boardFields": {"https://forge.example/orgs/acme/projects/1": [
               {"name": "Size", "kind": "select", "options": ["S", "L"]}]},
             "labels": {"https://forge.example/acme/app": [{"name": "bug", "color": "d73a4a", "description": "Wrong"}]},
             "issuesRefuseMembers": ["type", "Priority", "parent"]
             %s}
            """;

    @TempDir Path directory;

    @Test
    void anIssueIsReadAsTheAnswersSpellItAndAnUnknownOneIsNoSuchIssue() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final TrackerIssue issue = reader.issue(ACCESS, "T-1");
            assertThat(issue.title()).isEqualTo("Read an issue");
            assertThat(issue.fields()).isEqualTo(Map.of("Size", "L"));
            assertThat(issue.authorStanding()).isEqualTo(TrackerIssue.Standing.MEMBER);
            assertThat(issue.number()).isEqualTo(1L);
            assertThat(reader.issue(ACCESS, "T-2").type()).isNull();
            assertRefused(
                    () -> reader.issue(ACCESS, "T-99"), ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
            assertRefused(
                    () -> reader.issue(new ForgeAccess(API, "other"), "T-1"),
                    ForgeIssuesRefused.Reason.CREDENTIAL_REFUSED);
        }
        assertNothingWritten();
    }

    @Test
    void aCreatedIssueIsAnsweredWrittenOnceAndReadBackOnItsBoard() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final TrackerIssue made =
                    reader.create(
                            ACCESS,
                            REPOSITORY,
                            new NewIssue(
                                    "New",
                                    "A body.",
                                    null,
                                    List.of("bug"),
                                    List.of(),
                                    Map.of("Size", "S"),
                                    null,
                                    List.of(),
                                    BOARD));
            assertThat(made.reference()).isEqualTo("STUB-1001");
            assertThat(made.version()).isNotBlank();
            assertThat(made.state()).isEqualTo("open");
            assertThat(made.fields()).isEqualTo(Map.of("Size", "S"));
            assertThat(reader.issue(ACCESS, "STUB-1001")).isEqualTo(made);
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null).issues())
                    .extracting(TrackerIssue::reference)
                    .containsExactly("T-1", "STUB-1001");
            assertRefused(
                    () -> reader.create(ACCESS, "https://forge.example/nowhere", minimal()),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        final List<String> lines = Files.readAllLines(directory.resolve(StubIssues.WRITES));
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst()).contains("\"op\":\"create\"").doesNotContain("marker");
    }

    @Test
    void aCreateWhoseStepIsRefusedNamesTheStepAndTheReferenceMade() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThatThrownBy(
                            () ->
                                    reader.create(
                                            ACCESS,
                                            REPOSITORY,
                                            new NewIssue(
                                                    "Child", "", null, List.of(), List.of(),
                                                    Map.of(), "T-1", List.of(), null)))
                    .isInstanceOfSatisfying(
                            ForgeIssuesRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                                assertThat(refused.field()).isEqualTo("parent");
                                assertThat(refused.reference()).isEqualTo("STUB-1001");
                            });
            assertThat(reader.issue(ACCESS, "STUB-1001").title())
                    .as("the issue made is there, to be finished rather than made again")
                    .isEqualTo("Child");
        }
    }

    @Test
    void anEditAtTheVersionReadIsWrittenAndAtAStaleOneIsAConflictThatWritesNothing()
            throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final TrackerIssue edited =
                    reader.edit(
                            ACCESS,
                            "T-1",
                            new IssueChanges(
                                    "Renamed",
                                    null,
                                    "completed",
                                    null,
                                    null,
                                    List.of(),
                                    Map.of("Size", "", "Estimate", "3"),
                                    null,
                                    null,
                                    List.of("T-2")),
                            "v1");
            assertThat(edited.title()).isEqualTo("Renamed");
            assertThat(edited.state()).isEqualTo("completed");
            assertThat(edited.assignees()).isEmpty();
            assertThat(edited.fields()).isEqualTo(Map.of("Estimate", "3"));
            assertThat(edited.blockedBy()).containsExactly("T-2");
            assertThat(edited.body()).as("a member left out stays").isEqualTo("The body.");
            assertThat(edited.version()).isNotEqualTo("v1");
            assertThat(reader.issue(ACCESS, "T-1")).isEqualTo(edited);
            assertThatThrownBy(() -> reader.edit(ACCESS, "T-1", title("Again"), "v1"))
                    .isInstanceOfSatisfying(
                            ForgeIssuesRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeIssuesRefused.Reason.CONFLICT);
                                assertThat(refused.version()).isEqualTo(edited.version());
                            });
            assertThat(reader.issue(ACCESS, "T-1").title()).isEqualTo("Renamed");
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES)))
                .as("the conflict wrote nothing")
                .hasSize(1);
    }

    @Test
    void anEditOfAMemberTheTrackerCannotHoldIsRefusedByNameAndWritesNothing() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertRefusedField(
                    () ->
                            reader.edit(
                                    ACCESS,
                                    "T-1",
                                    new IssueChanges(
                                            null, null, null, "Bug", null, null, null, null, null,
                                            null),
                                    "v1"),
                    "type");
            assertRefusedField(
                    () ->
                            reader.edit(
                                    ACCESS,
                                    "T-1",
                                    new IssueChanges(
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            Map.of("Priority", "High"),
                                            null,
                                            null,
                                            null),
                                    "v1"),
                    "Priority");
            assertRefusedField(
                    () ->
                            reader.edit(
                                    ACCESS,
                                    "T-1",
                                    new IssueChanges(
                                            null, null, "done", null, null, null, null, null, null,
                                            null),
                                    "v1"),
                    "state");
            assertRefused(
                    () -> reader.edit(ACCESS, "T-99", title("x"), "v1"),
                    ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        assertNothingWritten();
    }

    @Test
    void aCommentIsWrittenAndJoinsTheIssuesComments() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final IssueComment posted = reader.comment(ACCESS, "T-1", "Done.");
            assertThat(posted.url()).startsWith("https://forge.example/acme/app/issues/1#");
            assertThat(reader.issueComments(ACCESS, "T-1", null).comments())
                    .extracting(TrackerComment::id, TrackerComment::body)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("c1", "First."),
                            org.assertj.core.groups.Tuple.tuple(posted.id(), "Done."));
            assertThat(reader.issueComments(ACCESS, "T-2", null).comments()).isEmpty();
            assertRefused(
                    () -> reader.comment(ACCESS, "T-99", "x"),
                    ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(1);
    }

    @Test
    void theBoardAnswersItsIssuesFieldsAndChangeTokenAndABoardWriteShowsInTheNextRead()
            throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final IssuePage first = reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null);
            assertThat(first.issues()).extracting(TrackerIssue::reference).containsExactly("T-1");
            assertThat(first.fields())
                    .containsExactly(
                            new BoardField("Size", BoardField.Kind.SELECT, List.of("S", "L")));
            assertThat(first.cursor()).isNull();
            assertThat(first.changes()).isNotNull();
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, first.changes()))
                    .as("unchanged since its change token")
                    .isEqualTo(new IssuePage(List.of(), null, true, first.changes(), null));
            assertThat(
                            reader.board(ACCESS, REPOSITORY, BoardSide.UNLISTED, BOARD, null, null)
                                    .issues())
                    .extracting(TrackerIssue::reference)
                    .containsExactly("T-2");
            assertThat(
                            reader.boardWrite(
                                    ACCESS,
                                    BOARD,
                                    List.of(
                                            new BoardChange("T-2", BoardChange.Place.ADD, Map.of()),
                                            new BoardChange(
                                                    "T-1", BoardChange.Place.REMOVE, Map.of()),
                                            new BoardChange(
                                                    "T-99", BoardChange.Place.ADD, Map.of()),
                                            new BoardChange(
                                                    "T-2",
                                                    BoardChange.Place.KEEP,
                                                    Map.of("Priority", "High")))))
                    .containsExactly(
                            new BoardOutcome("T-2", BoardOutcome.Outcome.DONE, null),
                            new BoardOutcome("T-1", BoardOutcome.Outcome.DONE, null),
                            new BoardOutcome("T-99", BoardOutcome.Outcome.NO_SUCH_ISSUE, null),
                            new BoardOutcome("T-2", BoardOutcome.Outcome.REFUSED, "Priority"));
            final IssuePage after =
                    reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, first.changes());
            assertThat(after.unchanged()).isFalse();
            assertThat(after.issues()).extracting(TrackerIssue::reference).containsExactly("T-2");
            assertRefused(
                    () ->
                            reader.board(
                                    ACCESS,
                                    "https://forge.example/nowhere",
                                    BoardSide.BOARD,
                                    null,
                                    null,
                                    null),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(1);
    }

    @Test
    void aBoardWritesFieldsShowOnTheIssueAndAWriteWithNothingDoneWritesNoLine() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(
                            reader.boardWrite(
                                    ACCESS,
                                    BOARD,
                                    List.of(
                                            new BoardChange(
                                                    "T-99", BoardChange.Place.ADD, Map.of()),
                                            new BoardChange(
                                                    "T-1",
                                                    BoardChange.Place.KEEP,
                                                    Map.of("Priority", "High")))))
                    .extracting(BoardOutcome::outcome)
                    .containsExactly(
                            BoardOutcome.Outcome.NO_SUCH_ISSUE, BoardOutcome.Outcome.REFUSED);
            assertNothingWritten();
            final TrackerIssue before = reader.issue(ACCESS, "T-1");
            reader.boardWrite(
                    ACCESS,
                    BOARD,
                    List.of(
                            new BoardChange(
                                    "T-1",
                                    BoardChange.Place.KEEP,
                                    Map.of("Size", "", "Estimate", "5"))));
            final TrackerIssue after = reader.issue(ACCESS, "T-1");
            assertThat(after.fields()).isEqualTo(Map.of("Estimate", "5"));
            assertThat(after.fieldsSet()).containsOnlyKeys("Estimate");
            assertThat(after.version()).isNotEqualTo(before.version());
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null).issues())
                    .containsExactly(after);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(1);
    }

    @Test
    void aLabelIsAddedOnceAndOneAlreadyThereIsNotAddedAgain() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(new IssueLabel("bug", "d73a4a", "Wrong"));
            assertThat(reader.addLabel(ACCESS, REPOSITORY, new IssueLabel("bug", null, null)))
                    .isFalse();
            assertThat(reader.addLabel(ACCESS, REPOSITORY, new IssueLabel("fresh", null, null)))
                    .isTrue();
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(
                            new IssueLabel("bug", "d73a4a", "Wrong"),
                            new IssueLabel("fresh", null, null));
            assertRefused(
                    () -> reader.labels(ACCESS, "https://forge.example/nowhere"),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(1);
    }

    @Test
    void anUpdatedLabelStaysOnItsIssuesAndADeletedOneLeavesThem() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(reader.serves("label-edit")).isTrue();
            final String made =
                    reader.create(
                                    ACCESS,
                                    REPOSITORY,
                                    new NewIssue(
                                            "New",
                                            "",
                                            null,
                                            List.of("bug", "core"),
                                            List.of(),
                                            Map.of(),
                                            null,
                                            List.of(),
                                            null))
                            .reference();
            assertThat(reader.addLabel(ACCESS, REPOSITORY, new IssueLabel("fresh", null, null)))
                    .isTrue();
            assertRefusedField(
                    () ->
                            reader.updateLabel(
                                    ACCESS,
                                    REPOSITORY,
                                    "bug",
                                    new LabelChanges("fresh", null, null)),
                    "name");
            assertThat(
                            reader.updateLabel(
                                    ACCESS,
                                    REPOSITORY,
                                    "missing",
                                    new LabelChanges("other", null, null)))
                    .isNull();
            assertThat(
                            reader.updateLabel(
                                    ACCESS,
                                    REPOSITORY,
                                    "bug",
                                    new LabelChanges("defect", "00ff00", "")))
                    .isEqualTo(new IssueLabel("defect", "00ff00", null));
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(
                            new IssueLabel("defect", "00ff00", null),
                            new IssueLabel("fresh", null, null));
            assertThat(reader.issue(ACCESS, made).labels()).containsExactly("defect", "core");
            assertThat(reader.deleteLabel(ACCESS, REPOSITORY, "defect")).isTrue();
            assertThat(reader.deleteLabel(ACCESS, REPOSITORY, "defect")).isFalse();
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(new IssueLabel("fresh", null, null));
            assertThat(reader.issue(ACCESS, made).labels()).containsExactly("core");
            assertThat(reader.issue(ACCESS, "T-1").labels())
                    .as("an issue without the label keeps its own")
                    .containsExactly("core");
            assertThat(reader.addLabel(ACCESS, REPOSITORY, new IssueLabel("defect", null, null)))
                    .as("a deleted label can be added again")
                    .isTrue();
            assertRefused(
                    () -> reader.deleteLabel(ACCESS, "https://forge.example/nowhere", "bug"),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES)))
                .as("create, two labels added, one updated, one deleted; nothing for a miss")
                .hasSize(5);
    }

    @Test
    void issuesRefuseRefusesEveryCallWithWhatItCarries() throws IOException {
        try (InstalledIssuesReader reader =
                reader(
                        answers(
                                ", \"issuesRefuse\": {\"reason\": \"RATE_LIMITED\", \"retryAfter\": 30}"))) {
            assertRefused(
                    () -> reader.issue(ACCESS, "T-1"),
                    refused -> assertThat(refused.retryAfterSeconds()).isEqualTo(30));
        }
        try (InstalledIssuesReader reader =
                reader(
                        answers(
                                ", \"issuesRefuse\": {\"reason\": \"REFUSED\", \"field\": \"board\","
                                        + " \"reference\": \"T-7\"}"))) {
            assertRefused(
                    () -> reader.create(ACCESS, REPOSITORY, minimal()),
                    refused -> {
                        assertThat(refused.field()).isEqualTo("board");
                        assertThat(refused.reference()).isEqualTo("T-7");
                    });
        }
        try (InstalledIssuesReader reader =
                reader(
                        answers(
                                ", \"issuesRefuse\": {\"reason\": \"CONFLICT\", \"version\": \"v9\"}"))) {
            assertRefused(
                    () -> reader.edit(ACCESS, "T-1", title("x"), "v1"),
                    refused -> assertThat(refused.version()).isEqualTo("v9"));
        }
        assertNothingWritten();
    }

    @Test
    void theStubDescribesEveryIssuesFunctionButThoseLeftOut() throws IOException {
        assertThat(
                        new StubIssuesReader(answers(""))
                                .describe()
                                .service("issues")
                                .orElseThrow()
                                .functions())
                .containsExactlyElementsOf(StubIssues.FUNCTIONS);
        try (InstalledIssuesReader reader =
                reader(answers(", \"leaveOut\": [\"edit\", \"board\"]"))) {
            assertThatThrownBy(() -> reader.edit(ACCESS, "T-1", title("x"), "v1"))
                    .isInstanceOf(FunctionNotSupported.class);
            assertThat(reader.issue(ACCESS, "T-1").reference()).isEqualTo("T-1");
        }
        assertThat(
                        new StubIssuesReader(answers(", \"leaveOut\": [\"edit\", \"board\"]"))
                                .describe()
                                .service("issues")
                                .orElseThrow()
                                .functions())
                .doesNotContain("edit", "board")
                .contains("read", "create");
        assertThatThrownBy(
                        () ->
                                new StubIssuesReader(answers(", \"leaveOut\": [\"read\"]"))
                                        .describe())
                .as("read is mandatory: without it the stub describes no issues service")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theStubDescribesTheIssuesServiceAlone() throws IOException {
        final AdapterDescription described = new StubIssuesReader(answers("")).describe();
        assertThat(described.adapter()).isEqualTo(StubIssuesReader.ADAPTER);
        assertThat(described.services())
                .extracting(AdapterDescription.Service::name)
                .containsExactly("issues");
    }

    @Test
    void anIssueIsReadThroughTheInstalledAdapterAsPoreloStartsIt() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(reader.issue(ACCESS, "T-1").title())
                    .as("the executable describes, serves and answers over Issues1")
                    .isEqualTo("Read an issue");
        }
    }

    @Test
    void boardIssuesAnswerTheOnesOnTheBoardAndNullForTheRest() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(reader.boardIssues(ACCESS, BOARD, List.of("T-1", "T-2", "T-99")))
                    .extracting(issue -> issue == null ? null : issue.reference())
                    .containsExactly("T-1", null, null);
            assertRefused(
                    () -> reader.boardIssues(ACCESS, REPOSITORY, List.of("T-1")),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
    }

    @Test
    void anAccountAndASignInAreAnsweredFromTheirAnswersAndOtherwiseUnreachable()
            throws IOException {
        final String more =
                ", \"accounts\": {\""
                        + StubIssues.tokenKey("marker")
                        + "\": {\"porelo/forgeAccountId\": \"78\","
                        + " \"porelo/forgeAccountName\": \"author\"},\""
                        + StubIssues.tokenKey("nobody")
                        + "\": {\"noAccount\": true}},"
                        + " \"signIn\": {\"https://forge.example/\": {\"kind\": \"browser\","
                        + " \"authorizationUrl\": \"https://auth.example/a\","
                        + " \"tokenUrl\": \"https://auth.example/t\", \"scopes\": \"repo\"},"
                        + " \"https://device.example/\": {\"kind\": \"device\","
                        + " \"authorizationUrl\": \"https://auth.example/d\","
                        + " \"tokenUrl\": \"https://auth.example/dt\", \"clientId\": \"stub-client\","
                        + " \"scopes\": \"read\"}}";
        try (InstalledIssuesReader reader = reader(untokened(answers(more)))) {
            assertThat(reader.account(ACCESS))
                    .isEqualTo(new org.fuin.porelo.build.api.ReviewAccount("78", "author"));
            assertRefused(
                    () -> reader.account(new ForgeAccess(API, "nobody")),
                    ForgeIssuesRefused.Reason.NO_ACCOUNT);
            assertRefused(
                    () -> reader.account(new ForgeAccess(API, "stranger")),
                    ForgeIssuesRefused.Reason.UNREACHABLE);
            final org.fuin.porelo.build.api.SignInGrant browser = reader.signIn(API, "mine");
            assertThat(browser.kind())
                    .isEqualTo(org.fuin.porelo.build.api.SignInGrant.Kind.BROWSER);
            assertThat(browser.clientId()).as("the caller's, none in the grant").isEqualTo("mine");
            assertThat(browser.authorizationUrl()).isEqualTo("https://auth.example/a");
            assertThat(browser.tokenUrl()).isEqualTo("https://auth.example/t");
            assertThat(browser.scopes()).isEqualTo("repo");
            final org.fuin.porelo.build.api.SignInGrant device =
                    reader.signIn("https://device.example/", "mine");
            assertThat(device.kind()).isEqualTo(org.fuin.porelo.build.api.SignInGrant.Kind.DEVICE);
            assertThat(device.clientId()).as("the grant's wins").isEqualTo("stub-client");
            assertRefused(
                    () -> reader.signIn("https://other.example/", null),
                    ForgeIssuesRefused.Reason.UNREACHABLE);
        }
    }

    @Test
    void aSignInIsRefusedAsEveryOtherCallIsWhereIssuesRefuseIsSet() throws IOException {
        final String more =
                ", \"issuesRefuse\": {\"reason\": \"RATE_LIMITED\", \"retryAfter\": 7},"
                        + " \"signIn\": {\"https://forge.example/\": {\"kind\": \"browser\","
                        + " \"authorizationUrl\": \"https://auth.example/a\","
                        + " \"tokenUrl\": \"https://auth.example/t\", \"scopes\": \"repo\"}}";
        try (InstalledIssuesReader reader = reader(answers(more))) {
            assertRefused(
                    () -> reader.signIn(API, "mine"),
                    refused -> assertThat(refused.retryAfterSeconds()).isEqualTo(7));
        }
    }

    @Test
    void aBoardChangedByRewritingTheAnswersIsNotAnsweredUnchanged() throws IOException {
        final Path file = answers("");
        try (InstalledIssuesReader reader = reader(file)) {
            final IssuePage first = reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null);
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, first.changes()))
                    .as("the same answers stay unchanged")
                    .extracting(IssuePage::unchanged)
                    .isEqualTo(true);
            Files.writeString(
                    file,
                    Files.readString(file)
                            .replace("projects/1\": [\"T-1\"]", "projects/1\": [\"T-1\", \"T-2\"]"),
                    StandardCharsets.UTF_8);
            final IssuePage after =
                    reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, first.changes());
            assertThat(after.unchanged()).isFalse();
            assertThat(after.issues())
                    .extracting(TrackerIssue::reference)
                    .containsExactly("T-1", "T-2");
            assertThat(after.changes()).isNotEqualTo(first.changes());
        }
    }

    @Test
    void manyConcurrentCreatesGetDistinctReferencesAndEachOneLine() throws Exception {
        final StubIssues stub = new StubIssues(answers(""));
        final int count = 24;
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(count);
        try {
            final List<java.util.concurrent.Future<String>> made = new java.util.ArrayList<>();
            for (int each = 0; each < count; each++) {
                made.add(
                        pool.submit(
                                () -> {
                                    go.await();
                                    return stub.create(ACCESS, REPOSITORY, minimal()).reference();
                                }));
            }
            go.countDown();
            final java.util.Set<String> references = new java.util.HashSet<>();
            for (final java.util.concurrent.Future<String> each : made) {
                references.add(each.get());
            }
            assertThat(references).hasSize(count);
            assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(count);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aCreateStopsAtTheFirstRefusedStepAndWritesNoLaterOne() throws IOException {
        final NewIssue all =
                new NewIssue(
                        "Child",
                        "",
                        null,
                        List.of(),
                        List.of(),
                        Map.of("Size", "S"),
                        "T-1",
                        List.of("T-2"),
                        BOARD);
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertRefusedStep(() -> reader.create(ACCESS, REPOSITORY, all), "parent");
            final TrackerIssue made = reader.issue(ACCESS, "STUB-1001");
            assertThat(made.fields()).as("before the refused step").isEqualTo(Map.of("Size", "S"));
            assertThat(made.archived()).as("on the board").isFalse();
            assertThat(made.parent()).as("the refused step").isNull();
            assertThat(made.blockedBy()).as("after it").isEmpty();
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null).issues())
                    .extracting(TrackerIssue::reference)
                    .contains("STUB-1001");
        }
        final Path file = answers("");
        Files.writeString(
                file,
                Files.readString(file).replace("\"Priority\", \"parent\"", "\"board\""),
                StandardCharsets.UTF_8);
        Files.deleteIfExists(directory.resolve(StubIssues.WRITES));
        try (InstalledIssuesReader reader = reader(file)) {
            assertRefusedStep(() -> reader.create(ACCESS, REPOSITORY, all), "board");
            final TrackerIssue made = reader.issue(ACCESS, "STUB-1001");
            assertThat(made.fields()).isEmpty();
            assertThat(made.fieldsSet()).isEmpty();
            assertThat(made.parent()).isNull();
            assertThat(made.blockedBy()).isEmpty();
            assertThat(made.archived()).as("never put on a board").isNull();
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null).issues())
                    .extracting(TrackerIssue::reference)
                    .containsExactly("T-1");
        }
    }

    @Test
    void anEditToANonOpenStateClosesTheIssueAndBackToOpenReopensIt() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final TrackerIssue open = reader.issue(ACCESS, "T-1");
            assertThat(open.closed()).isNull();
            final TrackerIssue closed = reader.edit(ACCESS, "T-1", state("completed"), "v1");
            assertThat(closed.closed()).isEqualTo(closed.updated());
            assertThat(closed.transitions()).contains("open").doesNotContain("completed");
            final TrackerIssue again = reader.edit(ACCESS, "T-1", state("open"), closed.version());
            assertThat(again.closed()).isNull();
            assertThat(again.state()).isEqualTo("open");
            assertThat(again.transitions()).contains("completed");
            final String made = reader.create(ACCESS, REPOSITORY, minimal()).reference();
            final TrackerIssue shut =
                    reader.edit(
                            ACCESS, made, state("closed"), reader.issue(ACCESS, made).version());
            assertThat(shut.closed()).isNotNull();
            assertThat(shut.transitions()).containsExactly("open");
            assertThat(reader.edit(ACCESS, made, state("open"), shut.version()).transitions())
                    .containsExactly("closed");
        }
    }

    @Test
    void theUnlistedSideIsTheScopesOpenIssuesNotOnTheNamedBoardWithWritesApplied()
            throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(unlisted(reader)).containsExactly("T-2");
            reader.boardWrite(
                    ACCESS,
                    BOARD,
                    List.of(
                            new BoardChange("T-2", BoardChange.Place.ADD, Map.of()),
                            new BoardChange("T-1", BoardChange.Place.REMOVE, Map.of())));
            assertThat(unlisted(reader)).containsExactly("T-1");
            final String off = reader.create(ACCESS, REPOSITORY, minimal()).reference();
            assertThat(unlisted(reader)).containsExactly("T-1", off);
            reader.create(
                    ACCESS,
                    REPOSITORY,
                    new NewIssue(
                            "On", "", null, List.of(), List.of(), Map.of(), null, List.of(),
                            BOARD));
            assertThat(unlisted(reader))
                    .as("one made on the board is listed")
                    .containsExactly("T-1", off);
            reader.edit(ACCESS, off, state("closed"), reader.issue(ACCESS, off).version());
            assertThat(unlisted(reader)).as("a closed one is none").containsExactly("T-1");
            assertRefused(
                    () ->
                            reader.board(
                                    ACCESS,
                                    REPOSITORY,
                                    BoardSide.UNLISTED,
                                    "https://forge.example/orgs/acme/projects/9",
                                    null,
                                    null),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
    }

    @Test
    void anAnswersFileThatIsMalformedOrLeavesOutAnUnknownFunctionFailsTheDescribe()
            throws IOException {
        final Path missing = directory.resolve("none.json");
        assertThat(
                        new StubIssuesReader(missing)
                                .describe()
                                .service("issues")
                                .orElseThrow()
                                .functions())
                .as("no file yet: everything")
                .containsExactlyElementsOf(StubIssues.FUNCTIONS);
        final Path broken =
                Files.writeString(
                        directory.resolve("broken.json"),
                        "{\"leaveOut\": [",
                        StandardCharsets.UTF_8);
        assertThatThrownBy(() -> new StubIssuesReader(broken).describe())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("broken.json");
        assertThatThrownBy(
                        () ->
                                new StubIssuesReader(answers(", \"leaveOut\": [\"bogus\"]"))
                                        .describe())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bogus");
    }

    @Test
    void aRenamedOrDeletedLabelGivesEveryIssueThatCarriedItANewVersionAndNoOtherOne()
            throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final String made =
                    reader.create(
                                    ACCESS,
                                    REPOSITORY,
                                    new NewIssue(
                                            "New",
                                            "",
                                            null,
                                            List.of("bug"),
                                            List.of(),
                                            Map.of(),
                                            null,
                                            List.of(),
                                            null))
                            .reference();
            final String before = reader.issue(ACCESS, made).version();
            reader.updateLabel(ACCESS, REPOSITORY, "bug", new LabelChanges("defect", null, null));
            final String renamed = reader.issue(ACCESS, made).version();
            assertThat(renamed).isNotEqualTo(before);
            reader.deleteLabel(ACCESS, REPOSITORY, "defect");
            assertThat(reader.issue(ACCESS, made).version()).isNotIn(before, renamed);
            assertThat(reader.issue(ACCESS, "T-1").version())
                    .as("it never carried it")
                    .isEqualTo("v1");
        }
    }

    @Test
    void aTornLineInTheWritesIsAnUnreachableRefusalNamingTheFileNotItsContent() throws IOException {
        final StubIssues stub = new StubIssues(answers(""));
        Files.writeString(
                directory.resolve(StubIssues.WRITES),
                "{\"op\": \"torn-marker",
                StandardCharsets.UTF_8);
        final java.io.PrintStream was = System.err;
        final java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            assertRefused(() -> stub.issue(ACCESS, "T-1"), ForgeIssuesRefused.Reason.UNREACHABLE);
        } finally {
            System.setErr(was);
        }
        assertThat(captured.toString(StandardCharsets.UTF_8))
                .contains(StubIssues.WRITES)
                .doesNotContain("torn-marker");
    }

    @Test
    void anUpdatedLabelGivingOnlyOneOfColorAndDescriptionKeepsTheOther() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(
                            reader.updateLabel(
                                    ACCESS,
                                    REPOSITORY,
                                    "bug",
                                    new LabelChanges(null, "00ff00", null)))
                    .isEqualTo(new IssueLabel("bug", "00ff00", "Wrong"));
            assertThat(
                            reader.updateLabel(
                                    ACCESS,
                                    REPOSITORY,
                                    "bug",
                                    new LabelChanges(null, null, "Broken")))
                    .isEqualTo(new IssueLabel("bug", "00ff00", "Broken"));
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(new IssueLabel("bug", "00ff00", "Broken"));
        }
    }

    @Test
    void boardIssuesAnswerInTheOrderAskedWhateverTheBoardsOrder() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(reader.boardIssues(ACCESS, BOARD, List.of("T-99", "T-1")))
                    .extracting(issue -> issue == null ? null : issue.reference())
                    .containsExactly(null, "T-1");
        }
    }

    @Test
    void aBoardAndACommentListLongerThanAPageAreCutAtItsCursorAndOnlyTheLastCarriesChanges()
            throws IOException {
        final StringBuilder issues = new StringBuilder();
        final StringBuilder listed = new StringBuilder();
        final StringBuilder comments = new StringBuilder();
        for (int each = 1; each <= 130; each++) {
            issues.append(each > 1 ? "," : "")
                    .append("\"T-")
                    .append(each)
                    .append("\": {\"reference\": \"T-")
                    .append(each)
                    .append("\", \"url\": \"https://forge.example/acme/app/issues/")
                    .append(each)
                    .append(
                            "\", \"title\": \"t\", \"body\": \"\", \"state\": \"open\", \"transitions\": [],"
                                    + " \"labels\": [], \"assignees\": [], \"fields\": {}, \"children\": [],"
                                    + " \"blockedBy\": [], \"version\": \"v1\", \"updated\": \"2026-01-01T00:00:00Z\","
                                    + " \"fieldsSet\": {}, \"scope\": \"https://forge.example/acme/app\"}");
            listed.append(each > 1 ? "," : "").append("\"T-").append(each).append('"');
            comments.append(each > 1 ? "," : "")
                    .append("{\"id\": \"c")
                    .append(each)
                    .append(
                            "\", \"body\": \"b\", \"author\": \"a\", \"created\": \"2026-01-01T00:00:00Z\"}");
        }
        final Path file =
                Files.writeString(
                        directory.resolve("answers.json"),
                        "{\"issues\": {"
                                + issues
                                + "}, \"issueComments\": {\"T-1\": ["
                                + comments
                                + "]}, \"boards\": {\""
                                + BOARD
                                + "\": ["
                                + listed
                                + "]}, \"boardFields\": {\""
                                + BOARD
                                + "\": [{\"name\": \"Size\", \"kind\": \"text\", \"options\": []}]}}",
                        StandardCharsets.UTF_8);
        try (InstalledIssuesReader reader = reader(file)) {
            final IssuePage first = reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null);
            assertThat(first.issues()).hasSize(100);
            assertThat(first.cursor()).isEqualTo("100");
            assertThat(first.changes()).isNull();
            assertThat(first.fields()).isNotNull();
            final IssuePage last = reader.board(ACCESS, BOARD, BoardSide.BOARD, null, "100", null);
            assertThat(last.issues()).hasSize(30);
            assertThat(last.issues().getFirst().reference()).isEqualTo("T-101");
            assertThat(last.cursor()).isNull();
            assertThat(last.changes()).isNotNull();
            assertThat(last.fields()).isNull();
            final org.fuin.porelo.issues.api.CommentPage page =
                    reader.issueComments(ACCESS, "T-1", null);
            assertThat(page.comments()).hasSize(100);
            assertThat(page.cursor()).isEqualTo("100");
            final org.fuin.porelo.issues.api.CommentPage rest =
                    reader.issueComments(ACCESS, "T-1", "100");
            assertThat(rest.comments())
                    .extracting(TrackerComment::id)
                    .startsWith("c101")
                    .hasSize(30);
            assertThat(rest.cursor()).isNull();
        }
    }

    private static List<String> unlisted(final InstalledIssuesReader reader) {
        return reader
                .board(ACCESS, REPOSITORY, BoardSide.UNLISTED, BOARD, null, null)
                .issues()
                .stream()
                .map(TrackerIssue::reference)
                .toList();
    }

    /** The answers without the one token they accept, so that each token is told by its account. */
    private static Path untokened(final Path file) throws IOException {
        return Files.writeString(
                file,
                Files.readString(file).replace("\"token\": \"marker\",", ""),
                StandardCharsets.UTF_8);
    }

    private void assertNothingWritten() throws IOException {
        final Path file = directory.resolve(StubIssues.WRITES);
        assertThat(!Files.exists(file) || Files.size(file) == 0).as("nothing written").isTrue();
    }

    private static IssueChanges state(final String state) {
        return new IssueChanges(null, null, state, null, null, null, null, null, null, null);
    }

    private static IssueChanges title(final String title) {
        return new IssueChanges(title, null, null, null, null, null, null, null, null, null);
    }

    private static NewIssue minimal() {
        return new NewIssue("New", "", null, List.of(), List.of(), Map.of(), null, List.of(), null);
    }

    private static void assertRefused(final Runnable call, final ForgeIssuesRefused.Reason reason) {
        assertRefused(call, refused -> assertThat(refused.reason()).isEqualTo(reason));
    }

    private static void assertRefused(
            final Runnable call, final Consumer<ForgeIssuesRefused> check) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(ForgeIssuesRefused.class, check::accept);
    }

    private static void assertRefusedStep(final Runnable call, final String step) {
        assertRefused(
                call,
                refused -> {
                    assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                    assertThat(refused.field()).isEqualTo(step);
                    assertThat(refused.reference()).isEqualTo("STUB-1001");
                });
    }

    private static void assertRefusedField(final Runnable call, final String field) {
        assertRefused(
                call,
                refused -> {
                    assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                    assertThat(refused.field()).isEqualTo(field);
                    assertThat(refused.reference()).isNull();
                });
    }

    private Path answers(final String more) throws IOException {
        return Files.writeString(
                directory.resolve("answers.json"),
                ANSWERS.formatted(ISSUE, more),
                StandardCharsets.UTF_8);
    }

    /** The stub installed as the adapter {@code issues-stub} of a catalog of its own. */
    private InstalledIssuesReader reader(final Path answers) throws IOException {
        final Path catalog = Files.createDirectories(directory.resolve("adapters"));
        final Path home = Files.createDirectories(catalog.resolve(StubIssuesReader.ADAPTER));
        final Path file = home.resolve(AdapterDirectory.EXECUTABLE);
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + StubIssuesReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubIssuesReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return new InstalledIssuesReader(
                StubIssuesReader.ADAPTER,
                new AdapterDirectory(List.of(catalog)),
                directory.resolve("i.sock"),
                LimitFactors.DEFAULT);
    }
}
