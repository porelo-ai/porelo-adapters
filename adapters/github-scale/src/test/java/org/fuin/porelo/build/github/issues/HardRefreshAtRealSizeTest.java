package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.forge.github.fake.BoardShape;
import org.fuin.porelo.forge.github.fake.CostModel;
import org.fuin.porelo.forge.github.fake.Served;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A person's Refresh of a board of porelo-ai/1's shape, its items lumped on one day as GitHub's
 * test project's are, with the latencies measured on GitHub. Harm: the Refresh keeps the person
 * waiting a minute and a half, or answers another board than a read of every page one after the
 * other does. The cold read cuts the items by days back from today, the Refresh by the days and
 * repositories the cache holds, so the two answer the same board through other ranges; the
 * sequential read's answer is compared by running this case on the code before the ranges.
 */
class HardRefreshAtRealSizeTest {

    /**
     * porelo-ai/1 as its cache held it: 22 repositories, 2234 items, 3869 issues in the
     * repositories' lists, about 837 of them with blockers or sub-issues.
     */
    static final BoardShape PORELO_AI_ONE =
            new BoardShape(
                    22,
                    2234,
                    20,
                    3869 - (2234 - 20),
                    0.6,
                    600,
                    6.0,
                    0.07,
                    12,
                    2.0,
                    1.5,
                    Map.of(50, 1200, 90, 6000, 99, 20000),
                    60,
                    7,
                    4);

    /** The share of the items on the one lumped day, as on GitHub's test project (184 of 197). */
    static final int LUMPED_PERCENT = 93;

    /** The bound a Refresh of porelo-ai/1 is to meet. */
    static final Duration BOUND = Duration.ofSeconds(35);

    /**
     * The time to GitHub's answer by request kind, measured by a timed hard refresh on GitHub: an
     * item page of a hundred with values 1.5 to 1.9 s, a REST list page 0.7 to 1.35 s, an issue
     * read of a hundred ids 4.3 s; a page of a hundred items' times 0.92 s (20 pages in 18.3 s).
     * The upper end of each, so the bound holds for the slower pages. The fake waits each answer's
     * whole time, so the adapter's own work between requests counts as it would against GitHub.
     */
    static CostModel measured() {
        return new CostModel(
                Map.of(
                        "GraphQL ProjectItemValues", Duration.ofMillis(1900),
                        "GraphQL ProjectItemStamps", Duration.ofMillis(920),
                        "GraphQL IssueBoard", Duration.ofMillis(4300),
                        "GraphQL IssueBoardByNumber", Duration.ofMillis(4300),
                        "GraphQL Look", Duration.ofMillis(550),
                        "GET /repos/{owner}/{repo}/issues", Duration.ofMillis(1350)),
                Duration.ofMillis(400),
                1_500_000,
                1);
    }

    @Test
    void aRefreshOfABoardOfPoreloAiOnesShapeReadsItWholeWithinTheBound(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Early in a day, so the lumped items' seconds stay within it whenever the case runs.
        final Instant lumped =
                Instant.now()
                        .truncatedTo(ChronoUnit.DAYS)
                        .minus(Duration.ofDays(30))
                        .plus(Duration.ofHours(1));
        try (ScaleRig rig =
                new ScaleRig(
                        "aRefreshOfABoardOfPoreloAiOnesShapeReadsItWholeWithinTheBound",
                        files,
                        PORELO_AI_ONE,
                        measured(),
                        (index, old) ->
                                index % 100 < LUMPED_PERCENT
                                        ? lumped.plusSeconds(index)
                                        : lumped.plus(Duration.ofDays(1 + index % 29)))) {
            final BoardContent cold =
                    (BoardContent) rig.prepare(() -> rig.tracker.read(new View.WholeBoard()));

            final var refresh =
                    rig.measure(
                            "a person's Refresh with the cache held",
                            () -> rig.tracker.read(new View.Reload()));
            final BoardContent board = (BoardContent) refresh.get();
            final long elapsed = refresh.step().elapsedMillis();
            final List<String> lines = lines(board, rig);
            final String digest = digest(lines);
            final Path directory = Files.createDirectories(Path.of("target", "performance"));
            Files.write(directory.resolve("real-size-board.txt"), lines, StandardCharsets.UTF_8);
            timeline(rig, directory.resolve("real-size-requests.txt"));
            rig.target("Refresh, elapsed ms", "at most " + BOUND.toMillis(), elapsed, true);
            rig.target("board answer, SHA-256 in its order", "recorded", digest, true);
            rig.target("board answer, issues", "recorded", board.issues().size(), true);

            assertThat(lines)
                    .as("the Refresh's answer, issue by issue in its order, as the cold read's")
                    .containsExactlyElementsOf(lines(cold, rig));

            assertThat(elapsed)
                    .as(
                            "elapsed ms of a Refresh of porelo-ai/1's shape: target at most %d,"
                                    + " was %d; requests %s; board digest %s over %d issues",
                            BOUND.toMillis(),
                            elapsed,
                            refresh.step().kinds(),
                            digest,
                            board.issues().size())
                    .isLessThanOrEqualTo(BOUND.toMillis());
        }
    }

