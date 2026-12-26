package org.fuin.porelo.issues.api.model;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * An issue as the tracker holds it, with its values on the board.
 *
 * @param ref the id people see and every call names it by
 * @param sortKey the text that puts it in the order people of the tracker expect, compared
 *     character by character: 1 to 200 printable ASCII characters. For sorting alone; it need not
 *     be unique
 * @param shortName the shortest form in which people of the tracker name it inside the project, the
 *     {@code ref} where there is none: one line of 1 to 200 characters. For showing alone; it need
 *     not be unique
 * @param mention how a commit message names it so that the tracker finds it: 1 to 200 printable
 *     ASCII characters without a space, no {@code -} first and no {@code ..}
 * @param url its address for a person
 * @param scope where it is kept
 * @param version the token of this reading, for an expectation
 * @param updated when it last changed
 * @param created when it was created; null where the tracker has not said yet
 * @param author who made it, or null where the tracker does not say
 * @param title its title
 * @param body its text
 * @param type its issue type, or null for none
 * @param open whether it is open
 * @param closed when it was last closed, or null while open
 * @param closeReason why it was closed, or null while open or where the tracker keeps no reason
 * @param assignees the accounts it is assigned to
 * @param labels its labels, by name
 * @param parent the issue it is a part of, or null
 * @param children its own parts, in their order
 * @param blockedBy the issues it waits on
 * @param onBoard whether it is an item of the board
 * @param archived whether it is archived on the board
 * @param column its column, or null off the board or in no column
 * @param movesTo the columns a {@code MoveTo} may name from here, in the board's order
 * @param fields its board field values, a field without a value left out
 * @param fieldsSet when each board field was last set, a field left out where the tracker does not
 *     say; the column's time under {@link #COLUMN}
 */
public record Issue(
        IssueRef ref,
        String sortKey,
        String shortName,
        String mention,
        URI url,
        ScopeRef scope,
        Version version,
        Instant updated,
        @Nullable Instant created,
        @Nullable Author author,
        String title,
        String body,
        @Nullable String type,
        boolean open,
        @Nullable Instant closed,
        @Nullable CloseReason closeReason,
        List<String> assignees,
        List<String> labels,
        @Nullable IssueRef parent,
        List<IssueRef> children,
        List<IssueRef> blockedBy,
        boolean onBoard,
        boolean archived,
        @Nullable String column,
        List<String> movesTo,
        Map<FieldName, FieldValue> fields,
        Map<FieldName, Instant> fieldsSet) {

    /** The name {@link #fieldsSet} keeps the column's time under. */
    public static final FieldName COLUMN = new FieldName("Column");

    private static final Pattern SORT_KEY = Pattern.compile("[ -~]{1,200}");

    private static final Pattern SHORT_NAME =
            Pattern.compile("[^\\p{Cntrl}\\x{2028}\\x{2029}]{1,200}");

    private static final Pattern MENTION = Pattern.compile("(?!-)(?!.*\\.\\.)[!-~]{1,200}");

    /**
     * Copies the collections.
     *
     * @throws IllegalArgumentException when a sort key, short name or mention is none
     */
    public Issue {
        if (sortKey.isBlank() || !SORT_KEY.matcher(sortKey).matches()) {
            throw new IllegalArgumentException("a sort key is 1 to 200 printable characters");
        }
        if (shortName.isBlank() || !SHORT_NAME.matcher(shortName).matches()) {
            throw new IllegalArgumentException("a short name is one line of 1 to 200 characters");
        }
        if (!MENTION.matcher(mention).matches()) {
            throw new IllegalArgumentException(
                    "a mention is 1 to 200 printable characters without a space or \"..\"");
        }
        assignees = List.copyOf(assignees);
        labels = List.copyOf(labels);
        children = List.copyOf(children);
        blockedBy = List.copyOf(blockedBy);
        movesTo = List.copyOf(movesTo);
        fields = Map.copyOf(fields);
        fieldsSet = Map.copyOf(fieldsSet);
    }
}
