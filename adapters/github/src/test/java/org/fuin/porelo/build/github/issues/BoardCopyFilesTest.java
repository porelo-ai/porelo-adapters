package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.WEB;
import static org.fuin.porelo.build.github.issues.IssueFixtures.items;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.IssuePage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The file a finished copy is kept in, so a restarted adapter answers a board without a walk. */
class BoardCopyFilesTest {

    @Test
    void theNativeImagesConfigurationOfTheCopyFileIsBuiltIntoTheAdapter() throws IOException {
        // Harm: a native adapter that can neither write nor read its copy file walks every board
        // anew after each start, and answers a whole board to every token it gave out before.
        final String folder = "META-INF/native-image/org.fuin.porelo/porelo-adapter-github/";
        final ClassLoader loader = BoardCopyFiles.class.getClassLoader();

        try (var properties = loader.getResourceAsStream(folder + "native-image.properties")) {
            assertThat(properties)
                    .as("the build-time initialization of the copy file's serializer is built in")
                    .isNotNull();
            assertThat(
                            new String(
                                    properties.readAllBytes(),
                                    java.nio.charset.StandardCharsets.UTF_8))
                    .as("it names the serializer's holder")
                    .contains(BoardCopyFory.class.getName());
        }
        assertThat(loader.getResource(folder + "reachability-metadata.json"))
                .as("the reflection metadata of the stored classes is built in")
                .isNotNull();
    }

    @Test
    void theTestsKeepTheirBoardCopiesOutOfTheAccountsOwnCache() {
        final Path account =
                Path.of(System.getProperty("user.home")).resolve(".cache").toAbsolutePath();
        final Path build = Path.of("target").toAbsolutePath();

        final Path used =
                BoardCopyFiles.defaultDirectory(System::getenv).toAbsolutePath().normalize();

        assertThat(used)
                .as(
                        "a test that builds the whole reader writes and deletes board copies here,"
                                + " so it must lie in the build's own folder, not the account's"
                                + " cache %s",
                        account)
                // Compared as written: the folder exists only once a test wrote to it.
                .startsWithRaw(build.normalize());
    }

    @TempDir Path dir;

    private final Scene scene = new Scene().withBoard();

    private final Pace pace = new Pace();

    // A deadline past the real clock, as a reconciliation of a copy from its file walks within it.
    private final IssueCall call =
            new IssueCall(
                    WEB,
                    IssueFixtures.TOKEN,
                    scene.rest,
                    scene.projects,
                    java.time.Instant.now().plus(java.time.Duration.ofDays(1)));

