package org.fuin.porelo.build.github.tracker;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.model.Author;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.model.Version;
import org.jspecify.annotations.Nullable;

/**
 * An issue as the GitHub reads answer it, made into the interface's {@link Issue}: its board values
 * typed by the board's fields, its column apart from them, and its version from {@link
 * Fingerprints}, so every view that read the same issue answers the same version.
 */
final class IssueModel {

    /** The state the reads give an open issue. */
    private static final String OPEN = "open";

    /** The state the reads give an issue closed as not planned or as a duplicate. */
    private static final String NOT_PLANNED = "not planned";

    private IssueModel() {}

    /**
     * The board as far as an issue's values need it.
     *
     * @param column The field whose options are the board's columns; null where it has none.
     * @param kinds Each board field's kind, by name.
     * @param columns The board's columns in order, which an issue on it may move to.
     */
    record Board(
            @Nullable FieldName column, Map<FieldName, Field.Kind> kinds, List<String> columns) {

        /** Copies the collections. */
        Board {
            kinds = Map.copyOf(kinds);
            columns = List.copyOf(columns);
        }
    }

    /**
     * Makes one issue.
     *
     * @param read The issue as the reads answer it.
     * @param onBoard Whether it is an item of the board.
     * @param board The board's fields.
     * @return The issue, with its version.
     * @throws IllegalStateException When a board value does not fit its field's kind: an answer
     *     read wrong is never passed on as another value.
     */
    static Issue of(final TrackerIssue read, final boolean onBoard, final Board board) {
        final Map<FieldName, FieldValue> fields = new LinkedHashMap<>();
        @Nullable String column = null;
        for (final Map.Entry<String, String> value : read.fields().entrySet()) {
            final FieldName name = new FieldName(value.getKey());
            if (name.equals(board.column())) {
                column = value.getValue();
            } else {
                // The issue's own field says its kind, whatever definitions were read before.
                final Field.@Nullable Kind own = read.fieldKinds().get(value.getKey());
                fields.put(
                        name,
                        typed(name, value.getValue(), own != null ? own : board.kinds().get(name)));
            }
        }
        final Map<FieldName, Instant> set = new LinkedHashMap<>();
        for (final Map.Entry<String, String> when : read.fieldsSet().entrySet()) {
            final FieldName name = new FieldName(when.getKey());
            set.put(
                    name.equals(board.column()) ? Issue.COLUMN : name,
                    Instant.parse(when.getValue()));
        }
        final boolean open = OPEN.equals(read.state());
        final @Nullable String closed = read.closed();
        final @Nullable String created = read.created();
        final @Nullable String parent = read.parent();
        final Issue unversioned =
                new Issue(
                        new IssueRef(read.reference()),
                        // The tracker's edge names the issue for its board.
                        BoardNames.UNNAMED,
                        BoardNames.UNNAMED,
                        BoardNames.UNNAMED,
                        URI.create(read.url()),
                        new ScopeRef(read.scope()),
                        new Version("unset"),
                        Instant.parse(read.updated()),
                        created == null ? null : Instant.parse(created),
                        author(read),
                        read.title(),
                        read.body(),
                        read.type(),
                        open,
                        closed == null ? null : Instant.parse(closed),
                        open
                                ? null
                                : NOT_PLANNED.equals(read.state())
                                        ? CloseReason.NOT_PLANNED
                                        : CloseReason.COMPLETED,
                        read.assignees(),
                        read.labels(),
                        parent == null ? null : new IssueRef(parent),
                        refs(read.children()),
                        refs(read.blockedBy()),
                        onBoard,
                        Boolean.TRUE.equals(read.archived()),
                        onBoard ? column : null,
                        onBoard ? board.columns() : List.of(),
                        fields,
                        set);
        return withVersion(unversioned, Fingerprints.of(unversioned));
    }

    /**
     * Answers an issue as archived or not on the board; its version stays, since none covers that.
     *
     * @param issue The issue.
     * @param archived Whether GitHub holds an archived item of it.
     * @return It.
     */
    static Issue archived(final Issue issue, final boolean archived) {
        return with(issue, issue.version(), archived);
    }

    private static Issue withVersion(final Issue i, final Version version) {
        return with(i, version, i.archived());
    }

    private static Issue with(final Issue i, final Version version, final boolean archived) {
        return new Issue(
                i.ref(),
                i.sortKey(),
                i.shortName(),
                i.mention(),
                i.url(),
                i.scope(),
                version,
                i.updated(),
                i.created(),
                i.author(),
                i.title(),
                i.body(),
                i.type(),
                i.open(),
                i.closed(),
                i.closeReason(),
                i.assignees(),
                i.labels(),
                i.parent(),
                i.children(),
                i.blockedBy(),
                i.onBoard(),
                archived,
                i.column(),
                i.movesTo(),
                i.fields(),
                i.fieldsSet());
    }

    private static @Nullable Author author(final TrackerIssue read) {
        return author(read.author(), read.authorStanding());
    }

    /**
     * Makes an author of what a read says, one whose standing GitHub does not say as of none.
     *
     * @param login The login, or null where GitHub names no account.
     * @param standing How it stands to the repository, or null.
     * @return The author, or null without a login.
     */
    static @Nullable Author author(
            final @Nullable String login, final TrackerIssue.@Nullable Standing standing) {
        if (login == null) {
            return null;
        }
        return new Author(
                login,
                standing == null ? Author.Standing.NONE : Author.Standing.valueOf(standing.name()));
    }

    private static List<IssueRef> refs(final List<String> refs) {
        return refs.stream().map(IssueRef::new).toList();
    }

    private static FieldValue typed(
            final FieldName name, final String text, final Field.@Nullable Kind kind) {
        try {
            return switch (kind == null ? Field.Kind.TEXT : kind) {
                case TEXT -> new FieldValue.Text(text);
                case NUMBER -> new FieldValue.Number(new BigDecimal(text));
                case SELECT -> new FieldValue.Option(text);
                case DATE -> new FieldValue.Date(LocalDate.parse(text));
                case ITERATION -> new FieldValue.Iteration(text);
            };
        } catch (final NumberFormatException | DateTimeParseException e) {
            throw new IllegalStateException(
                    "The board's field " + name.value() + " holds a value not of its kind " + kind,
                    e);
        }
    }
}
