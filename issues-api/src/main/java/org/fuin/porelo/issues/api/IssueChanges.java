package org.fuin.porelo.issues.api;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The members of an issue an edit sets: each one given is replaced whole, each {@code null} stays.
 * In {@code fields} each name given is set, a name given with {@code ""} is cleared, and a name
 * left out stays; {@code parent} {@code ""} takes the issue from its parent.
 *
 * @param title Its new title.
 * @param body Its new Markdown text.
 * @param state The state to move it to, one of its transitions.
 * @param type Its new type.
 * @param labels Its labels.
 * @param assignees Its assignees.
 * @param fields The fields to set or clear.
 * @param parent Its new parent, or {@code ""} for none.
 * @param children Its sub-issues.
 * @param blockedBy The issues it waits for.
 */
public record IssueChanges(
        @Nullable String title,
        @Nullable String body,
        @Nullable String state,
        @Nullable String type,
        @Nullable List<String> labels,
        @Nullable List<String> assignees,
        @Nullable Map<String, String> fields,
        @Nullable String parent,
        @Nullable List<String> children,
        @Nullable List<String> blockedBy) {

    /**
     * Copies the lists and the fields that are given.
     *
     * @param title The title, or {@code null}.
     * @param body The body, or {@code null}.
     * @param state The state, or {@code null}.
     * @param type The type, or {@code null}.
     * @param labels The labels, or {@code null}.
     * @param assignees The assignees, or {@code null}.
     * @param fields The fields, or {@code null}.
     * @param parent The parent, or {@code null}.
     * @param children The children, or {@code null}.
     * @param blockedBy The issues it waits for, or {@code null}.
     */
    public IssueChanges {
        labels = labels == null ? null : List.copyOf(labels);
        assignees = assignees == null ? null : List.copyOf(assignees);
        fields = fields == null ? null : Map.copyOf(fields);
        children = children == null ? null : List.copyOf(children);
        blockedBy = blockedBy == null ? null : List.copyOf(blockedBy);
    }
}
