package org.fuin.porelo.simulated.model;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** The folder a test reads. */
final class Results {

    private static final String ADDRESS = "address";
    private static final String REQUESTS = "requests.jsonl";
    private static final String MISSING = "missing.json";

    private final Path folder;

    private Results(final Path folder) {
        this.folder = folder;
    }

    /**
     * Opens the folder, which must hold no results, since a test would take old ones for its own.
     */
    static Results in(final Path folder) throws UnusableInput {
        for (final String name : List.of(ADDRESS, REQUESTS, MISSING)) {
            if (Files.exists(folder.resolve(name))) {
                throw new UnusableInput(folder + ": already holds results (" + name + ")");
            }
        }
        try {
            Files.createDirectories(folder);
            Files.createFile(folder.resolve(REQUESTS));
        } catch (final IOException refused) {
            throw new UnusableInput(
                    folder + ": cannot be written to (" + refused.getClass().getSimpleName() + ")");
        }
        return new Results(folder);
    }

    void address(final String address) throws IOException {
        whole(ADDRESS, address + "\n");
    }

    void request(
            final @Nullable String conversation,
            final @Nullable Integer number,
            final @Nullable String answer)
            throws IOException {
        final ObjectNode line =
                Wire.object()
                        .put("conversation", conversation)
                        .put("number", number)
                        .put("answer", answer);
        Files.writeString(
                folder.resolve(REQUESTS), Wire.written(line) + "\n", StandardOpenOption.APPEND);
    }

    void missing(final ObjectNode missing) throws IOException {
        whole(MISSING, Wire.written(missing) + "\n");
    }

    /** Written under another name first, so that a file that is there is whole. */
    private void whole(final String name, final String content) throws IOException {
        final Path part = folder.resolve(name + ".part");
        Files.writeString(part, content);
        Files.move(part, folder.resolve(name), StandardCopyOption.ATOMIC_MOVE);
    }
}
