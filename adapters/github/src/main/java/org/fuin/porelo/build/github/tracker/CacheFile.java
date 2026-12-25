package org.fuin.porelo.build.github.tracker;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.apache.fory.Fory;
import org.apache.fory.ThreadSafeFory;
import org.apache.fory.config.CompatibleMode;
import org.apache.fory.memory.MemoryBuffer;
import org.jspecify.annotations.Nullable;

/**
 * The file of one GitHub project's cache for one credential, so an adapter started anew answers
 * from it with no read of GitHub.
 *
 * <p>A file is named by a digest of the instance, the project and a digest of the credential, so
 * another credential never finds it, and holds no credential. Its directory is readable by its
 * owner only, and it is written whole under a temporary name and moved into place. A file of
 * another format, unreadable or not a regular file reads as none and is deleted, and why is told in
 * one line that names nothing of an issue.
 */
class CacheFile {

    /** The format a file is written in; a file of another is deleted. */
    static final int VERSION = 3;

    /** The first bytes of every file, so a stranger's file is never parsed. */
    private static final int MAGIC = 0x50474331;

    /**
     * The largest file read: a project of 3,500 issues takes some megabytes. One that the adapter's
     * memory does not hold is read as none.
     */
    static final long MOST_BYTES = 128L * 1024 * 1024;

    private static final String SUFFIX = ".cache";

