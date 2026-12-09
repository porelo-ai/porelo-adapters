package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.URI;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ExtraService;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The issues client against an adapter found in a catalog and started as an executable: every
 * method round-trips through the adapter's server and back, each refusal arrives as the contract
 * names it, a board call is sent only where the adapter's git addresses reach, and an answer past
 * the contract's bounds is the adapter's fault.
 */
class InstalledIssuesReaderTest {

    private static final String API = "https://tracker.example/";

    private static final ForgeAccess ACCESS = new ForgeAccess(API, "marker-token");

    @TempDir Path directory;

    /**
     * The adapter {@code tracker} as the tests start it: the stand-in tracker served through the
     * build server's extra service for issues. Its git addresses are those in {@link #ADDRESSES},
     * its functions those in {@link #FUNCTIONS}; every function when that is not set.
     */
    public static final class Served extends FakeIssuesReader implements BuildReader {

        /** The environment variable naming the git addresses, separated by commas. */
        static final String ADDRESSES = "SERVED_ADDRESSES";

        /** The environment variable naming the functions served, separated by commas. */
        static final String FUNCTIONS = "SERVED_FUNCTIONS";

        private final List<String> addresses;

        private Served(final List<String> functions, final List<String> addresses) {
            super(functions);
            this.addresses = addresses;
        }

        /**
         * Serves the stand-in tracker.
         *
         * @param arguments As every adapter takes them.
         */
        public static void main(final String[] arguments) {
            final String functions = System.getenv(FUNCTIONS);
            final String addresses = System.getenv(ADDRESSES);
            final Served served =
                    new Served(
                            functions == null ? EVERY : list(functions),
                            addresses == null ? List.of() : list(addresses));
            BuildMain.run(served, arguments, List.of(issues(served)));
        }

        private static List<String> list(final String commas) {
            return commas.isEmpty() ? List.of() : Arrays.asList(commas.split(","));
        }

        private static ExtraService issues(final Served served) {
            return new ExtraService() {
                @Override
                public ServiceContract contract() {
                    return IssuesContract.ISSUES;
                }

                @Override
                public String idl() {
                    return IssuesContract.idl();
                }

                @Override
                public void register(
                        final VarlinkServer server, final AdapterDescription description) {
                    IssuesMethods.register(server, served, description);
                }
            };
        }

        @Override
        public AdapterDescription describe() {
            final AdapterDescription base = super.describe();
            return new AdapterDescription(base.adapter(), base.services(), addresses, base.facts());
        }

        @Override
        public String head(final Target target, final String branch) {
            throw new UnsupportedOperationException("no build service is described");
        }

        @Override
        public Build build(final Target target, final String commit, final Build.Logs logs) {
            throw new UnsupportedOperationException("no build service is described");
        }
    }

    /**
     * An adapter {@code raw} that writes its frames by hand, so it can answer what no server built
     * on the kit could and describe what the kit would not: its describe is the one the answers
     * file names under {@link #DESCRIBE}, else the issues service with every function and the git
     * address {@code https://tracker.example/}. Each method's name maps to a list of frames, one
     * per call of that method and the last one repeated; a frame is an object ({@code parameters}
     * and, for a refusal, {@code error}), or a string written as it stands; a method not named is
     * answered with {@code not-json}.
     */
    public static final class Raw {

        /** The environment variable that names the file of answers. */
        static final String ANSWERS = "RAW_ISSUES_ANSWERS";

        /** The key of the describe, as the adapter's describe is written. */
        static final String DESCRIBE = "@describe";

        private Raw() {}

        /**
         * Describes, or serves one connection after another until the process is ended.
         *
         * @param arguments {@code describe}, or {@code --limits <line> serve <socket>}.
         * @throws IOException When the socket cannot be served.
         */
        public static void main(final String[] arguments) throws IOException {
            final Map<?, ?> answers =
                    (Map<?, ?>) Json.parseExact(Files.readString(Path.of(System.getenv(ANSWERS))));
            final Object describe = answers.get(DESCRIBE);
            if (!Arrays.asList(arguments).contains("serve")) {
                System.out.println(Json.write(describe));
                return;
            }
            final Path socket = Path.of(arguments[arguments.length - 1]);
            final Map<String, Integer> calls = new HashMap<>();
            Files.deleteIfExists(socket);
            try (ServerSocketChannel server =
                    ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
                server.bind(UnixDomainSocketAddress.of(socket));
                System.out.println("ready " + socket);
                System.out.flush();
                while (true) {
                    try (SocketChannel connection = server.accept()) {
                        serve(connection, answers, describe, calls);
                    } catch (IOException ex) {
                        // The caller went; the next one connects anew.
                    }
                }
            }
        }

