package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.Priority;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Which field a board's schema names as the priority. Harm: a caller sets an issue's priority in a
 * field that does not hold it, or to an option the field lacks.
 */
class SchemasTest {

    private static final FieldName FIELD = new FieldName("Priority");

    private static final List<String> ALL = List.of("Urgent", "High", "Medium", "Low");

    @Test
    void theProjectsOwnSelectStandsForEachWordItHasAnOptionFor() {
        assertThat(priority(List.of(select(ALL)), List.of()))
                .isEqualTo(new Priority(FIELD, "Urgent", "High", "Medium", "Low", null));
        assertThat(priority(List.of(select(List.of("Low", "Urgent", "Someday"))), List.of()))
                .as("a word without its option, and an option that is no word")
                .isEqualTo(new Priority(FIELD, "Urgent", null, null, "Low", null));
    }

    @Test
    void theOrganizationsFieldHoldsItWhereTheProjectHasNone() {
        assertThat(priority(List.of(), List.of(own("SINGLE_SELECT", ALL))))
                .isEqualTo(new Priority(FIELD, "Urgent", "High", "Medium", "Low", null));
    }

    @Test
    void theProjectsOwnComesBeforeTheOrganizations() {
        assertThat(priority(List.of(select(List.of("High"))), List.of(own("SINGLE_SELECT", ALL))))
                .isEqualTo(new Priority(FIELD, null, "High", null, null, null));
    }

    @Test
    void aFieldThatIsNoSingleSelectOrIsNotThereHoldsNone() {
        final BoardField text = new BoardField("Priority", BoardField.Kind.TEXT, List.of());
        assertThat(priority(List.of(), List.of())).as("no such field").isNull();
        assertThat(priority(List.of(), List.of(own("TEXT", List.of()))))
                .as("the organization's, a text")
                .isNull();
        assertThat(priority(List.of(text), List.of(own("SINGLE_SELECT", ALL))))
                .as("a write to the name reaches the project's text")
                .isNull();
    }

    private static @Nullable Priority priority(
            final List<BoardField> fields, final List<Cached.Field> own) {
        return Schemas.schema(fields, List.of(), own, true).priority();
    }

    private static BoardField select(final List<String> options) {
        return new BoardField("Priority", BoardField.Kind.SELECT, options);
    }

    private static Cached.Field own(final String type, final List<String> options) {
        return new Cached.Field("IF_1", 1, "Priority", type, options, options);
    }
}
