package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldOptionsInner;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.IssueFieldValueSingleSelectOption;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestIssueFieldValuesInner;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A field the GitHub project lacks, such as Priority, is the organization's issue field: it is set
 * by the issue's REST update from the definitions and values the cache holds.
 */
class IssueFieldWritesTest {

    private static final FieldName PRIORITY = new FieldName("Priority");

    @TempDir Path copies;

    private TrackerScene scene;

    private BoardContent whole;

    /** An issue holding Priority Low and Size 3, read whole into the cache. */
    private void board() {
        scene = new TrackerScene(copies);
        scene.rest.issueFieldsHeld.add(priority("Low", "High"));
        scene.rest.issueFieldsHeld.add(
                Models.of(
                        IssueField.class,
                        "id",
                        32L,
                        "name",
                        "Size",
                        "dataType",
                        IssueField.DataTypeEnum.NUMBER));
        final TrackerScene.Built seven = new TrackerScene.Built(7);
        seven.own =
                List.of(
                        Models.of(
                                IssueFieldValue.class,
                                "issueFieldId",
                                31L,
                                "issueFieldName",
                                "Priority",
                                "dataType",
                                IssueFieldValue.DataTypeEnum.SINGLE_SELECT,
                                "value",
                                "Low",
                                "singleSelectOption",
                                Models.of(
                                        IssueFieldValueSingleSelectOption.class,
                                        "id",
                                        1L,
                                        "name",
                                        "Low")),
                        Models.of(
                                IssueFieldValue.class,
                                "issueFieldId",
                                32L,
                                "issueFieldName",
                                "Size",
                                "dataType",
                                IssueFieldValue.DataTypeEnum.NUMBER,
                                "value",
                                3));
        scene.onBoard(seven, TrackerScene.option("F_status", "Todo"));
        whole = scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        scene.rest.calls.clear();
        scene.projects.calls.clear();
    }

