package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.management.ManagementFactory;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * How a whole board's answer grows with the board: linear in its issues, and an issue that did not
 * change costs next to nothing to answer again. Judged by the allocated bytes and the CPU time of
 * the answering thread. A loaded machine moves the CPU time, so its bound leaves room for that.
 */
class CacheGrowthTest {

    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static final List<Cached.Field> FIELDS =
            List.of(
                    new Cached.Field(
                            "F_status",
                            1,
                            "Status",
                            "SINGLE_SELECT",
                            List.of("New", "Backlog", "In progress", "Review", "Done"),
                            List.of("o1", "o2", "o3", "o4", "o5")),
                    new Cached.Field("F_estimate", 2, "Estimate", "NUMBER", List.of(), List.of()));

    /**
     * {@return a cache of n issues shaped like a real board: one story per six sub-issues, each
     * sub-issue blocked by its previous sibling, every issue an item with a status}
     */
    static Cache board(final int n) {
        final List<Cached.Issue> issues = new ArrayList<>();
        final List<Cached.Item> items = new ArrayList<>();
        @Nullable String story = null;
        int storyIndex = -1;
        List<String> children = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            final String id = "I_" + i;
            final boolean isStory = (i - 1) % 7 == 0;
            if (isStory) {
                finish(issues, storyIndex, children);
                story = id;
                storyIndex = issues.size();
                children = new ArrayList<>();
            } else {
                children.add(id);
            }
            final List<String> blockedBy =
                    !isStory && children.size() > 1
                            ? List.of(children.get(children.size() - 2))
                            : List.of();
            issues.add(
                    new Cached.Issue(
                            id,
                            "acme/app",
                            i,
                            1000L + i,
                            "https://github.com/acme/app/issues/" + i,
                            "Issue " + i,
                            "Some text of issue " + i,
                            i % 5 == 0 ? "CLOSED" : "OPEN",
                            null,
                            isStory ? "Story" : "Task",
                            List.of("area-" + i % 4),
                            List.of(),
                            "ann",
                            "MEMBER",
                            "2026-12-01T10:00:00Z",
                            "2026-11-30T10:00:00Z",
                            i % 5 == 0 ? "2026-12-02T10:00:00Z" : null,
                            0,
                            List.of(),
                            isStory ? null : story,
                            blockedBy,
                            List.of(),
                            0,
                            blockedBy.size(),
                            false,
                            0));
            items.add(
                    new Cached.Item(
                            "PVTI_" + i,
                            id,
                            false,
                            "2026-12-01T10:00:00Z",
                            List.of(
                                    new Cached.Value(
                                            "F_status",
                                            "o" + (1 + i % 5),
                                            List.of(
                                                            "New",
                                                            "Backlog",
                                                            "In progress",
                                                            "Review",
                                                            "Done")
                                                    .get(i % 5),
                                            null,
                                            "2026-12-01T10:00:00Z"),
                                    new Cached.Value(
                                            "F_estimate", null, null, (double) (i % 8), null))));
        }
        finish(issues, storyIndex, children);
        final Cache cache = new Cache(Cached.State.empty(), InstantSource.system());
        cache.hardRefresh(
                "P1",
                "2026-12-01T10:00:00Z",
                FIELDS,
                List.of(),
                List.of(new Cached.Repository("acme/app", n, "2026-12-01T10:00:00Z")),
                issues,
                items);
        return cache;
    }

    private static void finish(
            final List<Cached.Issue> issues, final int index, final List<String> children) {
        if (index >= 0) {
            issues.set(index, Cache.withChildren(issues.get(index), children));
        }
    }

    /** {@return the bytes the current thread allocates for one whole board's answer} */
    private static long bytes(final Cache cache) {
        final long before = THREADS.getCurrentThreadAllocatedBytes();
        cache.board();
        return THREADS.getCurrentThreadAllocatedBytes() - before;
    }

    /** {@return the least CPU nanoseconds of a first whole answer, on fresh caches of n issues} */
    private static long firstAnswerNanos(final int n) {
        long least = Long.MAX_VALUE;
        for (int round = 0; round < 3; round++) {
            final Cache cache = board(n);
            final long before = THREADS.getCurrentThreadCpuTime();
            cache.board();
            least = Math.min(least, THREADS.getCurrentThreadCpuTime() - before);
        }
        return least;
    }

    @Test
    void anUnchangedBoardIsAnsweredAgainForAFewHundredBytesAnIssueAtAnySize() {
        for (final int n : List.of(1000, 4000)) {
            final Cache cache = board(n);
            cache.board();
            long least = Long.MAX_VALUE;
            for (int round = 0; round < 3; round++) {
                least = Math.min(least, bytes(cache));
            }

            assertThat(least / n)
                    .as(
                            "bytes an issue for answering %d unchanged issues again: their kept"
                                    + " models, not each built anew (about 20 KB an issue)",
                            n)
                    .isLessThan(2048);
        }
    }

    @Test
    void aFirstWholeAnswerGrowsLinearlyWithTheBoard() {
        // Warmed once, so the compiler's work stays out of the figures.
        firstAnswerNanos(2000);
        final long small = firstAnswerNanos(2000);
        final long large = firstAnswerNanos(8000);

        assertThat((double) large / small)
                .as(
                        "a board four times as large costs about four times as much, never the"
                                + " sixteen times of a scan of all issues for each (2000: %d ms,"
                                + " 8000: %d ms)",
                        small / 1_000_000, large / 1_000_000)
                // With four busy threads per processor, linear measured up to 6.45 and a scan of
                // all issues for each 8.6 and more.
                .isLessThan(7.5);
    }
}
