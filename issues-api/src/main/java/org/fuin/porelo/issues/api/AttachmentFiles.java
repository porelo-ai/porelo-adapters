package org.fuin.porelo.issues.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The rules about the files an attachment is handed over by: a path is absolute and normal, no link
 * lies on the way to it, only a regular file is sent, and a file received appears whole under a
 * name nothing had before, or not at all.
 *
 * <p>Java opens a file by its whole path, so the way is checked before the file is opened and the
 * file again after. Between the two, an account that may rename a folder on the way could still put
 * a link in its place; opening folder by folder would close that gap, but needs the right to list
 * every folder above, which a person's home often does not give.
 */
public final class AttachmentFiles {

    /** Folders whose files are devices or the kernel's, never a person's. */
    private static final List<Path> NO_FILES =
            List.of(Path.of("/proc"), Path.of("/sys"), Path.of("/dev"));

    private AttachmentFiles() {}

    /**
     * A file opened to be sent.
     *
     * @param content its bytes
     * @param length how many there were when it was opened
     */
    public record Sending(InputStream content, long length) implements AutoCloseable {

        @Override
        public void close() {
            try {
                content.close();
            } catch (IOException ex) {
                // Read only: nothing is lost with it.
            }
        }
    }

    /**
     * Opens a file to send it.
     *
     * @param path the file
     * @param most the most bytes it may hold
     * @return the file, opened
     * @throws TrackerException {@link Failure.Invalid} when the path or the file breaks a rule
     */
    public static Sending open(final Path path, final long most) {
        try {
            wayChecked(path);
            final BasicFileAttributes before = attributes(path);
            // Judged before it is opened, since opening a pipe waits for its other end.
            if (!before.isRegularFile()) {
                throw invalid("The file to attach is no regular file");
            }
            final FileChannel channel =
                    FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            try {
                if (!Objects.equals(before.fileKey(), attributes(path).fileKey())) {
                    throw invalid("The file to attach was replaced while it was opened");
                }
                final long length = channel.size();
                if (length == 0) {
                    throw invalid("The file to attach is empty");
                }
                if (length > most) {
                    throw invalid(
                            "The file to attach holds "
                                    + length
                                    + " bytes, more than the "
                                    + most
                                    + " its type may");
                }
                return new Sending(Channels.newInputStream(channel), length);
            } catch (IOException | RuntimeException ex) {
                channel.close();
                throw ex;
            }
        } catch (NoSuchFileException ex) {
            throw invalid("There is no file to attach at the path given");
        } catch (IOException ex) {
            throw invalid("The file to attach cannot be read: " + ex.getClass().getSimpleName());
        }
    }

    /**
     * Prepares a file to be received: it is written under a name of its own beside the one asked
     * for, which it takes only once it is whole.
     *
     * @param into the file asked for, which must not exist
     * @param most the most bytes it may hold
     * @return the file to write
     * @throws TrackerException {@link Failure.Invalid} when the path breaks a rule or is taken
     */
    public static Receiving create(final Path into, final long most) {
        try {
            wayChecked(into);
            if (Files.exists(into, LinkOption.NOFOLLOW_LINKS)) {
                throw taken();
            }
            final Path part = into.resolveSibling(".attachment-" + UUID.randomUUID() + ".part");
            return new Receiving(
                    into,
                    part,
                    most,
                    Channels.newOutputStream(
                            FileChannel.open(
                                    part,
                                    Set.of(
                                            StandardOpenOption.CREATE_NEW,
                                            StandardOpenOption.WRITE,
                                            LinkOption.NOFOLLOW_LINKS),
                                    PosixFilePermissions.asFileAttribute(
                                            PosixFilePermissions.fromString("rw-------")))));
        } catch (IOException ex) {
            throw invalid("The file to receive cannot be made: " + ex.getClass().getSimpleName());
        }
    }

    /** A file being received; closed before it is {@link #finished()}, nothing of it stays. */
    public static final class Receiving extends OutputStream {

        private final Path into;

        private final Path part;

        private final long most;

        private final OutputStream out;

        private long written;

        private boolean over;

        private Receiving(
                final Path into, final Path part, final long most, final OutputStream out) {
            this.into = into;
            this.part = part;
            this.most = most;
            this.out = out;
        }

        @Override
        public void write(final int one) throws IOException {
            write(new byte[] {(byte) one}, 0, 1);
        }

        @Override
        public void write(final byte[] bytes, final int from, final int length) throws IOException {
            if (length > most - written) {
                over = true;
                throw new IOException("The attachment holds more than " + most + " bytes");
            }
            out.write(bytes, from, length);
            written += length;
        }

        /** {@return how many bytes were written} */
        public long written() {
            return written;
        }

        /**
         * Says why a write to this file failed.
         *
         * @param why what it threw
         * @return the failure to answer
         */
        public TrackerException refused(final IOException why) {
            return over
                    ? invalid("The attachment holds more than " + most + " bytes")
                    : new TrackerException(
                            new Failure.Internal(
                                    "The attachment could not be written to its file: "
                                            + why.getClass().getSimpleName()));
        }

        /**
         * Gives the whole file the name asked for.
         *
         * @throws TrackerException {@link Failure.Invalid} when something took the name meanwhile;
         *     {@link Failure.Internal} when the call was stopped, or the file system has no links
         */
        public void finished() {
            try {
                out.close();
                if (Thread.currentThread().isInterrupted()) {
                    throw new TrackerException(
                            new Failure.Internal("The call was stopped before the file was whole"));
                }
                // A link never takes the place of a file that is there, as a move would.
                Files.createLink(into, part);
            } catch (FileAlreadyExistsException ex) {
                throw taken();
            } catch (IOException | UnsupportedOperationException ex) {
                throw new TrackerException(
                        new Failure.Internal(
                                "The attachment could not be given its name: "
                                        + ex.getClass().getSimpleName()));
            }
        }

        /** Removes what was written under the name of its own; the finished file stays. */
        @Override
        public void close() throws IOException {
            try {
                out.close();
            } finally {
                Files.deleteIfExists(part);
            }
        }
    }

    private static void wayChecked(final Path path) throws IOException {
        final Path folder = path.getParent();
        if (!path.isAbsolute() || folder == null || !path.equals(path.normalize())) {
            throw invalid("The path is not absolute and normal");
        }
        if (NO_FILES.stream().anyMatch(path::startsWith)) {
            throw invalid("The path lies below a folder that holds no files of a person");
        }
        final Path real;
        try {
            real = folder.toRealPath();
        } catch (NoSuchFileException ex) {
            throw invalid("The folder of the path does not exist");
        }
        if (!real.equals(folder)) {
            throw invalid("A link lies on the way to the file");
        }
    }

    private static BasicFileAttributes attributes(final Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static TrackerException taken() {
        return invalid("The file to receive exists already");
    }

    private static TrackerException invalid(final String message) {
        return new TrackerException(new Failure.Invalid(null, message));
    }
}
