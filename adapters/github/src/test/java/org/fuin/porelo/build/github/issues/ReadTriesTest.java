package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.forge.github.model.IssuesCreateRequest;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** How often a request of the issues service arrives at a GitHub over HTTP that fails. */
@Timeout(60)
class ReadTriesTest {

    private static final String TOKEN = "planted-token-0123456789";

    /** Closes the connection without an answer. */
    private static final int LOST = 0;

    private static final LimitFactors QUICK = LimitFactors.parse("retries=0.1");

    private final AtomicInteger arrived = new AtomicInteger();

    /** The statuses of the next answers; the last one stays. */
    private final Deque<Integer> answers = new ArrayDeque<>();

    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service(
                    "test", "1", Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8));

    private final Pace pace = new Pace(Clock.systemUTC(), QUICK, Thread::sleep, telemetry);

    private HttpServer github;

    @BeforeEach
    void serve() throws IOException {
        github = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        github.createContext("/", this::answer);
        github.start();
    }

    @AfterEach
    void stop() {
        github.stop(0);
    }

    @Test
    void aReadAnsweredWithAServerErrorArrivesAsOftenAsTheClientsBoundSays() {
        // Harm: two loops multiply their tries, a load on GitHub and minutes of waiting.
        answers.add(502);
        final IssueCall call = call(Duration.ofMinutes(1));

        assertThatThrownBy(() -> read(call)).isInstanceOf(GitHubException.class);

        assertThat(arrived).as("the tries of one read").hasValue(4);
        assertThat(call.meter().requests()).as("the requests of the call").isEqualTo(4);
        assertThat(call.meter().statuses()).isEqualTo(Map.of(502, 4));
    }

    @Test
    void aReadAnsweredAtTheSecondTryGivesItsAnswerAndItsFailedTryIsOneLine() {
        // Harm: one dropped answer among hundreds of reads throws a whole project away.
        answers.add(502);
        answers.add(200);
        final IssueCall call = call(Duration.ofMinutes(1));

        assertThat(read(call)).isNotNull();

        assertThat(call.meter().requests()).as("the requests of the call").isEqualTo(2);
        assertThat(printed.toString(StandardCharsets.UTF_8).lines())
                .as("the line for this machine")
                .singleElement()
                .asString()
                .contains("status 502", "planted words");
        assertThat(telemetry.lines())
                .as("the line that may leave it")
                .singleElement()
                .extracting(TelemetryInMemory.ExportedLine::text)
                .asString()
                .contains("status 502")
                .doesNotContain("planted");
    }

    @Test
    void eachTryWithoutAnAnswerIsCountedOnceTheLastIncluded() {
        // Harm: a call's line says GitHub answered where it never did.
        answers.add(502);
        answers.add(LOST);
        final IssueCall call = call(Duration.ofMinutes(1));

        assertThatThrownBy(() -> read(call)).isInstanceOf(GitHubException.class);

        // Not the arrivals: the JDK's own client sends a GET again on a connection closed
        // unanswered.
        assertThat(call.meter().requests()).isEqualTo(4);
        assertThat(call.meter().statuses()).isEqualTo(Map.of(CallMeter.NO_ANSWER, 3, 502, 1));
    }

    @Test
    void aReadRefusedForItsRateArrivesOnceAndHoldsTheNextUnsent() {
        // Harm: requests sent into a spent limit, which GitHub counts against the token.
        answers.add(429);
        final IssueCall call = call(Duration.ofMinutes(1));

        assertThatThrownBy(() -> read(call)).isInstanceOf(ForgeIssuesRefused.class);
        assertThatThrownBy(() -> read(call)).isInstanceOf(ForgeIssuesRefused.class);

        assertThat(arrived).as("the one that found the limit").hasValue(1);
    }

    @Test
    void aWriteAnsweredWithAServerErrorArrivesOnce() {
        // Harm: a second issue.
        answers.add(502);
        final IssueCall call = call(Duration.ofMinutes(1));

        assertThatThrownBy(
                        () ->
                                pace.write(
                                        call,
                                        () ->
                                                call.rest()
                                                        .createIssue(
                                                                TOKEN,
                                                                "acme",
                                                                "app",
                                                                new IssuesCreateRequest(
                                                                        "title", "", null, null,
                                                                        null, null, null, null)),
                                        1))
                .isInstanceOf(GitHubException.class);

        assertThat(arrived).hasValue(1);
    }

    @Test
    void aTryThatDoesNotFitBeforeTheCallsDeadlineIsNotMade() {
        // Harm: a call that answers after its caller gave up.
        answers.add(502);
        final IssueCall call = call(Duration.ofSeconds(5));
        final IssueCall slow =
                new IssueCall(
                        call.web(),
                        call.token(),
                        client(LimitFactors.parse("retries=100")).within(call.deadline()),
                        call.projects(),
                        call.deadline(),
                        call.meter());

        assertThatThrownBy(() -> read(slow)).isInstanceOf(GitHubException.class);

        assertThat(arrived).hasValue(1);
    }

    @Test
    void aFailureThatComesByTwiceIsOneRequest() {
        // Harm: a stopped call, or a read inside another, tells more requests than were sent.
        answers.add(LOST);
        final IssueCall stopped = call(Duration.ofMinutes(1));
        final Retry interrupting =
                ReadTries.of(QUICK, telemetry)
                        .pausing(
                                wait -> {
                                    throw new InterruptedException();
                                });

        assertThatThrownBy(
                        () ->
                                pace.read(
                                        stopped,
                                        () ->
                                                client(QUICK)
                                                        .withRetry(interrupting)
                                                        .issueFields(TOKEN, "acme")))
                .isInstanceOf(GitHubException.class);
        assertThat(Thread.interrupted()).as("the stop is kept for the caller").isTrue();
        assertThat(stopped.meter().requests()).as("one try, its wait cut short").isEqualTo(1);
        assertThat(stopped.meter().statuses()).isEqualTo(Map.of(CallMeter.NO_ANSWER, 1));

        final IssueCall nested = call(Duration.ofMinutes(1));
        assertThatThrownBy(() -> pace.read(nested, () -> read(nested)))
                .isInstanceOf(GitHubException.class);
        assertThat(nested.meter().requests()).as("four tries inside another read").isEqualTo(4);
        assertThat(nested.meter().statuses()).isEqualTo(Map.of(CallMeter.NO_ANSWER, 4));
    }

    private Object read(final IssueCall call) {
        return pace.read(call, () -> call.rest().issueFields(call.token(), "acme"));
    }

    private IssueCall call(final Duration time) {
        final Instant deadline = Instant.now().plus(time);
        return new IssueCall(
                "https://github.com/",
                TOKEN,
                client(QUICK).within(deadline),
                new GitHubGraphQl(base(), http(), Strictness.LENIENT)
                        .withRetry(Retry.NONE)
                        .within(deadline),
                deadline,
                new CallMeter());
    }

    private GitHubClient client(final LimitFactors limits) {
        return new GitHubClient(
                        base(), URI.create("https://github.com/"), http(), Strictness.LENIENT)
                .withListener(CallMeter::heard)
                .withRetry(ReadTries.of(limits, telemetry));
    }

    private static Http http() {
        return new Http(
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                HttpObserver.NONE);
    }

    private URI base() {
        return URI.create("http://127.0.0.1:" + github.getAddress().getPort() + "/");
    }

    private void answer(final HttpExchange exchange) throws IOException {
        arrived.incrementAndGet();
        exchange.getRequestBody().readAllBytes();
        final int status = answers.size() > 1 ? answers.remove() : answers.element();
        if (status == LOST) {
            exchange.close();
            return;
        }
        final byte[] body =
                (status == 200 ? "[]" : "{\"message\":\"planted words\"}")
                        .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        if (status == 429) {
            exchange.getResponseHeaders().add("Retry-After", "30");
        }
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