        private static void serve(
                final SocketChannel connection,
                final Map<?, ?> answers,
                final Object describe,
                final Map<String, Integer> calls)
                throws IOException {
            while (true) {
                final String frame = frame(connection);
                if (frame == null) {
                    return;
                }
                final Map<?, ?> call = (Map<?, ?>) Json.parseExact(frame);
                final String method = String.valueOf(call.get("method"));
                final String answer;
                if (method.endsWith(".Describe")) {
                    answer = Json.write(Map.of("parameters", describe));
                } else if (answers.get(method) instanceof List<?> frames && !frames.isEmpty()) {
                    final int at = calls.merge(method, 1, Integer::sum) - 1;
                    final Object chosen = frames.get(Math.min(at, frames.size() - 1));
                    answer = chosen instanceof String text ? text : Json.write(chosen);
                } else {
                    answer = "not-json";
                }
                final ByteBuffer buffer =
                        ByteBuffer.wrap((answer + "\0").getBytes(StandardCharsets.UTF_8));
                while (buffer.hasRemaining()) {
                    connection.write(buffer);
                }
            }
        }

        private static @Nullable String frame(final SocketChannel connection) throws IOException {
            final ByteArrayOutputStream read = new ByteArrayOutputStream();
            final ByteBuffer one = ByteBuffer.allocate(1);
            while (true) {
                one.clear();
                if (connection.read(one) < 0) {
                    return null;
                }
                final byte got = one.get(0);
                if (got == 0) {
                    return read.toString(StandardCharsets.UTF_8);
                }
                read.write(got);
            }
        }
    }

    @Test
    void everyMethodRoundTripsAndTheTrackerGetsWhatWasSent() throws IOException {
        final Path log = directory.resolve("calls.log");
        final NewIssue fresh =
                new NewIssue(
                        "New",
                        "A *body*.",
                        "Task",
                        List.of("core"),
                        List.of("octo"),
                        Map.of("Size", "S"),
                        "T-0",
                        List.of("T-4"),
                        "https://tracker.example/orgs/o/projects/1");
        final IssueChanges changes =
                new IssueChanges(
                        "Renamed",
                        "Body.",
                        "completed",
                        "Bug",
                        List.of("bug"),
                        List.of(),
                        Map.of("Priority", ""),
                        "",
                        List.of("T-2"),
                        List.of());
        final BoardChange change =
                new BoardChange("T-1", BoardChange.Place.ADD, Map.of("Status", "Todo"));
        final IssueLabel label = new IssueLabel("fresh", "00ff00", "New");
        try (InstalledIssuesReader reader = served(log, null, API)) {
            assertThat(reader.issue(ACCESS, "T-1")).isEqualTo(FakeIssuesReader.ISSUE);
            assertThat(reader.issue(ACCESS, "PROJ-12")).isEqualTo(FakeIssuesReader.BARE);
            assertThat(reader.create(ACCESS, "o/r", fresh)).isEqualTo(FakeIssuesReader.ISSUE);
            assertThat(reader.edit(ACCESS, "T-1", changes, "v1")).isEqualTo(FakeIssuesReader.BARE);
            assertThat(reader.edit(ACCESS, "T-1", emptyChanges(), "v1"))
                    .isEqualTo(FakeIssuesReader.BARE);
            assertThat(reader.comment(ACCESS, "T-1", "Done."))
                    .isEqualTo(new IssueComment("c3", "https://tracker.example/T-1#c3"));
            assertThat(reader.comment(ACCESS, "PROJ-12", "Done."))
                    .isEqualTo(new IssueComment("c3", null));
            assertThat(reader.issueComments(ACCESS, "T-1", null))
                    .isEqualTo(FakeIssuesReader.COMMENTS);
            assertThat(reader.issueComments(ACCESS, "T-1", "comments-2"))
                    .isEqualTo(new CommentPage(List.of(), null));
            assertThat(reader.board(ACCESS, "o/r", BoardSide.BOARD, null, null, null))
                    .isEqualTo(FakeIssuesReader.FIRST);
            assertThat(reader.board(ACCESS, "o/r", BoardSide.BOARD, null, "page-2", null))
                    .isEqualTo(FakeIssuesReader.LAST);
            assertThat(reader.board(ACCESS, "o/r", BoardSide.BOARD, null, null, "changes-1"))
                    .isEqualTo(FakeIssuesReader.UNCHANGED);
            assertThat(reader.board(ACCESS, "o/r", BoardSide.BOARD, null, null, "changes-0"))
                    .as("a delta arrives with its changed issues and gone references")
                    .isEqualTo(FakeIssuesReader.DELTA);
            assertThat(
                            reader.unlisted(
                                    ACCESS,
                                    "https://tracker.example/orgs/o/projects/1",
                                    List.of("o/a", "o/b", "o/c"),
                                    Map.of("o/a", "list-0"),
                                    null))
                    .as("each list's outcome, one refused without failing the others")
                    .isEqualTo(FakeIssuesReader.LISTS);
            assertThat(
                            reader.board(
                                    ACCESS,
                                    "https://tracker.example/o/r",
                                    BoardSide.UNLISTED,
                                    "https://tracker.example/orgs/o/projects/1",
                                    null,
                                    null))
                    .isEqualTo(FakeIssuesReader.FIRST);
            assertThat(
                            reader.boardWrite(
                                    ACCESS,
                                    "o/r",
                                    List.of(
                                            change,
                                            new BoardChange(
                                                    "gone", BoardChange.Place.REMOVE, Map.of()),
                                            new BoardChange(
                                                    "refused", BoardChange.Place.KEEP, Map.of()),
                                            new BoardChange(
                                                    "lost", BoardChange.Place.KEEP, Map.of()))))
                    .containsExactly(
                            new BoardOutcome("T-1", BoardOutcome.Outcome.DONE, null),
                            new BoardOutcome("gone", BoardOutcome.Outcome.NO_SUCH_ISSUE, null),
                            new BoardOutcome("refused", BoardOutcome.Outcome.REFUSED, "Size"),
                            new BoardOutcome("lost", BoardOutcome.Outcome.UNKNOWN, null));
            assertThat(reader.labels(ACCESS, "o/r")).isEqualTo(FakeIssuesReader.LABELS);
            assertThat(reader.addLabel(ACCESS, "o/r", label)).isTrue();
            assertThat(reader.addLabel(ACCESS, "o/r", new IssueLabel("bug", null, null))).isFalse();
            assertThat(reader.account(ACCESS)).isEqualTo(new ReviewAccount("77", "octo"));
            assertThat(reader.signIn(API, "client"))
                    .isEqualTo(
                            new SignInGrant(
                                    SignInGrant.Kind.DEVICE,
                                    "https://tracker.example/device",
                                    "https://tracker.example/token",
                                    "client",
                                    "issues"));
        }
        assertThat(Files.readAllLines(log))
                .as("what reached the tracker, each record as it was sent")
                .containsExactly(
                        "issue T-1",
                        "issue PROJ-12",
                        "create o/r " + fresh,
                        "edit T-1 v1 " + changes,
                        "edit T-1 v1 " + emptyChanges(),
                        "comment T-1 Done.",
                        "comment PROJ-12 Done.",
                        "comments T-1 null",
                        "comments T-1 comments-2",
                        "board o/r BOARD null null null",
                        "board o/r BOARD null page-2 null",
                        "board o/r BOARD null null changes-1",
                        "board o/r BOARD null null changes-0",
                        "unlisted https://tracker.example/orgs/o/projects/1 [o/a, o/b, o/c]"
                                + " {o/a=list-0} null",
                        "board https://tracker.example/o/r UNLISTED"
                                + " https://tracker.example/orgs/o/projects/1 null null",
                        "boardWrite o/r ["
                                + change
                                + ", "
                                + new BoardChange("gone", BoardChange.Place.REMOVE, Map.of())
                                + ", "
                                + new BoardChange("refused", BoardChange.Place.KEEP, Map.of())
                                + ", "
                                + new BoardChange("lost", BoardChange.Place.KEEP, Map.of())
                                + "]",
                        "labels o/r",
                        "addLabel o/r " + label,
                        "addLabel o/r " + new IssueLabel("bug", null, null),
                        "account",
                        "signIn " + API + " client");
    }

