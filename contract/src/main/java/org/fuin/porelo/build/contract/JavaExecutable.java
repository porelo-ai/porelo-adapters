package org.fuin.porelo.build.contract;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.TreeMap;

/** Writes an owner-only executable that starts an adapter's main on the test class path. */
public final class JavaExecutable {

    private JavaExecutable() {}

    /**
     * Writes a launcher, quoting each shell argument independently.
     *
     * @param directory An existing scratch directory belonging to this test.
     * @param main The adapter's main class.
     * @return The executable's absolute path.
     * @throws IOException When the launcher cannot be written.
     */
    public static Path write(final Path directory, final Class<?> main) throws IOException {
        return write(directory, main, Map.of());
    }

    /**
     * Writes a launcher that also sets system properties, none of them a secret.
     *
     * @param directory An existing scratch directory belonging to this test.
     * @param main The adapter's main class.
     * @param properties System properties for the started JVM, such as the contract case.
     * @return The executable's absolute path.
     * @throws IOException When the launcher cannot be written.
     */
    public static Path write(
            final Path directory, final Class<?> main, final Map<String, String> properties)
            throws IOException {
        final Path executable = directory.resolve("adapter").toAbsolutePath();
        Files.createFile(
                executable,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        final StringBuilder defines = new StringBuilder();
        for (final Map.Entry<String, String> property : new TreeMap<>(properties).entrySet()) {
            if (!property.getKey().matches("[a-z][a-z.]*")) {
                throw new IllegalArgumentException("Invalid property name: " + property.getKey());
            }
            defines.append(' ').append(quote("-D" + property.getKey() + "=" + property.getValue()));
        }
        Files.writeString(
                executable,
                "#!/bin/sh\nexec "
                        + quote(Path.of(System.getProperty("java.home"), "bin", "java").toString())
                        + defines
                        + " -cp "
                        + quote(System.getProperty("java.class.path"))
                        + " "
                        + quote(main.getName())
                        + " \"$@\"\n");
        return executable;
    }

    private static String quote(final String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
