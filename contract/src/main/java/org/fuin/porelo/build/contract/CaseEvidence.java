package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import org.fuin.porelo.build.api.Build;

/**
 * What a case holds beyond its verdict, asked of the adapter's actual answer, so an adapter whose
 * expected and actual answers are both empty cannot pass it.
 */
final class CaseEvidence {

    private CaseEvidence() {
        throw new UnsupportedOperationException("Utility");
    }

    /**
     * Holds the actual answer of a case to what the case holds; a case that holds nothing beyond
     * its verdict passes.
     *
     * @param name The case's name.
     * @param actual The adapter's actual answer.
     */
    static void check(final String name, final Build actual) {
        if (ContractCase.TRIGGERS.equals(name)) {
            triggers(actual);
        } else if (ContractCase.FAILED_TESTS.equals(name)) {
            failedTests(actual);
        }
    }

    private static void triggers(final Build actual) {
        assertThat(
                        actual.runs().stream()
                                .map(Build.Run::event)
                                .filter(Objects::nonNull)
                                .distinct()
                                .count())
                .as("triggers: at least two distinct run events")
                .isGreaterThanOrEqualTo(2);
        assertThat(actual.jobs()).as("triggers: jobs of the runs").isNotEmpty();
        final List<String> ids =
                actual.runs().stream().map(Build.Run::id).filter(Objects::nonNull).toList();
        for (final Build.Job job : actual.jobs()) {
            assertThat(job.run())
                    .as("triggers: job %s names a run of the answer", job.name())
                    .isNotNull()
                    .isIn(ids);
        }
    }

    private static void failedTests(final Build actual) {
        assertThat(actual.jobs())
                .as("failed-tests: a failed job with named failed tests and an https page")
                .anyMatch(
                        job ->
                                Build.FAILURE.equals(job.result())
                                        && job.failedTests() != null
                                        && !job.failedTests().isEmpty()
                                        && job.url() != null
                                        && job.url().startsWith("https://"));
    }
}
