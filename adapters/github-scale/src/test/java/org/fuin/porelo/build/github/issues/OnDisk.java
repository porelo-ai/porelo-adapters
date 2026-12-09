package org.fuin.porelo.build.github.issues;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDirFactory;

/**
 * Makes a test's directory under the module's {@code target}, on disk and readable by its owner
 * alone, since a board copy of real size is too large for a temporary directory kept in memory.
 */
public final class OnDisk implements TempDirFactory {

    @Override
    public Path createTempDirectory(
            final AnnotatedElementContext element, final ExtensionContext context)
            throws Exception {
        final Path parent = Files.createDirectories(Path.of("target", "scale-files"));
        return Files.createTempDirectory(
                parent.toAbsolutePath(),
                "case",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }
}
