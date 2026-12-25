package org.fuin.porelo.build.github.standin;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.InstalledIssueTracker;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;

/**
 * Drives a built GitHub adapter under the memory bound Porelo starts it with: it reads the
 * stand-in's board, then moves three issues and asks for the changes, again and again, and prints
 * what memory the adapter's process holds. Test support only: no package ships it.
 *
 * <p>Arguments: {@code --adapter <file>} (required), {@code --folder <dir>} (an empty folder for
 * the adapter's files and output, required), {@code --issues <n>} (default 2000), {@code --writes
 * <n>} (default 300), {@code --data <bytes>} (default 1 GiB, as Porelo's), {@code --option <o>}
 * (passed to the adapter before its mode, repeatable). It exits 0 when the adapter answered every
 * call as done and still runs, 1 otherwise.
 */
public final class WritesUnderBound {

    private static final int MOVED = 3;

    private WritesUnderBound() {}

    /**
     * Runs the writes.
     *
     * @param args As the class says.
     * @throws Exception When the stand-in or the adapter does not start.
     */
    public static void main(final String[] args) throws Exception {
        Path adapter = null;
        Path folder = null;
        int issues = 2000;
        int writes = 300;
        long data = 1L << 30;
        final List<String> options = new ArrayList<>();
        for (int at = 0; at + 1 < args.length; at += 2) {
            final String value = args[at + 1];
            switch (args[at]) {
                case "--adapter" -> adapter = Path.of(value).toAbsolutePath();
                case "--folder" -> folder = Path.of(value).toAbsolutePath();
                case "--issues" -> issues = Integer.parseInt(value);
                case "--writes" -> writes = Integer.parseInt(value);
                case "--data" -> data = Long.parseLong(value);
                case "--option" -> options.add(value);
                default -> throw new IllegalArgumentException("Unknown argument " + args[at]);
            }
        }
        if (adapter == null || folder == null) {
            throw new IllegalArgumentException("--adapter and --folder are required");
        }
        final boolean held = run(adapter, folder, issues, writes, data, options);
        System.exit(held ? 0 : 1);
    }

    private static boolean run(
            final Path adapter,
            final Path folder,
            final int issues,
            final int writes,
            final long data,
            final List<String> options)
            throws Exception {
        final Path config = Files.createDirectories(folder.resolve("config/porelo"));
        final Path out = folder.resolve("adapter.out");
        final Path socket = folder.resolve("s");
        try (GitHubStandIn standIn =
                GitHubStandIn.start(
                        "standin-org", issues, 7, 0, config.resolve("ca-certificates.pem"), true)) {
            // Far past GitHub's 5,000 an hour: the run is about memory, not about the pace.
            standIn.github().rateLimit(1_000_000);
            final List<String> command =
                    new ArrayList<>(
                            List.of("/usr/bin/prlimit", "--data=" + data, adapter.toString()));
            command.addAll(options);
            command.addAll(List.of("serve", socket.toString()));
            final ProcessBuilder builder =
                    new ProcessBuilder(command)
                            .redirectErrorStream(true)
                            .redirectOutput(out.toFile());
            builder.environment().clear();
            builder.environment().put("PATH", "/usr/bin:/bin");
            builder.environment().put("HOME", folder.toString());
            builder.environment().put("XDG_CONFIG_HOME", folder.resolve("config").toString());
            builder.environment().put("XDG_CACHE_HOME", folder.resolve("cache").toString());
            final Process process = builder.start();
            final AtomicLong most = new AtomicLong();
            Thread.ofPlatform().daemon().start(() -> sample(process, most));
            try {
                ready(process, out);
                try (HttpClient client =
                        HttpClient.of(
                                new HttpClient.Settings(socket, Duration.ofSeconds(20), null))) {
                    return writes(
                            new InstalledIssueTracker(
                                    client,
                                    new Access(URI.create(standIn.web()), "stand-in-token"),
                                    new BoardRef(standIn.board()),
                                    Duration.ofMinutes(5)),
                            process,
                            folder,
                            writes);
                }
            } finally {
                System.out.println("most data seen: " + most.get() + " kB of " + (data >> 10));
                process.destroy();
                process.waitFor(30, TimeUnit.SECONDS);
            }
        }
    }

