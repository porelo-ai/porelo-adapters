package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ListMarkFilesTest {

    private static final String NAME = "0a1b2c3d";

    private static final List<ListMarkFiles.Page> PAGES =
            List.of(
                    new ListMarkFiles.Page(null, "\"e1\"", "2", true),
                    new ListMarkFiles.Page("2", null, null, false));

    @TempDir Path directory;

    @Test
    void aTokenKeptIsReadBackAsItWasKept() {
        // Harm: a restarted adapter judging a list by tags it never had, so a change goes unseen.
        final ListMarkFiles files = new ListMarkFiles(directory);
        files.store(NAME, PAGES, List.of("I_1", "I_2"));

        assertThat(new ListMarkFiles(directory).load(NAME))
                .as("the pages and ids kept")
                .isEqualTo(new ListMarkFiles.Kept(PAGES, List.of("I_1", "I_2")));
    }

    @Test
    void aDamagedFileOrALinkUnderTheNameIsNeverRead() throws Exception {
        // Harm: a crash on a file cut short, or a link a stranger left read as the token's tags.
        final ListMarkFiles files = new ListMarkFiles(directory);
        files.store(NAME, PAGES, List.of("I_1"));
        final Path file = directory.resolve(NAME + ".list");
        final byte[] whole = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(whole, whole.length - 3));
        assertThat(files.load(NAME)).as("a file cut short").isNull();

        final Path elsewhere = Files.createTempFile(directory, "other", ".bin");
        files.store("ffee", PAGES, List.of("I_1"));
        Files.move(
                directory.resolve("ffee.list"),
                elsewhere,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.delete(file);
        Files.createSymbolicLink(file, elsewhere);
        assertThat(files.load(NAME)).as("a link under the name").isNull();
        assertThat(files.load("../" + NAME)).as("a name that is no nonce").isNull();
    }
}