    @Test
    void boardIssuesRoundTripsInTheOrderAskedWithANullForAnIssueTheTrackerLacks()
            throws IOException {
        final Path log = directory.resolve("calls.log");
        final List<String> references = List.of("PROJ-12", "gone", "T-1");
        try (InstalledIssuesReader reader = served(log, null, API)) {
            assertThat(reader.boardIssues(ACCESS, "o/r", references))
                    .containsExactly(FakeIssuesReader.BARE, null, FakeIssuesReader.ISSUE);
            final List<String> hundred =
                    IntStream.rangeClosed(1, IssuesProtocol.MAX_BOARD_ISSUES)
                            .mapToObj(at -> "T-" + (at + 100))
                            .toList();
            assertThat(reader.boardIssues(ACCESS, "o/r", hundred))
                    .hasSize(IssuesProtocol.MAX_BOARD_ISSUES);
            assertThat(reader.boardIssues(ACCESS, "paged", references))
                    .as("a shorter answer is the leading issues")
                    .containsExactly(FakeIssuesReader.BARE);
            assertBeyond(
                    () -> reader.boardIssues(ACCESS, "over", references),
                    "4 board issues for 3 references");
            assertBeyond(() -> reader.boardIssues(ACCESS, "huge", references), "beyond 1 MiB");
        }
        assertThat(Files.readAllLines(log))
                .containsExactly(
                        "boardIssues o/r " + references,
                        "boardIssues o/r "
                                + IntStream.rangeClosed(1, IssuesProtocol.MAX_BOARD_ISSUES)
                                        .mapToObj(at -> "T-" + (at + 100))
                                        .toList(),
                        "boardIssues paged " + references,
                        "boardIssues over " + references,
                        "boardIssues huge " + references);
    }

    @Test
    void anUnlistedReadOfTooManyOrRepeatedScopesOrAForeignTokenIsRefusedBeforeAnyCall()
            throws IOException {
        // Harm: a read the adapter cannot answer for every list, or a token laid on the wrong list.
        final Path log = directory.resolve("calls.log");
        final String board = "https://tracker.example/orgs/o/projects/1";
        final List<String> tooMany =
                IntStream.rangeClosed(1, IssuesProtocol.MAX_UNLISTED_SCOPES + 1)
                        .mapToObj(at -> "o/r" + at)
                        .toList();
        try (InstalledIssuesReader reader = served(log, null, API)) {
            for (final List<String> scopes :
                    List.<List<String>>of(tooMany, List.of(), List.of("o/a", "o/b", "o/a"))) {
                assertRefused(
                        () -> reader.unlisted(ACCESS, board, scopes, Map.of(), null),
                        refused ->
                                assertThat(refused.field()).as("the scopes").isEqualTo("scopes"));
            }
            assertRefused(
                    () ->
                            reader.unlisted(
                                    ACCESS, board, List.of("o/a"), Map.of("o/b", "list-b"), null),
                    refused ->
                            assertThat(refused.field())
                                    .as("a token of a list not asked")
                                    .isEqualTo("since"));
        }
        assertThat(log).as("nothing reached the tracker").doesNotExist();
    }

