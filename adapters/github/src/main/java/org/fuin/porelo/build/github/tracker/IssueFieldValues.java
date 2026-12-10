package org.fuin.porelo.build.github.tracker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestIssueFieldValuesInner;
import org.jspecify.annotations.Nullable;

/**
 * The organization issue field values a REST update sends, from the definitions and values the
 * cache holds: GitHub replaces every value an issue holds, so each one not set goes back as it
 * stands.
 */
final class IssueFieldValues {

    private IssueFieldValues() {}

    /**
     * What an update sends and what the issue then holds.
     *
     * @param sent The values the update sends.
     * @param holds The issue's values once GitHub took them.
     */
    record Values(List<IssuesUpdateRequestIssueFieldValuesInner> sent, List<Cached.Own> holds) {

        /** Copies the lists. */
        Values {
            sent = List.copyOf(sent);
            holds = List.copyOf(holds);
        }
    }

    /**
     * {@return the field of a name among the definitions; null when there is none}
     *
     * @param definitions The organization's issue field definitions.
     * @param name The field's name.
     */
    static Cached.@Nullable Field named(final List<Cached.Field> definitions, final String name) {
        for (final Cached.Field field : definitions) {
            if (field.name().equals(name)) {
                return field;
            }
        }
        return null;
    }

    /**
     * {@return whether a value's kind is one a field holds: an option for a single select, a number
     * for a number, a text for a text or a date; no value clears any}
     *
     * @param field The field.
     * @param value The value.
     */
    static boolean fits(
            final Cached.Field field,
            final org.fuin.porelo.issues.api.model.@Nullable FieldValue value) {
        return switch (value) {
            case null -> true;
            case org.fuin.porelo.issues.api.model.FieldValue.Option option ->
                    "SINGLE_SELECT".equals(field.dataType());
            case org.fuin.porelo.issues.api.model.FieldValue.Number number ->
                    "NUMBER".equals(field.dataType());
            case org.fuin.porelo.issues.api.model.FieldValue.Text text ->
                    "TEXT".equals(field.dataType()) || "DATE".equals(field.dataType());
            default -> false;
        };
    }

    /**
     * {@return the field a name and value name among the definitions; null when none can hold it}
     *
     * @param definitions The organization's issue field definitions.
     * @param name The field's name.
     * @param text The value, {@code ""} to clear it.
     */
    static Cached.@Nullable Field field(
            final List<Cached.Field> definitions, final String name, final String text) {
        for (final Cached.Field field : definitions) {
            if (field.name().equals(name)) {
                return text.isEmpty() || value(field, text) != null ? field : null;
            }
        }
        return null;
    }

    /**
     * Answers the values an update sends, or null when one the issue holds cannot go back as it
     * stands or a value set is one no field holds, so the change is refused rather than clearing a
     * value.
     *
     * @param definitions The organization's issue field definitions.
     * @param held The issue's values as the cache holds them.
     * @param given The fields to set by name, at least one; {@code ""} clears one.
     * @return The values, or null.
     */
    static @Nullable Values values(
            final List<Cached.Field> definitions,
            final List<Cached.Own> held,
            final Map<String, String> given) {
        final Map<Long, Object> sent = new LinkedHashMap<>();
        final Map<Long, Cached.Own> holds = new LinkedHashMap<>();
        final Map<Long, @Nullable Object> set = new LinkedHashMap<>();
        final Map<Long, Cached.Field> fields = new LinkedHashMap<>();
        for (final Map.Entry<String, String> each :
                given.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
            final Cached.@Nullable Field field = field(definitions, each.getKey(), each.getValue());
            if (field == null) {
                return null;
            }
            set.put(
                    field.databaseId(),
                    each.getValue().isEmpty() ? null : value(field, each.getValue()));
            fields.put(field.databaseId(), field);
        }
        for (final Cached.Own own : held) {
            final long id;
            try {
                id = Long.parseLong(own.fieldId());
            } catch (final NumberFormatException e) {
                return null;
            }
            if (set.containsKey(id)) {
                continue;
            }
            final @Nullable Object kept = writable(own);
            if (kept == null) {
                return null;
            }
            sent.put(id, kept);
            holds.put(id, own);
        }
        set.forEach(
                (id, value) -> {
                    if (value != null) {
                        sent.put(id, value);
                        holds.put(id, own(Objects.requireNonNull(fields.get(id)), value));
                    }
                });
        final List<IssuesUpdateRequestIssueFieldValuesInner> request = new ArrayList<>();
        sent.forEach(
                (id, value) ->
                        request.add(
                                new IssuesUpdateRequestIssueFieldValuesInner(
                                        id, value, null, null, null)));
        return new Values(request, List.copyOf(holds.values()));
    }

    /**
     * {@return a value as the update takes it for a field, or null when the field cannot hold it}
     */
    private static @Nullable Object value(final Cached.Field field, final String text) {
        return switch (field.dataType()) {
            case "SINGLE_SELECT" -> field.optionNames().contains(text) ? text : null;
            case "NUMBER" -> number(text);
            case "TEXT", "DATE" -> text;
            default -> null;
        };
    }

    /** {@return a held value as an update sends it back unchanged, or null when it cannot} */
    private static @Nullable Object writable(final Cached.Own own) {
        final @Nullable String text = own.text();
        if (text == null) {
            return null;
        }
        return switch (own.dataType()) {
            case "SINGLE_SELECT", "TEXT", "DATE" -> text;
            case "NUMBER" -> number(text);
            // A multi-select's options the update request has no form for.
            default -> null;
        };
    }

    private static Cached.Own own(final Cached.Field field, final Object value) {
        final String text =
                value instanceof Double number ? CacheParts.number(number) : value.toString();
        final int option = field.optionNames().indexOf(text);
        return new Cached.Own(
                field.id(),
                field.name(),
                field.dataType(),
                option < 0 ? null : field.optionIds().get(option),
                text);
    }

    private static @Nullable Double number(final String text) {
        try {
            final double number = Double.parseDouble(text);
            return Double.isFinite(number) ? number : null;
        } catch (final NumberFormatException e) {
            return null;
        }
    }
}