    @Test
    void aPriorityWriteSendsOneUpdateKeepingTheOtherValuesAndReadsNothingBeforeIt() {
        // Harm: a priority write that reads the issue and the definitions first costs three
        // requests more than it needs, and one that sends Priority alone clears the issue's Size.
        board();

        final List<BatchResult> written = set(new FieldValue.Option("High"));

        assertThat(commands(written))
                .as("Priority set")
                .allMatch(CommandResult.Done.class::isInstance);
        assertThat(restMethods())
                .as("REST requests of the write: the update alone")
                .containsExactly("updateIssue");
        assertThat(projectMethods())
                .as("GraphQL requests of the write: no read of the fields or of the issue")
                .doesNotContain("projectFields", "issueBoard", "issueBoardByNumber");
        assertThat(sent())
                .as("the update's values: Priority set, Size kept")
                .extracting(
                        IssuesUpdateRequestIssueFieldValuesInner::fieldId,
                        IssuesUpdateRequestIssueFieldValuesInner::value)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(31L, "High"),
                        org.assertj.core.groups.Tuple.tuple(32L, 3.0));
        assertThat(answered(written).fields().get(PRIORITY))
                .as("Priority answered as the option set")
                .isEqualTo(new FieldValue.Option("High"));
    }

    @Test
    void anOptionAddedAtTheOrganizationIsFoundByOneReadOfTheDefinitionsAndSent() {
        // Harm: an option added to Priority since the last whole read is refused until the next
        // one, though GitHub holds it.
        board();
        scene.rest.issueFieldsHeld.set(0, priority("Low", "High", "Urgent"));

        final List<BatchResult> written = set(new FieldValue.Option("Urgent"));

        assertThat(commands(written))
                .as("Priority set")
                .allMatch(CommandResult.Done.class::isInstance);
        assertThat(scene.rest.calls("issueFields"))
                .as("reads of the organization's definitions")
                .hasSize(1);
        assertThat(sent())
                .as("the new option sent, Size kept")
                .extracting(
                        IssuesUpdateRequestIssueFieldValuesInner::fieldId,
                        IssuesUpdateRequestIssueFieldValuesInner::value)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(31L, "Urgent"),
                        org.assertj.core.groups.Tuple.tuple(32L, 3.0));
        assertThat(projectMethods())
                .as("no read of the project's fields for an organization's option")
                .doesNotContain("projectFields");
    }

    @Test
    void anOptionNeitherTheCacheNorTheOrganizationHoldsIsRefusedWithNothingSent() {
        // Harm: a value GitHub cannot hold sent half way, or the issue's other values cleared.
        board();

        final List<BatchResult> written = set(new FieldValue.Option("Someday"));

        assertThat(scene.rest.calls("updateIssue")).as("nothing sent").isEmpty();
        assertThat(scene.rest.calls("issueFields"))
                .as("reads of the organization's definitions before refusing")
                .hasSize(1);
        assertThat(invalid(written)).as("refused naming the field").contains("Priority");
    }

    @Test
    void aTextForAFieldOfOptionsIsRefusedWithNothingSent() {
        // Harm: a value of the wrong kind sent as an option's name, which GitHub stores or refuses
        // half way.
        board();

        final List<BatchResult> written = set(new FieldValue.Text("High"));

        assertThat(scene.rest.calls("updateIssue")).as("nothing sent").isEmpty();
        assertThat(invalid(written)).as("refused naming the field").contains("Priority");
    }

    @Test
    void anIssueOfAnotherOrganizationIsCheckedAgainstThatOrganizationsFields() {
        // Harm: Priority sent to another organization's issue by the ids of the project's own
        // organization, or that organization's fields taken into the cache for the project's.
        board();
        scene.rest.issueFieldsOf.put("other-org", List.of());
        final TrackerScene.Built other = new TrackerScene.Built(5);
        other.repository = "other-org/lib";
        scene.offBoard(other);

        final List<BatchResult> refused =
                scene.tracker.execute(
                        List.of(
                                new org.fuin.porelo.issues.api.command.Batch(
                                        new BatchId("o"),
                                        List.of(
                                                new Command.SetField(
                                                        new CommandId("o"),
                                                        new IssueRef("other-org/lib#5"),
                                                        PRIORITY,
                                                        new FieldValue.Option("High"))))),
                        java.time.Duration.ofMinutes(5));
        final List<BatchResult> written = set(new FieldValue.Option("High"));

        assertThat(scene.rest.calls("issueFields"))
                .as("the other organization's fields read")
                .extracting(call -> call.arguments().getFirst())
                .contains("other-org");
        assertThat(invalid(refused))
                .as("the other organization's issue refused before sending: it has no Priority")
                .contains("Priority");
        assertThat(commands(written))
                .as("the project's own issue still set from the cache")
                .allMatch(CommandResult.Done.class::isInstance);
    }

    private static String invalid(final List<BatchResult> written) {
        final BatchResult result = written.getFirst();
        final String failure =
                switch (result) {
                    case BatchResult.NotWritten not -> String.valueOf(not.why());
                    case BatchResult.Written done -> done.commands().toString();
                    default -> result.toString();
                };
        assertThat(failure).as("refused as invalid").contains("Invalid");
        return failure;
    }

    @Test
    void aPriorityIsReadAsAnOptionOfTheOrganizationsField() {
        // Harm: the planner shows Priority as free text and cannot offer its options.
        board();

        assertThat(
                        whole.issues().stream()
                                .filter(issue -> issue.ref().equals(seven()))
                                .findFirst()
                                .orElseThrow()
                                .fields()
                                .get(PRIORITY))
                .as("Priority as the whole read answers it")
                .isEqualTo(new FieldValue.Option("Low"));
    }

    private List<BatchResult> set(final FieldValue value) {
        return scene.tracker.execute(
                List.of(
                        new org.fuin.porelo.issues.api.command.Batch(
                                new BatchId("p"),
                                List.of(
                                        new Command.SetField(
                                                new CommandId("s"), seven(), PRIORITY, value)))),
                java.time.Duration.ofMinutes(5));
    }

    private static IssueField priority(final String... options) {
        final List<IssueFieldOptionsInner> listed = new java.util.ArrayList<>();
        for (int at = 0; at < options.length; at++) {
            listed.add(
                    Models.of(
                            IssueFieldOptionsInner.class,
                            "id",
                            (long) at + 1,
                            "name",
                            options[at]));
        }
        return Models.of(
                IssueField.class,
                "id",
                31L,
                "name",
                "Priority",
                "dataType",
                IssueField.DataTypeEnum.SINGLE_SELECT,
                "options",
                listed);
    }

    private static IssueRef seven() {
        return new IssueRef(TrackerScene.REPOSITORY + "#7");
    }

    private List<IssuesUpdateRequestIssueFieldValuesInner> sent() {
        final List<FakeGitHub.Call> updates = scene.rest.calls("updateIssue");
        assertThat(updates).as("one update sent").hasSize(1);
        final IssuesUpdateRequest request =
                (IssuesUpdateRequest) updates.getFirst().arguments().get(1);
        return request.issueFieldValues();
    }

    private List<String> restMethods() {
        return scene.rest.calls.stream().map(FakeGitHub.Call::method).toList();
    }

    private List<String> projectMethods() {
        return scene.projects.calls.stream().map(FakeGitHub.Call::method).toList();
    }

    private static List<CommandResult> commands(final List<BatchResult> written) {
        assertThat(written.getFirst()).as("written").isInstanceOf(BatchResult.Written.class);
        return ((BatchResult.Written) written.getFirst()).commands();
    }

    private static Issue answered(final List<BatchResult> written) {
        return ((BatchResult.Written) written.getFirst())
                .issues().stream()
                        .filter(issue -> issue.ref().equals(seven()))
                        .findFirst()
                        .orElseThrow();
    }
}
