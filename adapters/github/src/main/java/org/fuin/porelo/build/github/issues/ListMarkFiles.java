package org.fuin.porelo.build.github.issues;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * Keeps what a repository list's change token was made from - each page's tag and the open issues'
 * ids - in a file per token, so a restarted adapter judges the token by conditional reads, which
 * cost no rate, instead of reading every list whole. A file holds no credential and no issue's
 * content; it is named by the token's random nonce alone.
 */
final class ListMarkFiles {

    /** The most files kept; the oldest go first. */
    static final int MOST_FILES = 512;

    /** The most bytes one file may take. */
    static final long MOST_BYTES = 4L << 20;

    private static final int MAGIC = 0x504c4d31;

    private static final int VERSION = 1;

    private static final String SUFFIX = ".list";

    private static final FileAttribute<?> DIRECTORY_MODE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));

    private static final FileAttribute<?> FILE_MODE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));

    /**
     * One page as GitHub last answered it.
     *
     * @param at Where it starts: its page number, null for the first.
     * @param etag Its tag, or null when GitHub gave none.
     * @param next Where the next page starts, or null after the last.
     * @param full Whether it held as many issues as a page may.
     */
    record Page(@Nullable String at, @Nullable String etag, @Nullable String next, boolean full) {}

    /**
     * What a file gave back.
     *
     * @param pages The list's pages.
     * @param ids The open issues' ids.
     */
    record Kept(List<Page> pages, List<String> ids) {}

    private final Path directory;

    /**
     * Constructor.
     *
     * @param directory The directory the files lie in; made when the first is written.
     */
    ListMarkFiles(final Path directory) {
        this.directory = directory;
    }

    /** {@return the files in the user's cache directory, beside the board copies} */
    static ListMarkFiles fromEnvironment() {
        return new ListMarkFiles(defaultDirectory(System::getenv));
    }

    /**
     * Names the directory for an environment.
     *
     * @param env What a variable holds, or null.
     * @return {@code $XDG_CACHE_HOME/porelo/adapters/github/lists}, or under {@code $HOME/.cache}.
     */
    static Path defaultDirectory(final UnaryOperator<@Nullable String> env) {
        return BoardCopyFiles.defaultDirectory(env).resolveSibling("lists");
    }

    /**
     * Keeps a token's pages and ids; a failure to write leaves the token to be read whole after a
     * restart, as before.
     *
     * @param name The token's nonce, in hex.
     * @param pages Its pages.
     * @param ids Its open issues' ids.
     */
    void store(final String name, final List<Page> pages, final List<String> ids) {
        if (!name.matches("[0-9a-f]{1,64}")) {
            return;
        }
        try {
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeInt(pages.size());
                for (final Page page : pages) {
                    nullable(out, page.at());
                    nullable(out, page.etag());
                    nullable(out, page.next());
                    out.writeBoolean(page.full());
                }
                out.writeInt(ids.size());
                for (final String id : ids) {
                    out.writeUTF(id);
                }
            }
            if (bytes.size() > MOST_BYTES) {
                return;
            }
            Files.createDirectories(directory, DIRECTORY_MODE);
            final Path temporary = Files.createTempFile(directory, name, ".tmp", FILE_MODE);
            try {
                Files.write(temporary, bytes.toByteArray());
                Files.move(
                        temporary,
                        directory.resolve(name + SUFFIX),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            prune();
        } catch (final IOException | RuntimeException e) {
            // Kept in memory still; only a restart reads the list whole again.
        }
    }

    /**
     * Reads a token's pages and ids.
     *
     * @param name The token's nonce, in hex.
     * @return What the file held, or null when there is none that reads.
     */
    @Nullable Kept load(final String name) {
        if (!name.matches("[0-9a-f]{1,64}")) {
            return null;
        }
        final Path file = directory.resolve(name + SUFFIX);
        try {
            // A link or a device a stranger left under the name is never opened.
            final BasicFileAttributes attributes =
                    Files.readAttributes(
                            file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > MOST_BYTES) {
                return null;
            }
            try (DataInputStream in =
                    new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(file)))) {
                if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                    return null;
                }
                final int count = in.readInt();
                if (count < 0 || count > MOST_BYTES) {
                    return null;
                }
                final List<Page> pages = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    pages.add(new Page(nullable(in), nullable(in), nullable(in), in.readBoolean()));
                }
                final int many = in.readInt();
                if (many < 0 || many > MOST_BYTES) {
                    return null;
                }
                final List<String> ids = new ArrayList<>();
                for (int i = 0; i < many; i++) {
                    ids.add(in.readUTF());
                }
                if (in.available() != 0) {
                    return null;
                }
                return new Kept(List.copyOf(pages), List.copyOf(ids));
            }
        } catch (final NoSuchFileException e) {
            return null;
        } catch (final IOException | RuntimeException e) {
            return null;
        }
    }

    private void prune() throws IOException {
        final List<Path> all = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*" + SUFFIX)) {
            files.forEach(all::add);
        }
        if (all.size() <= MOST_FILES) {
            return;
        }
        all.sort(Comparator.comparing(ListMarkFiles::modified));
        for (final Path file : all.subList(0, all.size() - MOST_FILES)) {
            Files.deleteIfExists(file);
        }
    }

    private static FileTime modified(final Path file) {
        try {
            return Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS);
        } catch (final IOException e) {
            return FileTime.fromMillis(0);
        }
    }

    private static void nullable(final DataOutputStream out, final @Nullable String value)
            throws IOException {
        out.writeBoolean(value != null);
        if (value != null) {
            out.writeUTF(value);
        }
    }

    private static @Nullable String nullable(final DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }
}
