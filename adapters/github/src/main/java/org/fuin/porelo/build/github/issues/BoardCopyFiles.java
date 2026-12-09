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
 * whole. Every failure of a file, one missing, of another version, unparsable, too large or made
 * for other fields, reads as no file, and a bad one is deleted; nothing of an issue reaches an
 * exception or a log.
 */
class BoardCopyFiles {

    /** The format a file is written in; a file of another is deleted. */
    static final int VERSION = 3;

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
            List<String> itemsOfIssues) {}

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
     */
    record Loaded(
            Instant readAt,
            List<TrackerIssue> issues,
            Set<String> members,
            long bytes,
            Set<String> items,
            Map<String, String> itemOf,
            ProjectFieldsRead fields) {}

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
     * Reads the file of a board and credential, when it was made for these fields.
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
        final Path file = file(web, owner, number, token);
        try {
            final @Nullable Loaded loaded = parse(file, (held, readAt) -> same(held, look), most);
            if (loaded == null) {
                delete(file);
            }
            return loaded;
        } catch (final NoSuchFileException e) {
            return null;
        } catch (final IOException | RuntimeException | StackOverflowError e) {
            delete(file);
            return null;
        }
    }

    private static boolean same(final ProjectFieldsRead held, final ProjectFieldsRead look) {
        return held.projectId().equals(look.projectId())
                && held.updatedAt().equals(look.updatedAt())
                && Arrays.equals(BoardChanges.fieldsDigest(held), BoardChanges.fieldsDigest(look));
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
     * @return What the file held, or null when there is none that fits.
     */
    @Nullable Loaded loadFor(
            final String web,
            final String owner,
            final int number,
            final String token,
            final byte[] structure,
            final Instant readAt,
            final long most) {
        final Path file = file(web, owner, number, token);
        try {
            return parse(
                    file,
                    (held, at) ->
                            at.getEpochSecond() == readAt.getEpochSecond()
                                    && Arrays.equals(BoardChanges.structureDigest(held), structure),
                    most);
        } catch (final NoSuchFileException e) {
            return null;
        } catch (final IOException | RuntimeException | StackOverflowError e) {
            delete(file);
            return null;
        }
    }

    private @Nullable Loaded parse(
            final Path file, final BiPredicate<ProjectFieldsRead, Instant> fits, final long most)
            throws IOException {
        // A link or a device a stranger left under the name is never opened.
        final BasicFileAttributes attributes =
                Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            return null;
        }
        final long size = attributes.size();
        if (size > most || size < 8) {
            return null;
        }
        final ByteBuffer all = ByteBuffer.wrap(Files.readAllBytes(file));
        if (all.getInt() != MAGIC || all.getInt() != VERSION) {
            return null;
        }
        final Stored stored = BoardCopyFory.read(Arrays.copyOfRange(all.array(), 8, all.limit()));
        final ProjectFieldsRead held = fields(stored);
        if (!fits.test(held, Instant.parse(stored.readAt()))) {
            return null;
        }
        long bytes = 0;
        for (final TrackerIssue issue : stored.issues()) {
            bytes += IssueAnswers.bytes(issue);
        }
        if (bytes > most) {
            return null;
        }
        return new Loaded(
                Instant.parse(stored.readAt()),
                List.copyOf(stored.issues()),
                new LinkedHashSet<>(stored.members()),
                bytes,
                Set.copyOf(stored.items()),
                itemOf(stored),
                held);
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
     * Writes a finished copy; a failure leaves no file and is not thrown.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file.
     * @param fields The fields as read before the walk.
     * @param readAt When they were read.
     * @param issues The issues in the board's order.
     * @param members The node ids of the issues on the board, in the order of the issues.
     * @param items The ids of the board's items.
     * @param itemOf The item of each issue on the board, by the issue's node id.
     * @return Why no file was written, without a path; null when it was.
     */
    @Nullable String store(
            final String web,
            final String owner,
            final int number,
            final String token,
            final ProjectFieldsRead fields,
            final Instant readAt,
            final List<TrackerIssue> issues,
            final Set<String> members,
            final Set<String> items,
            final Map<String, String> itemOf) {
        final Path file = file(web, owner, number, token);
        @Nullable Path temporary = null;
        try {
            final byte[] body =
                    BoardCopyFory.write(
                            new Stored(
                                    fields.projectId(),
                                    fields.updatedAt().toString(),
                                    stored(fields),
                                    readAt.toString(),
                                    new ArrayList<>(issues),
                                    new ArrayList<>(members),
                                    new ArrayList<>(items),
                                    new ArrayList<>(itemOf.keySet()),
                                    new ArrayList<>(itemOf.values())));
            final ByteBuffer bytes = ByteBuffer.allocate(8 + body.length);
            bytes.putInt(MAGIC).putInt(VERSION).put(body);
            Files.createDirectories(directory, DIRECTORY_MODE);
            temporary = Files.createTempFile(directory, ".board-", ".tmp", FILE_MODE);
            Files.write(temporary, bytes.array());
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

    /** Deletes the file of a board and credential, as a copy that failed its check is not kept. */
    void delete(final String web, final String owner, final int number, final String token) {
        delete(file(web, owner, number, token));
    }

    /** Deletes every file; a write through the adapter may have changed any board. */
    void deleteAll() {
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
