package org.fuin.porelo.issues.api;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An issue to create in a scope; the members as in {@link TrackerIssue}, each set where given.
 *
 * @param title Its one line.
 * @param body Its Markdown text.
 * @param type The tracker's issue type; {@code null} for the tracker's default.
 * @param labels Its labels.
 * @param assignees The logins to assign it to.
 * @param fields Its other values by name, each as text.
 * @param parent The issue it is a sub-issue of; {@code null} for none.
 * @param blockedBy The issues it waits for.
 * @param board The scope of the board to place it on, where the tracker keeps boards apart; {@code
 *     null} for none.
 */
public record NewIssue(
        String title,
        String body,
        @Nullable String type,
        List<String> labels,
        List<String> assignees,
        Map<String, String> fields,
        @Nullable String parent,
        List<String> blockedBy,
        @Nullable String board) {

    /**
     * Refuses a missing title or body and copies the lists and the fields.
     *
     * @param title The title.
     * @param body The body.
     * @param type The type, or {@code null}.
     * @param labels The labels.
     * @param assignees The assignees.
     * @param fields The fields.
     * @param parent The parent, or {@code null}.
     * @param blockedBy The issues it waits for.
     * @param board The board's scope, or {@code null}.
     */
    public NewIssue {
        Answers.required(title, "title");
        if (body == null) {
            throw new IllegalArgumentException("body is missing");
        }
        labels = Answers.list(labels, "labels");
        assignees = Answers.list(assignees, "assignees");
        fields = Map.copyOf(fields);
        blockedBy = Answers.list(blockedBy, "blockedBy");
    }
}
