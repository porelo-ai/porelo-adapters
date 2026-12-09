package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A read of board issues by their references, through a server with a stand-in tracker. */
class BoardIssuesTest {

    private static final String API = "https://tracker.example/";

    private static final String TOKEN = "marker";

    private static final String IFACE = IssuesProtocol.INTERFACE;

    @TempDir Path directory;

    @Test
    void theDescriptionDeclaresBoardIssuesUnderTheFunctionBoard() {
        final String idl = IssuesContract.idl();
        assertThat(idl)
                .contains(
                        "\nmethod BoardIssues(api: string, token: string, scope: string,"
                                + " references: []string) -> (issues: []?TrackerIssue)\n")
                .contains("board (Board, Unlisted, BoardIssues, BoardWrite)");
        assertThat(
                        IssuesContract.ISSUES.functions().stream()
                                .filter(function -> function.name().equals("board"))
                                .map(ServiceContract.Function::methods)
                                .toList())
                .containsExactly(List.of("Board", "Unlisted", "BoardIssues", "BoardWrite"));
        assertThat(IssuesProtocol.BOARD_ISSUES).isEqualTo(IFACE + ".BoardIssues");
    }

    @Test
    void aReaderThatDoesNotOverrideItAnswersNotSupportedForBoard() {
        final IssuesReader readOnly = (access, reference) -> FakeIssuesReader.ISSUE;
        assertThatThrownBy(
                        () ->
                                readOnly.boardIssues(
                                        new ForgeAccess(API, TOKEN), "o/r", List.of("T-1")))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        refused -> assertThat(refused.function()).isEqualTo("board"));
    }

    @Test
    void noMoreThanAHundredOrARepeatedReferenceIsRefusedBeforeTheReaderIsAsked()
            throws IOException {
        final List<String> tooMany =
                IntStream.rangeClosed(1, IssuesProtocol.MAX_BOARD_ISSUES + 1)
                        .mapToObj(at -> "T-" + at)
                        .toList();
        final FakeIssuesReader tracker = new FakeIssuesReader();
        serve(
                tracker,
                client -> {
                    for (final List<String> references :
                            List.of(tooMany, List.of("T-1", "T-2", "T-1"), List.<String>of())) {
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        IssuesProtocol.BOARD_ISSUES,
                                                        asked(references)))
                                .as("%d references", references.size())
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused -> {
                                            assertThat(refused.getErrorName())
                                                    .isEqualTo(IFACE + ".Refused");
                                            assertThat(refused.getParameters())
                                                    .isEqualTo(Map.of("field", "references"));
                                        });
                    }
                    assertThatThrownBy(
                                    () ->
                                            client.call(
                                                    IssuesProtocol.BOARD_ISSUES,
                                                    asked(List.of("T-1", "bad ref"))))
                            .isInstanceOfSatisfying(
                                    VarlinkException.class,
                                    refused -> {
                                        assertThat(refused.getErrorName())
                                                .isEqualTo(Parameters.INVALID);
                                        assertThat(refused.getParameters())
                                                .containsEntry("parameter", "references");
                                    });
                });
        assertThat(tracker.called).as("no call reached the tracker").isEmpty();
    }

    @Test
    void aHundredDistinctReferencesReachTheReader() throws IOException {
        final List<String> hundred =
                IntStream.rangeClosed(1, IssuesProtocol.MAX_BOARD_ISSUES)
                        .mapToObj(at -> "T-" + (at + 100))
                        .toList();
        final FakeIssuesReader tracker = new FakeIssuesReader();
        serve(
                tracker,
                client ->
                        assertThat(
                                        IssuesWire.boardIssues(
                                                client.call(
                                                        IssuesProtocol.BOARD_ISSUES,
                                                        asked(hundred))))
                                .hasSize(IssuesProtocol.MAX_BOARD_ISSUES));
        assertThat(tracker.called).containsExactly("boardIssues o/r " + hundred);
    }

    @Test
    void aRoundTripKeepsTheOrderAskedAndANullForAnIssueTheTrackerLacks() throws IOException {
        final FakeIssuesReader tracker = new FakeIssuesReader();
        final List<String> references = List.of("PROJ-12", "gone", "T-1");
        serve(
                tracker,
                client -> {
                    final Map<String, Object> answer =
                            client.call(IssuesProtocol.BOARD_ISSUES, asked(references));
                    final List<@Nullable TrackerIssue> issues = IssuesWire.boardIssues(answer);
                    assertThat(issues)
                            .containsExactly(FakeIssuesReader.BARE, null, FakeIssuesReader.ISSUE);
                    final List<@Nullable TrackerIssue> expected = new ArrayList<>();
                    expected.addAll(Arrays.asList(FakeIssuesReader.BARE, null));
                    expected.add(FakeIssuesReader.ISSUE);
                    final Map<String, Object> encoded = new LinkedHashMap<>();
                    encoded.put("issues", IssuesWire.boardIssues(expected));
                    assertThat(IssuesWire.boardIssues(encoded))
                            .as("encoded and read back without a socket")
                            .isEqualTo(expected);
                });
        assertThat(tracker.called).containsExactly("boardIssues o/r " + references);
    }

    @Test
    void aShorterAnswerIsPassedOnAndOneLongerThanAskedOrPastOneMibIsTheAdaptersFailure()
            throws IOException {
        serve(
                new FakeIssuesReader(),
                client -> {
                    assertThat(
                                    IssuesWire.boardIssues(
                                            client.call(
                                                    IssuesProtocol.BOARD_ISSUES,
                                                    asked("paged", List.of("T-1", "PROJ-12")))))
                            .containsExactly(FakeIssuesReader.ISSUE);
                    for (final String scope : List.of("over", "huge")) {
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        IssuesProtocol.BOARD_ISSUES,
                                                        asked(scope, List.of("T-1", "T-2"))))
                                .as(scope)
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused ->
                                                assertThat(refused.getErrorName())
                                                        .isEqualTo(IFACE + ".Failed"));
                    }
                });
    }

    @Test
    void aRefusalOfTheTrackerTravelsAsTheContractsError() throws IOException {
        serve(
                new FakeIssuesReader(),
                client ->
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        IssuesProtocol.BOARD_ISSUES,
                                                        asked("nowhere", List.of("T-1"))))
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused ->
                                                assertThat(refused.getErrorName())
                                                        .isEqualTo(IFACE + ".NoSuchScope")));
    }

    private static Map<String, Object> asked(final List<String> references) {
        return asked("o/r", references);
    }

    private static Map<String, Object> asked(final String scope, final List<String> references) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("api", API);
        parameters.put("token", TOKEN);
        parameters.put("scope", scope);
        parameters.put("references", references);
        return parameters;
    }

    private void serve(final FakeIssuesReader tracker, final IssuesServerTest.Calls calls)
            throws IOException {
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("b.sock"), AdapterProtocol.INTERFACE)) {
            IssuesMethods.register(
                    server, tracker, tracker.describe().checked(List.of(IssuesContract.ISSUES)));
            Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }
}
