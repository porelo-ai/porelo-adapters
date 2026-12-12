package org.fuin.porelo.build.github.tracker;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The parts the cache keeps, in types its file's serializer writes without help: texts, numbers and
 * lists, never a type of the forge clients, so a change there never makes a file unreadable. Every
 * time is GitHub's own as an RFC 3339 text, but a cache time, which is the adapter's clock in
 * milliseconds.
 */
final class Cached {

    private Cached() {}

    /**
     * One issue, known by its node id.
     *
     * @param id Its node id.
     * @param repository Its repository, {@code owner/name}.
     * @param number Its number in the repository.
     * @param databaseId Its id in REST.
     * @param url Its address for a person.
     * @param title Its title.
     * @param body Its body, empty for none.
     * @param state {@code open} or {@code closed}.
     * @param stateReason GitHub's reason it was closed, lower case; null when open or not given.
     * @param type Its issue type; null for none.
     * @param labels Its labels.
     * @param assignees The logins it is assigned to.
     * @param author The login that opened it; null when GitHub does not say.
     * @param authorStanding How that login stands to the repository, a {@code
     *     TrackerIssue.Standing}'s name; null when GitHub does not say.
     * @param updatedAt GitHub's last change of it.
     * @param createdAt When GitHub made it; null where no read has said yet.
     * @param closedAt When GitHub last closed it; null while open.
     * @param comments Its count of comments.
     * @param own Its organization issue field values.
     * @param parent The node id of its parent; null for none.
     * @param blockedBy The node ids of the issues it is blocked by.
     * @param children The node ids of its sub-issues in GitHub's order, as last read or written; it
     *     orders the children the parent links name and never adds or drops one.
     * @param subIssues Its count of sub-issues as GitHub last gave it.
     * @param blockers Its count of blockers as GitHub last gave it.
     * @param outside Whether it lies outside the project's repositories and is kept only as a
     *     parent or a blocker of one inside.
     * @param at Its cache time: when its last change entered the cache.
     */
    record Issue(
            String id,
            String repository,
            int number,
            long databaseId,
            String url,
            String title,
            String body,
            String state,
            @Nullable String stateReason,
            @Nullable String type,
            List<String> labels,
            List<String> assignees,
            @Nullable String author,
            @Nullable String authorStanding,
            String updatedAt,
            @Nullable String createdAt,
            @Nullable String closedAt,
            int comments,
            List<Own> own,
            @Nullable String parent,
            List<String> blockedBy,
            List<String> children,
            int subIssues,
            int blockers,
            boolean outside,
            long at) {

        /** Copies the lists. */
        Issue {
            labels = List.copyOf(labels);
            assignees = List.copyOf(assignees);
            own = List.copyOf(own);
            blockedBy = List.copyOf(blockedBy);
            children = List.copyOf(children);
        }

        /**
         * {@return this issue with another cache time}
         *
         * @param time The cache time.
         */
        Issue at(final long time) {
            return new Issue(
                    id,
                    repository,
                    number,
                    databaseId,
                    url,
                    title,
                    body,
                    state,
                    stateReason,
                    type,
                    labels,
                    assignees,
                    author,
                    authorStanding,
                    updatedAt,
                    createdAt,
                    closedAt,
                    comments,
                    own,
                    parent,
                    blockedBy,
                    children,
                    subIssues,
                    blockers,
                    outside,
                    time);
        }

        /**
         * {@return this issue without what moves no version: its times of change and making, its
         * comments and its cache time}
         */
        Issue quiet() {
            return new Issue(
                    id,
                    repository,
                    number,
                    databaseId,
                    url,
                    title,
                    body,
                    state,
                    stateReason,
                    type,
                    labels,
                    assignees,
                    author,
                    authorStanding,
                    "",
                    null,
                    closedAt,
                    0,
                    own,
                    parent,
                    blockedBy,
                    children,
                    subIssues,
                    blockers,
                    outside,
                    0);
        }

        /** {@return its reference, {@code owner/name#number}} */
        String reference() {
            return repository + "#" + number;
        }
    }

    /**
     * One organization issue field value of an issue, kept raw, so a write sends it back as held.
     *
     * @param fieldId The field's id.
     * @param name The field's name.
     * @param dataType GitHub's data type of the field, such as {@code SINGLE_SELECT}.
     * @param optionId A single select value's option id; null for another kind.
     * @param text The value as text: a single select's option name, a number, a date's day or a
     *     text.
     */
    record Own(
            String fieldId,
            String name,
            String dataType,
            @Nullable String optionId,
            @Nullable String text) {}

