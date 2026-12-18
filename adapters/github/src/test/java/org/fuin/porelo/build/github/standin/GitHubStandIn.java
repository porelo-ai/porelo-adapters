package org.fuin.porelo.build.github.standin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.fuin.porelo.forge.github.fake.Board;
import org.fuin.porelo.forge.github.fake.BoardGenerator;
import org.fuin.porelo.forge.github.fake.BoardShape;
import org.fuin.porelo.forge.github.fake.CostModel;
import org.fuin.porelo.forge.github.fake.FakeGitHub;
import org.fuin.porelo.forge.github.fake.FieldSpec;
import org.fuin.porelo.forge.github.fake.Planning;
import org.jspecify.annotations.Nullable;

/**
 * A GitHub Enterprise Server stand-in on this machine's loopback interface, for driving the shipped
 * GitHub adapter end to end without a forge: Gorge's fake GitHub, holding a generated board, behind
 * an https front that answers an Enterprise Server's paths ({@code /api/v3/} and {@code
 * /api/graphql}) and names itself, {@code https://localhost:<port>/}, wherever the fake names
 * github.com. Its certificate is made at each start and written as a PEM file, which the adapter
 * trusts as an account's own certificate authority. Test support only: no package ships it.
 *
 * <p>Arguments: {@code --issues <n>} (the board's items, default 2000), {@code --port <p>} (0, the
 * default, takes a free one), {@code --ca <file>} (where the certificate goes, required), {@code
 * --org <name>} (default {@code standin-org}), {@code --seed <n>} (default 7), {@code --planning}
 * (the project fields of the project's own planning board: Status, Size, Risk, Worker and its
 * numbers, and 14 open stories with the first repository's other open items as their sub-issues).
 * It prints one line {@code ready board=<address> ca=<file> issues=<n>} once it answers, and runs
 * until stopped.
 */
public final class GitHubStandIn implements AutoCloseable {

    /** The repositories the generated board's issues lie in. */
    private static final int REPOSITORIES = 3;

    /** Request headers the front never passes on: the client sets them itself. */
    private static final Set<String> HOP =
            Set.of("host", "content-length", "connection", "upgrade", "expect", "keep-alive");

    /** Answer headers the front never passes on: it sets the length of the body it rewrote. */
    private static final Set<String> HOP_BACK =
            Set.of("content-length", "transfer-encoding", "connection", "keep-alive", "date");

    /** A GraphQL body whose operation changes GitHub. */
    private static final Pattern MUTATION = Pattern.compile("\"query\"\\s*:\\s*\"\\s*mutation\\b");

    private final FakeGitHub github;

    private final HttpsServer front;

    private final HttpClient http;

    private final String own;

    private final String fake;

    /** The requests that came, in their order. */
    private final List<Asked> asked = new CopyOnWriteArrayList<>();

    /** The gate the next write stops at, or null. */
    private final AtomicReference<@Nullable Gate> gate = new AtomicReference<>();

    /** Every gate set, also one a write already stands at. */
    private final List<Gate> gates = new java.util.concurrent.CopyOnWriteArrayList<>();

