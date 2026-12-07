package org.fuin.porelo.issues.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * The issues contract's records as they travel: each to its varlink object and back, shared by the
 * adapter's side and Porelo's. Reading back refuses with {@link IllegalArgumentException} a member
 * of the wrong shape, which each side turns into its own error.
 */
final class IssuesWire {

    private IssuesWire() {
        throw new UnsupportedOperationException("Utility class");
    }

    static Map<String, Object> issue(final TrackerIssue issue) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("reference", issue.reference());
        out.put("url", issue.url());
        out.put("title", issue.title());
        out.put("body", issue.body());
        out.put("state", issue.state());
        out.put("transitions", issue.transitions());
        put(out, "type", issue.type());
        out.put("labels", issue.labels());
        out.put("assignees", issue.assignees());
        out.put("fields", issue.fields());
        put(out, "parent", issue.parent());
        out.put("children", issue.children());
        out.put("blockedBy", issue.blockedBy());
        out.put("version", issue.version());
        out.put("updated", issue.updated());
        put(out, "author", issue.author());
        if (issue.authorStanding() != null) {
            out.put("authorStanding", wire(issue.authorStanding()));
        }
        put(out, "archived", issue.archived());
        put(out, "closed", issue.closed());
        out.put("fieldsSet", issue.fieldsSet());
        out.put("scope", issue.scope());
        put(out, "number", issue.number());
        return out;
    }

    static TrackerIssue issue(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "issue");
        final String standing = optionalText(in, "authorStanding");
        return new TrackerIssue(
                text(in, "reference"),
                text(in, "url"),
                text(in, "title"),
                text(in, "body"),
                text(in, "state"),
                texts(in, "transitions"),
                optionalText(in, "type"),
                texts(in, "labels"),
                texts(in, "assignees"),
                textMap(in, "fields"),
                optionalText(in, "parent"),
                texts(in, "children"),
                texts(in, "blockedBy"),
                text(in, "version"),
                text(in, "updated"),
                optionalText(in, "author"),
                standing == null ? null : constant(standing, TrackerIssue.Standing.class),
                optionalFlag(in, "archived"),
                optionalText(in, "closed"),
                textMap(in, "fieldsSet"),
                text(in, "scope"),
                optionalNumber(in, "number"));
    }

    /**
     * The issues of one read of board issues as they travel, {@code null} where the tracker has no
     * such issue.
     */
    static List<@Nullable Object> boardIssues(final List<@Nullable TrackerIssue> issues) {
        final List<@Nullable Object> out = new ArrayList<>();
        for (final @Nullable TrackerIssue each : issues) {
            out.add(each == null ? null : issue(each));
        }
        return out;
    }

    /** The issues of a {@code BoardIssues} answer, read back; a missing member is refused. */
    static List<@Nullable TrackerIssue> boardIssues(final Map<String, Object> answer) {
        if (!(answer.get("issues") instanceof List<?> values)) {
            throw new IllegalArgumentException("issues is no list");
        }
        final List<@Nullable TrackerIssue> out = new ArrayList<>();
        for (final Object value : values) {
            out.add(value == null ? null : issue(value));
        }
        return out;
    }

    static Map<String, Object> newIssue(final NewIssue issue) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("title", issue.title());
        out.put("body", issue.body());
        put(out, "type", issue.type());
        out.put("labels", issue.labels());
        out.put("assignees", issue.assignees());
        out.put("fields", issue.fields());
        put(out, "parent", issue.parent());
        out.put("blockedBy", issue.blockedBy());
        put(out, "board", issue.board());
        return out;
    }

    static NewIssue newIssue(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "issue");
        return new NewIssue(
                text(in, "title"),
                text(in, "body"),
                optionalText(in, "type"),
                texts(in, "labels"),
                texts(in, "assignees"),
                textMap(in, "fields"),
                optionalText(in, "parent"),
                texts(in, "blockedBy"),
                optionalText(in, "board"));
    }

    static Map<String, Object> changes(final IssueChanges changes) {
        final Map<String, Object> out = new LinkedHashMap<>();
        put(out, "title", changes.title());
        put(out, "body", changes.body());
        put(out, "state", changes.state());
        put(out, "type", changes.type());
        put(out, "labels", changes.labels());
        put(out, "assignees", changes.assignees());
        put(out, "fields", changes.fields());
        put(out, "parent", changes.parent());
        put(out, "children", changes.children());
        put(out, "blockedBy", changes.blockedBy());
        return out;
    }

    static IssueChanges changes(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "changes");
        return new IssueChanges(
                optionalText(in, "title"),
                optionalText(in, "body"),
                optionalText(in, "state"),
                optionalText(in, "type"),
                in.get("labels") == null ? null : texts(in, "labels"),
                in.get("assignees") == null ? null : texts(in, "assignees"),
                in.get("fields") == null ? null : textMap(in, "fields"),
                optionalText(in, "parent"),
                in.get("children") == null ? null : texts(in, "children"),
                in.get("blockedBy") == null ? null : texts(in, "blockedBy"));
    }

    static Map<String, Object> boardChange(final BoardChange change) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("reference", change.reference());
        out.put("place", wire(change.place()));
        out.put("fields", change.fields());
        return out;
    }

    static BoardChange boardChange(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "change");
        return new BoardChange(
                text(in, "reference"),
                constant(text(in, "place"), BoardChange.Place.class),
                textMap(in, "fields"));
    }

    static Map<String, Object> outcome(final BoardOutcome outcome) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("reference", outcome.reference());
        out.put("outcome", camel(outcome.outcome()));
        put(out, "field", outcome.field());
        return out;
    }

    static BoardOutcome outcome(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "outcome");
        final String said = text(in, "outcome");
        for (final BoardOutcome.Outcome each : BoardOutcome.Outcome.values()) {
            if (camel(each).equals(said)) {
                return new BoardOutcome(text(in, "reference"), each, optionalText(in, "field"));
            }
        }
        throw new IllegalArgumentException("an outcome is none of the contract's");
    }

    static Map<String, Object> field(final BoardField field) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", field.name());
        out.put("kind", wire(field.kind()));
        out.put("options", field.options());
        return out;
    }

    static BoardField field(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "field");
        return new BoardField(
                text(in, "name"),
                constant(text(in, "kind"), BoardField.Kind.class),
                texts(in, "options"));
    }

    static Map<String, Object> comment(final TrackerComment comment) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", comment.id());
        out.put("body", comment.body());
        put(out, "author", comment.author());
        out.put("created", comment.created());
        return out;
    }

    static TrackerComment comment(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "comment");
        return new TrackerComment(
                text(in, "id"), text(in, "body"), optionalText(in, "author"), text(in, "created"));
    }

    static Map<String, Object> label(final IssueLabel label) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", label.name());
        put(out, "color", label.color());
        put(out, "description", label.description());
        return out;
    }

    static IssueLabel label(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "label");
        return new IssueLabel(
                text(in, "name"), optionalText(in, "color"), optionalText(in, "description"));
    }

    static Map<String, Object> labelChanges(final LabelChanges changes) {
        final Map<String, Object> out = new LinkedHashMap<>();
        put(out, "name", changes.name());
        put(out, "color", changes.color());
        put(out, "description", changes.description());
        return out;
    }

    static LabelChanges labelChanges(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "changes");
        return new LabelChanges(
                optionalText(in, "name"),
                optionalText(in, "color"),
                optionalText(in, "description"));
    }

    /** A list member read element by element; a missing member is refused. */
    static <T> List<T> each(
            final Map<String, Object> in,
            final String name,
            final java.util.function.Function<@Nullable Object, T> read) {
        if (!(in.get(name) instanceof List<?> values)) {
            throw new IllegalArgumentException(name + " is no list");
        }
        final List<T> out = new ArrayList<>();
        for (final Object value : values) {
            out.add(read.apply(value));
        }
        return out;
    }

    /** An enum constant as the contract spells it: lower case. */
    static String wire(final Enum<?> constant) {
        return constant.name().toLowerCase(Locale.ROOT);
    }

    /** An enum constant in the contract's lower camel case, as BoardOutcome spells it. */
    static String camel(final Enum<?> constant) {
        final String[] words = constant.name().toLowerCase(Locale.ROOT).split("_");
        final StringBuilder out = new StringBuilder(words[0]);
        for (int i = 1; i < words.length; i++) {
            out.append(Character.toUpperCase(words[i].charAt(0))).append(words[i].substring(1));
        }
        return out.toString();
    }

    static <E extends Enum<E>> E constant(final String said, final Class<E> type) {
        for (final E each : type.getEnumConstants()) {
            if (wire(each).equals(said)) {
                return each;
            }
        }
        throw new IllegalArgumentException("a member is none of " + type.getSimpleName());
    }

    private static void put(
            final Map<String, Object> out, final String name, final @Nullable Object value) {
        if (value != null) {
            out.put(name, value);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(final @Nullable Object value, final String name) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(name + " is no object");
        }
        return (Map<String, Object>) map;
    }

    static String text(final Map<String, Object> in, final String name) {
        if (!(in.get(name) instanceof String text)) {
            throw new IllegalArgumentException(name + " is no text");
        }
        return text;
    }

    static @Nullable String optionalText(final Map<String, Object> in, final String name) {
        final Object value = in.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException(name + " is no text");
        }
        return text;
    }

    private static @Nullable Boolean optionalFlag(final Map<String, Object> in, final String name) {
        final Object value = in.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException(name + " is no boolean");
        }
        return flag;
    }

    private static @Nullable Long optionalNumber(final Map<String, Object> in, final String name) {
        final Object value = in.get(name);
        if (value == null) {
            return null;
        }
        return Long.valueOf(
                VarlinkNumbers.whole(value)
                        .orElseThrow(
                                () -> new IllegalArgumentException(name + " is no whole number")));
    }

    static List<String> texts(final Map<String, Object> in, final String name) {
        return each(
                in,
                name,
                value -> {
                    if (!(value instanceof String text)) {
                        throw new IllegalArgumentException(name + " holds no text");
                    }
                    return text;
                });
    }

    static Map<String, String> textMap(final Map<String, Object> in, final String name) {
        if (!(in.get(name) instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(name + " is no map");
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)
                    || !(entry.getValue() instanceof String value)) {
                throw new IllegalArgumentException(name + " holds no text");
            }
            out.put(key, value);
        }
        return out;
    }
}
