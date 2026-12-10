package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldOptionsInner;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestIssueFieldValuesInner;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.junit.jupiter.api.Test;

/** The organization issue field values an update sends for an issue the cache does not hold. */
class IssueFieldUpdatesTest {

    @Test
    void aValueSetKeepsEveryOtherValueTheIssueHoldsAndAClearDropsItsOwn() {
        // Harm: GitHub replaces every issue field value, so one not sent back is cleared for good.
        final Issue held = holding(text(50L, "keep me"), text(51L, "clear me"));

        final List<IssuesUpdateRequestIssueFieldValuesInner> sent =
                IssueFieldUpdates.fieldValues(
                        List.of(priority(), textField(51L, "Note")),
                        held,
                        Map.of("Priority", "High", "Note", ""));

        assertThat(sent)
                .as("the held text sent back, the option set, the cleared one left out")
                .extracting(
                        IssuesUpdateRequestIssueFieldValuesInner::fieldId,
                        IssuesUpdateRequestIssueFieldValuesInner::value)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(50L, "keep me"),
                        org.assertj.core.groups.Tuple.tuple(31L, "High"));
    }

    @Test
    void aHeldValueThatCannotBeSentBackRefusesTheChangeRatherThanClearIt() {
        // Harm: a multi-select GitHub holds is cleared by an update that cannot name it.
        final Issue held =
                holding(
                        Models.of(
                                IssueFieldValue.class,
                                "issueFieldId",
                                40L,
                                "dataType",
                                IssueFieldValue.DataTypeEnum.MULTI_SELECT));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                IssueFieldUpdates.fieldValues(
                                        List.of(priority()), held, Map.of("Priority", "High")));

        assertThat(refused).as("refused before anything is sent").isNotNull();
        assertThat(refused.field()).as("naming the field set").isEqualTo("Priority");
    }

    @Test
    void anOptionTheFieldLacksIsRefusedNamingTheField() {
        // Harm: a value GitHub cannot hold sent, and refused there after other parts were written.
        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                IssueFieldUpdates.fieldValues(
                                        List.of(priority()),
                                        holding(),
                                        Map.of("Priority", "Urgent")));

        assertThat(refused).as("refused before anything is sent").isNotNull();
        assertThat(refused.field()).as("naming the field").isEqualTo("Priority");
    }

    private static Issue holding(final IssueFieldValue... values) {
        return Models.of(
                Issue.class, "nodeId", "I_7", "number", 7, "issueFieldValues", List.of(values));
    }

    private static IssueFieldValue text(final long field, final String value) {
        return Models.of(
                IssueFieldValue.class,
                "issueFieldId",
                field,
                "dataType",
                IssueFieldValue.DataTypeEnum.TEXT,
                "value",
                value);
    }

    private static IssueField textField(final long id, final String name) {
        return Models.of(
                IssueField.class, "id", id, "name", name, "dataType", IssueField.DataTypeEnum.TEXT);
    }

    private static IssueField priority() {
        return Models.of(
                IssueField.class,
                "id",
                31L,
                "name",
                "Priority",
                "dataType",
                IssueField.DataTypeEnum.SINGLE_SELECT,
                "options",
                List.of(
                        Models.of(IssueFieldOptionsInner.class, "id", 1L, "name", "High"),
                        Models.of(IssueFieldOptionsInner.class, "id", 2L, "name", "Low")));
    }
}
