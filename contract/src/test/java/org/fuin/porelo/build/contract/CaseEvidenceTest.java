package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.fuin.porelo.build.api.Build;
import org.junit.jupiter.api.Test;

class CaseEvidenceTest {

    private static final List<Build.Run> TRIGGERS =
            List.of(
                    new Build.Run("checks", Build.SUCCESS, "push", "one"),
                    new Build.Run("checks", Build.SUCCESS, "schedule", "two"));
    private static final String PAGE = "https://forge.example/jobs/test";

    @Test
    void emptyTriggersCannotPassAsEvidence() {
        assertThatThrownBy(() -> CaseEvidence.check("triggers", new Build(Build.SUCCESS, "")))
                .as("equal empty expected and actual builds must not satisfy triggers")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("at least two distinct run events");
    }

    @Test
    void triggersWithoutEventsOrLinkedJobsAreRejected() {
        final Build actual =
                new Build(
                        Build.SUCCESS,
                        List.of(new Build.Job("checks / test", Build.SUCCESS)),
                        "",
                        List.of(new Build.Run("checks", Build.SUCCESS)));
        assertThatThrownBy(() -> CaseEvidence.check("triggers", actual))
                .as("a run without a trigger and an unlinked job provide no trigger evidence")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("at least two distinct run events");
    }

    @Test
    void duplicateEventsAndNullDoNotCountAsTwoTriggers() {
        final Build actual =
                new Build(
                        Build.SUCCESS,
                        List.of(),
                        "",
                        List.of(
                                new Build.Run("first", Build.SUCCESS, "push", "one"),
                                new Build.Run("second", Build.SUCCESS, "push", "two"),
                                new Build.Run("third", Build.SUCCESS, null, "three")));
        assertThatThrownBy(() -> CaseEvidence.check("triggers", actual))
                .as("trigger evidence needs distinct non-null events")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("at least two distinct run events");
    }

    @Test
    void everyTriggersJobMustNameARunInTheAnswer() {
        for (final Build.Job unlinked :
                List.of(
                        new Build.Job("unlinked", Build.SUCCESS),
                        new Build.Job("unknown run", Build.SUCCESS, null, "absent", null, null))) {
            final Build actual =
                    new Build(
                            Build.SUCCESS,
                            List.of(
                                    new Build.Job("linked", Build.SUCCESS, null, "one", null, null),
                                    unlinked),
                            "",
                            List.of(
                                    TRIGGERS.get(0),
                                    TRIGGERS.get(1),
                                    new Build.Run("unnamed run", Build.SUCCESS)));
            assertThatThrownBy(() -> CaseEvidence.check("triggers", actual))
                    .as("one linked job cannot conceal a job belonging to no named run")
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("names a run of the answer");
        }
    }

    @Test
    void distinctTriggersWithAllJobsLinkedAreAccepted() {
        final Build actual =
                new Build(
                        Build.SUCCESS,
                        List.of(
                                new Build.Job("first", Build.SUCCESS, null, "one", null, null),
                                new Build.Job("second", Build.SUCCESS, null, "two", null, null)),
                        "",
                        TRIGGERS);
        assertThatCode(() -> CaseEvidence.check("triggers", actual))
                .as("two distinct triggers and jobs linked by run id satisfy the case")
                .doesNotThrowAnyException();
    }

    @Test
    void emptyFailedTestsCannotPassAsEvidence() {
        assertThatThrownBy(() -> CaseEvidence.check("failed-tests", new Build(Build.FAILURE, "")))
                .as("equal empty expected and actual builds must not satisfy failed-tests")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("a failed job with named failed tests and an https page");
    }

    @Test
    void aFailedJobWithoutTestNamesOrAPageIsRejected() {
        final Build actual = failedTests(new Build.Job("test", Build.FAILURE));
        assertThatThrownBy(() -> CaseEvidence.check("failed-tests", actual))
                .as("a failure result alone does not demonstrate failed-test reporting")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("a failed job with named failed tests and an https page");
    }

