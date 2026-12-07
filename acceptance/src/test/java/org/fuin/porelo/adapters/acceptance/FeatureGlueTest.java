package org.fuin.porelo.adapters.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.plugin.ConcurrentEventListener;
import io.cucumber.plugin.event.EventPublisher;
import io.cucumber.plugin.event.TestCaseStarted;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every step of every feature has exactly one glue, in the kit or in this module, checked by a dry
 * run in an ordinary build rather than minutes into a live run against a forge.
 */
class FeatureGlueTest {

    /** Where the module's features lie, relative to the module, which is a test's working dir. */
    private static final Path RESOURCES = Path.of("src", "test", "resources");

    /**
     * How many features the module holds. A feature added or removed changes it here, so a walk
     * that stopped finding them cannot pass on an empty set.
     */
    private static final int FEATURES = 2;

    private static final Set<String> RAN = ConcurrentHashMap.newKeySet();

    static List<String> features() throws IOException {
        try (Stream<Path> paths = Files.walk(RESOURCES)) {
            return paths.filter(path -> path.getFileName().toString().endsWith(".feature"))
                    .map(path -> RESOURCES.relativize(path).toString())
                    .sorted()
                    .toList();
        }
    }

    /** Counts the scenarios a dry run took, so a run that read none cannot pass as checked. */
    public static final class Scenarios implements ConcurrentEventListener {

        static final AtomicInteger TAKEN = new AtomicInteger();

        @Override
        public void setEventPublisher(final EventPublisher publisher) {
            publisher.registerHandlerFor(TestCaseStarted.class, event -> TAKEN.incrementAndGet());
        }
    }

    @ParameterizedTest
    @MethodSource("features")
    void everyStepHasExactlyOneGlue(final String feature) {
        RAN.add(feature);
        Scenarios.TAKEN.set(0);

        final byte exit =
                io.cucumber.core.cli.Main.run(
                        new String[] {
                            "--dry-run",
                            "--glue",
                            "org.fuin.porelo.acceptance",
                            "--glue",
                            "org.fuin.porelo.adapters.acceptance",
                            // Replaces a tag filter the build or the environment sets, which would
                            // leave every scenario out and the dry run checking nothing.
                            "--tags",
                            "not @porelo-no-such-tag",
                            "--plugin",
                            "summary",
                            "--plugin",
                            Scenarios.class.getName(),
                            "classpath:" + feature
                        },
                        Thread.currentThread().getContextClassLoader());

        assertThat(exit)
                .as("a dry run of %s finds an undefined or ambiguous step", feature)
                .isZero();
        assertThat(Scenarios.TAKEN.get())
                .as("the scenarios the dry run of %s took", feature)
                .isPositive();
    }

    @AfterAll
    static void everyFeatureWasDryRun() throws IOException {
        assertThat(features()).as("the features under %s", RESOURCES).hasSize(FEATURES);
        assertThat(RAN)
                .as("the features the dry run took, against those the module holds")
                .containsExactlyInAnyOrderElementsOf(features());
    }
}
