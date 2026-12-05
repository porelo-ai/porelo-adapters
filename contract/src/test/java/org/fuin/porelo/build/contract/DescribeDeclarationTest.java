package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.api.contract.AdapterDescribeContract;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The build API's describe contract turns red for an adapter whose describe is not its declaration.
 */
class DescribeDeclarationTest {

    /** What every stand-in adapter's test declares. */
    private static final AdapterDescription DECLARED = described("read", "thread-open");

    private Path scratch;

    @BeforeEach
    void scratch() throws IOException {
        Files.createDirectories(Path.of("target"));
        scratch = Files.createTempDirectory(Path.of("target"), "d-");
    }

    @AfterEach
    void clean() throws IOException {
        try (Stream<Path> paths = Files.walk(scratch)) {
            for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    @Test
    void aDescribeAsDeclaredPassesTheBuildApisDescribeContract() {
        assertThatCode(
                        () ->
                                AdapterDescribeContract.check(
                                        JavaExecutable.write(scratch, Honest.class),
                                        DECLARED,
                                        scratch))
                .as("the describe names what the test declares; what it leaves out is refused")
                .doesNotThrowAnyException();
    }

    @Test
    void aDescribeNamingAFunctionTheAdapterDoesNotServeIsRed() {
        assertThatThrownBy(
                        () ->
                                AdapterDescribeContract.check(
                                        JavaExecutable.write(scratch, Boasting.class),
                                        DECLARED,
                                        scratch))
                .as("open is named but not declared")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void aDescribeLeavingOutAFunctionTheAdapterServesIsRed() {
        assertThatThrownBy(
                        () ->
                                AdapterDescribeContract.check(
                                        JavaExecutable.write(scratch, Modest.class),
                                        DECLARED,
                                        scratch))
                .as("thread-open is declared but not named")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void noRetiredContractVersionIsServed() {
        assertThatCode(
                        () ->
                                RetiredContracts.check(
                                        JavaExecutable.write(scratch, Honest.class), scratch))
                .as("only the versions Porelo speaks are served")
                .doesNotThrowAnyException();
    }

    private static AdapterDescription described(final String... review) {
        return AdapterDescription.of(
                "stand-in",
                List.of("https://<host>/"),
                AdapterDescription.Service.of(ForgeContracts.REVIEW, List.of("token"), review),
                AdapterDescription.Service.of(
                        ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"));
    }

    /** An adapter serving read and thread-open, and answering a reply as not supported. */
    static final class Honest implements BuildReader, ReviewReader {

        private final AdapterDescription description;

        Honest(final AdapterDescription description) {
            this.description = description;
        }

        public static void main(final String[] arguments) {
            BuildMain.run(new Honest(DECLARED), arguments);
        }

        @Override
        public AdapterDescription describe() {
            return description;
        }

        @Override
        public String head(final Target target, final String branch) {
            return "";
        }

        @Override
        public Build build(final Target target, final String commit, final Build.Logs logs) {
            return Build.unknown("none");
        }

        @Override
        public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
            throw new IllegalStateException("not asked here");
        }

        @Override
        public @Nullable String pullRequestOf(
                final ForgeAccess access,
                final String upstream,
                final String branch,
                final @Nullable String from) {
            return null;
        }

        @Override
        public ConversationPage comments(
                final ForgeAccess access, final String url, final @Nullable String cursor) {
            throw new IllegalStateException("not asked here");
        }

        @Override
        public String post(
                final ForgeAccess access,
                final String url,
                final String document,
                final boolean opens) {
            if (!opens) {
                throw new FunctionNotSupported("comment");
            }
            return "1";
        }
    }

    /** Names open, which it leaves at the default. */
    static final class Boasting {
        public static void main(final String[] arguments) {
            BuildMain.run(new Honest(described("read", "thread-open", "open")), arguments);
        }
    }

    /** Leaves out thread-open, which it serves. */
    static final class Modest {
        public static void main(final String[] arguments) {
            BuildMain.run(new Honest(described("read")), arguments);
        }
    }
}
