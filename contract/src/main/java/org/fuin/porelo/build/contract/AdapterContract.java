package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * The build, review, directory, administration and issues contracts an adapter's describe names,
 * run through installed executables: its describe against what its test declares, every case of a
 * function it serves, and the typed answer of every function it leaves out.
 *
 * <p>A case is answered by the adapter's own reader built on a fake of its forge client: the
 * adapter's test names a faked main that reads the case from {@link FakedCase} and builds its
 * reader on a fake that answers it. Nothing of a forge's wire format takes part.
 */
public abstract class AdapterContract {

    private final Class<?> fakedMain;
    private final String forge;

    /**
     * Configures an adapter's contract tests.
     *
     * @param fakedMain The adapter's test main that serves its reader on a fake of its forge
     *     client, for the case {@link FakedCase#name()} names.
     * @param forge Its name, as its describe gives it.
     */
    protected AdapterContract(final Class<?> fakedMain, final String forge) {
        this.fakedMain = fakedMain;
        this.forge = forge;
    }

    /**
     * Returns what the adapter's describe must say: its name, its services with their functions and
     * credential kinds, and its git addresses. The suite holds the adapter to it.
     *
     * @return The declared describe.
     */
    protected abstract AdapterDescription declared();

    /**
     * Returns the answer the adapter must give to a build case on the fake its faked main builds
     * for that case: the head's commit (or {@code null} for an absent branch), the {@link Build},
     * or the {@link BuildRefused} whose reason and retry time it must refuse with.
     *
     * @param name The case's name, one of the published build cases.
     * @return The expected answer.
     */
    protected abstract @Nullable Object expectedBuildAnswer(String name);

    /**
     * Returns what differs at this adapter's forge in a service case: the value of each placeholder
     * the case names, and which outcome holds where the case lists several. The suite asks it for
     * every case it runs and refuses a value that is missing or that the case does not name.
     *
     * @param name The case's name, one of the published service cases.
     * @return The values, {@link ServiceValues#NONE} for a case that asks for none.
     */
    protected abstract ServiceValues serviceValues(String name);

    /**
     * Holds the published cases to the declared describe: each function it names, of every service,
     * has a case that exercises it.
     *
     * @throws java.io.IOException When a published case cannot be read.
     */
    @Test
    public final void everyDescribedFunctionHasACase() throws java.io.IOException {
        // A function without a case passes as tested although nothing asked it.
        assertThat(ServiceCase.uncovered(declared(), ServiceCase.all()))
                .as("the functions the %s adapter describes that no published case asks", forge)
                .isEmpty();
    }

    /**
     * Exercises every shared build case through a fresh installed adapter on a faked client.
     *
     * @return One named dynamic test per contract case.
     */
    @TestFactory
    public final Stream<DynamicTest> everyAdapterAnswersTheBuildContract() {
        // A wrong verdict or refusal sends a task down the wrong path.
        return ContractCase.all().stream()
                .map(each -> DynamicTest.dynamicTest(each.name(), () -> run(each)));
    }

    /**
     * Exercises each published case of the review, directory, administration and issues services
     * whose function its declared describe names, through a fresh executable on a faked client.
     *
     * @return One dynamic test per such case.
     * @throws java.io.IOException When a published case cannot be read.
     */
    @TestFactory
    public final Stream<DynamicTest> everyAdapterAnswersTheServiceContracts()
            throws java.io.IOException {
        final AdapterDescription declared = declared();
        return ServiceCase.all().stream()
                .filter(each -> declared.serves(each.service(), each.function()))
                .map(
                        each ->
                                DynamicTest.dynamicTest(
                                        each.name(),
                                        () ->
                                                scratch(
                                                        "r-",
                                                        scratch ->
                                                                ServiceProcess.run(
                                                                        executable(
                                                                                scratch,
                                                                                each.name()),
                                                                        forge,
                                                                        scratch,
                                                                        each.with(
                                                                                serviceValues(
                                                                                        each
                                                                                                .name())),
                                                                        FakedInstance.fresh()))));
    }

    /** What runs in a scratch directory of its own. */
    private interface InScratch {
        void run(Path scratch) throws Exception;
    }