    /** Reads the whole board through a freshly started adapter: new copies, same directory. */
    private List<String> restartedRead(final IssueCall call) {
        final BoardReads board =
                new BoardReads(
                        pace,
                        new BoardChanges(pace),
                        new BoardCopies(pace, new BoardCopyFiles(dir)));
        final List<String> references = new ArrayList<>();
        IssuePage page = board.page(call, BOARD, BoardSide.BOARD, null, null, null);
        page.issues().forEach(issue -> references.add(issue.reference()));
        while (page.cursor() != null) {
            page = board.page(call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            page.issues().forEach(issue -> references.add(issue.reference()));
        }
        return references;
    }

    private List<Path> boardFiles() throws IOException {
        try (Stream<Path> all = Files.list(dir)) {
            return all.filter(file -> file.toString().endsWith(".board")).toList();
        }
    }

    private Path onlyFile() throws IOException {
        assertThat(boardFiles()).as("one file for the one board and credential").hasSize(1);
        return boardFiles().get(0);
    }

    @Test
    void aRestartedAdapterAnswersAnUnchangedBoardFromItsFileWithoutAnItemRequest()
            throws IOException {
        // Harm: every restart of the adapter walking the whole board again, minutes of requests.
        scene.projects.items.put(ORG + "/1", items(120));
        final List<String> first = restartedRead(call);
        final int walked = scene.projects.reads("projectItems").size();

        final List<String> second = restartedRead(call);

        assertThat(walked).as("the first start walked the board").isPositive();
        assertThat(second).as("the same issues, in the same order").isEqualTo(first);
        assertThat(scene.projects.reads("projectItems"))
                .as("no item page asked after the restart")
                .hasSize(walked);
    }

    @Test
    void theListedVersionsAreKeptPerCredentialAndNoneWithoutAFileOrFromAnOtherOne()
            throws IOException {
        // Harm: a lost or foreign file of versions hides a change of an issue off the board.
        final BoardCopyFiles files = new BoardCopyFiles(dir);
        assertThat(files.loadListed("https://github.com/", "org", 1, "one"))
                .as("no file")
                .isEmpty();

        files.storeListed(
                "https://github.com/",
                "org",
                1,
                "one",
                Map.of(
                        "https://github.com/org/app u2_mark",
                        Map.of("org/app#9", "0123456789abcdef")));

        assertThat(files.loadListed("https://github.com/", "org", 1, "one"))
                .as("kept for the credential, under the list's mark")
                .containsExactly(
                        Map.entry(
                                "https://github.com/org/app u2_mark",
                                Map.of("org/app#9", "0123456789abcdef")));
        assertThat(files.loadListed("https://github.com/", "org", 1, "two"))
                .as("another credential's")
                .isEmpty();
        try (java.util.stream.Stream<Path> listed = Files.list(dir)) {
            for (final Path file :
                    listed.filter(each -> each.toString().endsWith(".listed")).toList()) {
                Files.writeString(file, "porelo listed versions 1\norg/app#9\tx\n");
            }
        }
        assertThat(files.loadListed("https://github.com/", "org", 1, "one"))
                .as("a file of another form")
                .isEmpty();
        files.storeListed(
                "https://github.com/",
                "org",
                1,
                "one",
                Map.of(
                        "https://github.com/org/app u2_mark",
                        Map.of("org/app#9", "0123456789abcdef")));
        files.delete("https://github.com/", "org", 1, "one");
        assertThat(files.loadListed("https://github.com/", "org", 1, "one"))
                .as("after the board's files of the credential were deleted")
                .isEmpty();
        files.storeMarks("https://github.com/", "org", 1, "one", "digest", "b\tboard\n");
        assertThat(files.loadMarks("https://github.com/", "org", 1, "one", "digest"))
                .as("the marks kept for the credential")
                .isEqualTo("b\tboard\n");
        assertThat(files.loadMarks("https://github.com/", "org", 1, "two", "digest"))
                .as("none for another credential")
                .isNull();
        files.delete("https://github.com/", "org", 1, "one");
        assertThat(files.loadMarks("https://github.com/", "org", 1, "one", "digest"))
                .as("after the board's files of the credential were deleted")
                .isNull();
        files.storeMarks("https://github.com/", "org", 1, "one", "digest", "b\tboard\n");
        files.deleteAll();
        assertThat(files.loadMarks("https://github.com/", "org", 1, "one", "digest"))
                .as("after every file was deleted")
                .isNull();
    }

    @Test
    void aFileOfAnotherCredentialIsNeverReadForThisOne() throws IOException {
        // Harm: one credential reading, from a file, issues of repositories only another may see.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);
        final FakeGitHub otherRest = new FakeGitHub(WEB);
        final FakeGitHubProjects otherProjects = new FakeGitHubProjects(otherRest.guard);
        otherProjects.projects.putAll(scene.projects.projects);
        otherProjects.items.putAll(scene.projects.items);
        final IssueCall other =
                new IssueCall(WEB, "another-lent-token", otherRest, otherProjects, call.deadline());

        restartedRead(other);

        assertThat(otherProjects.reads("projectItems"))
                .as("the other credential walked the board itself")
                .isNotEmpty();
        assertThat(boardFiles()).as("each credential has a file of its own").hasSize(2);
    }

    @Test
    void aFileWithoutTheTokenInItsNameOrBodyIsWritten() throws IOException {
        // Harm: the credential lying readable in the cache directory.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);

        final Path file = onlyFile();

        assertThat(file.getFileName().toString())
                .as("the name is a digest")
                .matches("[0-9a-f]{64}\\.board")
                .doesNotContain(IssueFixtures.TOKEN);
        assertThat(
                        new String(
                                Files.readAllBytes(file),
                                java.nio.charset.StandardCharsets.ISO_8859_1))
                .as("the body holds no credential")
                .doesNotContain(IssueFixtures.TOKEN);
    }

    @Test
    void aTruncatedFileIsDeletedAndTheBoardIsWalked() throws IOException {
        // Harm: a half-written file read as a board, or an error for a restart that could walk.
        scene.projects.items.put(ORG + "/1", items(40));
        final List<String> first = restartedRead(call);
        final Path file = onlyFile();
        final byte[] whole = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(whole, whole.length / 2));
        final int walked = scene.projects.reads("projectItems").size();

        final List<String> second = restartedRead(call);

        assertThat(second).as("the board read whole").isEqualTo(first);
        assertThat(scene.projects.reads("projectItems").size())
                .as("walked again")
                .isGreaterThan(walked);
        final int again = scene.projects.reads("projectItems").size();
        restartedRead(call);
        assertThat(scene.projects.reads("projectItems"))
                .as("the damaged file replaced by a whole one the next start takes on")
                .hasSize(again);
    }

