package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * How long writes wait at a GitHub that refuses them for its secondary limit, names no wait and
 * goes on answering reads, with the real clients over HTTP.
 */
@Timeout(60)
class WritesRefusedTest {

    private static final String TOKEN = "planted-token-0123456789";

    private static final Instant START = Instant.parse("2026-11-20T12:00:00Z");

    /** What GitHub does with a write. */
    private enum Writes {
        TAKEN,
        LIMITED,
        LIMITED_FOR_HALF_A_MINUTE,
        INVALID
    }

    /** A clock a test moves; the server's thread reads it too. */
    private static final class MovingClock extends Clock {

        private volatile Instant now = START;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void pass(final Duration wait) {
            now = now.plus(wait);
        }
    }

    private final MovingClock clock = new MovingClock();

    private final Pace pace = new Pace(clock, LimitFactors.DEFAULT, clock::pass);

    /** When each write reached GitHub. */
    private final List<Instant> arrived = new CopyOnWriteArrayList<>();

    private volatile Writes writes = Writes.LIMITED;

    private HttpServer github;

    private IssueCall call;

    @BeforeEach
    void serve() throws IOException {
        github = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        github.createContext("/", this::answer);
        github.start();
        final URI base = URI.create("http://127.0.0.1:" + github.getAddress().getPort() + "/");
        final Http http =
                new Http(
                        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                        HttpObserver.NONE);
        call =
                new IssueCall(
                        "https://github.com/",
                        TOKEN,
                        new GitHubClient(
                                        base,
                                        URI.create("https://github.com/"),
                                        http,
                                        Strictness.LENIENT)
                                .withRetry(Retry.NONE),
                        new GitHubGraphQl(base, http, Strictness.LENIENT).withRetry(Retry.NONE),
                        START.plus(Duration.ofDays(1)),
                        new CallMeter());
    }

    @AfterEach
    void stop() {
        github.stop(0);
    }

    @Test
    void theWaitDoublesUpToAnHourWhileReadsAreAnswered() {
        // Harm: writes sent every minute into a limit they renew, or reads stopped for an hour.
        final List<Integer> minutes = List.of(1, 2, 4, 8, 16, 32, 60, 60);
        for (final int wait : minutes) {
            assertThat(refusedFor()).as("the wait told").isEqualTo(wait * 60L);
            clock.pass(Duration.ofSeconds(59));
            assertThatThrownBy(this::read)
                    .as("a read within the first minute")
                    .isInstanceOf(ForgeIssuesRefused.class);
            clock.pass(Duration.ofSeconds(1));
            assertThat(read()).as("a read after the first minute").isNotNull();
            if (wait > 1) {
                clock.pass(Duration.ofMinutes(wait - 1).minusSeconds(1));
                assertThat(refusedFor()).as("a write a second too early").isEqualTo(1);
                assertThat(read()).as("a read while writes are held").isNotNull();
                clock.pass(Duration.ofSeconds(1));
            }
        }

        assertThat(arrived)
                .as("the writes that reached GitHub, one at the end of each wait")
                .containsExactly(at(0), at(1), at(3), at(7), at(15), at(31), at(63), at(123));
    }

    private static Instant at(final int minute) {
        return START.plus(Duration.ofMinutes(minute));
    }

    @Test
    void onlyAWriteGitHubTookStartsTheWaitAnew() {
        // Harm: a write refused for another reason ends the doubling, or none ever does.
        assertThat(refusedFor()).as("the first refusal").isEqualTo(60);
        clock.pass(Duration.ofMinutes(1));
        writes = Writes.INVALID;
        assertThatThrownBy(this::write)
                .as("a write refused for another reason")
                .isInstanceOf(GitHubException.class);
        writes = Writes.LIMITED;
        assertThat(refusedFor()).as("the refusal after it").isEqualTo(120);
        clock.pass(Duration.ofMinutes(2));

        writes = Writes.TAKEN;
        write();
        writes = Writes.LIMITED;

        assertThat(refusedFor()).as("the refusal after a write taken").isEqualTo(60);
    }

    @Test
    void aWaitGitHubNamedIsTakenAsItIs() {
        // Harm: a wait GitHub named doubled, or the doubling lost by one that came between.
        assertThat(refusedFor()).as("without a wait").isEqualTo(60);
        clock.pass(Duration.ofMinutes(1));
        writes = Writes.LIMITED_FOR_HALF_A_MINUTE;
        assertThat(refusedFor()).as("with a wait").isEqualTo(30);
        clock.pass(Duration.ofSeconds(30));
        writes = Writes.LIMITED;
        assertThat(refusedFor()).as("without a wait again").isEqualTo(120);
    }

    @Test
    void aGraphQlMutationRefusedForTheRateDoublesTheWaitToo() {
        // Harm: the writes of a board, which go by GraphQL, sent every minute.
        for (final long wait : List.of(60L, 120L, 240L)) {
            assertThat(
                            refusedFor(
                                    () ->
                                            pace.write(
                                                    call,
                                                    () ->
                                                            call.projects()
                                                                    .deleteProjectItems(
                                                                            TOKEN,
                                                                            "PVT_1",
                                                                            List.of("I")),
                                                    0)))
                    .as("the wait of the mutation")
                    .isEqualTo(wait);
            clock.pass(Duration.ofSeconds(wait));
            read();
        }
        assertThat(arrived).as("only the mutations reached GitHub").hasSize(3);
    }

    private Object read() {
        return pace.read(call, () -> call.rest().issueFields(TOKEN, "acme"));
    }

    private void write() {
        pace.write(
                call,
                () -> {
                    call.rest().deleteLabel(TOKEN, "acme", "app", "bug");
                    return "deleted";
                },
                0);
    }

    private long refusedFor() {
        return refusedFor(this::write);
    }

    private static long refusedFor(final ThrowingCallable write) {
        final ForgeIssuesRefused refused = catchThrowableOfType(ForgeIssuesRefused.class, write);
        assertThat(refused).as("the write refused for the rate").isNotNull();
        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
        return refused.retryAfterSeconds();
    }

    private void answer(final HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("x-ratelimit-limit", "5000");
            exchange.getResponseHeaders().add("x-ratelimit-remaining", "4321");
            if (exchange.getRequestMethod().equals("GET")) {
                send(exchange, 200, "[]");
                return;
            }
            arrived.add(clock.instant());
            switch (writes) {
                case TAKEN -> exchange.sendResponseHeaders(204, -1);
                case INVALID -> send(exchange, 422, "{\"message\":\"Validation Failed\"}");
                case LIMITED_FOR_HALF_A_MINUTE -> {
                    exchange.getResponseHeaders().add("Retry-After", "30");
                    limited(exchange);
                }
                case LIMITED -> limited(exchange);
            }
        }
    }

    private static void limited(final HttpExchange exchange) throws IOException {
        if (exchange.getRequestURI().getPath().endsWith("graphql")) {
            send(
                    exchange,
                    200,
                    "{\"data\":null,\"errors\":[{\"type\":\"RATE_LIMITED\","
                            + "\"message\":\"API rate limit exceeded\"}]}");
        } else {
            send(
                    exchange,
                    403,
                    "{\"message\":\"You have exceeded a secondary rate limit. Please wait a few"
                            + " minutes before you try again.\"}");
        }
    }

    private static void send(final HttpExchange exchange, final int status, final String body)
            throws IOException {
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