    @Test
    void aFailedJobNeedsNonemptyTestNames() {
        for (final Build.Job job :
                List.of(
                        new Build.Job("test", Build.FAILURE, null, null, null, PAGE),
                        new Build.Job("test", Build.FAILURE, null, null, List.of(), PAGE))) {
            assertThatThrownBy(() -> CaseEvidence.check("failed-tests", failedTests(job)))
                    .as("a job page cannot replace the names of failed tests")
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("a failed job with named failed tests and an https page");
        }
    }

    @Test
    void aFailedJobNeedsAnHttpsPage() {
        for (final Build.Job job :
                List.of(
                        new Build.Job("test", Build.FAILURE, null, null, List.of("aTest"), null),
                        new Build.Job(
                                "test",
                                Build.FAILURE,
                                null,
                                null,
                                List.of("aTest"),
                                "http://forge.example/jobs/test"))) {
            assertThatThrownBy(() -> CaseEvidence.check("failed-tests", failedTests(job)))
                    .as("failed test names must be accompanied by an HTTPS job page")
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("a failed job with named failed tests and an https page");
        }
    }

    @Test
    void theSameFailedJobMustCarryBothTestNamesAndPage() {
        final Build actual =
                new Build(
                        Build.FAILURE,
                        List.of(
                                new Build.Job(
                                        "failed",
                                        Build.FAILURE,
                                        null,
                                        null,
                                        List.of("aTest"),
                                        null),
                                new Build.Job(
                                        "passed",
                                        Build.SUCCESS,
                                        null,
                                        null,
                                        List.of("aTest"),
                                        PAGE)),
                        "");
        assertThatThrownBy(() -> CaseEvidence.check("failed-tests", actual))
                .as("a successful job's page cannot supply a failed job's missing evidence")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("a failed job with named failed tests and an https page");
    }

    @Test
    void aFailedJobWithTestNamesAndAnHttpsPageIsAccepted() {
        final Build actual =
                failedTests(
                        new Build.Job("test", Build.FAILURE, null, null, List.of("aTest"), PAGE));
        assertThatCode(() -> CaseEvidence.check("failed-tests", actual))
                .as("a failed job reports both failed tests and its HTTPS page")
                .doesNotThrowAnyException();
    }

    @Test
    void triggersWithoutJobsAreRejected() {
        final Build actual = new Build(Build.SUCCESS, List.of(), "", TRIGGERS);
        assertThatThrownBy(() -> CaseEvidence.check("triggers", actual))
                .as("runs with distinct triggers but no jobs answer only half of the case")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("jobs of the runs");
    }

    @Test
    void aCaseThatHoldsNothingBeyondItsVerdictPasses() {
        assertThatCode(() -> CaseEvidence.check("passed", new Build(Build.SUCCESS, "")))
                .doesNotThrowAnyException();
    }

    @Test
    void theSuiteRefusesAnEmptyTriggersAnswerItsAdapterExpects() {
        // The suite compares an answer with the adapter's own expectation: both empty agree.
        final Build empty = new Build(Build.SUCCESS, "");
        assertThatThrownBy(
                        () ->
                                AdapterContract.compareBuild(
                                        named(ContractCase.TRIGGERS), empty, empty))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("at least two distinct run events");
    }

    @Test
    void theSuiteRefusesAnEmptyFailedTestsAnswerItsAdapterExpects() {
        final Build empty = new Build(Build.FAILURE, "");
        assertThatThrownBy(
                        () ->
                                AdapterContract.compareBuild(
                                        named(ContractCase.FAILED_TESTS), empty, empty))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("a failed job with named failed tests and an https page");
    }

    private static ContractCase named(final String name) {
        return ContractCase.all().stream()
                .filter(each -> each.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static Build failedTests(final Build.Job job) {
        return new Build(Build.FAILURE, List.of(job), "");
    }
}
