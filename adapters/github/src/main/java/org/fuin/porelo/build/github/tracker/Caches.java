package org.fuin.porelo.build.github.tracker;

import java.io.IOException;
import java.nio.file.Path;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * The adapter process's caches, one per GitHub project and credential, each read from its file at
 * its first use after a start and written to it after every change it takes.
 */
public final class Caches {

    private final CacheFile files;

    private final InstantSource clock;

    private final Consumer<String> log;

    /** The caches in memory, by the path of their file. */
    private final Map<Path, Cache> held = new HashMap<>();

    /**
     * Constructor.
     *
     * @param files Where the caches' files lie.
     * @param clock The adapter's clock, which a cache time is taken from.
     * @param log Told in one line what happened to a file, never anything of an issue.
     */
    Caches(final CacheFile files, final InstantSource clock, final Consumer<String> log) {
        this.files = files;
        this.clock = clock;
        this.log = log;
    }

    /**
     * {@return the caches in a folder of the caller's own}
     *
     * @param folder The folder.
     * @param log Told in one line what happened to a file.
     */
    public static Caches inFolder(final Path folder, final Consumer<String> log) {
        return inFolder(folder, log, InstantSource.system());
    }

    /**
     * {@return the caches in a folder, on a clock of the caller's}
     *
     * @param folder The folder.
     * @param log Told in one line what happened to a file.
     * @param clock The clock the caches' times and their weekly comparison read.
     */
    public static Caches inFolder(
            final Path folder, final Consumer<String> log, final InstantSource clock) {
        // An older adapter kept its board copies and lists in two folders of the same folder.
        return new Caches(
                new CacheFile(folder, folder.resolve("boards"), folder.resolve("lists")),
                clock,
                log);
    }

    /**
     * {@return the caches in the user's cache directory, as XDG names it}
     *
     * @param log Told in one line what happened to a file.
     */
    public static Caches fromEnvironment(final Consumer<String> log) {
        return new Caches(CacheFile.fromEnvironment(), InstantSource.system(), log);
    }

    /**
     * Answers the cache of a project and credential, read from its file at its first use; an empty
     * one when there is none, which a hard refresh fills.
     *
     * @param key The project and credential.
     * @return The cache.
     */
    synchronized Cache cache(final Key key) {
        final Path path = files.file(key.web(), key.owner(), key.number(), key.token());
        final @Nullable Cache in = held.get(path);
        if (in != null) {
            return in;
        }
        final Cached.@Nullable State read =
                files.read(key.web(), key.owner(), key.number(), key.token(), log);
        final Cache made = new Cache(read == null ? Cached.State.empty() : read, clock);
        held.put(path, made);
        return made;
    }

    /**
     * Writes a cache to its file; a failure is told and leaves the cache in memory as it is, so a
     * restart only reads the project anew.
     *
     * @param key The project and credential.
     * @param cache The cache.
     */
    void save(final Key key, final Cache cache) {
        // Under the cache's lock, so an older state is never written after a newer one.
        synchronized (cache) {
            if (!cache.takeDirty()) {
                return;
            }
            try {
                files.write(key.web(), key.owner(), key.number(), key.token(), cache.state());
            } catch (final IOException | RuntimeException e) {
                cache.markDirty();
                // The class alone: a message may name the file's path.
                log.accept("github cache: file not written, " + e.getClass().getSimpleName());
            }
        }
    }

    /**
     * Writes one line to the log the caches were made with.
     *
     * @param line The line, which names no secret.
     */
    void log(final String line) {
        log.accept(line);
    }

    /**
     * A project and the credential its cache belongs to.
     *
     * @param web The instance's web root.
     * @param owner The project's owner.
     * @param number The project's number.
     * @param token The credential, used only to name the file and never kept in it.
     */
    record Key(String web, String owner, int number, String token) {

        @Override
        public String toString() {
            // The credential never reaches a log line through the key.
            return "Key[" + web + ", " + owner + ", " + number + "]";
        }
    }
}
