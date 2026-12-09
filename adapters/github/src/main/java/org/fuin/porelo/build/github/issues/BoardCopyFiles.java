package org.fuin.porelo.build.github.issues;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * The files the adapter keeps of its finished board copies, one per board and credential, so an
 * adapter started anew answers a board unchanged since from its file without walking it.
 *
 * <p>A file is named by a digest of the instance, the project and an unsalted digest of the
 * credential, so another credential never finds it, and holds no credential. The directory is
 * readable by its owner only, and a file is written under a temporary name and moved into place
 * whole. It is written again after every change the copy takes on, a delta or a write through the
 * adapter, and is never deleted for a write: it is the base the next read brings up to date. Every
 * failure of a file, of another version, unparsable, too large or made for other fields, reads as
 * no file, a bad one is deleted, and why is told in one line; nothing of an issue reaches an
 * exception or a log.
 */
class BoardCopyFiles {

    /** The format a file is written in; a file of another is deleted. */
    static final int VERSION = 5;

    /** The first bytes of every file, so a stranger's file is never parsed. */
    private static final int MAGIC = 0x50424331;

    private static final String SUFFIX = ".board";

    private static final FileAttribute<?> DIRECTORY_MODE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));

    private static final FileAttribute<?> FILE_MODE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));

    /** One field of the board, in the order it was read. */
    record StoredField(
            String name,
            String id,
            long databaseId,
            String dataType,
            List<String> optionNames,
            List<String> optionIds) {}

    /** What a file holds, in types Fory writes without help. */
    record Stored(
            String projectId,
            String updatedAt,
            List<StoredField> fields,
            String readAt,
            List<TrackerIssue> issues,
            List<String> members,
            List<String> items,
            List<String> itemIssues,
            List<String> itemsOfIssues,
            String checkedAt,
            List<String> marks,
            List<String> laidIssues,
            List<String> laidItems,
            List<String> laidReferences,
            List<String> laidAt,
            List<String> laidGone,
            List<String> pages) {}

    /** A mark of {@link Stored#marks}: only writes through the adapter changed the board since. */
    private static final String SURE = "sure";

    /** A mark of {@link Stored#marks}: the writes were laid on a copy that held the board. */
    private static final String LAID_ON_HELD = "laid-on-held";

    /**
     * What a copy keeps in its file.
     *
     * @param fields The board's fields as the copy holds them.
     * @param readAt When the read the copy answers began; a token of that read places in it.
     * @param checkedAt When the copy was last known to match the board.
     * @param issues The issues in the board's order.
     * @param members The node ids of the issues, in the order of the issues.
     * @param items The ids of the board's items.
     * @param itemOf The item of each issue on the board, by the issue's node id.
     * @param laid What writes through the adapter laid on it since {@code readAt}.
     * @param sure Whether nothing but those writes changed the board since {@code readAt}.
     * @param laidOnHeld Whether the copy the writes were laid on held the board then.
     * @param pages The pages of the board's item list as last read; null when none was.
     */
    record Kept(
            ProjectFieldsRead fields,
            Instant readAt,
            Instant checkedAt,
            List<TrackerIssue> issues,
            Set<String> members,
            Set<String> items,
            Map<String, String> itemOf,
            List<BoardCopies.Laid> laid,
            boolean sure,
            boolean laidOnHeld,
            BoardCopies.@Nullable Pages pages) {}

    /**
     * What a file gave back.
     *
     * @param readAt When the board's fields were read before the walk.
     * @param issues The issues in the board's order.
     * @param members The node ids of the issues on the board, in the order of the issues.
     * @param bytes The bytes the issues take as a page carries them.
     * @param items The ids of the board's items, drafts and pull requests among them.
     * @param itemOf The item of each issue on the board, by the issue's node id.
     * @param fields The board's fields as the file held them.
     * @param checkedAt When the copy was last known to match the board.
     * @param laid What writes through the adapter laid on it since {@code readAt}.
     * @param sure Whether nothing but those writes changed the board since {@code readAt}.
     * @param laidOnHeld Whether the copy the writes were laid on held the board then.
     * @param pages The pages of the board's item list as last read; null when none was.
     */
    record Loaded(
            Instant readAt,
            List<TrackerIssue> issues,
            Set<String> members,
            long bytes,
            Set<String> items,
            Map<String, String> itemOf,
            ProjectFieldsRead fields,
            Instant checkedAt,
            List<BoardCopies.Laid> laid,
            boolean sure,
            boolean laidOnHeld,
            BoardCopies.@Nullable Pages pages) {}

    private final Path directory;

    /**
     * Constructor.
     *
     * @param directory The directory the files lie in; made when the first is written.
     */
    BoardCopyFiles(final Path directory) {
        this.directory = directory;
    }

    /** {@return the files in the user's cache directory, as XDG names it} */
    static BoardCopyFiles fromEnvironment() {
        return new BoardCopyFiles(defaultDirectory(System::getenv));
    }

    /**
     * Names the directory for an environment.
     *
     * @param env What a variable holds, or null.
     * @return {@code $XDG_CACHE_HOME/porelo/adapters/github/boards}, or under {@code $HOME/.cache}
     *     when it is unset or not absolute.
     */
    static Path defaultDirectory(final UnaryOperator<@Nullable String> env) {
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
     * Reads the file of a board and credential, when it was made for fields of the same structure;
     * its time may be older than the board's, as the file is the base a delta brings up to date.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param look The board's fields as just read.
     * @param most The most bytes the issues may take.
     * @return What it holds, or null when there is none that fits; one that does not is deleted.
     */
    @Nullable Loaded load(
            final String web,
            final String owner,
            final int number,
            final String token,
            final ProjectFieldsRead look,
            final long most) {
        return load(web, owner, number, token, look, most, why -> {});
    }

    /**
     * Reads the file of a board and credential, as {@link #load(String, String, int, String,
     * ProjectFieldsRead, long)} does, and tells why a file there was not taken.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param look The board's fields as just read.
     * @param most The most bytes the issues may take.
     * @param dropped Told, in a few words without a path, why a file there was not taken.
     * @return What it holds, or null when there is none that fits; one that does not is deleted.
     */
    @Nullable Loaded load(
            final String web,
            final String owner,
            final int number,
            final String token,
            final ProjectFieldsRead look,
            final long most,
            final Consumer<String> dropped) {
        final Path file = file(web, owner, number, token);
        sweep();
        final @Nullable Object before = stamp(file);
        final String[] why = {"it does not fit"};
        try {
            final @Nullable Loaded loaded =
                    parse(file, (held, readAt) -> sameStructure(held, look), most, why);
            if (loaded == null) {
                afterRead.run();
                deleteIf(file, before);
                dropped.accept("copy file dropped: " + why[0]);
            }
            return loaded;
        } catch (final NoSuchFileException e) {
            return null;
        } catch (final IOException | RuntimeException | StackOverflowError e) {
            afterRead.run();
            deleteIf(file, before);
            // The class alone: a message may name the file's path.
            dropped.accept("copy file unreadable: " + e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Reads the file of a board and credential whatever fields it was made for, as the copy a
     * reader is shown before GitHub is asked; asks GitHub nothing.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param most The most bytes the issues may take.
     * @param dropped Told, in a few words without a path, why a file there was not taken.
     * @return What it holds, or null when there is none that can be read; such a one is deleted.
     */
    @Nullable Loaded loadAny(
            final String web,
            final String owner,
            final int number,
            final String token,
            final long most,
            final Consumer<String> dropped) {
        final Path file = file(web, owner, number, token);
        sweep();
        final @Nullable Object before = stamp(file);
        final String[] why = {"it does not fit"};
        try {
            final @Nullable Loaded loaded = parse(file, (held, readAt) -> true, most, why);
            if (loaded == null) {
                afterRead.run();
                deleteIf(file, before);
                dropped.accept("copy file dropped: " + why[0]);
            }
            return loaded;
        } catch (final NoSuchFileException e) {
            return null;
        } catch (final IOException | RuntimeException | StackOverflowError e) {
            afterRead.run();
            deleteIf(file, before);
            dropped.accept("copy file unreadable: " + e.getClass().getSimpleName());
            return null;
        }
    }

    private static boolean sameStructure(
            final ProjectFieldsRead held, final ProjectFieldsRead look) {
        return held.projectId().equals(look.projectId())
                && Arrays.equals(
                        BoardChanges.structureDigest(held), BoardChanges.structureDigest(look));
    }

    /**
     * Reads the file of a board as a token's read left it: the same structure of fields and the
     * same time of reading, whatever the board's time is now. A file that does not fit stays, for a
     * read without a token.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param structure The digest of the fields' structure the token holds.
     * @param readAt When the token's read began.
     * @param most The most bytes the issues may take.
     * @param dropped Told, in a few words without a path, why a file that could not be read was
     *     dropped.
     * @return What the file held, or null when there is none that fits.
     */
    @Nullable Loaded loadFor(
            final String web,
            final String owner,
            final int number,
            final String token,
            final byte[] structure,
            final Instant readAt,
            final long most,
            final Consumer<String> dropped) {
        final Path file = file(web, owner, number, token);
        sweep();
        final @Nullable Object before = stamp(file);
        try {
            return parse(
                    file,
                    (held, at) ->
                            at.getEpochSecond() == readAt.getEpochSecond()
                                    && Arrays.equals(BoardChanges.structureDigest(held), structure),
                    most,
                    new String[1]);
        } catch (final NoSuchFileException e) {
            return null;
        } catch (final IOException | RuntimeException | StackOverflowError e) {
            afterRead.run();
            deleteIf(file, before);
            dropped.accept("copy file unreadable: " + e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Reads a file.
     *
     * @param why Set to why a file that is there was not taken.
     */
    private @Nullable Loaded parse(
            final Path file,
            final BiPredicate<ProjectFieldsRead, Instant> fits,
            final long most,
            final String[] why)
            throws IOException {
        // A link or a device a stranger left under the name is never opened.
        final BasicFileAttributes attributes =
                Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            why[0] = "no regular file";
            return null;
        }
        final long size = attributes.size();
        if (size > most || size < 8) {
            why[0] = size < 8 ? "shorter than a header" : "larger than a copy may be";
            return null;
        }
        final ByteBuffer all = ByteBuffer.wrap(Files.readAllBytes(file));
        if (all.getInt() != MAGIC) {
            why[0] = "not a copy file";
            return null;
        }
        final int version = all.getInt();
        if (version != VERSION) {
            why[0] = "format " + version + ", not " + VERSION;
            return null;
        }
        final Stored stored = BoardCopyFory.read(Arrays.copyOfRange(all.array(), 8, all.limit()));
        final ProjectFieldsRead held = fields(stored);
        if (!fits.test(held, Instant.parse(stored.readAt()))) {
            why[0] = "made for other fields of the board";
            return null;
        }
        long bytes = 0;
        for (final TrackerIssue issue : stored.issues()) {
            bytes += IssueAnswers.bytes(issue);
        }
        if (bytes > most) {
            why[0] = "its issues are more than a copy may hold";
            return null;
        }
        return new Loaded(
                Instant.parse(stored.readAt()),
                List.copyOf(stored.issues()),
                new LinkedHashSet<>(stored.members()),
                bytes,
                Set.copyOf(stored.items()),
                itemOf(stored),
                held,
                Instant.parse(stored.checkedAt()),
                laid(stored),
                stored.marks().contains(SURE),
                stored.marks().contains(LAID_ON_HELD),
                BoardCopies.Pages.parse(stored.pages()));
    }

    /** What writes through the adapter laid, as a file held it; none when its lists differ. */
    private static List<BoardCopies.Laid> laid(final Stored stored) {
        final int count = stored.laidIssues().size();
        if (stored.laidItems().size() != count
                || stored.laidReferences().size() != count
                || stored.laidAt().size() != count
                || stored.laidGone().size() != count) {
            throw new IllegalStateException("the laid issues' lists differ in length");
        }
        final Map<String, TrackerIssue> byId = new HashMap<>();
        for (int at = 0; at < stored.members().size() && at < stored.issues().size(); at++) {
            byId.put(stored.members().get(at), stored.issues().get(at));
        }
        final List<BoardCopies.Laid> laid = new ArrayList<>();
        for (int at = 0; at < count; at++) {
            final String id = stored.laidIssues().get(at);
            final boolean gone = "1".equals(stored.laidGone().get(at));
            final @Nullable TrackerIssue issue = gone ? null : byId.get(id);
            if (!gone && issue == null) {
                throw new IllegalStateException("a laid issue the copy does not hold");
            }
            laid.add(
                    new BoardCopies.Laid(
                            id,
                            stored.laidItems().get(at),
                            stored.laidReferences().get(at),
                            issue,
                            Instant.parse(stored.laidAt().get(at))));
        }
        return List.copyOf(laid);
    }

    /** The item of each issue a file held; a file whose two lists differ in length holds none. */
    private static Map<String, String> itemOf(final Stored stored) {
        final Map<String, String> itemOf = new HashMap<>();
        if (stored.itemIssues().size() == stored.itemsOfIssues().size()) {
            for (int at = 0; at < stored.itemIssues().size(); at++) {
                itemOf.put(stored.itemIssues().get(at), stored.itemsOfIssues().get(at));
            }
        }
        return Map.copyOf(itemOf);
    }

    /**
     * Writes a finished copy in the place of the file before; a failure leaves the file before and
     * is not thrown.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param kept What the copy holds.
     * @return Why no file was written, without a path; null when it was.
     */
    @Nullable String store(
            final String web,
            final String owner,
            final int number,
            final String token,
            final Kept kept) {
        return store(web, owner, number, token, kept, () -> true);
    }

    /**
     * Writes a copy to its file, as {@link #store(String, String, int, String, Kept)} does, only
     * while the copy is still current, asked right before the file is moved into place.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param kept What the copy keeps.
     * @param current Whether the copy is still current.
     * @return Why the file was not written, in a few words without a path; null when it was.
     */
    synchronized @Nullable String store(
            final String web,
            final String owner,
            final int number,
            final String token,
            final Kept kept,
            final java.util.function.BooleanSupplier current) {
        final Path file = file(web, owner, number, token);
        sweep();
        @Nullable Path temporary = null;
        try {
            final List<String> marks = new ArrayList<>();
            if (kept.sure()) {
                marks.add(SURE);
            }
            if (kept.laidOnHeld()) {
                marks.add(LAID_ON_HELD);
            }
            final List<String> laidIssues = new ArrayList<>();
            final List<String> laidItems = new ArrayList<>();
            final List<String> laidReferences = new ArrayList<>();
            final List<String> laidAt = new ArrayList<>();
            final List<String> laidGone = new ArrayList<>();
            for (final BoardCopies.Laid one : kept.laid()) {
                laidIssues.add(one.issueId());
                laidItems.add(one.itemId());
                laidReferences.add(one.reference());
                laidAt.add(one.at().toString());
                laidGone.add(one.issue() == null ? "1" : "0");
            }
            final byte[] body =
                    BoardCopyFory.write(
                            new Stored(
                                    kept.fields().projectId(),
                                    kept.fields().updatedAt().toString(),
                                    stored(kept.fields()),
                                    kept.readAt().toString(),
                                    new ArrayList<>(kept.issues()),
                                    new ArrayList<>(kept.members()),
                                    new ArrayList<>(kept.items()),
                                    new ArrayList<>(kept.itemOf().keySet()),
                                    new ArrayList<>(kept.itemOf().values()),
                                    kept.checkedAt().toString(),
                                    marks,
                                    laidIssues,
                                    laidItems,
                                    laidReferences,
                                    laidAt,
                                    laidGone,
                                    kept.pages() == null
                                            ? new ArrayList<>()
                                            : kept.pages().lines()));
            final ByteBuffer bytes = ByteBuffer.allocate(8 + body.length);
            bytes.putInt(MAGIC).putInt(VERSION).put(body);
            Files.createDirectories(directory, DIRECTORY_MODE);
            temporary = Files.createTempFile(directory, ".board-", ".tmp", FILE_MODE);
            Files.write(temporary, bytes.array());
            if (!current.getAsBoolean()) {
                delete(temporary);
                temporary = null;
                return "a write through the adapter came meanwhile";
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            temporary = null;
            return null;
        } catch (final IOException | RuntimeException | StackOverflowError e) {
            // A file is only a shortcut: without it the board is walked, as before.
            if (temporary != null) {
                delete(temporary);
            }
            // The class alone: a message may name the file's path.
            return "file not written, " + e.getClass().getSimpleName();
        }
    }

    /** Runs between a file's read and its drop; a test lets another store land there. */
    volatile Runnable afterRead = () -> {};

    /** Whether the temporary files a killed process left were swept. */
    private final java.util.concurrent.atomic.AtomicBoolean swept =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** How old a temporary file must be before a sweep takes it as left by a killed process. */
    private static final java.time.Duration LEFT_OVER = java.time.Duration.ofHours(1);

    /** Deletes, once a process, the temporary files of a store a killed process left. */
    private void sweep() {
        if (!swept.compareAndSet(false, true)) {
            return;
        }
        final Instant before = Instant.now().minus(LEFT_OVER);
        try (DirectoryStream<Path> left = Files.newDirectoryStream(directory, ".board-*.tmp")) {
            for (final Path file : left) {
                try {
                    if (Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS)
                            .toInstant()
                            .isBefore(before)) {
                        delete(file);
                    }
                } catch (final IOException | RuntimeException e) {
                    // A file that cannot be told is left.
                }
            }
        } catch (final IOException | RuntimeException e) {
            // No directory, nothing left.
        }
    }

    /** {@return what tells one file at a path from another put there later; null without one} */
    private static @Nullable Object stamp(final Path file) {
        try {
            final java.nio.file.attribute.BasicFileAttributes attributes =
                    Files.readAttributes(
                            file,
                            java.nio.file.attribute.BasicFileAttributes.class,
                            LinkOption.NOFOLLOW_LINKS);
            return List.of(
                    String.valueOf(attributes.fileKey()),
                    attributes.lastModifiedTime().toMillis(),
                    attributes.size());
        } catch (final IOException | RuntimeException e) {
            return null;
        }
    }

    /** Deletes a file only while it is still the one read, never one stored there since. */
    private synchronized void deleteIf(final Path file, final @Nullable Object before) {
        if (before != null && before.equals(stamp(file))) {
            delete(file);
        }
    }

    /**
     * Deletes the files of a board and credential, its copy and the versions kept beside it, as a
     * copy that failed its check is not kept.
     */
    void delete(final String web, final String owner, final int number, final String token) {
        delete(file(web, owner, number, token));
        delete(listed(web, owner, number, token));
        deleteMarks(marks(web, owner, number, token));
    }

    /**
     * The most marks kept per board and credential: enough for every caller's token and a lost
     * answer's retry across many polls, while a folder of them stays a few megabytes at most.
     */
    static final int MOST_MARKS = 256;

    private static final String MARKS_SUFFIX = ".marks";

    /**
     * Keeps the marks a short token stands for, beside the board's copy, under their digest; the
     * oldest beyond {@link #MOST_MARKS} are dropped.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the folder.
     * @param digest The marks' digest, which names their file.
     * @param text The marks' text.
     * @throws IOException When the marks could not be kept, so no token may stand for them.
     */
    synchronized void storeMarks(
            final String web,
            final String owner,
            final int number,
            final String token,
            final String digest,
            final String text)
            throws IOException {
        final Path folder = marks(web, owner, number, token);
        @Nullable Path temporary = null;
        try {
            Files.createDirectories(folder, DIRECTORY_MODE);
            final List<Path> kept = new ArrayList<>();
            long newest = 0;
            try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "*.m")) {
                for (final Path each : files) {
                    kept.add(each);
                    newest = Math.max(newest, Files.getLastModifiedTime(each).toMillis());
                }
            }
            final Path named = folder.resolve(digest + ".m");
            if (!Files.exists(named, LinkOption.NOFOLLOW_LINKS)) {
                temporary = Files.createTempFile(folder, ".marks-", ".tmp", FILE_MODE);
                Files.writeString(temporary, text, StandardCharsets.UTF_8);
                Files.move(temporary, named, StandardCopyOption.ATOMIC_MOVE);
                temporary = null;
                kept.add(named);
            }
            // The newest last, even within one tick of the clock.
            Files.setLastModifiedTime(
                    named,
                    java.nio.file.attribute.FileTime.fromMillis(
                            Math.max(System.currentTimeMillis(), newest + 1)));
            if (kept.size() > MOST_MARKS) {
                final Map<Path, Long> times = new HashMap<>();
                for (final Path each : kept) {
                    times.put(each, Files.getLastModifiedTime(each).toMillis());
                }
                kept.sort(java.util.Comparator.comparing(times::get));
                for (final Path each : kept.subList(0, kept.size() - MOST_MARKS)) {
                    delete(each);
                }
            }
        } finally {
            if (temporary != null) {
                delete(temporary);
            }
        }
    }

    /**
     * Reads the marks a short token stands for; none when they were never kept here, were dropped
     * or cannot be read.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the folder.
     * @param digest The marks' digest.
     * @return The marks' text; null when not kept.
     */
    synchronized @Nullable String loadMarks(
            final String web,
            final String owner,
            final int number,
            final String token,
            final String digest) {
        if (!digest.matches("[A-Za-z0-9_-]{1,64}")) {
            return null;
        }
        try {
            final Path file = marks(web, owner, number, token).resolve(digest + ".m");
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException | RuntimeException e) {
            return null;
        }
    }

    private Path marks(final String web, final String owner, final int number, final String token) {
        final Path copy = file(web, owner, number, token);
        final String name = copy.getFileName().toString();
        return copy.resolveSibling(
                name.substring(0, name.length() - SUFFIX.length()) + MARKS_SUFFIX);
    }

    private static void deleteMarks(final Path folder) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (final Path file : files) {
                delete(file);
            }
        } catch (final IOException | RuntimeException e) {
            // No folder, no marks to drop.
        }
        delete(folder);
    }

    /** The first line of a file of the versions of a board's listed issues. */
    private static final String LISTED_HEADER = "porelo listed versions 2";

    private static final String LISTED_SUFFIX = ".listed";

    /**
     * Writes the short versions of the open issues a board's repository lists answered, beside its
     * copy, each generation under the list's mark its answer came with; a failure leaves the file
     * before and is not thrown.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param generations Each generation's short versions by reference, under the key of its list
     *     and mark, oldest first.
     */
    synchronized void storeListed(
            final String web,
            final String owner,
            final int number,
            final String token,
            final Map<String, Map<String, String>> generations) {
        final Path file = listed(web, owner, number, token);
        @Nullable Path temporary = null;
        try {
            final StringBuilder text = new StringBuilder(LISTED_HEADER).append('\n');
            generations.forEach(
                    (key, versions) -> {
                        text.append("g\t").append(key).append('\n');
                        versions.forEach(
                                (reference, version) ->
                                        text.append("v\t")
                                                .append(reference)
                                                .append('\t')
                                                .append(version)
                                                .append('\n'));
                    });
            Files.createDirectories(directory, DIRECTORY_MODE);
            temporary = Files.createTempFile(directory, ".board-", ".tmp", FILE_MODE);
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            temporary = null;
        } catch (final IOException | RuntimeException e) {
            // Without the file every listed issue a list answers anew is told.
            if (temporary != null) {
                delete(temporary);
            }
        }
    }

    /**
     * Reads the generations {@link #storeListed} kept; none when there is no file, it is of another
     * form or it cannot be read, so every issue a list answers anew is told.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @return Each generation's short versions by reference, under its key, oldest first.
     */
    synchronized Map<String, Map<String, String>> loadListed(
            final String web, final String owner, final int number, final String token) {
        try {
            final List<String> lines =
                    Files.readAllLines(listed(web, owner, number, token), StandardCharsets.UTF_8);
            if (lines.isEmpty() || !LISTED_HEADER.equals(lines.getFirst())) {
                return Map.of();
            }
            final Map<String, Map<String, String>> generations = new LinkedHashMap<>();
            @Nullable Map<String, String> current = null;
            for (final String line : lines.subList(1, lines.size())) {
                final String[] parts = line.split("\t", -1);
                if (parts.length == 2 && "g".equals(parts[0])) {
                    current = new LinkedHashMap<>();
                    generations.put(parts[1], current);
                } else if (parts.length == 3 && "v".equals(parts[0]) && current != null) {
                    current.put(parts[1], parts[2]);
                } else {
                    return Map.of();
                }
            }
            final Map<String, Map<String, String>> copied = new LinkedHashMap<>();
            generations.forEach((key, versions) -> copied.put(key, Map.copyOf(versions)));
            return java.util.Collections.unmodifiableMap(copied);
        } catch (final IOException | RuntimeException e) {
            return Map.of();
        }
    }

    private Path listed(
            final String web, final String owner, final int number, final String token) {
        final Path copy = file(web, owner, number, token);
        final String name = copy.getFileName().toString();
        return copy.resolveSibling(
                name.substring(0, name.length() - SUFFIX.length()) + LISTED_SUFFIX);
    }

    /** Deletes every file; a write through the adapter may have changed any board. */
    void deleteAll() {
        try (DirectoryStream<Path> folders =
                Files.newDirectoryStream(directory, "*" + MARKS_SUFFIX)) {
            for (final Path folder : folders) {
                deleteMarks(folder);
            }
        } catch (final IOException | RuntimeException e) {
            // No directory, no marks to drop.
        }
        try (DirectoryStream<Path> files =
                Files.newDirectoryStream(directory, "*" + LISTED_SUFFIX)) {
            for (final Path file : files) {
                delete(file);
            }
        } catch (final IOException | RuntimeException e) {
            // No directory, no file to be stale.
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*" + SUFFIX)) {
            for (final Path file : files) {
                delete(file);
            }
        } catch (final IOException | RuntimeException e) {
            // No directory, no file to be stale.
        }
    }

    private Path file(final String web, final String owner, final int number, final String token) {
        final MessageDigest digest = sha256();
        for (final String part :
                List.of(
                        web,
                        owner,
                        Integer.toString(number),
                        HexFormat.of().formatHex(BoardChanges.stableHolder(token)))) {
            digest.update(part.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
        }
        return directory.resolve(HexFormat.of().formatHex(digest.digest()) + SUFFIX);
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
            // Nothing more can be done for a file that stays; it is judged again at the next read.
        }
    }

    private static List<StoredField> stored(final ProjectFieldsRead read) {
        final List<StoredField> fields = new ArrayList<>();
        read.fields()
                .forEach(
                        (name, field) ->
                                fields.add(
                                        new StoredField(
                                                name,
                                                field.id(),
                                                field.databaseId(),
                                                field.dataType(),
                                                new ArrayList<>(field.options().keySet()),
                                                new ArrayList<>(field.options().values()))));
        return fields;
    }

    private static ProjectFieldsRead fields(final Stored stored) {
        final Map<String, ProjectFieldsRead.Field> fields = new LinkedHashMap<>();
        for (final StoredField field : stored.fields()) {
            final Map<String, String> options = new LinkedHashMap<>();
            for (int i = 0; i < field.optionNames().size(); i++) {
                options.put(field.optionNames().get(i), field.optionIds().get(i));
            }
            fields.put(
                    field.name(),
                    new ProjectFieldsRead.Field(
                            field.id(), field.databaseId(), field.dataType(), options));
        }
        return new ProjectFieldsRead(stored.projectId(), Instant.parse(stored.updatedAt()), fields);
    }
}