    /** An ISO time, which the digest takes as its distance from the board's making. */
    private static final Pattern TIME =
            Pattern.compile("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(\\.\\d+)?Z");

    /**
     * {@return the board answer as lines, one an issue in its order, then the schema: each record
     * by its parts, each map by its keys, since a map's order says nothing, and every time written
     * as its distance from the earliest, since the board is made at the run's time, so two runs on
     * the same seed compare alike}
     */
    private static List<String> lines(final BoardContent board, final ScaleRig rig) {
        final List<String> lines = new ArrayList<>();
        for (final Issue issue : board.issues()) {
            lines.add(canonical(issue));
        }
        lines.add(canonical(rig.tracker.read(new View.BoardSchema())));
        final Instant base =
                lines.stream()
                        .flatMap(line -> TIME.matcher(line).results())
                        .map(found -> Instant.parse(found.group()))
                        .min(Instant::compareTo)
                        .orElse(Instant.EPOCH);
        return lines.stream().map(line -> relative(line, base)).toList();
    }

    /** {@return a value as one line: a record by its parts, a map by its keys, a list in order} */
    private static String canonical(final @Nullable Object value) {
        if (value instanceof Record record) {
            final StringBuilder out =
                    new StringBuilder(record.getClass().getSimpleName()).append('[');
            for (final RecordComponent part : record.getClass().getRecordComponents()) {
                try {
                    out.append(part.getName())
                            .append('=')
                            .append(canonical(part.getAccessor().invoke(record)))
                            .append(';');
                } catch (final ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
            return out.append(']').toString();
        }
        if (value instanceof Map<?, ?> map) {
            final TreeMap<String, String> sorted = new TreeMap<>();
            map.forEach((key, each) -> sorted.put(canonical(key), canonical(each)));
            return sorted.toString();
        }
        if (value instanceof Set<?> set) {
            return set.stream()
                    .map(HardRefreshAtRealSizeTest::canonical)
                    .sorted()
                    .toList()
                    .toString();
        }
        if (value instanceof Collection<?> list) {
            return list.stream().map(HardRefreshAtRealSizeTest::canonical).toList().toString();
        }
        return String.valueOf(value).replace("\\", "\\\\").replace("\n", "\\n");
    }

    /** Writes each request of the step measured: its kind and its charged start and end. */
    private static void timeline(final ScaleRig rig, final Path file) throws IOException {
        final List<String> lines = new ArrayList<>();
        for (final Served one : rig.github.served()) {
            lines.add(one.start().toMillis() + " " + one.end().toMillis() + " " + one.kind());
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    private static String relative(final String text, final Instant base) {
        final Matcher matcher = TIME.matcher(text);
        final StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            final long seconds = Duration.between(base, Instant.parse(matcher.group())).toSeconds();
            matcher.appendReplacement(out, "T" + seconds);
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String digest(final List<String> lines) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (final String line : lines) {
                digest.update(line.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
