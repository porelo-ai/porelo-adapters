package org.fuin.porelo.build.review;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;
import org.jspecify.annotations.Nullable;

/**
 * One page of a repository's pull requests in one state, as the contract pages them: the cursor is
 * the number of the forge's page the next call begins at, and the forge's pages that a state or
 * author filter empties are read on within the call's bounds.
 *
 * @param rows The rows, newest created first, in the order the forge lists them.
 * @param cursor Where the next page begins, or {@code null} after the last.
 */
public record PullListing(List<PullRow> rows, @Nullable String cursor) {

    /** How many rows a forge page holds. */
    public static final int PER_PAGE = 30;

    /** At most this many forge pages one call reads, however few rows they yield. */
    public static final int MOST_PAGES = 5;

    private static final int MOST_CURSOR = 100_000;

    /**
     * One forge page, already filtered.
     *
     * @param rows The rows that fit the state and author wanted.
     * @param more Whether the forge has a page after this one.
     */
    public record Fetched(List<PullRow> rows, boolean more) {}

    /**
     * Reads which forge page a cursor names, before any request is made.
     *
     * @param cursor The cursor an earlier answer gave, or {@code null} for the first page.
     * @return The forge's page number, from 1.
     * @throws IllegalArgumentException If the cursor is none this adapter gave.
     */
    public static int firstPage(@Nullable String cursor) {
        if (cursor == null) {
            return 1;
        }
        if (!cursor.matches("[1-9][0-9]{0,5}") || Integer.parseInt(cursor) > MOST_CURSOR) {
            throw new IllegalArgumentException("not a cursor this adapter gave");
        }
        return Integer.parseInt(cursor);
    }

    /**
     * Reads the forge's page from {@code first} on, and the pages after it until a row is found. A
     * cursor is handed out only when {@link #firstPage} would take it.
     *
     * @param first The forge page to begin at, from {@link #firstPage}.
     * @param fetch Reads one forge page, numbered from 1, and filters it.
     * @return The rows and the next cursor.
     */
    public static PullListing list(int first, IntFunction<Fetched> fetch) {
        final List<PullRow> rows = new ArrayList<>();
        for (int page = first; page < first + MOST_PAGES; page++) {
            final Fetched read = fetch.apply(page);
            rows.addAll(read.rows());
            if (!read.more()) {
                return new PullListing(List.copyOf(rows), null);
            }
            if (!rows.isEmpty()) {
                return new PullListing(List.copyOf(rows), next(page + 1));
            }
        }
        return new PullListing(List.of(), next(first + MOST_PAGES));
    }

    private static @Nullable String next(int page) {
        return page > MOST_CURSOR ? null : String.valueOf(page);
    }

    /**
     * Whether a row belongs in a list.
     *
     * @param wanted The state asked for.
     * @param state The row's state.
     * @param author The author asked for, or {@code null} for every author.
     * @param login The row's author's login, or {@code null} when the forge names none.
     * @return Whether it fits.
     */
    public static boolean fits(
            PullState wanted, PullState state, @Nullable String author, @Nullable String login) {
        if (wanted != state) {
            return false;
        }
        return author == null
                || login != null
                        && login.toLowerCase(Locale.ROOT).equals(author.toLowerCase(Locale.ROOT));
    }
}
