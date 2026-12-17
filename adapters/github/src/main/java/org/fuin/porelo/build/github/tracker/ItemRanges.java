package org.fuin.porelo.build.github.tracker;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * Cuts a project's items into GitHub item filters that together select every item once: ranges of
 * the items' UTC update days, the oldest open below and the newest open above, so an item of any
 * time falls into exactly one. GitHub's filter knows whole days only, so a day holding more items
 * than one range should is cut by its items' repositories instead, its last part naming every
 * repository of the others negated, so an item of a repository not named still falls into it.
 */
final class ItemRanges {

    /** About how many items one range should hold: three pages. */
    static final int TARGET = 300;

    /** How many ranges a project without held items is cut into. */
    static final int COLD = 6;

    private ItemRanges() {}

    /**
     * One held item's time and repository.
     *
     * @param updatedAt When the item last changed.
     * @param repository Its issue's repository, {@code owner/name}.
     */
    record Held(Instant updatedAt, String repository) {}

    /**
     * {@return the filters for a project, from the items its cache holds; without any, windows that
     * double back from today, the oldest open below}
     *
     * @param held The items the cache holds.
     * @param now Now, whose UTC day is today.
     */
    static List<String> of(final List<Held> held, final Instant now) {
        if (held.isEmpty()) {
            return cold(day(now));
        }
        final TreeMap<LocalDate, Map<String, Integer>> byDay = new TreeMap<>();
        for (final Held one : held) {
            byDay.computeIfAbsent(day(one.updatedAt()), d -> new TreeMap<>())
                    .merge(one.repository(), 1, Integer::sum);
        }
        final List<String> filters = new ArrayList<>();
        @Nullable LocalDate from = null;
        int count = 0;
        for (final Map.Entry<LocalDate, Map<String, Integer>> entry : byDay.entrySet()) {
            final LocalDate day = entry.getKey();
            final int ofDay = entry.getValue().values().stream().mapToInt(Integer::intValue).sum();
            if (ofDay > TARGET) {
                // The range so far ends before the day, which is cut by its repositories.
                if (from == null || from.isBefore(day)) {
                    filters.add(range(from, day));
                }
                for (final String repositories : byRepository(entry.getValue())) {
                    filters.add((range(day, day.plusDays(1)) + " " + repositories).strip());
                }
                from = day.plusDays(1);
                count = 0;
                continue;
            }
            if (count > 0 && count + ofDay > TARGET) {
                filters.add(range(from, day));
                from = day;
                count = 0;
            }
            count += ofDay;
        }
        filters.add(range(from, null));
        return filters;
    }

    /** Windows of 1, 2, 4, ... days back from today, the last open below. */
    private static List<String> cold(final LocalDate today) {
        final List<String> filters = new ArrayList<>();
        @Nullable LocalDate to = null;
        LocalDate from = today.minusDays(1);
        for (int window = 1; window < COLD; window++) {
            filters.add(range(from, to));
            to = from;
            from = from.minusDays(1L << window);
        }
        filters.add(range(null, to));
        return filters;
    }

    /**
     * Groups one day's repositories, in name order, into parts of about {@link #TARGET} items: each
     * part names its repositories, the last names every other part's negated.
     */
    private static List<String> byRepository(final Map<String, Integer> ofDay) {
        final List<List<String>> parts = new ArrayList<>();
        List<String> part = new ArrayList<>();
        int count = 0;
        for (final Map.Entry<String, Integer> entry : ofDay.entrySet()) {
            if (!part.isEmpty() && count + entry.getValue() > TARGET) {
                parts.add(part);
                part = new ArrayList<>();
                count = 0;
            }
            part.add(entry.getKey());
            count += entry.getValue();
        }
        parts.add(part);
        final List<String> filters = new ArrayList<>();
        final List<String> named = new ArrayList<>();
        for (final List<String> each : parts.subList(0, parts.size() - 1)) {
            filters.add("repo:" + String.join(",", each));
            named.addAll(each);
        }
        // The last part takes every repository the others leave, those no held item names among
        // them; a day in one part needs no repository filter at all.
        filters.add(named.isEmpty() ? "" : "-repo:" + String.join(",", named));
        return filters;
    }

    /** {@return the filter of the days from one, inclusive, to another, exclusive; null is open} */
    private static String range(final @Nullable LocalDate from, final @Nullable LocalDate to) {
        final List<String> terms = new ArrayList<>();
        if (from != null) {
            terms.add("updated:>=" + from);
        }
        if (to != null) {
            terms.add("updated:<" + to);
        }
        return String.join(" ", terms);
    }

    private static LocalDate day(final Instant time) {
        return LocalDate.ofInstant(time, ZoneOffset.UTC);
    }
}
