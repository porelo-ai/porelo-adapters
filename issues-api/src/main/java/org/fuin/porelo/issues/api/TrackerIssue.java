package org.fuin.porelo.issues.api;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.issues.api.model.Field;
import org.jspecify.annotations.Nullable;

/**
 * One issue as an issue tracker holds it, as the issues service answers it.
 *
 * @param reference The tracker's own text for the issue; never parsed by Porelo.
 * @param url Its https address for a person.
 * @param title Its one line.
 * @param body Its Markdown text, {@code ""} when it has none.
 * @param state The tracker's own workflow name.
 * @param transitions The states an edit may move it to from here, in the tracker's order.
 * @param type The tracker's issue type; {@code null} where it keeps none.
 * @param labels Its labels, in the tracker's order.
 * @param assignees The logins it is assigned to, in the tracker's order.
 * @param fields Its other values by their name at the tracker or on the board, each as text.
 * @param fieldKinds The kinds of those of them that are the issue's own and not a board's, by the
 *     same name; one left out is of the kind the board's field has.
 * @param parent The reference of the issue it is a sub-issue of; {@code null} for none.
 * @param children The references of its sub-issues, in the tracker's order.
 * @param blockedBy The references of the issues it waits for.
 * @param version An opaque token that changes with every change to it.
 * @param updated When it last changed, an RFC 3339 time in UTC ending in {@code Z}.
 * @param created When it was created, an RFC 3339 time in UTC ending in {@code Z}; {@code null}
 *     where the tracker has not said yet.
 * @param author The login that opened it; {@code null} where the tracker does not say.
 * @param authorStanding How that account stands to the scope; {@code null} where the tracker does
 *     not say.
 * @param archived Whether it is archived on the scope's board; {@code null} where the tracker keeps
 *     no board apart or it is not on the board.
 * @param closed When it was last closed, an RFC 3339 time in UTC; {@code null} while open.
 * @param fieldsSet For each field, when it was last set; a field left out where the tracker does
 *     not say.
 * @param scope The container it lives in, written as a scope is written.
 * @param number The tracker's own number for it; {@code null} where it has none.
 */
public record TrackerIssue(
        String reference,
        String url,
        String title,
        String body,
        String state,
        List<String> transitions,
        @Nullable String type,
        List<String> labels,
        List<String> assignees,
        Map<String, String> fields,
        Map<String, Field.Kind> fieldKinds,
        @Nullable String parent,
        List<String> children,
        List<String> blockedBy,
        String version,
        String updated,
        @Nullable String created,
        @Nullable String author,
        @Nullable Standing authorStanding,
        @Nullable Boolean archived,
        @Nullable String closed,
        Map<String, String> fieldsSet,
        String scope,
        @Nullable Long number) {

    /** How an issue's author stands to its scope. */
    public enum Standing {
        /** The scope's owner. */
        OWNER,
        /** A member of the scope's organization. */
        MEMBER,
        /** A collaborator on the scope. */
        COLLABORATOR,
        /** One who contributed to the scope before. */
        CONTRIBUTOR,
        /** None of these. */
        NONE
    }

    /**
     * Refuses a missing member and copies the lists and the fields.
     *
     * @param reference The reference.
     * @param url The address.
     * @param title The title.
     * @param body The body.
     * @param state The state.
     * @param transitions The states it may move to.
     * @param type The type, or {@code null}.
     * @param labels The labels.
     * @param assignees The assignees.
     * @param fields The fields.
     * @param fieldKinds The kinds of the issue's own fields.
     * @param parent The parent, or {@code null}.
     * @param children The children.
     * @param blockedBy The issues it waits for.
     * @param version The change token.
     * @param updated When it last changed.
     * @param created When it was created, or {@code null}.
     * @param author The author, or {@code null}.
     * @param authorStanding The author's standing, or {@code null}.
     * @param archived Whether it is archived on the board, or {@code null}.
     * @param closed When it was closed, or {@code null}.
     * @param fieldsSet When each field was set.
     * @param scope Its container.
     * @param number Its number, or {@code null}.
     */
    public TrackerIssue {
        Answers.required(reference, "reference");
        Answers.required(url, "url");
        Answers.required(title, "title");
        Answers.required(state, "state");
        Answers.required(version, "version");
        Answers.required(updated, "updated");
        Answers.required(scope, "scope");
        fieldsSet = Map.copyOf(fieldsSet);
        if (body == null) {
            throw new IllegalArgumentException("body is missing");
        }
        transitions = Answers.list(transitions, "transitions");
        labels = Answers.list(labels, "labels");
        assignees = Answers.list(assignees, "assignees");
        fields = Map.copyOf(fields);
        fieldKinds = Map.copyOf(fieldKinds);
        children = Answers.list(children, "children");
        blockedBy = Answers.list(blockedBy, "blockedBy");
    }
}
