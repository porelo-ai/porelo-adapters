package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The adapter's side of the issues contract, through a server with a stand-in tracker. */
class IssuesServerTest {

    private static final String API = "https://tracker.example/";

    private static final String TOKEN = "marker";

    private static final String IFACE = IssuesProtocol.INTERFACE;

    @TempDir Path directory;

    @Test
    void aDescribeNamingIssuesAtVersionOneWithReadIsAccepted() {
        assertThatCode(
                        () ->
                                describing(
                                                new AdapterDescription.Service(
                                                        "issues",
                                                        "Issues",
                                                        1,
                                                        List.of("read"),
                                                        List.of("token")))
                                        .checked(List.of(IssuesContract.ISSUES)))
                .doesNotThrowAnyException();
    }

    @Test
    void aDescribeOfAnotherVersionAnUnknownFunctionOrNoReadIsRefusedByName() {
        assertRefused(
                new AdapterDescription.Service(
                        "issues", "Issues", 2, List.of("read"), List.of("token")),
                AdapterRefused.Reason.VERSION_UNKNOWN,
                "describes its issues service as Issues version 2");
        assertRefused(
                new AdapterDescription.Service(
                        "issues", "Issues", 1, List.of("read", "transition"), List.of("token")),
                AdapterRefused.Reason.FUNCTION_UNKNOWN,
                "names the function transition, which the issues contract does not know");
        assertRefused(
                new AdapterDescription.Service(
                        "issues", "Issues", 1, List.of("create", "edit"), List.of("token")),
                AdapterRefused.Reason.LACKS_FUNCTION,
                "lacks the function read, which every issues service serves");
    }