    private GitHubStandIn(final FakeGitHub github, final HttpsServer front) {
        this.github = github;
        this.front = front;
        this.http =
                HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(10))
                        .build();
        this.own = "https://localhost:" + front.getAddress().getPort() + "/";
        final String base = github.base().toString();
        this.fake = base.endsWith("/") ? base : base + "/";
    }

    /**
     * Generates a board and starts the fake GitHub and its https front.
     *
     * @param org The organization the board belongs to.
     * @param issues The board's items.
     * @param seed The generator's seed: the same seed makes the same board.
     * @param port The front's port on the loopback interface, 0 for a free one.
     * @param ca Where the front's certificate is written, as PEM.
     * @return The stand-in, answering.
     * @throws IOException When a port, the certificate or its file cannot be had.
     */
    public static GitHubStandIn start(
            final String org, final int issues, final long seed, final int port, final Path ca)
            throws IOException {
        return start(org, issues, seed, port, ca, false);
    }

    /** Status options of a planning board, as the project's own board holds them. */
    public static final List<String> STATUS =
            List.of(
                    "New",
                    "Accepted",
                    "In analysis",
                    "Analyzed",
                    "Under estimation",
                    "Estimated",
                    "Backlog check",
                    "Backlog",
                    "Implementing",
                    "Reading",
                    "Reworking",
                    "Review",
                    "Rework",
                    "Finished",
                    "Rejected");

    /**
     * The stories of a planning board: open issues of type Story in its first repository, spread
     * over the columns where planned work stands, the rest of that repository's open items their
     * sub-issues.
     */
    static final Planning STORIES =
            new Planning(
                    "Story",
                    14,
                    List.of(
                            "Backlog check",
                            "Backlog",
                            "Implementing",
                            "Reading",
                            "Reworking",
                            "Review",
                            "Rework"));

    /**
     * The project fields of a planning board beside Status, as the project's own board has them.
     */
    static List<FieldSpec> planningFields() {
        return List.of(
                FieldSpec.singleSelect("Status", STATUS.toArray(String[]::new)),
                FieldSpec.singleSelect("Size", "XS", "S", "M", "L", "XL"),
                FieldSpec.singleSelect("Risk", "harm", "ordinary", "small"),
                FieldSpec.singleSelect("Worker", "Agent", "Manual"),
                FieldSpec.number("Rank"),
                FieldSpec.number("Estimate"),
                FieldSpec.number("Minutes"),
                FieldSpec.number("VM minutes"),
                FieldSpec.number("Tokens"),
                FieldSpec.number("Stages"));
    }

    /**
     * Generates a board and starts the fake GitHub and its https front.
     *
     * @param org The organization the board belongs to.
     * @param issues The board's items.
     * @param seed The generator's seed: the same seed makes the same board.
     * @param port The front's port on the loopback interface, 0 for a free one.
     * @param ca Where the front's certificate is written, as PEM.
     * @param planning Whether the board carries a planning board's project fields.
     * @return The stand-in, answering.
     * @throws IOException When a port, the certificate or its file cannot be had.
     */
    public static GitHubStandIn start(
            final String org,
            final int issues,
            final long seed,
            final int port,
            final Path ca,
            final boolean planning)
            throws IOException {
        // Made an hour ago, so every item is older than a poll's settling, then on real time,
        // so a write and a poll see the time move as on GitHub.
        final Clock made = Clock.offset(Clock.systemUTC(), Duration.ofHours(1).negated());
        final Board board =
                planning
                        ? BoardGenerator.generate(
                                org,
                                1,
                                BoardShape.real().scaled(REPOSITORIES, issues),
                                seed,
                                made,
                                planningFields(),
                                STORIES)
                        : BoardGenerator.generate(
                                org, 1, BoardShape.real().scaled(REPOSITORIES, issues), seed, made);
        board.clock(Clock.systemUTC());
        final FakeGitHub github = FakeGitHub.start(board, CostModel.measured().waiting(0.0));
        try {
            final SSLContext tls = Certificate.make(ca);
            final HttpsServer front =
                    HttpsServer.create(
                            new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
            front.setHttpsConfigurator(new HttpsConfigurator(tls));
            front.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            final GitHubStandIn standIn = new GitHubStandIn(github, front);
            front.createContext("/", standIn::pass);
            front.start();
            return standIn;
        } catch (final IOException | RuntimeException e) {
            github.close();
            throw e;
        }
    }

    /** {@return the instance's web root, {@code https://localhost:<port>/}} */
    public String web() {
        return own;
    }

    /** {@return the board's address, as the adapter is given it} */
    public String board() {
        return own + "orgs/" + github.board().org() + "/projects/" + github.board().projectNumber();
    }

    /** {@return the fake behind the front, for a test to look at what it served} */
    public FakeGitHub github() {
        return github;
    }

    /** What becomes of a write let through its gate. */
    public enum Then {
        /** It is carried out and answered. */
        ANSWERED,
        /** It is not carried out; the gateway answers 502. */
        LOST_BEFORE,
        /** It is carried out; the gateway answers 502 all the same. */
        LOST_AFTER
    }

    /**
     * One request that came to the front.
     *
     * @param arrived When it came, as {@link System#nanoTime()} tells.
     * @param write Whether it changes GitHub.
     * @param answered When its answer was about to go out, 0 until then.
     */
    public record Asked(long arrived, boolean write, AtomicLong answered) {}

    /** Holds one write until it is released. */
    public static final class Gate {

        private final CompletableFuture<Asked> came = new CompletableFuture<>();

        private final CompletableFuture<Then> then = new CompletableFuture<>();

        private Gate() {}

        /**
         * Waits until the write is here.
         *
         * @param patience How long to wait for it.
         * @return The write, held.
         * @throws Exception When none came in that time.
         */
        public Asked arrived(final Duration patience) throws Exception {
            return came.get(patience.toMillis(), TimeUnit.MILLISECONDS);
        }

        /**
         * Lets the write go on.
         *
         * @param what What becomes of it.
         */
        public void release(final Then what) {
            then.complete(what);
        }
    }

    /**
     * Holds the next request that changes GitHub, until the gate releases it or the stand-in ends.
     *
     * @return Its gate.
     */
    public Gate holdNextWrite() {
        final Gate next = new Gate();
        gates.add(next);
        gate.set(next);
        return next;
    }

    /** {@return the requests that came so far, in their order} */
    public List<Asked> asked() {
        return List.copyOf(asked);
    }

    @Override
    public void close() {
        gates.forEach(each -> each.release(Then.LOST_BEFORE));
        front.stop(0);
        github.close();
    }

    /** Whether a request changes GitHub: a GraphQL mutation, or a REST call that is no read. */
    private static boolean writes(final String method, final String path, final byte[] sent) {
        return "graphql".equals(path)
                ? MUTATION.matcher(new String(sent, StandardCharsets.UTF_8)).find()
                : !"GET".equals(method) && !"HEAD".equals(method);
    }

    /** Waits at the gate, when one is set for this write. */
    private Then passing(final Asked request) {
        final @Nullable Gate held = request.write() ? gate.getAndSet(null) : null;
        if (held == null) {
            return Then.ANSWERED;
        }
        held.came.complete(request);
        return held.then.join();
    }

    private void pass(final HttpExchange exchange) throws IOException {
        try (exchange) {
            final URI asked = exchange.getRequestURI();
            final String path = fakePath(asked.getRawPath());
            if (path == null) {
                answer(exchange, 404, "{\"message\":\"Not Found\"}");
                return;
            }
            final byte[] sent = toGitHub(exchange.getRequestBody().readAllBytes());
            final Asked here =
                    new Asked(
                            System.nanoTime(),
                            writes(exchange.getRequestMethod(), path, sent),
                            new AtomicLong());
            this.asked.add(here);
            final Then then = passing(here);
            if (then == Then.LOST_BEFORE) {
                here.answered().set(System.nanoTime());
                answer(exchange, 502, "{\"message\":\"Bad Gateway\"}");
                return;
            }
            final HttpRequest.Builder request =
                    HttpRequest.newBuilder(
                                    URI.create(
                                            fake
                                                    + path
                                                    + (asked.getRawQuery() == null
                                                            ? ""
                                                            : "?" + asked.getRawQuery())))
                            .timeout(Duration.ofMinutes(2))
                            .method(
                                    exchange.getRequestMethod(),
                                    sent.length == 0
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofByteArray(sent));
            for (final Map.Entry<String, List<String>> header :
                    exchange.getRequestHeaders().entrySet()) {
                if (!HOP.contains(header.getKey().toLowerCase(Locale.ROOT))) {
                    header.getValue().forEach(v -> request.header(header.getKey(), v));
                }
            }
            final HttpResponse<byte[]> answer;
            try {
                answer = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                answer(exchange, 502, "{\"message\":\"Interrupted\"}");
                return;
            }
            here.answered().set(System.nanoTime());
            if (then == Then.LOST_AFTER) {
                answer(exchange, 502, "{\"message\":\"Bad Gateway\"}");
                return;
            }
            for (final Map.Entry<String, List<String>> header : answer.headers().map().entrySet()) {
                if (!HOP_BACK.contains(header.getKey().toLowerCase(Locale.ROOT))
                        && !header.getKey().startsWith(":")) {
                    header.getValue()
                            .forEach(
                                    v ->
                                            exchange.getResponseHeaders()
                                                    .add(header.getKey(), fromGitHub(v)));
                }
            }
            // An encoded answer, such as a compressed one, is passed on as it came: its bytes are
            // no text to name the stand-in in.
            final byte[] body =
                    answer.headers().firstValue("Content-Encoding").isPresent()
                            ? answer.body()
                            : fromGitHub(answer.body());
            exchange.sendResponseHeaders(answer.statusCode(), body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                exchange.getResponseBody().write(body);
            }
        } catch (final RuntimeException e) {
            // A fault of the stand-in answers as a gateway's would, never as a dropped line.
            System.err.println("stand-in: " + exchange.getRequestURI() + ": " + e);
            answer(exchange, 502, "{\"message\":\"Bad Gateway\"}");
        } catch (final IOException e) {
            System.err.println("stand-in: " + exchange.getRequestURI() + ": " + e);
            throw e;
        }
    }

    /** The fake's path of an Enterprise Server's path, or null for one it does not answer. */
    private static @Nullable String fakePath(final String path) {
        if ("/api/graphql".equals(path)) {
            return "graphql";
        }
        if (path.startsWith("/api/v3/")) {
            return path.substring("/api/v3/".length());
        }
        return null;
    }

    private static void answer(final HttpExchange exchange, final int status, final String body)
            throws IOException {
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /** What the adapter sent, with the stand-in's own addresses named as the fake knows them. */
    private byte[] toGitHub(final byte[] sent) {
        final String text = new String(sent, StandardCharsets.UTF_8);
        return text.contains(own)
                ? text.replace(own + "api/v3/", "https://api.github.com/")
                        .replace(own, "https://github.com/")
                        .getBytes(StandardCharsets.UTF_8)
                : sent;
    }

    /** What the fake answered, with its addresses named as the stand-in's own. */
    private byte[] fromGitHub(final byte[] answered) {
        final String text = new String(answered, StandardCharsets.UTF_8);
        return fromGitHub(text).getBytes(StandardCharsets.UTF_8);
    }

    private String fromGitHub(final String text) {
        return text.replace("https://api.github.com/", own + "api/v3/")
                .replace(fake, own + "api/v3/")
                .replace("https://github.com/", own);
    }

    /**
     * Starts the stand-in and runs until the process is stopped.
     *
     * @param args As the class says.
     * @throws Exception When it cannot start.
     */
    public static void main(final String[] args) throws Exception {
        String org = "standin-org";
        int issues = 2000;
        int port = 0;
        long seed = 7;
        boolean planning = false;
        @Nullable Path ca = null;
        for (int i = 0; i < args.length; i++) {
            final String value = i + 1 < args.length ? args[i + 1] : "";
            switch (args[i]) {
                case "--org" -> org = value;
                case "--issues" -> issues = Integer.parseInt(value);
                case "--port" -> port = Integer.parseInt(value);
                case "--seed" -> seed = Long.parseLong(value);
                case "--planning" -> {
                    planning = true;
                    i--;
                }
                case "--ca" -> ca = Path.of(value).toAbsolutePath();
                default -> throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
            i++;
        }
        if (ca == null) {
            throw new IllegalArgumentException("--ca <file> names where the certificate goes");
        }
        final GitHubStandIn standIn = start(org, issues, seed, port, ca, planning);
        final CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                () -> {
                                    standIn.close();
                                    stopped.countDown();
                                }));
        System.out.println("ready board=" + standIn.board() + " ca=" + ca + " issues=" + issues);
        System.out.flush();
        stopped.await();
    }

    /** The front's certificate, made with the JDK's keytool for each start and never kept. */
    static final class Certificate {

        private Certificate() {}

        /**
         * Makes a self-signed certificate for {@code localhost} and {@code 127.0.0.1}, writes it as
         * PEM, and returns the TLS context that serves it.
         */
        static SSLContext make(final Path ca) throws IOException {
            final Path folder = Files.createTempDirectory("github-standin-");
            final Path store = folder.resolve("front.p12");
            // A throwaway password, for a store deleted before the front answers.
            final byte[] random = new byte[18];
            new SecureRandom().nextBytes(random);
            final String password = HexFormat.of().formatHex(random);
            try {
                keytool(
                        password,
                        "-genkeypair",
                        "-alias",
                        "front",
                        "-keyalg",
                        "EC",
                        "-groupname",
                        "secp256r1",
                        "-dname",
                        "CN=localhost",
                        "-ext",
                        "SAN=dns:localhost,ip:127.0.0.1",
                        "-ext",
                        "BC:c=ca:true",
                        "-validity",
                        "7",
                        "-storetype",
                        "PKCS12",
                        "-keystore",
                        store.toString());
                final Path pem = folder.resolve("front.pem");
                keytool(
                        password,
                        "-exportcert",
                        "-rfc",
                        "-alias",
                        "front",
                        "-keystore",
                        store.toString(),
                        "-file",
                        pem.toString());
                if (ca.getParent() != null) {
                    Files.createDirectories(ca.getParent());
                }
                Files.copy(pem, ca, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                final KeyStore keys = KeyStore.getInstance("PKCS12");
                try (InputStream in = Files.newInputStream(store)) {
                    keys.load(in, password.toCharArray());
                }
                final KeyManagerFactory managers =
                        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                managers.init(keys, password.toCharArray());
                final SSLContext tls = SSLContext.getInstance("TLS");
                tls.init(managers.getKeyManagers(), null, null);
                return tls;
            } catch (final java.security.GeneralSecurityException e) {
                throw new IOException("The stand-in's certificate cannot be served", e);
            } finally {
                try (var files = Files.list(folder)) {
                    for (final Path file : files.toList()) {
                        Files.deleteIfExists(file);
                    }
                }
                Files.deleteIfExists(folder);
            }
        }

        /** Runs keytool with the store's password in its environment, never on its command line. */
        private static void keytool(final String password, final String... args)
                throws IOException {
            final Path tool = Path.of(System.getProperty("java.home"), "bin", "keytool");
            final List<String> command =
                    new java.util.ArrayList<>(List.of(tool.toString(), "-noprompt"));
            command.addAll(List.of(args));
            command.addAll(List.of("-storepass:env", "STANDIN_STORE"));
            final ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
            builder.environment().put("STANDIN_STORE", password);
            final Process process = builder.start();
            final String said;
            try (InputStream out = process.getInputStream()) {
                said = new String(out.readAllBytes(), StandardCharsets.UTF_8);
            }
            try {
                if (process.waitFor() != 0) {
                    throw new IOException("keytool failed: " + said.strip());
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new UncheckedIOException(new IOException("keytool interrupted", e));
            }
        }
    }
}