    private static final FileAttribute<?> DIRECTORY_MODE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));

    private static final FileAttribute<?> FILE_MODE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));

    private static final ThreadSafeFory FORY = fory();

    private final Path directory;

    /** The folder an older adapter's board copy kept its files in. */
    private final Path oldCopies;

    /** The folder an older adapter kept its repository lists in; null when it kept none. */
    private final @Nullable Path oldLists;

    /** What the buffer of a write starts with; it grows as the cache needs. */
    private static final int FIRST_BYTES = 1 << 16;

    /** The names an older adapter's board copy gave its files. */
    private static final List<String> OLD = List.of(".board", ".marks", ".listed");

    /** Whether the older adapter's files were looked for, once a process. */
    private boolean swept;

    /**
     * Constructor, for files no older adapter's copy lay beside but in the same directory.
     *
     * @param directory The directory the files lie in; made when the first is written.
     */
    CacheFile(final Path directory) {
        this(directory, directory, null);
    }

    /**
     * Constructor.
     *
     * @param directory The directory the files lie in; made when the first is written.
     * @param oldCopies The folder an older adapter's board copy kept its files in.
     * @param oldLists The folder an older adapter kept its repository lists in, deleted whole; null
     *     when it kept none.
     */
    CacheFile(final Path directory, final Path oldCopies, final @Nullable Path oldLists) {
        this.directory = directory;
        this.oldCopies = oldCopies;
        this.oldLists = oldLists;
    }

    /** {@return the files in the user's cache directory, as XDG names it} */
    static CacheFile fromEnvironment() {
        final Path directory = directory(System::getenv);
        return new CacheFile(directory, directory, directory.resolveSibling("lists"));
    }

    /**
     * Names the directory for an environment.
     *
     * @param env What a variable holds, or null.
     * @return {@code $XDG_CACHE_HOME/porelo/adapters/github/boards}, or under {@code $HOME/.cache}
     *     when it is unset or not absolute.
     */
    static Path directory(final UnaryOperator<@Nullable String> env) {
        final @Nullable String xdg = env.apply("XDG_CACHE_HOME");
        Path base = null;
        if (xdg != null && !xdg.isBlank() && Path.of(xdg).isAbsolute()) {
            base = Path.of(xdg);
        }
        if (base == null) {
            final @Nullable String home = env.apply("HOME");
            base =
                    Path.of(
                                    home != null && !home.isBlank()
                                            ? home
                                            : System.getProperty("user.home"))
                            .resolve(".cache");
        }
        return base.resolve("porelo").resolve("adapters").resolve("github").resolve("boards");
    }

    /**
     * Reads the cache of a project and credential.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param dropped Told in a few words why a file that was there was not taken.
     * @return What it holds; null when there is no file or it was not taken.
     */
    synchronized Cached.@Nullable State read(
            final String web,
            final String owner,
            final int number,
            final String token,
            final Consumer<String> dropped) {
        if (!swept) {
            swept = true;
            sweep(dropped);
        }
        final Path file = file(web, owner, number, token);
        try {
            // A link or a device a stranger left under the name is never opened.
            final PosixFileAttributes attributes =
                    Files.readAttributes(
                            file, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            final @Nullable String why =
                    !attributes.isRegularFile()
                            ? "no regular file"
                            : !owned(attributes)
                                    ? "not the user's own, or readable by others"
                                    : attributes.size() < 8
                                            ? "shorter than a header"
                                            : attributes.size() > MOST_BYTES ? "too large" : null;
            if (why != null) {
                return drop(file, why, dropped);
            }
            final byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (final IOException e) {
                // A read that failed says nothing about the file, which stays for the next start.
                dropped.accept("cache file not read, " + e.getClass().getSimpleName());
                return null;
            }
            final ByteBuffer all = ByteBuffer.wrap(bytes);
            if (all.getInt() != MAGIC) {
                return drop(file, "not a cache file", dropped);
            }
            final int version = all.getInt();
            if (version != VERSION) {
                return drop(file, "format " + version + ", not " + VERSION, dropped);
            }
            return (Cached.State) FORY.deserialize(Arrays.copyOfRange(all.array(), 8, all.limit()));
        } catch (final NoSuchFileException e) {
            return null;
        } catch (final IOException | RuntimeException | StackOverflowError | OutOfMemoryError e) {
            if (memoryShort(e)) {
                // It says nothing about the file, which stays for the next start.
                dropped.accept("cache file not read, the adapter's memory ran short");
                return null;
            }
            return drop(file, "unreadable, " + e.getClass().getSimpleName(), dropped);
        }
    }

    /** {@return whether memory ran short, which Fory tells as the cause of a failure of its own} */
    static boolean memoryShort(final Throwable thrown) {
        for (Throwable each = thrown; each != null; each = each.getCause()) {
            if (each instanceof OutOfMemoryError) {
                return true;
            }
        }
        return false;
    }

    /** {@return whether a file is the user's own and no one else may read or write it} */
    private static boolean owned(final PosixFileAttributes attributes) {
        final String user = System.getProperty("user.name");
        final java.util.Set<java.nio.file.attribute.PosixFilePermission> others =
                new java.util.HashSet<>(attributes.permissions());
        others.retainAll(
                java.util.EnumSet.of(
                        java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                        java.nio.file.attribute.PosixFilePermission.GROUP_WRITE,
                        java.nio.file.attribute.PosixFilePermission.OTHERS_READ,
                        java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE));
        return attributes.owner().getName().equals(user) && others.isEmpty();
    }

    private static Cached.@Nullable State drop(
            final Path file, final String why, final Consumer<String> dropped) {
        delete(file);
        dropped.accept("cache file dropped: " + why);
        return null;
    }

    /**
     * Writes the cache of a project and credential whole.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param state What the cache holds.
     * @throws IOException When the file cannot be written; the file before stays as it was.
     */
    synchronized void write(
            final String web,
            final String owner,
            final int number,
            final String token,
            final Cached.State state)
            throws IOException {
        final Path file = file(web, owner, number, token);
        // A buffer of this write's own: one of Fory's stays with it at the size it grew to when a
        // write fails, so memory that ran short once would stay short.
        final MemoryBuffer buffer = MemoryBuffer.newHeapBuffer(FIRST_BYTES);
        FORY.serialize(buffer, state);
        final byte[] body = buffer.getBytes(0, buffer.writerIndex());
        final ByteBuffer bytes = ByteBuffer.allocate(8 + body.length);
        bytes.putInt(MAGIC).putInt(VERSION).put(body);
        Files.createDirectories(directory, DIRECTORY_MODE);
        final Path temporary = Files.createTempFile(directory, ".cache-", ".tmp", FILE_MODE);
        try {
            Files.write(temporary, bytes.array());
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            delete(temporary);
        }
    }

    /**
     * Deletes the cache of a project and credential.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     */
    synchronized void delete(
            final String web, final String owner, final int number, final String token) {
        delete(file(web, owner, number, token));
    }

    /** {@return the path a project's and credential's file lies at} */
    Path file(final String web, final String owner, final int number, final String token) {
        final MessageDigest digest = sha256();
        for (final String part :
                List.of(
                        web,
                        owner,
                        Integer.toString(number),
                        HexFormat.of()
                                .formatHex(
                                        sha256().digest(token.getBytes(StandardCharsets.UTF_8))))) {
            digest.update(part.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
        }
        return directory.resolve(HexFormat.of().formatHex(digest.digest()) + SUFFIX);
    }

    /**
     * Deletes what an older adapter's board copy left: its files and its lists folder. A link is
     * deleted as itself, never followed; one that cannot be deleted is told and left.
     */
    private void sweep(final Consumer<String> dropped) {
        for (final Path file : oldFiles(dropped)) {
            // The older adapter kept its marks of a board in a folder of files.
            if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
                deleteFolder(file, "old board copy's folder", dropped);
            } else {
                delete(file, dropped);
            }
        }
        final @Nullable Path lists = oldLists;
        if (lists == null || !Files.exists(lists, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!Files.isDirectory(lists, LinkOption.NOFOLLOW_LINKS)) {
            dropped.accept("old lists not deleted, no folder");
            return;
        }
        deleteFolder(lists, "old lists", dropped);
    }

    /** Deletes a folder with all it holds; a link in it is deleted as itself, never followed. */
    private static void deleteFolder(
            final Path folder, final String what, final Consumer<String> dropped) {
        try (java.util.stream.Stream<Path> walk = Files.walk(folder)) {
            // Deepest first, so each folder is empty when its turn comes.
            for (final Path each : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                delete(each, dropped);
            }
        } catch (final IOException e) {
            dropped.accept(what + " not deleted, " + e.getClass().getSimpleName());
        } catch (final java.io.UncheckedIOException e) {
            // A folder in it that cannot be listed stays, and the cache is read all the same.
            dropped.accept(
                    what
                            + " not deleted, "
                            + java.util.Objects.requireNonNullElse(e.getCause(), e)
                                    .getClass()
                                    .getSimpleName());
        }
    }

    /** {@return the files an older adapter's board copy left; none when it left no folder} */
    private List<Path> oldFiles(final Consumer<String> dropped) {
        try (java.util.stream.Stream<Path> files = Files.list(oldCopies)) {
            return files.filter(
                            file -> OLD.stream().anyMatch(file.getFileName().toString()::endsWith))
                    .toList();
        } catch (final NoSuchFileException e) {
            return List.of();
        } catch (final IOException e) {
            dropped.accept("old board copy not looked for, " + e.getClass().getSimpleName());
            return List.of();
        }
    }

    private static void delete(final Path file, final Consumer<String> dropped) {
        try {
            Files.deleteIfExists(file);
        } catch (final IOException e) {
            dropped.accept("old board copy's file not deleted, " + e.getClass().getSimpleName());
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void delete(final Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (final IOException | RuntimeException e) {
            // A file that stays is judged again at the next read.
        }
    }

    private static ThreadSafeFory fory() {
        // Codegen needs a compiler at run time, which the native image has none of.
        final ThreadSafeFory fory =
                Fory.builder()
                        .withXlang(false)
                        .withCompatibleMode(CompatibleMode.COMPATIBLE)
                        .requireClassRegistration(true)
                        .withCodegen(false)
                        .buildThreadSafeFory();
        fory.register(Cached.State.class);
        fory.register(Cached.Issue.class);
        fory.register(Cached.Own.class);
        fory.register(Cached.Item.class);
        fory.register(Cached.Value.class);
        fory.register(Cached.Field.class);
        fory.register(Cached.Repository.class);
        fory.register(Cached.Left.class);
        // Fory's GraalVM registry takes only the serializers made here, while the image is built;
        // without them every write and read of the native adapter fails as not registered.
        fory.ensureSerializersCompiled();
        return fory;
    }
}
