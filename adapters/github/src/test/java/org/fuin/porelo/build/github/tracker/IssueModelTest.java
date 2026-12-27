package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.junit.jupiter.api.Test;

class IssueModelTest {

    private static final FieldName STATUS = new FieldName("Status");

    private static final IssueModel.Board BOARD =
            new IssueModel.Board(
                    STATUS,
                    Map.of(
                            STATUS,
                            Field.Kind.SELECT,
                            new FieldName("Estimate"),
                            Field.Kind.NUMBER,
                            new FieldName("Due"),
                            Field.Kind.DATE),
                    List.of("Todo", "Done"));

    static TrackerIssue read(final String state, final Map<String, String> fields) {
        return new TrackerIssue(
                "acme/app#1",
                "https://github.com/acme/app/issues/1",
                "Title",
                "Body",
                state,
                List.of(),
                "Task",
                List.of("bug"),
                List.of("ann"),
                fields,
                Map.of(),
                null,
                List.of(),
                List.of(),
                "v1",
                "2026-12-09T10:00:00Z",
                "2026-12-01T09:00:00Z",
                "ann",
                TrackerIssue.Standing.MEMBER,
                false,
                "open".equals(state) ? null : "2026-12-09T11:00:00Z",
                Map.of("Status", "2026-12-09T09:00:00Z"),
                "https://github.com/acme/app",
                1L);
    }

    @Test
    void anIssuesBoardValuesAreTypedByTheBoardAndItsColumnStandsApart() {
        // Harm: a board value passed on as another kind, or the column taken for a field a write
        // then sets.
        final Issue issue =
                IssueModel.of(
                        read(
                                "open",
                                Map.of("Status", "Todo", "Estimate", "3", "Due", "2026-12-24")),
                        true,
                        BOARD);

        assertThat(issue.column()).as("the column apart").isEqualTo("Todo");
        assertThat(issue.fields())
                .as("each value of its field's kind, the column not among them")
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of(
                                new FieldName("Estimate"),
                                new FieldValue.Number(new BigDecimal("3")),
                                new FieldName("Due"),
                                new FieldValue.Date(LocalDate.parse("2026-12-24"))));
        assertThat(issue.fieldsSet())
                .as("the column's time under its own name")
                .containsKey(Issue.COLUMN);
        assertThat(issue.version())
                .as("the version is the fingerprint of the issue as made")
                .isEqualTo(Fingerprints.of(issue));
    }

    @Test
    void aClosedIssueCarriesItsReasonAndAnIssueOffTheBoardNoColumn() {
        // Harm: an issue closed as not planned shown as done, or one off the board given a column.
        final Issue closed =
                IssueModel.of(read("not planned", Map.of("Status", "Done")), false, BOARD);

        assertThat(closed.open()).as("closed").isFalse();
        assertThat(closed.closeReason()).as("its reason").isEqualTo(CloseReason.NOT_PLANNED);
        assertThat(closed.column()).as("off the board: no column").isNull();
        assertThat(closed.movesTo()).as("off the board: nowhere to move").isEmpty();
    }

    @Test
    void aValueNotOfItsFieldsKindIsRefusedNeverPassedOn() {
        // Harm: a misread number passed on as text and written back over the real value.
        assertThatThrownBy(
                        () -> IssueModel.of(read("open", Map.of("Estimate", "three")), true, BOARD))
                .as("refused, naming the field")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Estimate");
    }
}