    private static boolean writes(
            final InstalledIssueTracker tracker,
            final Process process,
            final Path folder,
            final int writes)
            throws IOException {
        BoardContent whole = tracker.read(new View.WholeBoard());
        final List<Issue> moved =
                whole.issues().stream().filter(each -> each.column() != null).toList();
        System.out.println(
                "read " + whole.issues().size() + " issues, cache " + cached(folder) + " bytes");
        System.out.println("read: " + memory(process));
        int notDone = 0;
        for (int write = 1; write <= writes; write++) {
            final List<Command> commands = new ArrayList<>();
            for (int each = 0; each < MOVED; each++) {
                final Issue issue = moved.get((write * MOVED + each) % moved.size());
                commands.add(
                        new Command.MoveTo(
                                new CommandId("m" + write + "-" + each),
                                issue.ref(),
                                GitHubStandIn.STATUS.get(write % GitHubStandIn.STATUS.size())));
            }
            try {
                final List<BatchResult> results =
                        tracker.execute(
                                List.of(new Batch(new BatchId("b" + write), commands)),
                                Duration.ofMinutes(5));
                if (!done(results)) {
                    notDone++;
                    System.out.println("write " + write + " not done: " + results);
                }
                final Changes changes = tracker.read(new View.ChangedSince(whole.token()));
                if (write % 50 == 0) {
                    whole = tracker.read(new View.WholeBoard());
                }
                if (write % 10 == 0) {
                    System.out.println(
                            "write "
                                    + write
                                    + ": "
                                    + changes.changed().size()
                                    + " changed, "
                                    + memory(process));
                }
            } catch (final RuntimeException e) {
                notDone++;
                System.out.println("write " + write + " failed: " + e);
            }
            if (!process.isAlive()) {
                System.out.println(
                        "ENDED at write " + write + " with exit code " + process.exitValue());
                return false;
            }
        }
        System.out.println(writes + " writes, " + notDone + " not done, " + memory(process));
        return notDone == 0;
    }

    private static boolean done(final List<BatchResult> results) {
        return results.stream()
                .allMatch(
                        each ->
                                each instanceof BatchResult.Written written
                                        && written.commands().stream()
                                                .allMatch(
                                                        result ->
                                                                result instanceof CommandResult.Done
                                                                        || result
                                                                                instanceof
                                                                                CommandResult
                                                                                        .Unchanged));
    }

    private static void ready(final Process process, final Path out) throws Exception {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!Files.readString(out).contains("ready ")) {
            if (!process.isAlive() || System.nanoTime() > until) {
                throw new IllegalStateException("Not ready: " + Files.readString(out));
            }
            Thread.sleep(50);
        }
    }

    /** The size of the board's cache file. */
    private static long cached(final Path folder) throws IOException {
        try (Stream<Path> files = Files.walk(folder.resolve("cache"))) {
            return files.filter(Files::isRegularFile)
                    .mapToLong(each -> each.toFile().length())
                    .sum();
        }
    }

    /**
     * Keeps the largest data size seen, which the bound counts and the kernel keeps no peak of: it
     * is largest while a collection copies, far shorter than a write.
     */
    private static void sample(final Process process, final AtomicLong most) {
        final Path status = Path.of("/proc/" + process.pid() + "/status");
        try {
            while (process.isAlive()) {
                for (final String line : Files.readAllLines(status)) {
                    if (line.startsWith("VmData")) {
                        final long now = Long.parseLong(line.replaceAll("\\D", ""));
                        most.accumulateAndGet(now, Math::max);
                    }
                }
                Thread.sleep(2);
            }
        } catch (final IOException e) {
            // The process ended.
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** What the kernel says the process holds, and held at most. */
    private static String memory(final Process process) throws IOException {
        final Path status = Path.of("/proc/" + process.pid() + "/status");
        if (!Files.exists(status)) {
            return "gone";
        }
        final StringBuilder text = new StringBuilder();
        for (final String line : Files.readAllLines(status)) {
            if (line.startsWith("VmData") || line.startsWith("VmRSS") || line.startsWith("VmHWM")) {
                text.append(line.replaceAll("\\s+", " ")).append("; ");
            }
        }
        return text.toString();
    }
}