    /**
     * One item of the GitHub project.
     *
     * @param id The item's id.
     * @param issue The node id of its issue.
     * @param archived Whether GitHub archived it.
     * @param updatedAt The item's {@code updatedAt} as GitHub gave it.
     * @param values Its project field values.
     */
    record Item(String id, String issue, boolean archived, String updatedAt, List<Value> values) {

        /** Copies the values. */
        Item {
            values = List.copyOf(values);
        }
    }

    /**
     * One project field value of an item.
     *
     * @param fieldId The field's id.
     * @param optionId A single select value's option id; null for another kind.
     * @param text The value as text: a single select's option name, a text, a date or an
     *     iteration's title.
     * @param number A number value; null for another kind.
     * @param updatedAt When GitHub last set it; null when GitHub gives none.
     */
    record Value(
            String fieldId,
            @Nullable String optionId,
            @Nullable String text,
            @Nullable Double number,
            @Nullable String updatedAt) {}

    /**
     * One field with its options, of the GitHub project or of the organization's issue fields.
     *
     * @param id Its node id.
     * @param databaseId Its number, as REST names it; 0 where GitHub gives none.
     * @param name Its name.
     * @param dataType GitHub's data type.
     * @param optionNames A single select's option names, in GitHub's order.
     * @param optionIds The option ids, in the order of the names.
     */
    record Field(
            String id,
            long databaseId,
            String name,
            String dataType,
            List<String> optionNames,
            List<String> optionIds) {

        /** Copies the lists and requires one id per name. */
        Field {
            optionNames = List.copyOf(optionNames);
            optionIds = List.copyOf(optionIds);
            if (optionNames.size() != optionIds.size()) {
                throw new IllegalArgumentException("Expected one option id per option name");
            }
        }
    }

    /**
     * What the last quick check saw of a repository.
     *
     * @param repository The repository, {@code owner/name}.
     * @param openCount Its count of open issues.
     * @param newest The {@code updatedAt} of its newest issue of any state; null for none.
     */
    record Repository(String repository, int openCount, @Nullable String newest) {}

    /**
     * An issue that left the cache since the last hard refresh.
     *
     * @param id Its node id.
     * @param reference Its reference, {@code owner/name#number}.
     * @param at The cache time it left.
     */
    record Left(String id, String reference, long at) {}

    /**
     * The whole cache, as its file holds it.
     *
     * @param projectId The GitHub project's node id.
     * @param projectUpdatedAt The project's {@code updatedAt} as the cache last saw it.
     * @param itemCount The project's count of items as the cache last saw it.
     * @param itemsComparedAt When the cache's items were last compared with GitHub's, in
     *     milliseconds of the adapter's clock.
     * @param fields The project's fields, in GitHub's order.
     * @param issueFields The organization's issue field definitions.
     * @param repositories What the last quick check saw of each repository of the project.
     * @param issues The issues, the outside ones among them.
     * @param items The project's items, in its order.
     * @param left The issues that left since the last hard refresh.
     * @param readAgain The node ids of the issues to read again after an unclear answer.
     * @param hardRefreshAt The cache time of the last hard refresh; 0 when none was made.
     * @param lastStamped The latest cache time given to a change.
     * @param lastHandedOut The latest cache time handed out in a change token.
     * @param cacheId Names this cache in its tokens, made anew by every hard refresh, so a token of
     *     another cache, or of one dropped and read anew, is never placed in it.
     */
    record State(
            String projectId,
            String projectUpdatedAt,
            int itemCount,
            long itemsComparedAt,
            List<Field> fields,
            List<Field> issueFields,
            List<Repository> repositories,
            List<Issue> issues,
            List<Item> items,
            List<Left> left,
            List<String> readAgain,
            long hardRefreshAt,
            long lastStamped,
            long lastHandedOut,
            String cacheId) {

        /** Copies the lists. */
        State {
            fields = List.copyOf(fields);
            issueFields = List.copyOf(issueFields);
            repositories = List.copyOf(repositories);
            issues = List.copyOf(issues);
            items = List.copyOf(items);
            left = List.copyOf(left);
            readAgain = List.copyOf(readAgain);
        }

        /** {@return a cache that holds nothing yet} */
        static State empty() {
            return new State(
                    "",
                    "1970-01-01T00:00:00Z",
                    0,
                    0,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    0,
                    0,
                    0,
                    "");
        }
    }
}