    private static void scratch(final String prefix, final InScratch body) throws Exception {
        Files.createDirectories(Path.of("target"));
        final Path scratch = Files.createTempDirectory(Path.of("target"), prefix);
        try {
            body.run(scratch);
        } finally {
            try (Stream<Path> paths = Files.walk(scratch)) {
                for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    private Path executable(final Path scratch, final String name) throws java.io.IOException {
        return JavaExecutable.write(scratch, fakedMain, Map.of(FakedCase.CASE_PROPERTY, name));
    }

    private void run(final ContractCase test) throws Exception {
        scratch(
                "c-",
                scratch -> {
                    final FakedInstance instance = FakedInstance.fresh();
                    final @Nullable Object expected = expectedBuildAnswer(test.name());
                    try (InstalledBuildReader reader =
                            new InstalledBuildReader(
                                    forge,
                                    JavaExecutable.catalog(
                                            scratch, forge, executable(scratch, test.name())),
                                    scratch.resolve("s"))) {
                        final Target target =
                                new Target(
                                        "https://forge.example/" + test.repository() + ".git",
                                        FakedCase.API,
                                        instance.token());
                        compare(test, expected, reader, target);
                    }
                });
    }

    private static void compare(
            final ContractCase test,
            final @Nullable Object expected,
            final InstalledBuildReader reader,
            final Target target) {
        if (test.expected() instanceof ContractCase.Refusal refusal) {
            assertThat(expected)
                    .as("%s: the adapter's test expects a refusal", test.name())
                    .isInstanceOf(BuildRefused.class);
            if (!(expected instanceof BuildRefused wanted)) {
                throw new AssertionError(test.name() + ": the adapter's test expects no refusal");
            }
            assertThat(wanted.reason())
                    .as("%s: the published reason", test.name())
                    .isEqualTo(refusal.reason());
            assertThatThrownBy(() -> test.question().ask(reader, target))
                    .as("%s refusal", test.name())
                    .isInstanceOfSatisfying(
                            BuildRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .as("%s refusal reason", test.name())
                                        .isEqualTo(wanted.reason());
                                assertThat(refused.retryAfterSeconds())
                                        .as("%s retry-after", test.name())
                                        .isEqualTo(wanted.retryAfterSeconds());
                                assertThat(refused.detail())
                                        .as("%s keeps the token out of its detail", test.name())
                                        .doesNotContain(target.token());
                            });
            return;
        }
        final Object answer = test.question().ask(reader, target);
        if (test.expected() instanceof ContractCase.HeadAnswer head) {
            // Porelo's reader answers an empty commit for a branch the forge does not have.
            final boolean absent = answer == null || "".equals(answer);
            assertThat(absent).as("%s head absent", test.name()).isEqualTo(head.absent());
            if (!absent) {
                assertThat(answer).as("%s head", test.name()).isEqualTo(expected);
            }
            return;
        }
        assertThat(answer).as("%s build answer", test.name()).isInstanceOf(Build.class);
        assertThat(expected)
                .as("%s: the adapter's test expects a build", test.name())
                .isInstanceOf(Build.class);
        final Build actual = (Build) answer;
        if (!(expected instanceof Build wanted)) {
            throw new AssertionError(test.name() + ": the adapter's test expects no build");
        }
        compareBuild(test, wanted, actual);
    }

    /**
     * Holds a build answer to its case: its verdict, its runs and jobs as the adapter's test
     * expects them, the build API's limits, and what the case itself holds.
     */
    static void compareBuild(final ContractCase test, final Build wanted, final Build actual) {
        final ContractCase.Verdict verdict = (ContractCase.Verdict) test.expected();
        assertThat(actual.verdict()).as("%s verdict", test.name()).isEqualTo(verdict.value());
        assertThat(wanted.verdict())
                .as("%s expected verdict", test.name())
                .isEqualTo(verdict.value());
        assertThat(actual.runs())
                .as("%s runs in forge order", test.name())
                .containsExactlyElementsOf(wanted.runs());
        assertThat(actual.jobs())
                .as("%s jobs", test.name())
                .containsExactlyElementsOf(wanted.jobs())
                .hasSizeLessThanOrEqualTo(Build.MOST_JOBS);
        if (!actual.finished()) {
            assertThat(actual.jobs())
                    .as("%s has no jobs before a final verdict", test.name())
                    .isEmpty();
        }
        long bytes = 0;
        for (final Build.Job job : actual.jobs()) {
            final byte[] log = job.log();
            if (log != null) {
                assertThat(log.length)
                        .as("%s tail of %s", test.name(), job.name())
                        .isLessThanOrEqualTo(Build.TAIL);
                bytes += log.length;
            }
        }
        assertThat(bytes)
                .as("%s total log budget", test.name())
                .isLessThanOrEqualTo(Build.MOST_LOG_BYTES);
        CaseEvidence.check(test.name(), actual);
    }
}
