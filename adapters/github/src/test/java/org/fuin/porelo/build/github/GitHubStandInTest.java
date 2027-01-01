package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.build.github.standin.GitHubStandIn;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.InstalledIssueTracker;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Schema;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * The GitHub stand-in the end-to-end profiler test drives the shipped adapter against: the adapter,
 * started as Porelo starts it and trusting the stand-in's certificate as an account's own
 * authority, reads, writes and reloads the board it serves over the contract Issues.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "the adapter keeps no copy of a board there, which needs file modes")
class GitHubStandInTest {

    private static final Duration PATIENCE = Duration.ofMinutes(1);

    @TempDir Path scratch;

    @Test
    void theAdapterReadsMovesAndReloadsTheBoardTheStandInServesOverHttps() throws Exception {
        // Harm: the profiler test measures a chain that never reached the board, or one whose
        // writes and reloads the stand-in refused.
        throughTheAdapter(false, GitHubStandInTest::movesAndReloads);
    }

    @Test
    void aPlanningBoardCarriesTheProjectsOwnColumnsAndFieldsOnTheStandInsHost() throws Exception {
        // Harm: the planner leaves every item of the fixture out, as its scopes lie on another
        // host or its board lacks the planner's columns and fields.
        throughTheAdapter(
                true,
                (standIn, tracker) -> {
                    final BoardContent whole = tracker.read(new View.WholeBoard());
                    final Schema schema = tracker.read(new View.BoardSchema());
                    assertThat(schema.columns())
                            .as("Status's options, as the project's own board has them")
                            .containsExactlyElementsOf(GitHubStandIn.STATUS);
                    assertThat(schema.fields())
                            .as("the planner's fields")
                            .extracting(each -> each.name().value())
                            .contains(
                                    "Size",
                                    "Risk",
                                    "Worker",
                                    "Rank",
                                    "Estimate",
                                    "Minutes",
                                    "VM minutes",
                                    "Tokens",
                                    "Stages");
                    assertThat(schema.scopes())
                            .as("the board's repositories, on the stand-in's host")
                            .isNotEmpty()
                            .allMatch(each -> each.value().startsWith(standIn.web()));
                    assertThat(schema.types()).as("the issue types").contains("Story");
                    final List<Issue> stories =
                            whole.issues().stream()
                                    .filter(each -> each.open() && "Story".equals(each.type()))
                                    .toList();
                    assertThat(stories)
                            .as("the open stories, each with its sub-issues")
                            .hasSizeGreaterThanOrEqualTo(11)
                            .allMatch(each -> !each.children().isEmpty());
                });
    }

    @Test
    void anIssueIsMadeAndChangedWithItsLabelsAndTheOrganizationsFields() throws Exception {
        // Harm: a list in a request that only the native program cannot send, which leaves an
        // issue made on GitHub and the rest of its batch unwritten.
        throughTheAdapter(false, GitHubStandInTest::makesAndChanges);
    }

    @Test
    void anIssueIsAssigned() throws Exception {
        // Harm: as above, for the other list of a request the native program must send.
        throughTheAdapter(false, GitHubStandInTest::assigns);
    }

    /** Starts the stand-in and the adapter as Porelo starts it, and hands both to a check. */
    private void throughTheAdapter(
            final boolean planning,
            final java.util.function.BiConsumer<GitHubStandIn, InstalledIssueTracker> check)
            throws Exception {
        final Path config = scratch.resolve("config");
        try (GitHubStandIn standIn =
                GitHubStandIn.start(
                        "standin-org",
                        250,
                        7,
                        0,
                        config.resolve("porelo/ca-certificates.pem"),
                        planning)) {
            final Path socket = scratch.resolve("issues.sock");
            final ProcessBuilder builder =
                    new ProcessBuilder(executable().toString(), "serve", socket.toString())
                            .redirectErrorStream(true)
                            .redirectOutput(scratch.resolve("adapter.out").toFile());
            builder.environment().clear();
            builder.environment().put("PATH", "/usr/bin:/bin");
            builder.environment().put("HOME", scratch.toString());
            builder.environment().put("XDG_CONFIG_HOME", config.toString());
            builder.environment().put("XDG_CACHE_HOME", scratch.resolve("cache").toString());
            final Process adapter = builder.start();
            try {
                awaitListening(socket, scratch.resolve("adapter.out"), adapter);
                try (HttpClient client =
                        HttpClient.of(
                                new HttpClient.Settings(socket, Duration.ofSeconds(20), null))) {
                    final InstalledIssueTracker tracker =
                            new InstalledIssueTracker(
                                    client,
                                    new Access(URI.create(standIn.web()), "stand-in-token"),
                                    new BoardRef(standIn.board()),
                                    PATIENCE);
                    check.accept(standIn, tracker);
                }
            } finally {
                adapter.destroy();
                adapter.waitFor(30, TimeUnit.SECONDS);
            }
        }
    }