    @Test
    void aFileOfAnotherVersionIsDeletedAndNeverParsed() throws IOException {
        // Harm: a file of an older format read into issues it does not hold.
        scene.projects.items.put(ORG + "/1", items(5));
        restartedRead(call);
        final Path file = onlyFile();
        final byte[] bytes = Files.readAllBytes(file);
        bytes[7] = (byte) (bytes[7] + 1);
        Files.write(file, bytes);
        final int walked = scene.projects.reads("projectItems").size();

        final var read = restartedRead(call);

        assertThat(read).as("the board answered").hasSize(5);
        assertThat(scene.projects.reads("projectItems").size())
                .as("walked again")
                .isGreaterThan(walked);
    }

    @Test
    void garbageOfNoVersionAtAllIsDeletedByTheLoaderAndReadAsAbsent() throws IOException {
        // Harm: a stranger's file in the directory failing a read that could walk the board.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);
        final Path file = onlyFile();
        Files.write(file, "not a board at all".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        final ProjectFieldsRead look =
                ProjectFieldsRead.read(call, new References.Project(ORG, false, 1), pace);

        final var loaded =
                new BoardCopyFiles(dir)
                        .load(WEB, ORG, 1, IssueFixtures.TOKEN, look, BoardCopies.MOST_COPY_BYTES);

        assertThat(loaded).as("absent, not an error").isNull();
        assertThat(file).as("the bad file deleted").doesNotExist();
    }

    @Test
    void aFileLargerThanTheBoundIsDeletedUnread() throws IOException {
        // Harm: a file grown past the copy bound filling memory when it is read.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);
        final Path file = onlyFile();
        final ProjectFieldsRead look =
                ProjectFieldsRead.read(call, new References.Project(ORG, false, 1), pace);

        final var loaded =
                new BoardCopyFiles(dir).load(WEB, ORG, 1, IssueFixtures.TOKEN, look, 100);

        assertThat(loaded).as("absent").isNull();
        assertThat(file).as("deleted").doesNotExist();
    }

    @Test
    void aBoardGitHubChangedSinceIgnoresTheFileAndShowsTheNewIssue() throws IOException {
        // Harm: a restart answering a board from a file made before GitHub changed it.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);
        scene.projects.items.put(ORG + "/1", items(4));
        scene.withBoardChangedAt(IssueFixtures.UPDATED.plusSeconds(600));
        final int walked = scene.projects.reads("projectItems").size();

        final List<String> read = restartedRead(call);

        assertThat(read).as("the issue added since").contains(IssueFixtures.REPOSITORY + "#4");
        assertThat(scene.projects.reads("projectItems").size())
                .as("the board walked anew")
                .isGreaterThan(walked);
    }

    @Test
    void theDirectoryAndTheFileAreReadableByTheirOwnerOnly() throws IOException {
        // Harm: issue texts of private repositories readable by other accounts of the machine.
        final Path inner = dir.resolve("cache").resolve("boards");
        scene.projects.items.put(ORG + "/1", items(3));
        final BoardReads board =
                new BoardReads(
                        pace,
                        new BoardChanges(pace),
                        new BoardCopies(pace, new BoardCopyFiles(inner)));
        IssuePage page = board.page(call, BOARD, BoardSide.BOARD, null, null, null);
        while (page.cursor() != null) {
            page = board.page(call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
        }

        try (Stream<Path> all = Files.list(inner)) {
            final List<Path> files = all.toList();
            assertThat(files).as("the file was written").hasSize(1);
            assertThat(Files.getPosixFilePermissions(files.get(0)))
                    .as("the file's mode")
                    .isEqualTo(PosixFilePermissions.fromString("rw-------"));
        }
        assertThat(Files.getPosixFilePermissions(inner))
                .as("the directory's mode")
                .isEqualTo(PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void noFileIsLeftUnderATemporaryNameAfterAWrite() throws IOException {
        // Harm: half-written files piling up in the cache, each holding issue texts.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);
        restartedRead(call);

        try (Stream<Path> all = Files.list(dir)) {
            assertThat(all.map(file -> file.getFileName().toString()))
                    .as("only the finished file")
                    .allMatch(name -> name.endsWith(".board"));
        }
    }

    @Test
    void aWriteThroughTheAdapterLeavesTheFilesForARestartToBringUpToDate() throws IOException {
        // Harm: a label write deleting every board's file, so each board is walked anew after the
        // next restart.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);
        final BoardCopies copies = new BoardCopies(pace, new BoardCopyFiles(dir));
        final int walked = scene.projects.reads("projectItems").size();

        copies.forget();

        assertThat(boardFiles()).as("the board's file is still there").hasSize(1);
        restartedRead(call);
        assertThat(scene.projects.reads("projectItems"))
                .as("a restart takes the file on, no item page asked")
                .hasSize(walked);
    }

    @Test
    void aCopyThatEndedBeforeItsFileWasMovedIntoPlaceWritesNoFile() throws IOException {
        // Harm: a copy a write ended landing in the file after the write, so a restart answers
        // the board as it stood before the write.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);
        final Path file = onlyFile();
        final byte[] before = Files.readAllBytes(file);
        Files.delete(file);
        final BoardCopyFiles files = new BoardCopyFiles(dir);
        final BoardCopyFiles.Loaded loaded = parsed(file.getFileName(), before);

        final String why =
                files.store(
                        WEB,
                        ORG,
                        1,
                        IssueFixtures.TOKEN,
                        new BoardCopyFiles.Kept(
                                loaded.fields(),
                                loaded.readAt(),
                                loaded.checkedAt(),
                                loaded.issues(),
                                loaded.members(),
                                loaded.items(),
                                loaded.itemOf(),
                                loaded.laid(),
                                loaded.sure(),
                                loaded.laidOnHeld(),
                                loaded.pages()),
                        () -> false);

        assertThat(why).as("told why no file was written").isNotNull();
        try (Stream<Path> all = Files.list(dir)) {
            assertThat(all).as("no file, not even a temporary one").isEmpty();
        }
    }

    /** {@return a file's content as a load reads it, from the bytes given} */
    private BoardCopyFiles.Loaded parsed(final Path name, final byte[] bytes) throws IOException {
        final Path other = Files.createTempDirectory(dir.getParent(), "parsed-");
        final BoardCopyFiles files = new BoardCopyFiles(other);
        Files.write(other.resolve(name), bytes);
        return java.util.Objects.requireNonNull(
                files.loadAny(WEB, ORG, 1, IssueFixtures.TOKEN, Long.MAX_VALUE, why -> {}));
    }

    @Test
    void aLoadDropsOnlyTheFileItReadNeverOneStoredThereSince() throws IOException {
        // Harm: a load that found an old file unfit deleting the good file a walk stored there
        // meanwhile, so the next restart walks the board anew.
        scene.projects.items.put(ORG + "/1", items(3));
        restartedRead(call);
        final Path file = onlyFile();
        final byte[] good = Files.readAllBytes(file);
        final byte[] other = Arrays.copyOf(good, good.length);
        other[7] = (byte) (other[7] + 1);
        Files.write(file, other);
        final BoardCopyFiles files = new BoardCopyFiles(dir);
        files.afterRead =
                () -> {
                    try {
                        final Path fresh = Files.createTempFile(dir, "fresh-", ".part");
                        Files.write(fresh, good);
                        Files.move(fresh, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                    } catch (final IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                };

        files.loadAny(WEB, ORG, 1, IssueFixtures.TOKEN, Long.MAX_VALUE, why -> {});

        assertThat(file).as("the file stored after the read stands").exists();
        assertThat(Files.readAllBytes(file)).as("as it was stored").isEqualTo(good);
    }

    @Test
    void aTemporaryFileAKilledProcessLeftIsSweptAndAFreshOneKept() throws IOException {
        // Harm: half-written copies of up to 64 MiB each, holding issue texts, piling up in the
        // cache after every kill.
        Files.createDirectories(dir);
        final Path old = dir.resolve(".board-left.tmp");
        final Path fresh = dir.resolve(".board-writing.tmp");
        Files.write(old, new byte[] {1});
        Files.write(fresh, new byte[] {1});
        Files.setLastModifiedTime(
                old,
                java.nio.file.attribute.FileTime.from(
                        java.time.Instant.now().minus(java.time.Duration.ofDays(2))));

        new BoardCopyFiles(dir)
                .loadAny(WEB, ORG, 1, IssueFixtures.TOKEN, Long.MAX_VALUE, why -> {});

        assertThat(old).as("the left-over file").doesNotExist();
        assertThat(fresh).as("a file another adapter may be writing now").exists();
    }

    @Test
    void theDirectoryFollowsXdgWhenAbsoluteAndTheHomeCacheOtherwise() {
        // Harm: files under a relative path of the current directory, or none at all.
        final UnaryOperator<String> xdg = name -> name.equals("XDG_CACHE_HOME") ? "/x/cache" : "/h";
        final UnaryOperator<String> relative =
                name -> name.equals("XDG_CACHE_HOME") ? "cache" : "/h";

        assertThat(BoardCopyFiles.defaultDirectory(xdg))
                .as("under XDG")
                .isEqualTo(Path.of("/x/cache/porelo/adapters/github/boards"));
        assertThat(BoardCopyFiles.defaultDirectory(relative))
                .as("a relative value is ignored")
                .isEqualTo(Path.of("/h/.cache/porelo/adapters/github/boards"));
    }
}
