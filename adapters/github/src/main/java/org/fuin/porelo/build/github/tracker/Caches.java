package org.fuin.porelo.build.github.tracker;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.issues.api.IssuesService;
import org.fuin.porelo.telemetry.DurationMeasure;
import org.fuin.porelo.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

/**
 * The adapter process's caches, one per GitHub project and credential, each read from its file at
 * its first use after a start and written to it after every change it takes.
 */
public final class Caches {

    private final CacheFile files;

    private final InstantSource clock;

    private final IssuesService.Lines lines;

    private final DurationMeasure took;

    /** The caches in memory, by the path of their file. */
    private final Map<Path, Cache> held = new HashMap<>();

    /**
     * Constructor.
     *
     * @param files Where the caches' files lie.
     * @param clock The adapter's clock, which a cache time is taken from.
     * @param lines Told in one line what happened to a file, never anything of an issue.
     * @param took Counts how long each read and write of a file took.
     */
    Caches(
            final CacheFile files,
            final InstantSource clock,
            final IssuesService.Lines lines,
            final DurationMeasure took) {
        this.took = took;
        this.files = files;
        this.clock = clock;
        this.lines = lines;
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
        return inFolder(folder, clock, (whole, own) -> log.accept(whole), (time, by) -> {});
    }

    /**
     * {@return the caches in a folder, on a clock of the caller's, their lines in both forms}
     *
     * @param folder The folder.
     * @param clock The clock the caches' times and their weekly comparison read.
     * @param lines Told what happened to a file and to a board.
     * @param took Counts how long each read and write of a file took.
     */
    static Caches inFolder(
            final Path folder,
            final InstantSource clock,
            final IssuesService.Lines lines,
            final DurationMeasure took) {
        // An older adapter kept its board copies and lists in two folders of the same folder.
        return new Caches(
                new CacheFile(folder, folder.resolve("boards"), folder.resolve("lists")),
                clock,
                lines,
                took);
    }

    /**
     * {@return the caches in the user's cache directory, as XDG names it}
     *
     * @param telemetry Told what happened to a file and how long its reads and writes took.
     */
    public static Caches fromEnvironment(final Telemetry telemetry) {
        return new Caches(
                CacheFile.fromEnvironment(),
                InstantSource.system(),
                telemetry.logger("github cache")::line,
                telemetry.duration("porelo.cache.file.duration"));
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
        final long began = System.nanoTime();
        final Cached.@Nullable State read =
                files.read(key.web(), key.owner(), key.number(), key.token(), this::log);
        took(began, "read");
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
            final long began = System.nanoTime();
            try {
                files.write(key.web(), key.owner(), key.number(), key.token(), cache.state());
            } catch (final IOException | RuntimeException | OutOfMemoryError e) {
                // Memory too: the file is written whole, so it takes the most of a call. What the
                // call did stands without it, and its answer must not be lost.
                cache.markDirty();
                // The class alone: a message may name the file's path.
                log(
                        "github cache: file not written, "
                                + (CacheFile.memoryShort(e)
                                        ? "the adapter's memory ran short"
                                        : e.getClass().getSimpleName()));
            } finally {
                took(began, "write");
            }
        }
    }

    private void took(final long began, final String what) {
        took.record(Duration.ofNanos(System.nanoTime() - began), Map.of("porelo.cache.file", what));
    }

    /**
     * Writes one line to the log the caches were made with.
     *
     * @param line The line, which names no secret and nothing of a board.
     */
    void log(final String line) {
        lines.line(line, line);
    }

    /**
     * Writes one line of a board to the log the caches were made with.
     *
     * @param whole The line for this machine, which names no secret.
     * @param own The line without the board, which may leave it.
     */
    void log(final String whole, final String own) {
        lines.line(whole, own);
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