    @Test
    void noMoreThanAHundredOrARepeatedOrNoReferenceIsRefusedBeforeAnyCall() throws IOException {
        final Path log = directory.resolve("calls.log");
        final List<String> tooMany =
                IntStream.rangeClosed(1, IssuesProtocol.MAX_BOARD_ISSUES + 1)
                        .mapToObj(at -> "T-" + at)
                        .toList();
        try (InstalledIssuesReader reader = served(log, null, API)) {
            for (final List<String> references :
                    List.<List<String>>of(tooMany, List.of(), List.of("T-1", "T-2", "T-1"))) {
                assertRefused(
                        () -> reader.boardIssues(ACCESS, "o/r", references),
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                            assertThat(refused.field()).isEqualTo("references");
                        });
            }
            assertThatThrownBy(() -> reader.boardIssues(ACCESS, "o/r", List.of("bad ref")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(log).as("nothing reached the tracker").doesNotExist();
    }

    @Test
    void aBoardCallOutsideTheAdaptersGitAddressesIsRefusedBeforeAnythingIsSent()
            throws IOException {
        final Path log = directory.resolve("calls.log");
        final ForgeAccess elsewhere = new ForgeAccess("https://other.example/", "marker-token");
        try (InstalledIssuesReader reader = served(log, null, API)) {
            for (final Runnable call :
                    List.<Runnable>of(
                            () -> reader.board(elsewhere, "o/r", BoardSide.BOARD, null, null, null),
                            () -> reader.boardIssues(elsewhere, "o/r", List.of("T-1")),
                            () ->
                                    reader.boardIssues(
                                            new ForgeAccess(
                                                    "https://evil"
                                                            + URI.create(API).getHost()
                                                            + "/",
                                                    "marker-token"),
                                            "o/r",
                                            List.of("T-1")),
                            () -> reader.boardWrite(elsewhere, "o/r", List.of()),
                            () ->
                                    reader.board(
                                            ACCESS,
                                            "https://other.example/orgs/o/projects/1",
                                            BoardSide.BOARD,
                                            null,
                                            null,
                                            null),
                            () ->
                                    reader.board(
                                            ACCESS,
                                            "o/r",
                                            BoardSide.UNLISTED,
                                            "https://other.example/orgs/o/projects/1",
                                            null,
                                            null))) {
                assertRefused(
                        call,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeIssuesRefused.Reason.REFUSED));
            }
            assertThat(
                            reader.boardIssues(
                                    new ForgeAccess("https://api.tracker.example/", "marker-token"),
                                    "o/r",
                                    List.of("T-1")))
                    .as("a host below a git address's host is covered")
                    .containsExactly(FakeIssuesReader.ISSUE);
        }
        assertThat(Files.readAllLines(log)).containsExactly("boardIssues o/r [T-1]");
        final Path other = Files.createTempDirectory(directory, "other-");
        try (InstalledIssuesReader reader = served(other, log, null, "https://other.example/")) {
            assertRefused(
                    () -> reader.board(ACCESS, "o/r", BoardSide.BOARD, null, null, null),
                    refused -> assertThat(refused.field()).isEqualTo("api"));
        }
        final Path none = Files.createTempDirectory(directory, "none-");
        try (InstalledIssuesReader reader = served(none, log, null, "")) {
            assertThat(
                            reader.boardIssues(
                                    new ForgeAccess("https://other.example/", "marker-token"),
                                    "o/r",
                                    List.of("T-1")))
                    .as("an adapter of no git address, such as a tracker's, is held to no host")
                    .containsExactly(FakeIssuesReader.ISSUE);
        }
        final Path near = Files.createTempDirectory(directory, "near-");
        try (InstalledIssuesReader reader =
                served(near, log, null, "https://<host>.corp.example/")) {
            assertRefused(
                    () ->
                            reader.boardIssues(
                                    new ForgeAccess("https://other.example/", "marker-token"),
                                    "o/r",
                                    List.of("T-1")),
                    refused -> assertThat(refused.field()).isEqualTo("api"));
        }
        final Path any = Files.createTempDirectory(directory, "any-");
        try (InstalledIssuesReader reader = served(any, log, null, "https://<host>/")) {
            assertThat(
                            reader.boardIssues(
                                    new ForgeAccess("https://other.example/", "marker-token"),
                                    "https://other.example/orgs/o/projects/1",
                                    List.of("T-1")))
                    .as("an any-host git address covers every instance")
                    .containsExactly(FakeIssuesReader.ISSUE);
        }
    }

    @Test
    void aDescribeNotHoldingTheIssuesServiceToItsContractIsRefused() throws IOException {
        final AdapterDescription.Service wrongVersion =
                new AdapterDescription.Service(
                        "issues", "Issues", 2, List.of("read"), List.of("token"));
        final AdapterDescription.Service lacksRead =
                AdapterDescription.Service.of(IssuesContract.ISSUES, List.of("token"), "create");
        final AdapterDescription.Service unknownFunction =
                new AdapterDescription.Service(
                        "issues",
                        IssuesContract.ISSUES.contract(),
                        IssuesContract.ISSUES.version(),
                        List.of("read", "teleport"),
                        List.of("token"));
        for (final AdapterDescription.Service service :
                List.of(wrongVersion, lacksRead, unknownFunction)) {
            final Path folder = Files.createTempDirectory(directory, "case-");
            final Map<String, Object> describe =
                    new AdapterDescription("raw", List.of(service), List.of(API)).asMap();
            final Path catalog = installRaw(folder, Map.of(Raw.DESCRIBE, describe));
            assertThatThrownBy(
                            () ->
                                    new InstalledIssuesReader(
                                            "raw",
                                            new AdapterDirectory(List.of(catalog)),
                                            folder.resolve("i.sock"),
                                            LimitFactors.DEFAULT))
                    .as("%s", service)
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("does not hold the issues service to its contract");
        }
    }

    @Test
    void eachRefusalArrivesWithWhatItCarries() throws IOException {
        try (InstalledIssuesReader reader = served(null, null, API)) {
            assertRefused(
                    () -> reader.edit(ACCESS, "conflict", emptyChanges(), "v1"),
                    refused -> {
                        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.CONFLICT);
                        assertThat(refused.version()).isEqualTo("v9");
                    });
            assertRefused(
                    () -> reader.create(ACCESS, "refused", minimal()),
                    refused -> {
                        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                        assertThat(refused.field()).isEqualTo("board");
                        assertThat(refused.reference()).isEqualTo("T-7");
                    });
            assertRefused(
                    () -> reader.issue(ACCESS, "limited"),
                    refused -> {
                        assertThat(refused.reason())
                                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
                        assertThat(refused.retryAfterSeconds()).isEqualTo(30);
                        // Harm: GitHub's own words of the limit lost, so nobody can tell why.
                        assertThat(refused.detail())
                                .as("the tracker's words")
                                .isEqualTo("You have exceeded a secondary rate limit.");
                    });
            assertRefused(
                    () -> reader.edit(ACCESS, "lost", emptyChanges(), "v1"),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN));
            assertRefused(
                    () -> reader.issue(ACCESS, "gone"),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE));
            assertThatThrownBy(() -> reader.issue(ACCESS, "lost"))
                    .as("a read cannot have an unknown outcome: it is the adapter's failure")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("WriteOutcomeUnknown");
        }
    }

    @Test
    void aFunctionTheAdapterDoesNotServeIsRefusedBeforeAnythingIsSent() throws IOException {
        final Path log = directory.resolve("calls.log");
        try (InstalledIssuesReader reader = served(log, List.of("read"), API)) {
            assertThat(reader.serves("read")).isTrue();
            assertThat(reader.serves("edit")).isFalse();
            assertThatThrownBy(() -> reader.edit(ACCESS, "T-1", emptyChanges(), "v1"))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> assertThat(refused.function()).isEqualTo("edit"));
            assertThatThrownBy(() -> reader.create(ACCESS, "o/r", minimal()))
                    .isInstanceOf(FunctionNotSupported.class);
            assertThatThrownBy(() -> reader.boardIssues(ACCESS, "o/r", List.of("T-1")))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> assertThat(refused.function()).isEqualTo("board"));
            assertThat(reader.issue(ACCESS, "T-1")).isEqualTo(FakeIssuesReader.ISSUE);
            assertThat(reader.serves("label-edit")).isFalse();
            assertThatThrownBy(() -> reader.deleteLabel(ACCESS, "o/r", "bug"))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> assertThat(refused.function()).isEqualTo("label-edit"));
            assertThatThrownBy(
                            () ->
                                    reader.updateLabel(
                                            ACCESS,
                                            "o/r",
                                            "bug",
                                            new LabelChanges("defect", null, null)))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> assertThat(refused.function()).isEqualTo("label-edit"));
        }
        assertThat(Files.readAllLines(log)).containsExactly("issue T-1");
    }

    @Test
    void aLabelIsDeletedOrUpdatedAndTheTrackerGetsWhatWasSent() throws IOException {
        final Path log = directory.resolve("calls.log");
        final LabelChanges recolor = new LabelChanges(null, "00ff00", "");
        final LabelChanges rename = new LabelChanges("defect", null, null);
        final LabelChanges taken = new LabelChanges("plain", null, null);
        try (InstalledIssuesReader reader = served(log, null, API)) {
            assertThat(reader.serves("label-edit")).isTrue();
            assertThat(reader.deleteLabel(ACCESS, "o/r", "bug")).isTrue();
            assertThat(reader.deleteLabel(ACCESS, "o/r", "missing")).isFalse();
            assertThat(reader.updateLabel(ACCESS, "o/r", "bug", recolor))
                    .isEqualTo(new IssueLabel("bug", "00ff00", null));
            assertThat(reader.updateLabel(ACCESS, "o/r", "bug", rename))
                    .isEqualTo(new IssueLabel("defect", "d73a4a", "Something is wrong"));
            assertThat(reader.updateLabel(ACCESS, "o/r", "missing", rename)).isNull();
            assertRefused(
                    () -> reader.updateLabel(ACCESS, "o/r", "bug", taken),
                    refused -> {
                        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                        assertThat(refused.field()).isEqualTo("name");
                        assertThat(refused.reference()).isNull();
                    });
            assertRefused(
                    () -> reader.deleteLabel(ACCESS, "lost", "bug"),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        }
        assertThat(Files.readAllLines(log))
                .as("what reached the tracker, each record as it was sent")
                .containsExactly(
                        "deleteLabel o/r bug",
                        "deleteLabel o/r missing",
                        "updateLabel o/r bug " + recolor,
                        "updateLabel o/r bug " + rename,
                        "updateLabel o/r missing " + rename,
                        "updateLabel o/r bug " + taken,
                        "deleteLabel lost bug");
    }

    @Test
    void aPageOrTextPastTheContractsBoundsIsTheAdaptersFault() throws IOException {
        try (InstalledIssuesReader reader = served(null, null, API)) {
            assertBeyond(() -> reader.issue(ACCESS, "huge"), "beyond 1 MiB");
            assertBeyond(
                    () -> reader.board(ACCESS, "huge", BoardSide.BOARD, null, null, null),
                    "page beyond 1 MiB");
            assertBeyond(
                    () -> reader.board(ACCESS, "long", BoardSide.BOARD, null, null, null),
                    "cursor beyond its bound");
            assertBeyond(
                    () -> reader.issueComments(ACCESS, "long", null), "cursor beyond its bound");
        }
        final List<Object> issues = new ArrayList<>();
        for (int at = 0; at <= IssuePage.MAX_ISSUES; at++) {
            issues.add(IssuesWire.issue(FakeIssuesReader.BARE));
        }
        try (InstalledIssuesReader reader =
                raw(
                        Map.of(
                                IssuesProtocol.BOARD,
                                List.of(
                                        Map.of(
                                                "parameters",
                                                Map.of(
                                                        "issues",
                                                        issues,
                                                        "unchanged",
                                                        Boolean.FALSE)))))) {
            assertBeyond(
                    () -> reader.board(ACCESS, "o/r", BoardSide.BOARD, null, null, null),
                    "not a page of issues");
        }
    }

    @Test
    void aWriteWhoseAnswerNeverCameIsWriteOutcomeUnknownAndAReadIsTheAdaptersFault()
            throws IOException {
        try (InstalledIssuesReader reader = raw(Map.of())) {
            assertRefused(
                    () -> reader.create(ACCESS, "o/r", minimal()),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN));
            assertRefused(
                    () -> reader.comment(ACCESS, "T-1", "Done."),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        }
        try (InstalledIssuesReader reader = raw(Map.of())) {
            assertThatThrownBy(() -> reader.issue(ACCESS, "T-1"))
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void theLentTokenIsInNoMessageAndNoLogLine() throws IOException {
        final Path log = directory.resolve("calls.log");
        try (InstalledIssuesReader reader = served(log, null, API)) {
            for (final Runnable call :
                    List.<Runnable>of(
                            () -> reader.issue(ACCESS, "leak"),
                            () -> reader.edit(ACCESS, "leak", emptyChanges(), "v1"),
                            () -> reader.labels(ACCESS, "leak"),
                            () -> reader.boardIssues(ACCESS, "leak", List.of("T-1")))) {
                assertThatThrownBy(call::run)
                        .isInstanceOf(BuildReaderException.class)
                        .satisfies(
                                ex ->
                                        assertThat(String.valueOf(ex.getMessage()))
                                                .contains("is no good")
                                                .doesNotContain(ACCESS.token()));
            }
        }
        assertThat(Files.readString(log)).doesNotContain(ACCESS.token());
    }

    @Test
    void aRefusalHoldingTheLentTokenArrivesWithoutItOrIsTheAdaptersFault() throws IOException {
        final String secret = "ghp_sentinel123";
        final ForgeAccess lent = new ForgeAccess(API, secret);
        try (InstalledIssuesReader reader =
                raw(
                        Map.of(
                                IssuesProtocol.EDIT,
                                List.of(
                                        refusal("Conflict", Map.of("version", "v-" + secret)),
                                        refusal("Refused", Map.of("field", "denied " + secret)),
                                        refusal(
                                                "Refused",
                                                Map.of("field", "board", "reference", secret)),
                                        refusal("Refused", Map.of("field", "f".repeat(129))),
                                        refusal(
                                                "Refused",
                                                Map.of("field", "board", "reference", "bad ref")),
                                        refusal("Conflict", Map.of("version", "v\n1")))))) {
            for (int at = 0; at < 6; at++) {
                assertThatThrownBy(() -> reader.edit(lent, "T-1", emptyChanges(), "v1"))
                        .as("answer %d", at)
                        .satisfies(
                                thrown -> {
                                    assertThat(String.valueOf(thrown.getMessage()))
                                            .doesNotContain(secret);
                                    if (thrown instanceof ForgeIssuesRefused refused) {
                                        assertThat(
                                                        String.valueOf(refused.version())
                                                                + refused.field()
                                                                + refused.reference())
                                                .doesNotContain(secret)
                                                .doesNotContain("\n");
                                        assertThat(String.valueOf(refused.field()).length())
                                                .isLessThanOrEqualTo(128);
                                    } else {
                                        assertThat(thrown).isInstanceOf(BuildReaderException.class);
                                    }
                                });
            }
        }
    }

    @Test
    void aReferenceTextOrCursorOutsideTheBoundsIsNeverSent() throws IOException {
        final Path log = directory.resolve("calls.log");
        final String over = "x".repeat(IssuesProtocol.MAX_TEXT_BYTES + 1);
        try (InstalledIssuesReader reader = served(log, null, API)) {
            for (final Runnable call :
                    List.<Runnable>of(
                            () -> reader.issue(ACCESS, "bad ref"),
                            () ->
                                    reader.create(
                                            ACCESS,
                                            "o/r",
                                            new NewIssue(
                                                    "New", over, null, List.of(), List.of(),
                                                    Map.of(), null, List.of(), null)),
                            () ->
                                    reader.create(
                                            ACCESS,
                                            "o/r",
                                            new NewIssue(
                                                    "New", "", null, List.of(), List.of(), Map.of(),
                                                    "bad ref", List.of(), null)),
                            () ->
                                    reader.edit(
                                            ACCESS,
                                            "T-1",
                                            new IssueChanges(
                                                    null, over, null, null, null, null, null, null,
                                                    null, null),
                                            "v1"),
                            () ->
                                    reader.edit(
                                            ACCESS,
                                            "T-1",
                                            new IssueChanges(
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    List.of("bad ref"),
                                                    null),
                                            "v1"),
                            () ->
                                    reader.boardWrite(
                                            ACCESS,
                                            "o/r",
                                            List.of(
                                                    new BoardChange(
                                                            "bad ref",
                                                            BoardChange.Place.ADD,
                                                            Map.of()))),
                            () -> reader.issueComments(ACCESS, "T-1", " "),
                            () -> reader.issueComments(ACCESS, "T-1", "c".repeat(257)),
                            () ->
                                    reader.board(
                                            ACCESS,
                                            "o/r",
                                            BoardSide.BOARD,
                                            null,
                                            null,
                                            "c".repeat(257)))) {
                assertThatThrownBy(call::run).isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThat(log).as("nothing reached the tracker").doesNotExist();
    }

    @Test
    void anAnswerWithAReferenceOrNumberOrFlagOfAnotherShapeIsTheAdaptersFault() throws IOException {
        final Map<String, Object> badReference =
                new java.util.LinkedHashMap<>(IssuesWire.issue(FakeIssuesReader.BARE));
        badReference.put("reference", "bad ref");
        final Map<String, Object> badBlocker =
                new java.util.LinkedHashMap<>(IssuesWire.issue(FakeIssuesReader.BARE));
        badBlocker.put("blockedBy", List.of("bad ref"));
        final Map<String, Object> fraction =
                new java.util.LinkedHashMap<>(IssuesWire.issue(FakeIssuesReader.BARE));
        fraction.put("number", Double.valueOf(2.5));
        try (InstalledIssuesReader reader =
                raw(
                        Map.of(
                                IssuesProtocol.ISSUE,
                                List.of(
                                        answer(Map.of("issue", badReference)),
                                        answer(Map.of("issue", badBlocker)),
                                        answer(Map.of("issue", fraction))),
                                IssuesProtocol.BOARD,
                                List.of(
                                        answer(Map.of("issues", List.of(), "unchanged", "yes")),
                                        answer(Map.of("issues", List.of())),
                                        answer(
                                                Map.of(
                                                        "issues",
                                                        List.of(),
                                                        "unchanged",
                                                        Boolean.FALSE,
                                                        "cursor",
                                                        "a\tb"))),
                                IssuesProtocol.BOARD_ISSUES,
                                List.of(
                                        answer(Map.of("issues", "none")),
                                        answer(Map.of("issues", List.of())),
                                        answer(Map.of("issues", List.of(badReference))),
                                        answer(
                                                Map.of(
                                                        "issues",
                                                        List.of(
                                                                IssuesWire.issue(
                                                                        FakeIssuesReader.BARE),
                                                                IssuesWire.issue(
                                                                        FakeIssuesReader
                                                                                .BARE)))))))) {
            for (int at = 0; at < 3; at++) {
                assertThatThrownBy(() -> reader.issue(ACCESS, "T-1"))
                        .as("issue answer %d", at)
                        .isInstanceOf(BuildReaderException.class);
            }
            for (int at = 0; at < 3; at++) {
                assertThatThrownBy(
                                () ->
                                        reader.board(
                                                ACCESS, "o/r", BoardSide.BOARD, null, null, null))
                        .as("board answer %d", at)
                        .isInstanceOf(BuildReaderException.class);
            }
            for (int at = 0; at < 4; at++) {
                assertThatThrownBy(() -> reader.boardIssues(ACCESS, "o/r", List.of("T-1")))
                        .as("board issues answer %d", at)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
    }

    private static Map<String, Object> answer(final Map<String, Object> parameters) {
        return Map.of("parameters", parameters);
    }

    private static Map<String, Object> refusal(
            final String error, final Map<String, Object> parameters) {
        return Map.of("error", IssuesProtocol.INTERFACE + "." + error, "parameters", parameters);
    }

    private static IssueChanges emptyChanges() {
        return new IssueChanges(null, null, null, null, null, null, null, null, null, null);
    }

    private static NewIssue minimal() {
        return new NewIssue("New", "", null, List.of(), List.of(), Map.of(), null, List.of(), null);
    }

    private static void assertRefused(
            final Runnable call, final Consumer<ForgeIssuesRefused> check) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(ForgeIssuesRefused.class, check::accept);
    }

    private static void assertBeyond(final Runnable call, final String message) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining(message);
    }

    @Test
    void withNoNameTheOneAdapterOfferingIssuesStartsAndANamedOneStartsByItsName()
            throws IOException {
        final Path folder = Files.createTempDirectory(directory, "two-");
        install(folder, "tracker", Served.class, Served.ADDRESSES + "='" + API + "' ");
        installRaw(
                folder,
                Map.of(
                        Raw.DESCRIBE,
                        AdapterDescription.of(
                                        "raw",
                                        List.of(API),
                                        AdapterDescription.Service.of(
                                                ForgeContracts.BUILD,
                                                List.of("token"),
                                                "read-status",
                                                "read-log"))
                                .asMap()));
        final AdapterDirectory catalog = new AdapterDirectory(List.of(folder.resolve("adapters")));

        try (InstalledIssuesReader reader =
                new InstalledIssuesReader(
                        null, catalog, folder.resolve("a.sock"), LimitFactors.DEFAULT)) {
            assertThat(reader.issue(ACCESS, "T-1")).isEqualTo(FakeIssuesReader.ISSUE);
        }
        try (InstalledIssuesReader reader =
                new InstalledIssuesReader(
                        "tracker", catalog, folder.resolve("b.sock"), LimitFactors.DEFAULT)) {
            assertThat(reader.issue(ACCESS, "T-1")).isEqualTo(FakeIssuesReader.ISSUE);
        }
    }

    /** The adapter {@code raw}, answering the given frames and describing the issues service. */
    private InstalledIssuesReader raw(final Map<String, List<Object>> answers) throws IOException {
        final Map<String, Object> all = new HashMap<>(answers);
        all.put(
                Raw.DESCRIBE,
                AdapterDescription.of(
                                "raw",
                                List.of(API),
                                AdapterDescription.Service.of(
                                        IssuesContract.ISSUES,
                                        List.of("token"),
                                        FakeIssuesReader.EVERY.toArray(String[]::new)))
                        .asMap());
        final Path folder = Files.createTempDirectory(directory, "raw-");
        final Path catalog = installRaw(folder, all);
        return new InstalledIssuesReader(
                "raw",
                new AdapterDirectory(List.of(catalog)),
                folder.resolve("r.sock"),
                LimitFactors.DEFAULT);
    }

    private InstalledIssuesReader served(
            final @Nullable Path log, final @Nullable List<String> functions, final String git)
            throws IOException {
        return served(directory, log, functions, git);
    }

    /**
     * The adapter {@code tracker}, serving the stand-in tracker with the git address given ({@code
     * ""} for none) and the functions given (every one for {@code null}).
     */
    private InstalledIssuesReader served(
            final Path folder,
            final @Nullable Path log,
            final @Nullable List<String> functions,
            final String git)
            throws IOException {
        final Path catalog =
                install(
                        folder,
                        "tracker",
                        Served.class,
                        (log == null ? "" : FakeIssuesReader.LOG + "='" + log + "' ")
                                + Served.ADDRESSES
                                + "='"
                                + git
                                + "' "
                                + (functions == null
                                        ? ""
                                        : Served.FUNCTIONS
                                                + "='"
                                                + String.join(",", functions)
                                                + "' "));
        return new InstalledIssuesReader(
                "tracker",
                new AdapterDirectory(List.of(catalog)),
                folder.resolve("i.sock"),
                LimitFactors.DEFAULT);
    }

    /** The catalog of the adapter {@code raw}, which answers what the file of answers holds. */
    private static Path installRaw(final Path folder, final Map<String, Object> answers)
            throws IOException {
        final Path file =
                Files.writeString(folder.resolve("raw-answers.json"), Json.write(answers));
        return install(folder, "raw", Raw.class, Raw.ANSWERS + "='" + file + "' ");
    }

    /** Writes the executable {@code <folder>/adapters/<name>/adapter} and returns the catalog. */
    private static Path install(
            final Path folder, final String name, final Class<?> main, final String environment)
            throws IOException {
        final Path catalog = folder.resolve("adapters");
        final Path home = catalog.resolve(name);
        Files.createDirectories(home);
        final Path executable = home.resolve(AdapterDirectory.EXECUTABLE);
        Files.writeString(
                executable,
                "#!/bin/sh\n"
                        + environment
                        + "exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + main.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return catalog;
    }
}
