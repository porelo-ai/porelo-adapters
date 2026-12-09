package org.fuin.porelo.build.github.tracker;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.model.Capability;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.Schema;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.jspecify.annotations.Nullable;

/**
 * A GitHub project's board as the interface names it: its columns are the options of the project's
 * single select {@code Status}, the field GitHub's board view groups by, and every other field of a
 * kind the interface knows is a board field.
 */
final class Schemas {

    /** The field whose options are a GitHub board's columns. */
    static final FieldName COLUMN = new FieldName("Status");

    /** What GitHub offers of what a tracker may lack: all of it. */
    static final Set<Capability> CAPABILITIES = EnumSet.allOf(Capability.class);

    /**
     * GitHub's longest texts: a title of 256 characters, a body and a comment of 65,536, as its API
     * refuses anything longer.
     */
    static final Schema.Limits LIMITS = new Schema.Limits(256, 65_536, 65_536);

    private Schemas() {}

    /**
     * The board's facts an issue's values are read by.
     *
     * @param fields The board's fields, as a board read's first page answers them.
     * @return The board.
     */
    static IssueModel.Board board(final List<BoardField> fields) {
        final Map<FieldName, Field.Kind> kinds = new LinkedHashMap<>();
        @Nullable FieldName column = null;
        List<String> columns = List.of();
        for (final BoardField field : fields) {
            final FieldName name = new FieldName(field.name());
            kinds.put(name, kind(field.kind()));
            if (name.equals(COLUMN) && field.kind() == BoardField.Kind.SELECT) {
                column = name;
                columns = field.options();
            }
        }
        return new IssueModel.Board(column, kinds, columns);
    }

    /**
     * The board's facts from its fields as read alone, named as a board read names them.
     *
     * @param read The project's fields.
     * @return The board.
     */
    static IssueModel.Board board(final ProjectFieldsRead read) {
        final List<BoardField> fields = new ArrayList<>();
        read.fields()
                .forEach(
                        (name, field) -> {
                            final BoardField.@Nullable Kind kind = kind(field.dataType());
                            if (kind != null) {
                                fields.add(
                                        new BoardField(
                                                name,
                                                kind,
                                                kind == BoardField.Kind.SELECT
                                                        ? List.copyOf(field.options().keySet())
                                                        : List.of()));
                            }
                        });
        return board(fields);
    }

    /** GitHub's data types the interface has a kind for; the rest are no board field of it. */
    private static BoardField.@Nullable Kind kind(final String dataType) {
        return switch (dataType) {
            case "TEXT" -> BoardField.Kind.TEXT;
            case "NUMBER" -> BoardField.Kind.NUMBER;
            case "SINGLE_SELECT" -> BoardField.Kind.SELECT;
            case "DATE" -> BoardField.Kind.DATE;
            case "ITERATION" -> BoardField.Kind.ITERATION;
            default -> null;
        };
    }

    /**
     * The board's schema.
     *
     * @param fields The board's fields.
     * @param issues The board's issues, whose repositories are its scopes and whose types are the
     *     types it uses.
     * @return The schema.
     */
    static Schema schema(final List<BoardField> fields, final List<TrackerIssue> issues) {
        final List<String> columns = new ArrayList<>();
        final List<Field> others = new ArrayList<>();
        for (final BoardField field : fields) {
            if (field.name().equals(COLUMN.value()) && field.kind() == BoardField.Kind.SELECT) {
                columns.addAll(field.options());
            } else {
                others.add(
                        new Field(
                                new FieldName(field.name()), kind(field.kind()), field.options()));
            }
        }
        final Set<String> types = new TreeSet<>();
        for (final TrackerIssue issue : issues) {
            final @Nullable String type = issue.type();
            if (type != null) {
                types.add(type);
            }
        }
        return new Schema(
                columns, others, List.copyOf(types), scopes(issues), CAPABILITIES, LIMITS);
    }

    /**
     * The repositories the board's issues are kept in, in the order first met.
     *
     * @param issues The board's issues.
     * @return Their scopes.
     */
    static List<ScopeRef> scopes(final List<TrackerIssue> issues) {
        final Set<String> seen = new java.util.LinkedHashSet<>();
        for (final TrackerIssue issue : issues) {
            seen.add(issue.scope());
        }
        return seen.stream().map(ScopeRef::new).toList();
    }

    private static Field.Kind kind(final BoardField.Kind kind) {
        return switch (kind) {
            case TEXT -> Field.Kind.TEXT;
            case NUMBER -> Field.Kind.NUMBER;
            case SELECT -> Field.Kind.SELECT;
            case DATE -> Field.Kind.DATE;
            case ITERATION -> Field.Kind.ITERATION;
        };
    }
}
