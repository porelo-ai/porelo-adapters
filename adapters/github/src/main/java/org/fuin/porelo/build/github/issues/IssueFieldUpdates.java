package org.fuin.porelo.build.github.issues;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldOptionsInner;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.IssueFieldValueSingleSelectOption;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestIssueFieldValuesInner;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * The organization issue field values an issue's REST update sends, from the issue as GitHub holds
 * it: for an issue the project's cache does not hold the definitions of.
 */
public final class IssueFieldUpdates {

    private IssueFieldUpdates() {}

    /**
     * Answers the issue field values an update sends: GitHub replaces every value the issue holds,
     * so each value not given is sent back as it stands, and one that cannot be sent back as it
     * stands refuses the change rather than be cleared.
     *
     * @param org The issue fields of the issue's owner.
     * @param held The issue as GitHub holds it.
     * @param fields The fields to set by name, at least one; {@code ""} clears one.
     * @return The values to send.
     * @throws ForgeIssuesRefused Refused naming a field the owner lacks or whose value it cannot
     *     hold, or naming the first field given when a value held cannot be sent back.
     */
    public static List<IssuesUpdateRequestIssueFieldValuesInner> fieldValues(
            final List<IssueField> org, final Issue held, final Map<String, String> fields) {
        final Map<String, IssueField> named = new HashMap<>();
        for (final IssueField field : org) {
            named.put(field.name(), field);
        }
        // In the order of their names, so the field refused is always the same.
        final List<String> names = fields.keySet().stream().sorted().toList();
        final Map<Long, @Nullable Object> given = new LinkedHashMap<>();
        for (final String name : names) {
            final @Nullable IssueField field = named.get(name);
            final @Nullable Long id = field == null ? null : field.id();
            if (field == null || id == null) {
                throw ForgeIssuesRefused.refused(name, null);
            }
            final String text = Objects.requireNonNull(fields.get(name));
            given.put(id, text.isEmpty() ? null : value(name, field, text));
        }
        final Map<Long, Object> values = new LinkedHashMap<>();
        final List<IssueFieldValue> holds =
                Objects.requireNonNullElse(held.issueFieldValues(), List.of());
        for (final IssueFieldValue value : holds) {
            final @Nullable Long id = value.issueFieldId();
            if (id != null && given.containsKey(id)) {
                continue;
            }
            final @Nullable Object kept = writable(value);
            if (id == null || kept == null) {
                throw ForgeIssuesRefused.refused(names.getFirst(), null);
            }
            values.put(id, kept);
        }
        given.forEach(
                (id, value) -> {
                    if (value != null) {
                        values.put(id, value);
                    }
                });
        final List<IssuesUpdateRequestIssueFieldValuesInner> sent = new ArrayList<>();
        values.forEach(
                (id, value) ->
                        sent.add(
                                new IssuesUpdateRequestIssueFieldValuesInner(
                                        id, value, null, null, null)));
        return List.copyOf(sent);
    }

    private static Object value(final String name, final IssueField field, final String text) {
        final IssueField.@Nullable DataTypeEnum kind = field.dataType();
        if (kind == IssueField.DataTypeEnum.SINGLE_SELECT) {
            final List<IssueFieldOptionsInner> options =
                    Objects.requireNonNullElse(field.options(), List.of());
            if (options.stream().noneMatch(option -> text.equals(option.name()))) {
                throw ForgeIssuesRefused.refused(name, null);
            }
            return text;
        }
        if (kind == IssueField.DataTypeEnum.NUMBER) {
            return number(text, name);
        }
        if (kind == IssueField.DataTypeEnum.TEXT || kind == IssueField.DataTypeEnum.DATE) {
            return text;
        }
        throw ForgeIssuesRefused.refused(name, null);
    }

    /** Answers a held value as an update sends it back unchanged, or null when it cannot. */
    private static @Nullable Object writable(final IssueFieldValue value) {
        final IssueFieldValue.@Nullable DataTypeEnum kind = value.dataType();
        if (kind == null) {
            return null;
        }
        final @Nullable Object raw = value.value();
        return switch (kind) {
            case SINGLE_SELECT -> {
                final @Nullable IssueFieldValueSingleSelectOption option =
                        value.singleSelectOption();
                yield option == null ? null : option.name();
            }
            case TEXT, DATE -> raw instanceof String text ? text : null;
            case NUMBER ->
                    raw instanceof Number number && Double.isFinite(number.doubleValue())
                            ? number
                            : null;
            // A multi-select's options the update request has no form for.
            default -> null;
        };
    }

    private static double number(final String text, final String name) {
        try {
            final double number = Double.parseDouble(text);
            if (Double.isFinite(number)) {
                return number;
            }
        } catch (final NumberFormatException e) {
            // Refused below, as any number GitHub cannot hold.
        }
        throw ForgeIssuesRefused.refused(name, null);
    }
}
