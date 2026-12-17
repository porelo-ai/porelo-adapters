package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The cut of a project's items into GitHub item filters. Harm: an item no filter selects is never
 * cached, and one two filters select is read twice; a day holding most items is read by one lane
 * alone.
 */
class ItemRangesTest {

    private static final Instant NOW = Instant.parse("2026-12-17T21:30:00Z");

    private static final List<String> REPOSITORIES = List.of("o/a", "o/b", "o/c", "o/d");

    /** Every day from a year back to a week ahead, with a repository no held item names. */
    private static List<ItemRanges.Held> probes() {
        final List<ItemRanges.Held> probes = new ArrayList<>();
        for (int day = -365; day <= 7; day++) {
            for (final String repository : List.of("o/a", "o/b", "o/c", "o/d", "o/new")) {
                probes.add(
                        new ItemRanges.Held(
                                NOW.plus(Duration.ofDays(day)).plusSeconds(day * 977L),
                                repository));
            }
        }
        probes.add(new ItemRanges.Held(Instant.EPOCH, "o/a"));
        probes.add(new ItemRanges.Held(Instant.parse("2099-01-01T00:00:00Z"), "o/a"));
        return probes;
    }

    @Test
    void everyTimeAndRepositoryFallsIntoExactlyOneFilterOfAColdRead() {
        assertExactlyOne(ItemRanges.of(List.of(), NOW));
    }

    @Test
    void everyTimeAndRepositoryFallsIntoExactlyOneFilterOfASpreadBoard() {
        final List<ItemRanges.Held> held = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            held.add(
                    new ItemRanges.Held(
                            NOW.minus(Duration.ofHours(i * 3L)),
                            REPOSITORIES.get(i % REPOSITORIES.size())));
        }
        final List<String> filters = ItemRanges.of(held, NOW);

        assertThat(filters.size())
                .as("ranges of about %d items for 2000 spread items", ItemRanges.TARGET)
                .isBetween(2000 / ItemRanges.TARGET, 2 * 2000 / ItemRanges.TARGET);
        assertExactlyOne(filters);
    }

    @Test
    void aDayHoldingMostItemsIsCutByRepositoryAndAnUnknownOneStillFallsIntoIt() {
        final List<ItemRanges.Held> held = new ArrayList<>();
        final Instant lump = Instant.parse("2026-11-21T10:00:00Z");
        for (int i = 0; i < 900; i++) {
            held.add(
                    new ItemRanges.Held(
                            lump.plusSeconds(i), REPOSITORIES.get(i % REPOSITORIES.size())));
        }
        for (int i = 0; i < 60; i++) {
            held.add(new ItemRanges.Held(NOW.minus(Duration.ofDays(i)), "o/a"));
        }
        final List<String> filters = ItemRanges.of(held, NOW);

        assertThat(filters.stream().filter(f -> f.contains("updated:>=2026-11-21 ")).toList())
                .as("the lumped day's filters, each a part of its repositories")
                .containsExactly(
                        "updated:>=2026-11-21 updated:<2026-11-22 repo:o/a",
                        "updated:>=2026-11-21 updated:<2026-11-22 repo:o/b",
                        "updated:>=2026-11-21 updated:<2026-11-22 repo:o/c",
                        "updated:>=2026-11-21 updated:<2026-11-22 -repo:o/a,o/b,o/c");
        assertExactlyOne(filters);
    }

    @Test
    void twoLumpedDaysInARowLeaveNoEmptyRangeBetweenThem() {
        final List<ItemRanges.Held> held = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            held.add(
                    new ItemRanges.Held(
                            Instant.parse("2026-11-21T10:00:00Z").plus(Duration.ofDays(i % 2)),
                            REPOSITORIES.get(i % REPOSITORIES.size())));
        }
        final List<String> filters = ItemRanges.of(held, NOW);

        assertThat(filters)
                .as("no range from a day to the same day")
                .noneMatch(f -> f.equals("updated:>=2026-11-22 updated:<2026-11-22"));
        assertExactlyOne(filters);
    }

    private static void assertExactlyOne(final List<String> filters) {
        for (final ItemRanges.Held probe : probes()) {
            assertThat(filters.stream().filter(f -> selects(f, probe)).toList())
                    .as("the filters that select an item of %s", probe)
                    .hasSize(1);
        }
    }

    /** GitHub's item filter as measured: terms combined by and, days in UTC. */
    private static boolean selects(final String filter, final ItemRanges.Held item) {
        final LocalDate day = LocalDate.ofInstant(item.updatedAt(), ZoneOffset.UTC);
        for (final String term : filter.isBlank() ? new String[0] : filter.split(" ")) {
            final boolean selected;
            if (term.startsWith("updated:>=")) {
                selected = !day.isBefore(LocalDate.parse(term.substring(10)));
            } else if (term.startsWith("updated:<")) {
                selected = day.isBefore(LocalDate.parse(term.substring(9)));
            } else if (term.startsWith("-repo:")) {
                selected = !List.of(term.substring(6).split(",")).contains(item.repository());
            } else if (term.startsWith("repo:")) {
                selected = List.of(term.substring(5).split(",")).contains(item.repository());
            } else {
                throw new AssertionError("a term GitHub was not seen to understand: " + term);
            }
            if (!selected) {
                return false;
            }
        }
        return true;
    }
}