    private static void movesAndReloads(
            final GitHubStandIn standIn, final InstalledIssueTracker tracker) {
        final BoardContent whole = tracker.read(new View.WholeBoard());
        assertThat(whole.issues()).as("the board's issues").hasSizeGreaterThan(100);
        assertThat(whole.issues())
                .as("every issue named at the stand-in, never at github.com")
                .allMatch(each -> each.url().toString().startsWith(standIn.web()));
        final Issue issue =
                whole.issues().stream()
                        .filter(each -> each.column() != null)
                        .findFirst()
                        .orElseThrow();
        final String column =
                whole.issues().stream()
                        .map(Issue::column)
                        .filter(each -> each != null && !each.equals(issue.column()))
                        .findFirst()
                        .orElseThrow();

        final List<BatchResult> written =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("move"),
                                        List.of(
                                                new Command.MoveTo(
                                                        new CommandId("m1"),
                                                        issue.ref(),
                                                        column)))),
                        Duration.ofMinutes(5));
        final Changes changes = tracker.read(new View.ChangedSince(whole.token()));
        final BoardContent reloaded = tracker.read(new View.Reload());

        assertThat(written)
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.Written.class,
                        each ->
                                assertThat(each.commands())
                                        .as("the move done")
                                        .singleElement()
                                        .isInstanceOf(CommandResult.Done.class));
        assertThat(changes.changed())
                .as("the change since the whole read: the moved issue")
                .extracting(Issue::ref)
                .containsExactly(issue.ref());
        assertThat(reloaded.issues())
                .as("the reload reads the move from the stand-in")
                .filteredOn(each -> each.ref().equals(issue.ref()))
                .singleElement()
                .extracting(Issue::column)
                .isEqualTo(column);
        assertThat(reloaded.issues()).as("the reload's issues").hasSameSizeAs(whole.issues());
    }

    private static void makesAndChanges(
            final GitHubStandIn standIn, final InstalledIssueTracker tracker) {
        final BoardContent whole = tracker.read(new View.WholeBoard());
        final Schema schema = tracker.read(new View.BoardSchema());
        final LocalId made = new LocalId("made");
        final ScopeRef scope = schema.scopes().getFirst();
        final FieldName priority = new FieldName("Priority");
        final FieldValue low = new FieldValue.Option("Low");
        final Issue held =
                whole.issues().stream()
                        .filter(each -> !low.equals(each.fields().get(priority)))
                        .findFirst()
                        .orElseThrow();
        final String person = anyAssignee(whole);
        final String column = schema.columns().getLast();
        final String label =
                whole.issues().stream()
                        .flatMap(each -> each.labels().stream())
                        .findFirst()
                        .orElseThrow();

        final List<BatchResult> written =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("make"),
                                        List.of(
                                                new Command.CreateIssue(
                                                        new CommandId("c2"),
                                                        made,
                                                        scope,
                                                        "Made",
                                                        "Body",
                                                        null),
                                                new Command.SetLabels(
                                                        new CommandId("c3"),
                                                        made,
                                                        new Members.Exactly<>(List.of(label))),
                                                new Command.SetField(
                                                        new CommandId("c4"),
                                                        made,
                                                        priority,
                                                        new FieldValue.Option("High")),
                                                new Command.SetField(
                                                        new CommandId("c5"),
                                                        made,
                                                        new FieldName("Start date"),
                                                        new FieldValue.Text("2027-01-04")),
                                                new Command.SetField(
                                                        new CommandId("c6"),
                                                        made,
                                                        new FieldName("Target date"),
                                                        new FieldValue.Text("2027-01-08")),
                                                new Command.SetAssignees(
                                                        new CommandId("c7"),
                                                        made,
                                                        new Members.Exactly<>(List.of(person))),
                                                new Command.SetParent(
                                                        new CommandId("c8"), made, held.ref()),
                                                new Command.MoveTo(
                                                        new CommandId("c9"), made, column))),
                                new Batch(
                                        new BatchId("change"),
                                        List.of(
                                                new Command.SetField(
                                                        new CommandId("c10"),
                                                        held.ref(),
                                                        priority,
                                                        low)))),
                        Duration.ofMinutes(5));

        assertDone(written, 8, 1);
        final BoardContent reloaded = tracker.read(new View.Reload());
        final Issue now =
                issue(reloaded, ((BatchResult.Written) written.getFirst()).created().get(made));
        assertThat(now.labels()).as("its label").containsExactly(label);
        assertThat(now.assignees()).as("its assignee").containsExactly(person);
        assertThat(now.parent()).as("its parent").isEqualTo(held.ref());
        assertThat(now.column()).as("its column").isEqualTo(column);
        assertThat(now.fields())
                .as("the organization's fields set")
                .containsEntry(priority, new FieldValue.Option("High"))
                .containsKeys(new FieldName("Start date"), new FieldName("Target date"));
        assertThat(issue(reloaded, held.ref()).fields())
                .as("the other issue's field")
                .containsEntry(priority, low);
    }

    private static void assigns(final GitHubStandIn standIn, final InstalledIssueTracker tracker) {
        final BoardContent whole = tracker.read(new View.WholeBoard());
        final String person = anyAssignee(whole);
        final Issue free =
                whole.issues().stream()
                        .filter(each -> each.assignees().isEmpty())
                        .findFirst()
                        .orElseThrow();

        final List<BatchResult> written =
                tracker.execute(
                        List.of(
                                new Batch(
                                        new BatchId("assign"),
                                        List.of(
                                                new Command.SetAssignees(
                                                        new CommandId("a1"),
                                                        free.ref(),
                                                        new Members.Exactly<>(List.of(person)))))),
                        Duration.ofMinutes(5));

        assertDone(written, 1);
        assertThat(issue(tracker.read(new View.Reload()), free.ref()).assignees())
                // The fake keeps no login of the form an update sends, only that there is one.
                .as("one assignee, read from the stand-in")
                .hasSize(1);
    }

    private static String anyAssignee(final BoardContent whole) {
        return whole.issues().stream()
                .flatMap(each -> each.assignees().stream())
                .findFirst()
                .orElseThrow();
    }

    private static Issue issue(final BoardContent board, final IssueRef ref) {
        return board.issues().stream()
                .filter(each -> each.ref().equals(ref))
                .findFirst()
                .orElseThrow();
    }

    /** Holds that every batch was written, each with as many commands done as named. */
    private static void assertDone(final List<BatchResult> written, final Integer... done) {
        assertThat(written)
                .as("the commands done of each batch")
                .extracting(
                        batch ->
                                batch instanceof BatchResult.Written each
                                                && each.commands().stream()
                                                        .allMatch(
                                                                CommandResult.Done.class
                                                                        ::isInstance)
                                        ? each.commands().size()
                                        : batch)
                .isEqualTo(List.of(done));
    }

    /**
     * Waits until the adapter announces its listening socket, as Porelo does: the socket's file
     * appears when it is bound, before it listens, and a connection then is refused.
     */
    private static void awaitListening(final Path socket, final Path out, final Process adapter)
            throws InterruptedException, IOException {
        final String ready = "ready " + socket;
        final Instant until = Instant.now().plus(PATIENCE);
        while (!Files.exists(out) || !Files.readAllLines(out).contains(ready)) {
            assertThat(adapter.isAlive()).as("the adapter runs").isTrue();
            assertThat(Instant.now()).as("the adapter announces its socket").isBefore(until);
            Thread.sleep(50);
        }
    }

    /** {@return the adapter to start, here the one on the test class path} */
    Path executable() throws IOException {
        return JavaExecutable.write(scratch, GitHubReader.class);
    }
}
