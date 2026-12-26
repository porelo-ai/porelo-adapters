package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** The files of an attachment: what is sent, and that a file received is whole or not there. */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "checks Unix rights and pipes; boards are not promised there")
class AttachmentFilesTest {

    @TempDir Path given;

    private Path folder;

    @BeforeEach
    void real() throws IOException {
        folder = given.toRealPath();
    }

    private static void assertInvalid(final ThrowingCallable call, final String message) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        TrackerException.class,
                        ex ->
                                assertThat(ex.failure())
                                        .as("the failure")
                                        .isInstanceOf(Failure.Invalid.class)
                                        .extracting(Failure::message)
                                        .asString()
                                        .contains(message));
    }

    private List<Path> held() throws IOException {
        try (Stream<Path> all = Files.list(folder)) {
            return all.toList();
        }
    }

    @Test
    void aFileOfExactlyTheLimitIsSentAndOneByteMoreIsRefused() throws IOException {
        // Harm: a file too large is uploaded, or the largest one allowed is refused.
        final Path file = Files.write(folder.resolve("a.png"), new byte[] {1, 2, 3});

        try (AttachmentFiles.Sending sending = AttachmentFiles.open(file, 3)) {
            assertThat(sending.length()).as("its length").isEqualTo(3);
            assertThat(sending.content().readAllBytes()).as("its bytes").containsExactly(1, 2, 3);
        }
        assertInvalid(() -> AttachmentFiles.open(file, 2), "more than the 2");
        final Path empty = Files.createFile(folder.resolve("empty.png"));
        assertInvalid(() -> AttachmentFiles.open(empty, 9), "is empty");
    }

    @Test
    void aLinkAsTheFileOrInAParentFolderIsRefusedForBothWays() throws IOException {
        // Harm: a link planted on the way sends or writes a file nobody named.
        final Path real = Files.createDirectory(folder.resolve("real"));
        final Path secret = Files.write(real.resolve("secret"), new byte[] {1});
        final Path link = Files.createSymbolicLink(folder.resolve("link"), secret);
        final Path way = Files.createSymbolicLink(folder.resolve("way"), real);

        assertInvalid(() -> AttachmentFiles.open(link, 9), "no regular file");
        assertInvalid(() -> AttachmentFiles.open(way.resolve("secret"), 9), "link lies");
        assertInvalid(() -> AttachmentFiles.create(way.resolve("new"), 9), "link lies");
        assertInvalid(() -> AttachmentFiles.create(link, 9), "exists already");
    }

    @Test
    void aPipeIsRefusedAtOnceInsteadOfWaitingForItsOtherEnd() throws Exception {
        // Harm: a call hangs for good on a pipe nobody writes to.
        final Path pipe = folder.resolve("pipe");
        assertThat(new ProcessBuilder("mkfifo", pipe.toString()).start().waitFor())
                .as("mkfifo")
                .isZero();

        Assertions.assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () -> assertInvalid(() -> AttachmentFiles.open(pipe, 9), "no regular file"));
    }

    @Test
    void aPathThatIsRelativeNotNormalOrTheKernelsIsRefused() {
        // Harm: a file of the adapter's own folder or of the kernel leaves the machine.
        assertInvalid(() -> AttachmentFiles.open(Path.of("a.png"), 9), "not absolute");
        assertInvalid(() -> AttachmentFiles.open(folder.resolve("x/../a.png"), 9), "not absolute");
        assertInvalid(
                () -> AttachmentFiles.open(Path.of("/proc/self/environ"), 9), "holds no files");
        assertInvalid(() -> AttachmentFiles.create(Path.of("/dev/new"), 9), "holds no files");
    }

    @Test
    void aFileReceivedAppearsWholeUnderItsNameForItsOwnerAlone() throws IOException {
        // Harm: a file cut short looks like a whole one, or others on the machine read it.
        final Path into = folder.resolve("a.zip");

        try (AttachmentFiles.Receiving receiving = AttachmentFiles.create(into, 3)) {
            receiving.write(new byte[] {1, 2, 3});
            assertThat(into).as("the name while it is written").doesNotExist();
            receiving.finished();
        }

        assertThat(into).as("the finished file").hasBinaryContent(new byte[] {1, 2, 3});
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(into)))
                .as("who may read it")
                .isEqualTo("rw-------");
        assertThat(held()).as("nothing else stays").containsExactly(into);
    }

    @Test
    void aFileThatBreaksOffOrGrowsPastItsLimitLeavesNothing() throws IOException {
        // Harm: a part of a file stays behind, or a stranger's file fills the disk.
        final Path into = folder.resolve("a.zip");
        try (AttachmentFiles.Receiving receiving = AttachmentFiles.create(into, 3)) {
            receiving.write(new byte[] {1, 2});
        }
        assertThat(held()).as("after a break").isEmpty();

        try (AttachmentFiles.Receiving receiving = AttachmentFiles.create(into, 3)) {
            receiving.write(new byte[] {1, 2, 3});
            assertThatThrownBy(() -> receiving.write(4))
                    .isInstanceOfSatisfying(
                            IOException.class,
                            ex ->
                                    assertThat(receiving.refused(ex).failure())
                                            .as("the failure of one byte more")
                                            .isInstanceOf(Failure.Invalid.class));
        }
        assertThat(held()).as("after one byte more").isEmpty();
    }

    @Test
    void aFileWhoseCallWasStoppedNeverGetsItsName() throws IOException {
        // Harm: a call that failed leaves its file, and the next one is refused for it.
        final Path into = folder.resolve("a.zip");
        try (AttachmentFiles.Receiving receiving = AttachmentFiles.create(into, 3)) {
            receiving.write(1);
            receiving.flush();
            Thread.currentThread().interrupt();
            assertThatThrownBy(receiving::finished).isInstanceOf(TrackerException.class);
        } finally {
            assertThat(Thread.interrupted()).as("the stop is kept").isTrue();
        }
        assertThat(held()).as("what stays").isEmpty();
    }

    @Test
    void ofTwoFilesReceivedUnderOneNameTheFirstStaysUntouched() throws IOException {
        // Harm: a file somebody has is overwritten or removed by a second call.
        final Path into = folder.resolve("a.zip");
        try (AttachmentFiles.Receiving first = AttachmentFiles.create(into, 3);
                AttachmentFiles.Receiving second = AttachmentFiles.create(into, 3)) {
            first.write(1);
            second.write(2);
            first.finished();

            assertInvalid(second::finished, "exists already");
        }

        assertThat(into).as("the first file").hasBinaryContent(new byte[] {1});
        assertThat(held()).as("nothing of the second").containsExactly(into);
        assertInvalid(() -> AttachmentFiles.create(into, 3), "exists already");
    }
}
