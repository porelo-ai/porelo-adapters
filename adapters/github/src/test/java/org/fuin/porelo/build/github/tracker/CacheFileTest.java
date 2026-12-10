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
import org.junit.jupiter.api.io.TempDir;

/** The cache's file: what a restart reads back, who may read it and what it never holds. */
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
