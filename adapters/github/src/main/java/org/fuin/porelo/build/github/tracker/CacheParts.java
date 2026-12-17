package org.fuin.porelo.build.github.tracker;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.IssueLabelsInner;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.jspecify.annotations.Nullable;

/**
 * Turns GitHub's answers into the cache's parts. A parent or a blocker is named by its node id;
 * what REST names by its address is left for the reader to resolve.
 */
final class CacheParts {

    /** The API address of an issue, which REST names a parent by. */
    private static final Pattern ISSUE_URL =
            Pattern.compile(".*/repos/([^/]+)/([^/]+)/issues/(\\d+)/?$");

    private CacheParts() {}

    /**
     * Writes one of GitHub's times as the cache keeps it.
     *
     * @param time The time.
     * @return It in RFC 3339, UTC, to the second.
     */
    static String time(final Instant time) {
        return time.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static @Nullable String time(final @Nullable OffsetDateTime time) {
        return time == null ? null : time(time.toInstant());
    }

    /** {@return whether an issue as REST lists it counts any blocker or sub-issue} */
    static boolean linked(final Issue issue) {
        final var summary = issue.issueDependenciesSummary();
        final var subIssues = issue.subIssuesSummary();
        return (subIssues != null && subIssues.total() > 0)
                || (summary != null && summary.totalBlockedBy() > 0);
    }

    /**
     * An issue as REST lists it, without its parent and blockers, which the reader adds.
     *
     * @param issue The issue.
     * @param repository Its repository, {@code owner/name}.
     * @param definitions The organization's issue field definitions, by which a value's kind and
     *     name are read when the value names none.
     * @return It.
     */
    static Cached.Issue of(
            final Issue issue, final String repository, final List<Cached.Field> definitions) {
        final List<String> labels = new ArrayList<>();
        for (final IssueLabelsInner label : issue.labels()) {
            final @Nullable String name = label.name();
            if (name != null) {
                labels.add(name);
            }
        }
        final List<String> assignees = new ArrayList<>();
        final @Nullable List<SimpleUser> given = issue.assignees();
        if (given != null) {
            given.forEach(user -> assignees.add(user.login()));
        }
        final @Nullable SimpleUser user = issue.user();
        final var summary = issue.issueDependenciesSummary();
        final var subIssues = issue.subIssuesSummary();
        final var type = issue.type();
        final var reason = issue.stateReason();
        return new Cached.Issue(
                issue.nodeId(),
                repository,
                issue.number(),
                issue.id(),
                issue.htmlUrl().toString(),
                issue.title(),
                Objects.requireNonNullElse(issue.body(), ""),
                "open".equals(issue.state()) ? "open" : "closed",
                reason == null ? null : reason.name().toLowerCase(Locale.ROOT),
                type == null ? null : type.name(),
                labels,
                assignees,
                user == null ? null : user.login(),
                standing(issue.authorAssociation()),
                time(issue.updatedAt().toInstant()),
                time(issue.createdAt().toInstant()),
                time(issue.closedAt()),
                issue.comments(),
                own(issue.issueFieldValues(), definitions),
                null,
                List.of(),
                List.of(),
                subIssues == null ? 0 : subIssues.total(),
                summary == null ? 0 : summary.totalBlockedBy(),
                false,
                0);
    }

    /**
     * Names the issue a REST address names, as {@code owner/name#number}.
     *
     * @param url The address.
     * @return The reference; null when it names no issue.
     */
    static @Nullable String reference(final java.net.@Nullable URI url) {
        if (url == null) {
            return null;
        }
        final Matcher matcher = ISSUE_URL.matcher(url.toString());
        return matcher.matches()
                ? matcher.group(1) + "/" + matcher.group(2) + "#" + matcher.group(3)
                : null;
    }

    /**
     * An issue as GraphQL reads it, kept as one outside the project's repositories.
     *
     * @param issue The issue.
     * @param web The instance's web root, such as {@code https://github.com/}.
     * @return It.
     */
    static Cached.Issue outside(final GitHubGraphQl.BoardIssue issue, final String web) {
        final List<Cached.Own> own = new ArrayList<>();
        for (final GitHubGraphQl.IssueFieldOption option : issue.fieldOptions()) {
            own.add(new Cached.Own("", option.field(), "SINGLE_SELECT", null, option.option()));
        }
        final @Nullable Instant closedAt = issue.closedAt();
        final @Nullable String reason = issue.stateReason();
        final GitHubGraphQl.@Nullable IssueParent parent = issue.parent();
        return new Cached.Issue(
                issue.id(),
                issue.repository(),
                issue.number(),
                issue.databaseId(),
                web.replaceAll("/+$", "") + "/" + issue.repository() + "/issues/" + issue.number(),
                issue.title(),
                Objects.requireNonNullElse(issue.body(), ""),
                "OPEN".equals(issue.state()) ? "open" : "closed",
                reason == null ? null : reason.toLowerCase(Locale.ROOT),
                issue.issueType(),
                issue.labels(),
                issue.assignees(),
                issue.author(),
                issue.authorAssociation().isBlank()
                        ? null
                        : standingName(issue.authorAssociation()),
                time(issue.updatedAt()),
                null,
                closedAt == null ? null : time(closedAt),
                0,
                own,
                parent == null ? null : parent.id(),
                issue.blockedBy().nodes().stream().map(GitHubGraphQl.IssueRef::id).toList(),
                issue.subIssues().nodes().stream().map(GitHubGraphQl.IssueRef::id).toList(),
                issue.subIssues().totalCount(),
                issue.blockedBy().totalCount(),
                true,
                0);
    }

    /**
     * An item of the project with its values.
     *
     * @param item The item as GitHub read it.
     * @param values Its values, all of them.
     * @return It; null for a draft or a pull request.
     */
    static Cached.@Nullable Item item(
            final GitHubGraphQl.ProjectItem item, final List<GitHubGraphQl.ItemValue> values) {
        final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
        if (issue == null) {
            return null;
        }
        return new Cached.Item(
                item.id(), issue.id(), item.archived(), time(item.updatedAt()), values(values));
    }

    /**
     * Keeps an item's values.
     *
     * @param values The values as GitHub read them.
     * @return Them.
     */
    static List<Cached.Value> values(final List<GitHubGraphQl.ItemValue> values) {
        final List<Cached.Value> kept = new ArrayList<>();
        for (final GitHubGraphQl.ItemValue value : values) {
            final @Nullable Instant set = value.updatedAt();
            kept.add(
                    new Cached.Value(
                            value.fieldId(),
                            value.optionId(),
                            value.optionId() != null ? value.name() : value.text(),
                            value.number(),
                            set == null ? null : time(set)));
        }
        return kept;
    }

    /**
     * Keeps the project's fields.
     *
     * @param read The fields as read.
     * @return Them, in GitHub's order.
     */
    static List<Cached.Field> fields(final ProjectFieldsRead read) {
        final List<Cached.Field> fields = new ArrayList<>();
        read.fields()
                .forEach(
                        (name, field) ->
                                fields.add(
                                        new Cached.Field(
                                                field.id(),
                                                field.databaseId(),
                                                name,
                                                field.dataType(),
                                                List.copyOf(field.options().keySet()),
                                                List.copyOf(field.options().values()))));
        return fields;
    }

    /**
     * Keeps the project's fields as a quick check reads them.
     *
     * @param read The fields.
     * @return Them, in GitHub's order, a later field of a name GitHub repeats standing for it.
     */
    static List<Cached.Field> fields(final List<GitHubGraphQl.ProjectField> read) {
        final java.util.Map<String, Cached.Field> fields = new java.util.LinkedHashMap<>();
        for (final GitHubGraphQl.ProjectField field : read) {
            fields.remove(field.name());
            fields.put(
                    field.name(),
                    new Cached.Field(
                            field.id(),
                            field.databaseId(),
                            field.name(),
                            field.dataType(),
                            field.options().stream().map(GitHubGraphQl.FieldOption::name).toList(),
                            field.options().stream().map(GitHubGraphQl.FieldOption::id).toList()));
        }
        return List.copyOf(fields.values());
    }

    /**
     * Keeps the organization's issue field definitions.
     *
     * @param read The definitions as REST lists them.
     * @return Them.
     */
    static List<Cached.Field> issueFields(final List<IssueField> read) {
        final List<Cached.Field> fields = new ArrayList<>();
        for (final IssueField field : read) {
            final List<String> names = new ArrayList<>();
            final List<String> ids = new ArrayList<>();
            final var options = field.options();
            if (options != null) {
                options.forEach(
                        option -> {
                            names.add(option.name());
                            ids.add(Long.toString(option.id()));
                        });
            }
            fields.add(
                    new Cached.Field(
                            Long.toString(field.id()),
                            field.id(),
                            field.name(),
                            field.dataType().name(),
                            names,
                            ids));
        }
        return fields;
    }

    private static List<Cached.Own> own(
            final @Nullable List<IssueFieldValue> values, final List<Cached.Field> definitions) {
        final List<Cached.Own> own = new ArrayList<>();
        if (values == null) {
            return own;
        }
        for (final IssueFieldValue value : values) {
            final String id = Long.toString(value.issueFieldId());
            @Nullable String name = value.issueFieldName();
            if (name == null) {
                for (final Cached.Field field : definitions) {
                    if (field.id().equals(id)) {
                        name = field.name();
                    }
                }
            }
            if (name == null) {
                continue;
            }
            final String dataType = value.dataType().name();
            final var option = value.singleSelectOption();
            own.add(
                    new Cached.Own(
                            id,
                            name,
                            dataType,
                            option == null ? null : Long.toString(option.id()),
                            option != null ? option.name() : text(value)));
        }
        return own;
    }

    /** {@return a number as an issue field value's text holds it: whole numbers without a point} */
    static String number(final double n) {
        return Double.isFinite(n) && n == Math.rint(n) && Math.abs(n) < 1e15
                ? Long.toString((long) n)
                : Double.toString(n);
    }

    private static @Nullable String text(final IssueFieldValue value) {
        final @Nullable Object raw = value.value();
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return number(number.doubleValue());
        }
        final String text = raw.toString();
        // A date's value may carry a time; the contract's date is the day alone.
        return value.dataType() == IssueFieldValue.DataTypeEnum.DATE && text.length() > 10
                ? text.substring(0, 10)
                : text;
    }

    private static @Nullable String standing(final @Nullable AuthorAssociation association) {
        return association == null ? null : standingName(association.name());
    }

    private static String standingName(final String association) {
        return switch (association) {
            case "OWNER", "MEMBER", "COLLABORATOR", "CONTRIBUTOR" -> association;
            default -> "NONE";
        };
    }
}
