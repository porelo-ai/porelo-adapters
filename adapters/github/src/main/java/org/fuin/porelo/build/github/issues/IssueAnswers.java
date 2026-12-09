package org.fuin.porelo.build.github.issues;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Answers an issue as the issues service names it, from what GitHub's GraphQL and REST reads give,
 * and measures what a page of them takes on the wire.
 */
final class IssueAnswers {

    /** The most bytes a page answers, as the contract bounds it. */
    static final int MOST_PAGE_BYTES = 1 << 20;

    /** How long a version is, in hexadecimal digits. */
    private static final int VERSION_LENGTH = 40;

    /** The members of a reply around its issues: the method's names and the page's own members. */
    private static final int PAGE_OVERHEAD = 256;

    /** The member names and punctuation of one issue on the wire, above its texts. */
    private static final int ISSUE_OVERHEAD = 400;

    /** The quotes and comma of one text on the wire. */
    private static final int TEXT_OVERHEAD = 4;

    private IssueAnswers() {}

    /**
     * A project's fields as an issue's values name them.
     *
     * @param projectId The project's node id.
     * @param names The answered fields' names by their node ids; a kind the contract has no name
     *     for is left out.
     */
    record Board(String projectId, Map<String, String> names) {

        /** Copies the names. */
        Board {
            names = Map.copyOf(names);
        }

        /**
         * Takes the fields of the kinds the contract answers.
         *
         * @param read The project's fields.
         * @return The board.
         */
        static Board of(final ProjectFieldsRead read) {
            final Map<String, String> names = new LinkedHashMap<>();
            read.fields()
                    .forEach(
                            (name, field) -> {
                                if (kind(field.dataType()) != null) {
                                    names.put(field.id(), name);
                                }
                            });
            return new Board(read.projectId(), names);
        }
    }

