package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PullListingTest {

    private static final PullRow ROW =
            new PullRow("u", 1, "t", "h", PullState.OPEN, PullRequestOpening.UNKNOWN);

    @Test
    void noCursorBeginsAtThePageOneAndACursorAtItsOwnPage() {
        assertThat(PullListing.firstPage(null)).isEqualTo(1);
        assertThat(PullListing.firstPage("7")).isEqualTo(7);
        assertThat(PullListing.firstPage("100000")).isEqualTo(100_000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "01", "-1", "1.5", "abc", "100001", "1234567", " 1"})
    void aCursorNoOneGaveIsRefusedWithoutWordsOfItsOwn(final String cursor) {
        assertThatThrownBy(() -> PullListing.firstPage(cursor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("not a cursor this adapter gave");
    }

    @Test
    void thePageWithRowsEndsTheReadAndNamesTheNext() {
        final List<Integer> asked = new ArrayList<>();
        final PullListing listing =
                PullListing.list(
                        3,
                        page -> {
                            asked.add(page);
                            return new PullListing.Fetched(List.of(ROW), true);
                        });

        assertThat(asked).containsExactly(3);
        assertThat(listing.rows()).containsExactly(ROW);
        assertThat(listing.cursor()).isEqualTo("4");
    }

    @Test
    void thePageWithoutMoreEndsTheListWithNoCursor() {
        assertThat(
                        PullListing.list(1, page -> new PullListing.Fetched(List.of(ROW), false))
                                .cursor())
                .isNull();
    }

    @Test
    void emptyPagesAreReadOnFivePagesAtMostAndTheCursorFollowsThem() {
        final List<Integer> asked = new ArrayList<>();
        final PullListing listing =
                org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                        Duration.ofSeconds(10),
                        () ->
                                PullListing.list(
                                        2,
                                        page -> {
                                            asked.add(page);
                                            return new PullListing.Fetched(List.of(), true);
                                        }));

        assertThat(asked).containsExactly(2, 3, 4, 5, 6);
        assertThat(listing.rows()).isEmpty();
        assertThat(listing.cursor()).isEqualTo("7");
    }

    @Test
    void aRowAfterEmptyPagesEndsTheReadThere() {
        final PullListing listing =
                PullListing.list(
                        1,
                        page ->
                                new PullListing.Fetched(
                                        page == 3 ? List.of(ROW) : List.of(), true));

        assertThat(listing.rows()).containsExactly(ROW);
        assertThat(listing.cursor()).isEqualTo("4");
    }

    @ParameterizedTest
    @CsvSource({"99999, 100000", "100000, ''"})
    void aCursorTheListWouldRefuseIsNeverHandedOut(final String from, final String next) {
        final PullListing listing =
                PullListing.list(
                        PullListing.firstPage(from),
                        page -> new PullListing.Fetched(List.of(ROW), true));

        assertThat(listing.cursor()).isEqualTo(next.isEmpty() ? null : next);
    }

    @Test
    void aCursorAfterEmptyPagesPastTheLimitIsNull() {
        assertThat(
                        PullListing.list(99_999, page -> new PullListing.Fetched(List.of(), true))
                                .cursor())
                .isNull();
    }

    @Test
    void aRowFitsOnlyItsStateAndAuthorWithoutRegardToCase() {
        assertThat(PullListing.fits(PullState.OPEN, PullState.OPEN, null, null)).isTrue();
        assertThat(PullListing.fits(PullState.OPEN, PullState.CLOSED, null, "a")).isFalse();
        assertThat(PullListing.fits(PullState.OPEN, PullState.OPEN, "Ann", "aNN")).isTrue();
        assertThat(PullListing.fits(PullState.OPEN, PullState.OPEN, "ann", "bob")).isFalse();
        assertThat(PullListing.fits(PullState.OPEN, PullState.OPEN, "ann", null)).isFalse();
    }

    @Test
    void theStatesAreToldApartByTheForgesFlags() {
        assertThat(PullState.of(true, false)).isEqualTo(PullState.OPEN);
        assertThat(PullState.of(false, true)).isEqualTo(PullState.MERGED);
        assertThat(PullState.of(false, false)).isEqualTo(PullState.CLOSED);
        assertThat(PullState.MERGED.forgeList()).isEqualTo("closed");
        assertThat(PullState.OPEN.wire()).isEqualTo("open");
    }
}
