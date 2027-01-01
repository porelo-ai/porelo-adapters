package org.fuin.porelo.adapters.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Whether the Build takes a run of the suite for a scenario that ran. Harm: a release of an adapter
 * whose scenario never ran, since Maven is green when nothing was selected.
 */
@EnabledOnOs(value = OS.LINUX, disabledReason = "the Build runs the scenario on Linux alone")
class ScenarioRanTest {
    private static final String PASSED = "<testcase name=\"on Forgejo\" time=\"61.2\"/>";

    private static final String NOT_SELECTED =
            "<testcase name=\"on GitHub\"><skipped message=\"&apos;cucumber.filter.tags=@forgejo&apos;"
                    + " did not match this scenario\"/></testcase>";

    @TempDir Path dir;

    @Test
    void oneScenarioThatPassedIsTakenBesideOneTheTagLeavesOut() throws Exception {
        report(PASSED + NOT_SELECTED);

        final Result run = check();

        assertThat(run.exit()).as("exit for one that passed:%n%s", run.output()).isZero();
    }

    @Test
    void aRunWithoutAReportIsRefused() throws Exception {
        assertRefused("no report");
    }

    @Test
    void aRunWithoutAnyScenarioIsRefused() throws Exception {
        report("");
        assertRefused("an empty report");
    }

    @Test
    void aTagThatSelectsNothingIsRefused() throws Exception {
        report(NOT_SELECTED + NOT_SELECTED);
        assertRefused("no scenario selected");
    }

    @Test
    void aScenarioThatSkippedItselfIsRefused() throws Exception {
        report("<testcase name=\"on Forgejo\"><skipped message=\"no forge\"/></testcase>");
        assertRefused("a skipped scenario");
    }

    @Test
    void aFailedScenarioIsRefusedEvenBesideOneThatPassed() throws Exception {
        report(PASSED + "<testcase name=\"other\"><failure message=\"red\"/></testcase>");
        assertRefused("a failed scenario");
    }

    @Test
    void twoScenariosAreRefused() throws Exception {
        report(PASSED + PASSED);
        assertRefused("two scenarios");
    }

    private void report(final String cases) throws Exception {
        Files.writeString(
                dir.resolve("TEST-AcceptanceIT.xml"), "<testsuite>" + cases + "</testsuite>");
    }

    private void assertRefused(final String what) throws Exception {
        final Result run = check();
        assertThat(run.exit()).as("exit for %s:%n%s", what, run.output()).isEqualTo(1);
        assertThat(run.output()).as("the reason for %s", what).startsWith("::error::");
    }

    private Result check() throws Exception {
        final Path script =
                Path.of("../.github/scripts/scenario-ran.py").toAbsolutePath().normalize();
        final Path out = Files.createTempFile("scenario-ran", ".txt");
        try {
            final Process process =
                    new ProcessBuilder("python3", "-I", script.toString(), dir.toString())
                            .redirectErrorStream(true)
                            .redirectOutput(out.toFile())
                            .start();
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("the script still runs: " + Files.readString(out));
            }
            return new Result(process.exitValue(), Files.readString(out));
        } finally {
            Files.delete(out);
        }
    }

    private record Result(int exit, String output) {}
}
