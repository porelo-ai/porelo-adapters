package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** The cache's file: what a restart reads back, who may read it and what it never holds. */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "boards are not served there: their copy needs file modes")
class CacheFileTest {

    private static final String WEB = "https://github.com";

    private static final String TOKEN = "ghp_secretmarker0123456789";

    @TempDir Path directory;

    @Test
    void aCacheReadBackAfterARestartNeverGivesATimeAgainOrBackwards() throws IOException {
        final CacheTest.Clock clock = new CacheTest.Clock();
        final Cache before = CacheTest.filled(clock);
        final ChangeToken token = before.board().token();
        final CacheFile file = new CacheFile(directory);
        file.write(WEB, "acme", 1, TOKEN, before.state());

        final Cached.State read = file.read(WEB, "acme", 1, TOKEN, why -> {});
        assertThat(read).as("the cache as it was written").isEqualTo(before.state());

        clock.millis.addAndGet(-3_600_000);
        final Cache after = new Cache(read, clock);
        after.put(CacheTest.issue("B", 2, "open"), null);
        assertThat(after.changedSince(token).changed())
                .as("a change after the restart, with the clock set back, lies after the token")
                .extracting(i -> i.ref().value())
                .containsExactly("acme/app#2");
    }

    @Test
    void theFileIsTheOwnersAloneAndHoldsNoCredential() throws IOException {
        final CacheFile file = new CacheFile(directory.resolve("boards"));
        file.write(WEB, "acme", 1, TOKEN, CacheTest.filled(new CacheTest.Clock()).state());
        final Path written = file.file(WEB, "acme", 1, TOKEN);

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(written)))
                .as("only its owner reads the file")
                .isEqualTo("rw-------");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(directory.resolve("boards"))))
                .as("only its owner opens the directory")
                .isEqualTo("rwx------");
        assertThat(new String(Files.readAllBytes(written), StandardCharsets.ISO_8859_1))
                .as("the credential is in no byte of the file")
                .doesNotContain(TOKEN);
        assertThat(written.getFileName().toString()).as("nor in its name").doesNotContain(TOKEN);
        assertThat(file.read(WEB, "acme", 1, "another credential", why -> {}))
                .as("another credential finds no file")
                .isNull();
    }

    @Test
    void theOldBoardCopysFilesAreDeletedAtTheFirstReadAndNothingElse() throws IOException {
        // Harm: copies of the board an older adapter kept, with issue texts, left on disk for good.
        final Path boards = Files.createDirectories(directory.resolve("boards"));
        for (final String old : List.of("a1.board", "a1.marks", "a1.listed")) {
            Files.writeString(boards.resolve(old), "old");
        }
        final Path keep = Files.writeString(boards.resolve("note.txt"), "kept");
        final Path lists = Files.createDirectories(directory.resolve("lists").resolve("acme"));
        Files.writeString(lists.resolve("app.list"), "old");
        final Path elsewhere = Files.writeString(directory.resolve("elsewhere.board"), "kept");
        final Path link = Files.createSymbolicLink(boards.resolve("a2.board"), elsewhere);

        new CacheFile(boards, boards, directory.resolve("lists"))
                .read(WEB, "acme", 1, TOKEN, why -> {});

        try (java.util.stream.Stream<Path> left = Files.list(boards)) {
            assertThat(left.map(file -> file.getFileName().toString()))
                    .as("only what is no old copy's file stays")
                    .containsExactly("note.txt");
        }
        assertThat(keep).as("a file of another kind is left").exists();
        assertThat(directory.resolve("lists")).as("the old lists folder is gone").doesNotExist();
        assertThat(link).as("a link named as an old file is deleted itself").doesNotExist();
        assertThat(elsewhere).as("never what it points at").exists();
    }

    @Test
    void anOldCopysFolderOfMarksIsDeletedWholeWithoutFollowingALink() throws IOException {
        // Harm: the older adapter's folders of marks stay on disk for good and every start of the
        // adapter tells a failure; or a link in them leads the sweep to delete what lies elsewhere.
        final Path boards = Files.createDirectories(directory.resolve("boards"));
        final Path marks = Files.createDirectories(boards.resolve("a1.marks"));
        Files.writeString(marks.resolve("x1.m"), "old");
        Files.writeString(Files.createDirectories(marks.resolve("deeper")).resolve("x2.m"), "old");
        final Path elsewhere = Files.createDirectories(directory.resolve("elsewhere"));
        final Path theirs = Files.writeString(elsewhere.resolve("theirs.m"), "kept");
        Files.createSymbolicLink(marks.resolve("x3.m"), elsewhere);
        final Path linked = Files.createSymbolicLink(boards.resolve("a2.marks"), elsewhere);
        final List<String> told = new java.util.ArrayList<>();

        new CacheFile(boards, boards, null).read(WEB, "acme", 1, TOKEN, told::add);

        assertThat(marks).as("the old folder of marks is gone").doesNotExist();
        assertThat(linked).as("a link named as one is deleted itself").doesNotExist();
        assertThat(theirs).as("never what a link points at").exists();
        assertThat(told).as("nothing is told of a sweep that deleted everything").isEmpty();
    }

    @Test
    void anOldFolderThatCannotBeWalkedIsToldAndTheCacheStillRead() throws IOException {
        // Harm: one unreadable folder the older adapter left makes every start's first cache read
        // fail, and the board is read from GitHub whole each time.
        final Path boards = Files.createDirectories(directory.resolve("boards"));
        final CacheFile file = new CacheFile(boards, boards, null);
        file.write(WEB, "acme", 1, TOKEN, CacheTest.filled(new CacheTest.Clock()).state());
        final Path closed = Files.createDirectories(boards.resolve("a1.marks").resolve("closed"));
        Files.setPosixFilePermissions(closed, java.util.Set.of());
        final List<String> told = new java.util.ArrayList<>();
        try {
            assertThat(new CacheFile(boards, boards, null).read(WEB, "acme", 1, TOKEN, told::add))
                    .as("the cache read beside the folder that stays")
                    .isNotNull();
        } finally {
            Files.setPosixFilePermissions(
                    closed, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        assertThat(told).as("the folder that stays, told in one line").hasSize(1);
    }

    @Test
    void aCallersFolderSweepsOnlyTheOldCopyItHeldAndNothingBesideIt() throws IOException {
        // Harm: a folder of the caller's neighbor deleted because it is named as the old lists.
        final Path folder = Files.createDirectories(directory.resolve("mine"));
        final Path besideLists = Files.createDirectories(directory.resolve("lists"));
        Files.writeString(besideLists.resolve("theirs.txt"), "kept");
        Files.writeString(
                Files.createDirectories(folder.resolve("boards")).resolve("a1.board"), "old");
        Files.writeString(
                Files.createDirectories(folder.resolve("lists").resolve("acme")).resolve("app"),
                "old");

        Caches.inFolder(folder, line -> {}).cache(new Caches.Key(WEB, "acme", 1, TOKEN));

        assertThat(folder.resolve("boards").resolve("a1.board"))
                .as("the old copy in the caller's folder is gone")
                .doesNotExist();
        assertThat(folder.resolve("lists")).as("and its old lists").doesNotExist();
        assertThat(besideLists.resolve("theirs.txt")).as("what lies beside it stays").exists();
    }

    @Test
    void aFileOfAnotherFormatReadsAsNoneAndIsDeleted() throws IOException {
        final CacheFile file = new CacheFile(directory);
        file.write(WEB, "acme", 1, TOKEN, CacheTest.filled(new CacheTest.Clock()).state());
        final Path written = file.file(WEB, "acme", 1, TOKEN);
        final ByteBuffer bytes = ByteBuffer.wrap(Files.readAllBytes(written));
        bytes.putInt(4, CacheFile.VERSION + 1);
        Files.write(written, bytes.array());
        final List<String> why = new ArrayList<>();

        assertThat(file.read(WEB, "acme", 1, TOKEN, why::add))
                .as("a file of another format is not taken")
                .isNull();
        assertThat(written).as("and is deleted").doesNotExist();
        assertThat(why).as("why is told").hasSize(1);
    }

    @Test
    void aFileThatIsNotACacheReadsAsNoneAndIsDeleted() throws IOException {
        final CacheFile file = new CacheFile(directory);
        final Path written = file.file(WEB, "acme", 1, TOKEN);
        Files.writeString(written, "echo marker, not a cache file");

        assertThat(file.read(WEB, "acme", 1, TOKEN, why -> {})).isNull();
        assertThat(written).as("a stranger's file is deleted, not parsed").doesNotExist();
    }

    @Test
    void aFileOthersMayReadIsNotTaken() throws IOException {
        final CacheFile file = new CacheFile(directory);
        file.write(WEB, "acme", 1, TOKEN, CacheTest.filled(new CacheTest.Clock()).state());
        final Path written = file.file(WEB, "acme", 1, TOKEN);
        Files.setPosixFilePermissions(written, PosixFilePermissions.fromString("rw-rw-r--"));

        assertThat(file.read(WEB, "acme", 1, TOKEN, why -> {}))
                .as("a file another account may have written is not trusted")
                .isNull();
    }
}