    @Test
    void theRegisteredMethodsAreThePublishedDescriptionsAndEachFunctionsMethodsAreAmongThem()
            throws IOException {
        final Set<String> declared =
                Pattern.compile("(?m)^method (\\w+)\\(")
                        .matcher(IssuesContract.idl())
                        .results()
                        .map(match -> IFACE + "." + match.group(1))
                        .collect(Collectors.toSet());
        assertThat(
                        IssuesContract.ISSUES.functions().stream()
                                .flatMap(function -> function.methods().stream())
                                .map(IssuesContract.ISSUES::method)
                                .collect(Collectors.toSet()))
                .as("every method a function covers is published, and every published one covered")
                .isEqualTo(declared);
        final FakeIssuesReader tracker = new FakeIssuesReader();
        try (VarlinkServer server = registered(tracker, "i.sock")) {
            assertThat(server.methodNames().stream().filter(name -> name.startsWith(IFACE + ".")))
                    .as("registered issues methods match the published description")
                    .containsExactlyInAnyOrderElementsOf(declared);
            Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThat(client.call(IssuesProtocol.ISSUE, lent(Map.of("reference", "T-1"))))
                        .isEqualTo(Map.of("issue", FakeIssuesReader.ISSUE.asMap()));
            }
        }
        assertThat(tracker.called).containsExactly("issue T-1");
    }

    @Test
    void aFunctionTheDescribeLeavesOutIsAnsweredNotSupportedAndTheTrackerIsNeverCalled()
            throws IOException {
        final FakeIssuesReader tracker = new FakeIssuesReader(List.of("read"));
        final Map<String, String> functions = new LinkedHashMap<>();
        functions.put(IssuesProtocol.CREATE, "create");
        functions.put(IssuesProtocol.EDIT, "edit");
        functions.put(IssuesProtocol.COMMENT, "comment");
        functions.put(IssuesProtocol.COMMENTS, "comment");
        functions.put(IssuesProtocol.BOARD, "board");
        functions.put(IssuesProtocol.BOARD_ISSUES, "board");
        functions.put(IssuesProtocol.BOARD_WRITE, "board");
        functions.put(IssuesProtocol.LABELS, "labels");
        functions.put(IssuesProtocol.ADD_LABEL, "labels");
        functions.put(IssuesProtocol.DELETE_LABEL, "label-edit");
        functions.put(IssuesProtocol.UPDATE_LABEL, "label-edit");
        functions.put(IssuesProtocol.ACCOUNT, "account");
        functions.put(IssuesProtocol.SIGN_IN, "sign-in");
        serve(
                tracker,
                client -> {
                    for (final Map.Entry<String, String> function : functions.entrySet()) {
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        function.getKey(),
                                                        everyCall().get(function.getKey())))
                                .as(function.getKey())
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused -> {
                                            assertThat(refused.getErrorName())
                                                    .isEqualTo(IssuesProtocol.NOT_SUPPORTED);
                                            assertThat(refused.getParameters())
                                                    .isEqualTo(
                                                            Map.of(
                                                                    "function",
                                                                    function.getValue()));
                                        });
                    }
                    assertThat(
                                    client.call(
                                            IssuesProtocol.ISSUE,
                                            everyCall().get(IssuesProtocol.ISSUE)))
                            .as("the function it serves is called")
                            .containsKey("issue");
                });
        assertThat(tracker.called).containsExactly("issue T-1");
    }

    @Test
    void eachRefusalCarriesWhatTheContractDeclaresAndNoMore() throws IOException {
        serve(
                new FakeIssuesReader(),
                client -> {
                    assertError(
                            client,
                            IssuesProtocol.EDIT,
                            edit("conflict"),
                            "Conflict",
                            Map.of("version", "v9"));
                    assertError(
                            client,
                            IssuesProtocol.CREATE,
                            create("refused"),
                            "Refused",
                            Map.of("field", "board", "reference", "T-7"));
                    assertError(
                            client,
                            IssuesProtocol.ISSUE,
                            lent(Map.of("reference", "limited")),
                            "RateLimited",
                            Map.of(
                                    "retryAfter",
                                    30L,
                                    "detail",
                                    "You have exceeded a secondary rate limit."));
                    assertError(
                            client,
                            IssuesProtocol.ISSUE,
                            lent(Map.of("reference", "gone")),
                            "NoSuchIssue",
                            Map.of());
                    assertError(
                            client,
                            IssuesProtocol.LABELS,
                            lent(Map.of("scope", "nowhere")),
                            "NoSuchScope",
                            Map.of());
                });
    }

    @Test
    void aReaderServingReviewAndIssuesRefusesAnAccountAsTheIssuesContractNamesIt()
            throws IOException {
        // One class serves both: its account and sign-in refuse as the review contract does.
        final Map<ForgeReviewRefused, String> refusals =
                Map.of(
                        new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_ACCOUNT), "NoAccount",
                        new ForgeReviewRefused(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED),
                                "CredentialRefused",
                        new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_THREAD), "Failed");
        for (final Map.Entry<ForgeReviewRefused, String> refusal : refusals.entrySet()) {
            serve(
                    new FakeIssuesReader() {
                        @Override
                        public ReviewAccount account(final ForgeAccess access) {
                            throw refusal.getKey();
                        }
                    },
                    client ->
                            assertThatThrownBy(
                                            () ->
                                                    client.call(
                                                            IssuesProtocol.ACCOUNT, lent(Map.of())))
                                    .isInstanceOfSatisfying(
                                            VarlinkException.class,
                                            refused ->
                                                    assertThat(refused.getErrorName())
                                                            .isEqualTo(
                                                                    IFACE
                                                                            + "."
                                                                            + refusal.getValue())));
        }
        serve(
                new FakeIssuesReader() {
                    @Override
                    public ReviewAccount account(final ForgeAccess access) {
                        throw ForgeReviewRefused.rateLimited(12);
                    }
                },
                client ->
                        assertError(
                                client,
                                IssuesProtocol.ACCOUNT,
                                lent(Map.of()),
                                "RateLimited",
                                Map.of("retryAfter", 12L)));
    }

    @Test
    void aWriteWhoseOutcomeIsUnknownSaysSoAndAReadSayingItIsTheAdaptersFailure()
            throws IOException {
        serve(
                new FakeIssuesReader(),
                client -> {
                    for (final Map.Entry<String, Map<String, Object>> write :
                            List.of(
                                    Map.entry(IssuesProtocol.CREATE, create("lost")),
                                    Map.entry(IssuesProtocol.EDIT, edit("lost")),
                                    Map.entry(
                                            IssuesProtocol.COMMENT,
                                            lent(Map.of("reference", "lost", "text", "Done."))))) {
                        assertError(
                                client,
                                write.getKey(),
                                write.getValue(),
                                "WriteOutcomeUnknown",
                                Map.of());
                    }
                    for (final Map.Entry<String, Map<String, Object>> read :
                            List.of(
                                    Map.entry(
                                            IssuesProtocol.ISSUE,
                                            lent(Map.of("reference", "lost"))),
                                    Map.entry(IssuesProtocol.LABELS, lent(Map.of("scope", "lost"))),
                                    Map.entry(
                                            IssuesProtocol.COMMENTS,
                                            lent(Map.of("reference", "lost"))))) {
                        assertThatThrownBy(() -> client.call(read.getKey(), read.getValue()))
                                .as(read.getKey())
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused -> {
                                            assertThat(refused.getErrorName())
                                                    .isEqualTo(IFACE + ".Failed");
                                            assertThat(String.valueOf(refused.getParameters()))
                                                    .contains("WriteOutcomeUnknown");
                                        });
                    }
                });
    }

    @Test
    void aTrackerFailingWithTheTokenInItsMessageIsAnsweredFailedWithoutIt() throws IOException {
        serve(
                new FakeIssuesReader(),
                client -> {
                    for (final Map.Entry<String, Map<String, Object>> call :
                            List.of(
                                    Map.entry(
                                            IssuesProtocol.ISSUE,
                                            lent(Map.of("reference", "leak"))),
                                    Map.entry(IssuesProtocol.EDIT, edit("leak")),
                                    Map.entry(IssuesProtocol.CREATE, create("leak")),
                                    Map.entry(
                                            IssuesProtocol.LABELS,
                                            lent(Map.of("scope", "leak"))))) {
                        assertThatThrownBy(() -> client.call(call.getKey(), call.getValue()))
                                .as(call.getKey())
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused -> {
                                            assertThat(refused.getErrorName())
                                                    .isEqualTo(IFACE + ".Failed");
                                            assertThat(String.valueOf(refused.getParameters()))
                                                    .contains("is no good")
                                                    .doesNotContain(TOKEN);
                                        });
                    }
                });
    }

    @Test
    void moreThanAHundredBoardChangesAreRefusedBeforeTheTrackerIsCalled() throws IOException {
        final FakeIssuesReader tracker = new FakeIssuesReader();
        final List<Object> changes =
                java.util.stream.IntStream.range(0, IssuesProtocol.MAX_BOARD_CHANGES + 1)
                        .mapToObj(
                                at ->
                                        (Object)
                                                Map.of(
                                                        "reference",
                                                        "T-" + at,
                                                        "place",
                                                        "keep",
                                                        "fields",
                                                        Map.of()))
                        .toList();
        serve(
                tracker,
                client ->
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        IssuesProtocol.BOARD_WRITE,
                                                        lent(
                                                                Map.of(
                                                                        "scope", "o/r", "changes",
                                                                        changes))))
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused ->
                                                assertThat(refused.getErrorName())
                                                        .isEqualTo(IFACE + ".Failed")));
        assertThat(tracker.called).isEmpty();
    }

    @Test
    void aRefusalHoldingTheLentTokenReachesTheWireWithoutIt() throws IOException {
        serve(
                new FakeIssuesReader(),
                client -> {
                    for (final Map.Entry<String, Map<String, Object>> call :
                            List.of(
                                    Map.entry(IssuesProtocol.CREATE, create("denied")),
                                    Map.entry(IssuesProtocol.EDIT, edit("conflict-leak")),
                                    Map.entry(IssuesProtocol.CREATE, create("refused-leak")))) {
                        assertThatThrownBy(() -> client.call(call.getKey(), call.getValue()))
                                .as("%s %s", call.getKey(), call.getValue())
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused ->
                                                assertThat(String.valueOf(refused.getParameters()))
                                                        .doesNotContain(TOKEN));
                    }
                });
    }

    @Test
    void aReferenceTextOrCursorOutsideTheContractsBoundsIsInvalidBeforeTheTrackerIsCalled()
            throws IOException {
        final FakeIssuesReader tracker = new FakeIssuesReader();
        final String over = "x".repeat(IssuesProtocol.MAX_TEXT_BYTES + 1);
        serve(
                tracker,
                client -> {
                    for (final String reference : List.of("bad ref", "x".repeat(65), "T-1\n")) {
                        assertInvalid(
                                client,
                                IssuesProtocol.ISSUE,
                                lent(Map.of("reference", reference)),
                                "reference");
                    }
                    assertInvalid(
                            client,
                            IssuesProtocol.COMMENT,
                            lent(Map.of("reference", "T-1", "text", over)),
                            "text");
                    assertInvalid(
                            client,
                            IssuesProtocol.CREATE,
                            lent(Map.of("scope", "o/r", "issue", newIssue(over, null))),
                            "issue");
                    assertInvalid(
                            client,
                            IssuesProtocol.CREATE,
                            lent(Map.of("scope", "o/r", "issue", newIssue("", "bad ref"))),
                            "issue");
                    for (final Map<String, Object> changes :
                            List.<Map<String, Object>>of(
                                    Map.of("body", over),
                                    Map.of("children", List.of("bad ref")),
                                    Map.of("blockedBy", List.of("")),
                                    Map.of("parent", "bad ref"))) {
                        assertInvalid(
                                client,
                                IssuesProtocol.EDIT,
                                lent(
                                        Map.of(
                                                "reference",
                                                "T-1",
                                                "version",
                                                "v1",
                                                "changes",
                                                changes)),
                                "changes");
                    }
                    assertInvalid(
                            client,
                            IssuesProtocol.BOARD_WRITE,
                            lent(
                                    Map.of(
                                            "scope",
                                            "o/r",
                                            "changes",
                                            List.of(
                                                    Map.of(
                                                            "reference",
                                                            "bad ref",
                                                            "place",
                                                            "add",
                                                            "fields",
                                                            Map.of())))),
                            "changes");
                    for (final String name : List.of("cursor", "since")) {
                        for (final String cursor : List.of(" ", "c".repeat(257), "a\tb")) {
                            assertInvalid(
                                    client,
                                    IssuesProtocol.BOARD,
                                    lent(Map.of("scope", "o/r", "which", "board", name, cursor)),
                                    name);
                        }
                    }
                    assertInvalid(
                            client,
                            IssuesProtocol.COMMENTS,
                            lent(Map.of("reference", "T-1", "cursor", "c".repeat(257))),
                            "cursor");
                    assertInvalid(
                            client,
                            IssuesProtocol.BOARD,
                            lent(Map.of("scope", "o/r", "which", "unlisted")),
                            "board");
                });
        assertThat(tracker.called).as("no call reached the tracker").isEmpty();
        final FakeIssuesReader unlisted = new FakeIssuesReader();
        serve(
                unlisted,
                client ->
                        client.call(
                                IssuesProtocol.BOARD,
                                lent(
                                        Map.of(
                                                "scope",
                                                "o/r",
                                                "which",
                                                "unlisted",
                                                "board",
                                                "https://tracker.example/orgs/o/projects/1"))));
        assertThat(unlisted.called).hasSize(1);
    }

    @Test
    void anAnswerOutsideTheContractsBoundsIsTheAdaptersFailure() throws IOException {
        serve(
                new FakeIssuesReader(),
                client -> {
                    for (final Map.Entry<String, Map<String, Object>> call :
                            List.of(
                                    Map.entry(
                                            IssuesProtocol.ISSUE,
                                            lent(Map.of("reference", "badref"))),
                                    Map.entry(
                                            IssuesProtocol.BOARD,
                                            lent(Map.of("scope", "long", "which", "board"))),
                                    Map.entry(
                                            IssuesProtocol.COMMENTS,
                                            lent(Map.of("reference", "long"))))) {
                        assertThatThrownBy(() -> client.call(call.getKey(), call.getValue()))
                                .as(call.getKey())
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused ->
                                                assertThat(refused.getErrorName())
                                                        .isEqualTo(IFACE + ".Failed"));
                    }
                });
    }

    private static Map<String, Object> newIssue(final String body, final String parent) {
        final Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("title", "New");
        issue.put("body", body);
        issue.put("labels", List.of());
        issue.put("assignees", List.of());
        issue.put("fields", Map.of());
        issue.put("blockedBy", List.of());
        if (parent != null) {
            issue.put("parent", parent);
        }
        return issue;
    }

    private static void assertInvalid(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> parameters,
            final String parameter) {
        assertThatThrownBy(() -> client.call(method, parameters))
                .as("%s with %s", method, parameters.keySet())
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        refused -> {
                            assertThat(refused.getErrorName()).isEqualTo(Parameters.INVALID);
                            assertThat(refused.getParameters())
                                    .containsEntry("parameter", parameter);
                        });
    }

    /** One call of each method, with every parameter valid. */
    private static Map<String, Map<String, Object>> everyCall() {
        final Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
        calls.put(IssuesProtocol.ISSUE, lent(Map.of("reference", "T-1")));
        calls.put(IssuesProtocol.CREATE, create("o/r"));
        calls.put(IssuesProtocol.EDIT, edit("T-1"));
        calls.put(IssuesProtocol.COMMENT, lent(Map.of("reference", "T-1", "text", "Done.")));
        calls.put(IssuesProtocol.COMMENTS, lent(Map.of("reference", "T-1")));
        calls.put(IssuesProtocol.BOARD, lent(Map.of("scope", "o/r", "which", "board")));
        calls.put(
                IssuesProtocol.BOARD_ISSUES,
                lent(Map.of("scope", "o/r", "references", List.of("T-1"))));
        calls.put(
                IssuesProtocol.BOARD_WRITE,
                lent(
                        Map.of(
                                "scope",
                                "o/r",
                                "changes",
                                List.of(
                                        Map.of(
                                                "reference",
                                                "T-1",
                                                "place",
                                                "add",
                                                "fields",
                                                Map.of())))));
        calls.put(IssuesProtocol.LABELS, lent(Map.of("scope", "o/r")));
        calls.put(
                IssuesProtocol.ADD_LABEL,
                lent(Map.of("scope", "o/r", "label", Map.of("name", "new"))));
        calls.put(IssuesProtocol.DELETE_LABEL, lent(Map.of("scope", "o/r", "name", "bug")));
        calls.put(
                IssuesProtocol.UPDATE_LABEL,
                lent(Map.of("scope", "o/r", "name", "bug", "changes", Map.of("color", "00ff00"))));
        calls.put(IssuesProtocol.ACCOUNT, lent(Map.of()));
        calls.put(IssuesProtocol.SIGN_IN, Map.of("api", API));
        return calls;
    }

    private static Map<String, Object> create(final String scope) {
        return lent(
                Map.of(
                        "scope",
                        scope,
                        "issue",
                        Map.of(
                                "title",
                                "New",
                                "body",
                                "",
                                "labels",
                                List.of(),
                                "assignees",
                                List.of(),
                                "fields",
                                Map.of(),
                                "blockedBy",
                                List.of())));
    }

    private static Map<String, Object> edit(final String reference) {
        return lent(
                Map.of(
                        "reference",
                        reference,
                        "version",
                        "v1",
                        "changes",
                        Map.of("title", "Renamed")));
    }

    private static Map<String, Object> lent(final Map<String, Object> parameters) {
        final Map<String, Object> with = new LinkedHashMap<>(parameters);
        with.put("api", API);
        with.put("token", TOKEN);
        return with;
    }

    private static AdapterDescription describing(final AdapterDescription.Service service) {
        return new AdapterDescription("tracker", List.of(service), List.of());
    }

    private void assertRefused(
            final AdapterDescription.Service service,
            final AdapterRefused.Reason reason,
            final String message) {
        final FakeIssuesReader tracker =
                new FakeIssuesReader() {
                    @Override
                    public AdapterDescription describe() {
                        return describing(service);
                    }
                };
        assertThatThrownBy(() -> tracker.describe().checked(List.of(IssuesContract.ISSUES)))
                .as(message)
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(reason);
                            assertThat(refused.getMessage()).contains("tracker").contains(message);
                        });
    }

    private static void assertError(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> parameters,
            final String error,
            final Map<String, Object> said) {
        assertThatThrownBy(() -> client.call(method, parameters))
                .as("%s answering %s", method, error)
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        refused -> {
                            assertThat(refused.getErrorName()).isEqualTo(IFACE + "." + error);
                            assertThat(said(refused)).isEqualTo(said);
                        });
    }

    /** An error's parameters, each number as a {@link Long}, as the wire reads them back. */
    static Map<String, Object> said(final VarlinkException refused) {
        final Map<String, Object> said = new LinkedHashMap<>();
        refused.getParameters()
                .forEach(
                        (name, value) ->
                                said.put(
                                        name,
                                        value instanceof Number number
                                                ? Long.valueOf(number.longValue())
                                                : value));
        return said;
    }

    /** What a test asks of the served tracker. */
    interface Calls {
        void with(VarlinkClient client) throws IOException;
    }

    /**
     * Returns a server with the tracker's issues methods registered, not yet serving.
     *
     * @param tracker The tracker.
     * @param socket The socket's name in the test's directory.
     * @return The server.
     */
    private VarlinkServer registered(final FakeIssuesReader tracker, final String socket) {
        final VarlinkServer server =
                new VarlinkServer(directory.resolve(socket), AdapterProtocol.INTERFACE);
        IssuesMethods.register(
                server, tracker, tracker.describe().checked(List.of(IssuesContract.ISSUES)));
        return server;
    }

    private void serve(final FakeIssuesReader tracker, final Calls calls) throws IOException {
        try (VarlinkServer server = registered(tracker, "c.sock")) {
            Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }
}
