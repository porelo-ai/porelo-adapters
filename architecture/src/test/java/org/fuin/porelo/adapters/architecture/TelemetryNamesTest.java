package org.fuin.porelo.adapters.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every attribute key and measure the adapters record stands in the lists Porelo's parts agreed on.
 * Harm: the telemetry library drops a key it does not know, so what was to be seen is missing
 * without a word.
 */
class TelemetryNamesTest {

    private static final Pattern NAME = Pattern.compile("\"(porelo\\.[a-z_]+[a-z_.]*)\"");

    @Test
    void theAdaptersRecordOnlyTheAgreedKeysAndMeasures() throws IOException {
        final Set<String> agreed = new TreeSet<>(agreed("attribute-keys.txt"));
        agreed.addAll(agreed("metric-names.txt"));

        final Set<String> used = used();

        assertThat(used)
                .as("the names found in the adapters' code")
                .contains("porelo.cache.refresh", "porelo.cache.file.duration");
        assertThat(agreed).as("the agreed keys and measures").containsAll(used);
    }

    /** The first word of each line: a measure's is followed by its unit and kind. */
    private static List<String> agreed(final String list) throws IOException {
        try (InputStream in = TelemetryNamesTest.class.getResourceAsStream(list)) {
            assertThat(in).as("the list %s", list).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .map(line -> line.split(" ", 2)[0])
                    .toList();
        }
    }

    private static Set<String> used() throws IOException {
        final Path adapters = Path.of("..", "adapters");
        try (Stream<Path> files = Files.walk(adapters)) {
            return files.filter(each -> each.toString().endsWith(".java"))
                    .filter(each -> each.toString().contains("/src/main/java/"))
                    .map(TelemetryNamesTest::read)
                    .flatMap(text -> NAME.matcher(text).results().map(found -> found.group(1)))
                    .collect(Collectors.toCollection(TreeSet::new));
        }
    }

    private static String read(final Path file) {
        try {
            return Files.readString(file);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