    /**
     * What GitHub's REST read of an issue adds to its GraphQL read.
     *
     * @param url Its https address for a person.
     * @param assignees The logins it is assigned to.
     * @param author The login that opened it, or null.
     * @param standing How that account stands to the repository, or null.
     * @param fields Its own issue field values by name, as text.
     */
    record Rest(
            String url,
            List<String> assignees,
            @Nullable String author,
            TrackerIssue.@Nullable Standing standing,
            Map<String, String> fields) {

        /** Copies the lists. */
        Rest {
            assignees = List.copyOf(assignees);
            fields = Map.copyOf(fields);
        }

        /**
         * Takes what an issue's REST read says.
         *
         * @param issue The issue as REST answers it.
         * @return It.
         */
        static Rest of(final Issue issue) {
            final List<String> assignees = new ArrayList<>();
            final List<SimpleUser> given = issue.assignees();
            if (given != null) {
                given.forEach(user -> assignees.add(user.login()));
            }
            final SimpleUser user = issue.user();
            return new Rest(
                    issue.htmlUrl().toString(),
                    assignees,
                    user == null ? null : user.login(),
                    IssueAnswers.standing(issue.authorAssociation()),
                    fields(issue.issueFieldValues()));
        }

        private static Map<String, String> fields(final @Nullable List<IssueFieldValue> values) {
            final Map<String, String> fields = new LinkedHashMap<>();
            if (values == null) {
                return fields;
            }
            for (final IssueFieldValue value : values) {
                final String name = value.issueFieldName();
                final String text = text(value);
                if (name != null && text != null) {
                    fields.put(name, text);
                }
            }
            return fields;
        }

        private static @Nullable String text(final IssueFieldValue value) {
            if (value.dataType() == IssueFieldValue.DataTypeEnum.SINGLE_SELECT) {
                final var option = value.singleSelectOption();
                return option == null ? null : option.name();
            }
            final Object raw = value.value();
            if (raw == null || value.dataType() == IssueFieldValue.DataTypeEnum.MULTI_SELECT) {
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
    }

    /**
     * An issue as GitHub's GraphQL read gives it, with every list read whole.
     *
     * @param issue The issue.
     * @param labels Its labels, whole.
     * @param children Its sub-issues, whole.
     * @param blockedBy The issues it is blocked by, whole.
     * @param values Its item's values on the board, whole; empty without an item.
     * @param parent Its parent's reference, or null.
     * @param archived Whether its item is archived on the board; null without an item.
     */
    record Whole(
            GitHubGraphQl.BoardIssue issue,
            List<String> labels,
            List<GitHubGraphQl.IssueRef> children,
            List<GitHubGraphQl.IssueRef> blockedBy,
            List<GitHubGraphQl.ItemValue> values,
            @Nullable String parent,
            @Nullable Boolean archived) {

        /** Copies the lists. */
        Whole {
            labels = List.copyOf(labels);
            children = List.copyOf(children);
            blockedBy = List.copyOf(blockedBy);
            values = List.copyOf(values);
        }
    }

    /**
     * Answers an issue.
     *
     * @param web The instance's web root.
     * @param whole The issue as GraphQL gives it, every list whole.
     * @param board The project's fields, or null when no board is read.
     * @param rest What REST adds, or null when only GraphQL was read.
     * @return The issue.
     */
    static TrackerIssue answer(
            final String web,
            final Whole whole,
            final @Nullable Board board,
            final @Nullable Rest rest) {
        final GitHubGraphQl.BoardIssue issue = whole.issue();
        final String reference = reference(issue.repository(), issue.number());
        final String state = state(issue.state(), issue.stateReason());
        final Map<String, String> values = new LinkedHashMap<>();
        final Map<String, String> fieldsSet = new LinkedHashMap<>();
        if (board != null) {
            for (final GitHubGraphQl.ItemValue value : whole.values()) {
                final String name = board.names().get(value.fieldId());
                final String text = text(value);
                if (name != null && text != null) {
                    values.put(name, text);
                    final Instant set = value.updatedAt();
                    if (set != null) {
                        fieldsSet.put(name, time(set));
                    }
                }
            }
        }
        final Map<String, String> fields = new LinkedHashMap<>(values);
        final Map<String, String> own = new LinkedHashMap<>();
        if (rest != null) {
            own.putAll(rest.fields());
        } else {
            issue.fieldOptions().forEach(option -> own.put(option.field(), option.option()));
        }
        own.forEach(
                (name, text) -> {
                    fields.put(name, text);
                    // The issue's own value stands for the board's, so the board's time is not
                    // its time.
                    fieldsSet.remove(name);
                });
        final List<String> children = references(whole.children());
        final List<String> blockedBy = references(whole.blockedBy());
        final String updated = time(issue.updatedAt());
        final Instant closedAt = issue.closedAt();
        final String closed = "open".equals(state) || closedAt == null ? null : time(closedAt);
        final String body = Objects.requireNonNullElse(issue.body(), "");
        final String version =
                version(
                        updated,
                        reference,
                        issue.title(),
                        body,
                        state,
                        issue.issueType(),
                        whole.labels(),
                        whole.parent(),
                        children,
                        blockedBy,
                        closed);
        final String repository = repository(web, issue.repository());
        return new TrackerIssue(
                reference,
                rest != null ? rest.url() : repository + "/issues/" + issue.number(),
                issue.title(),
                body,
                state,
                "open".equals(state) ? List.of("completed", "not planned") : List.of("open"),
                issue.issueType(),
                whole.labels(),
                rest != null ? rest.assignees() : List.copyOf(issue.assignees()),
                fields,
                whole.parent(),
                children,
                blockedBy,
                version,
                updated,
                rest != null ? rest.author() : issue.author(),
                rest != null ? rest.standing() : standing(issue.authorAssociation()),
                whole.archived(),
                closed,
                fieldsSet,
                repository,
                (long) issue.number());
    }

    /**
     * Names a board field's kind as the contract does.
     *
     * @param dataType GitHub's data type.
     * @return The kind, or null for a type the contract has no kind for.
     */
    static BoardField.@Nullable Kind kind(final String dataType) {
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
     * Names a board's fields as the contract does, the kinds it has no name for left out.
     *
     * @param read The project's fields.
     * @return The fields.
     */
    static List<BoardField> fields(final ProjectFieldsRead read) {
        final List<BoardField> fields = new ArrayList<>();
        read.fields()
                .forEach(
                        (name, field) -> {
                            final BoardField.Kind kind = kind(field.dataType());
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
        return fields;
    }

    /**
     * Writes an issue's reference.
     *
     * @param repository Its repository, {@code owner/name}.
     * @param number Its number.
     * @return {@code owner/name#number}.
     */
    static String reference(final String repository, final long number) {
        return repository + "#" + number;
    }

    /**
     * Writes a repository's scope on the instance.
     *
     * @param web The instance's web root.
     * @param repository The repository, {@code owner/name}.
     * @return Its https address.
     */
    static String repository(final String web, final String repository) {
        return (web.endsWith("/") ? web : web + "/") + repository;
    }

    /**
     * Names how an author stands to the repository, from GitHub's GraphQL word for it.
     *
     * @param association GitHub's word, such as MEMBER; blank when it gave none.
     * @return The standing, or null when GitHub gave none.
     */
    static TrackerIssue.@Nullable Standing standing(final String association) {
        if (association.isBlank()) {
            return null;
        }
        return switch (association) {
            case "OWNER" -> TrackerIssue.Standing.OWNER;
            case "MEMBER" -> TrackerIssue.Standing.MEMBER;
            case "COLLABORATOR" -> TrackerIssue.Standing.COLLABORATOR;
            case "CONTRIBUTOR" -> TrackerIssue.Standing.CONTRIBUTOR;
            default -> TrackerIssue.Standing.NONE;
        };
    }

    /**
     * Names how an author stands to the repository.
     *
     * @param association GitHub's author association, or null when it gave none.
     * @return The standing, or null when GitHub gave none.
     */
    static TrackerIssue.@Nullable Standing standing(final @Nullable AuthorAssociation association) {
        if (association == null) {
            return null;
        }
        return switch (association) {
            case OWNER -> TrackerIssue.Standing.OWNER;
            case MEMBER -> TrackerIssue.Standing.MEMBER;
            case COLLABORATOR -> TrackerIssue.Standing.COLLABORATOR;
            case CONTRIBUTOR -> TrackerIssue.Standing.CONTRIBUTOR;
            default -> TrackerIssue.Standing.NONE;
        };
    }

    /**
     * Writes a time as the contract does.
     *
     * @param time The time.
     * @return It in RFC 3339, UTC, ending in Z.
     */
    static String time(final Instant time) {
        return time.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /**
     * Writes a time as the contract does.
     *
     * @param time The time.
     * @return It in RFC 3339, UTC, ending in Z.
     */
    static String time(final OffsetDateTime time) {
        return time(time.toInstant());
    }

    /**
     * Measures what a page takes on the wire, from above: every text's UTF-8 bytes, a character
     * JSON escapes counted twice, and the member names around them.
     *
     * @param page The page.
     * @return Its bytes, at least.
     */
    static long bytes(final IssuePage page) {
        long bytes = PAGE_OVERHEAD + text(page.cursor()) + text(page.changes());
        final List<BoardField> fields = page.fields();
        if (fields != null) {
            for (final BoardField field : fields) {
                bytes += ISSUE_OVERHEAD / 8 + text(field.name());
                for (final String option : field.options()) {
                    bytes += text(option);
                }
            }
        }
        for (final TrackerIssue issue : page.issues()) {
            bytes += bytes(issue);
        }
        return bytes;
    }

    /** {@return the bytes one issue takes on the wire, as a page counts it} */
    static long bytes(final TrackerIssue issue) {
        long bytes =
                ISSUE_OVERHEAD
                        + text(issue.reference())
                        + text(issue.url())
                        + text(issue.title())
                        + text(issue.body())
                        + text(issue.state())
                        + text(issue.type())
                        + text(issue.parent())
                        + text(issue.version())
                        + text(issue.updated())
                        + text(issue.author())
                        + text(issue.closed())
                        + text(issue.scope());
        for (final List<String> list :
                List.of(
                        issue.transitions(),
                        issue.labels(),
                        issue.assignees(),
                        issue.children(),
                        issue.blockedBy())) {
            for (final String text : list) {
                bytes += text(text);
            }
        }
        for (final Map<String, String> map : List.of(issue.fields(), issue.fieldsSet())) {
            for (final Map.Entry<String, String> entry : map.entrySet()) {
                bytes += text(entry.getKey()) + text(entry.getValue());
            }
        }
        return bytes;
    }

    private static long text(final @Nullable String text) {
        if (text == null) {
            return TEXT_OVERHEAD;
        }
        long bytes = TEXT_OVERHEAD + text.getBytes(StandardCharsets.UTF_8).length;
        for (int at = 0; at < text.length(); at++) {
            final char c = text.charAt(at);
            if (c == '"' || c == '\\' || c < 0x20) {
                // JSON writes a control character as six bytes at most.
                bytes += c < 0x20 ? 5 : 1;
            }
        }
        return bytes;
    }

    private static String state(final String state, final @Nullable String reason) {
        if ("OPEN".equalsIgnoreCase(state)) {
            return "open";
        }
        // GitHub shows an issue closed as a duplicate among those not planned.
        return reason != null
                        && ("NOT_PLANNED".equalsIgnoreCase(reason)
                                || "DUPLICATE".equalsIgnoreCase(reason))
                ? "not planned"
                : "completed";
    }

    private static List<String> references(final List<GitHubGraphQl.IssueRef> refs) {
        return refs.stream().map(ref -> reference(ref.repository(), ref.number())).toList();
    }

    private static @Nullable String text(final GitHubGraphQl.ItemValue value) {
        final String name = value.name();
        if (value.optionId() != null && name != null) {
            return name;
        }
        final String text = value.text();
        if (text != null) {
            return text;
        }
        final Double number = value.number();
        if (number != null) {
            return number(number);
        }
        return name;
    }

    private static String number(final double n) {
        return Double.isFinite(n) && n == Math.rint(n) && Math.abs(n) < 1e15
                ? Long.toString((long) n)
                : Double.toString(n);
    }

    /**
     * Digests what a change of the issue changes and what every read of it answers alike, with a
     * board or without, so a version read from either is compared by equality. A board's values and
     * their times are left out: Edit reads the issue without its board and writes none of them, so
     * no conflict it checks turns on them.
     */
    private static String version(
            final String updated,
            final String reference,
            final String title,
            final String body,
            final String state,
            final @Nullable String type,
            final List<String> labels,
            final @Nullable String parent,
            final List<String> children,
            final List<String> blockedBy,
            final @Nullable String closed) {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing from the runtime", e);
        }
        for (final String text :
                new String[] {updated, reference, title, body, state, type(type), closed(closed)}) {
            add(digest, text);
        }
        add(digest, parent == null ? "-" : "+" + parent);
        for (final List<String> list : List.of(labels, children, blockedBy)) {
            add(digest, Integer.toString(list.size()));
            list.forEach(text -> add(digest, text));
        }
        return HexFormat.of()
                .formatHex(digest.digest())
                .substring(0, VERSION_LENGTH)
                .toLowerCase(Locale.ROOT);
    }

    private static String type(final @Nullable String type) {
        return type == null ? "-" : "+" + type;
    }

    private static String closed(final @Nullable String closed) {
        return closed == null ? "-" : "+" + closed;
    }

    private static void add(final MessageDigest digest, final String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        // The length first, so no two lists of texts digest alike.
        digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) ':');
        digest.update(bytes);
    }
}
