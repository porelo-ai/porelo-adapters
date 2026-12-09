package org.fuin.porelo.build.github.tracker;

import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;

/**
 * A client whose answers carry the fake board's time in their {@code Date} header, as GitHub's
 * answers carry GitHub's clock: the server under the fake stamps the wall clock, which lags a board
 * whose clock a test moved on. Every other header and the body stay as served.
 */
final class BoardDateHttpClient extends HttpClient {

    private final HttpClient http;

    private final Supplier<java.time.Instant> now;

    /**
     * Wraps a client.
     *
     * @param http The client that sends.
     * @param now The board's time.
     */
    BoardDateHttpClient(final HttpClient http, final Supplier<java.time.Instant> now) {
        this.http = http;
        this.now = now;
    }

    @Override
    public Optional<CookieHandler> cookieHandler() {
        return http.cookieHandler();
    }

    @Override
    public Optional<Duration> connectTimeout() {
        return http.connectTimeout();
    }

    @Override
    public Redirect followRedirects() {
        return http.followRedirects();
    }

    @Override
    public Optional<ProxySelector> proxy() {
        return http.proxy();
    }

    @Override
    public SSLContext sslContext() {
        return http.sslContext();
    }

    @Override
    public SSLParameters sslParameters() {
        return http.sslParameters();
    }

    @Override
    public Optional<Authenticator> authenticator() {
        return http.authenticator();
    }

    @Override
    public Version version() {
        return http.version();
    }

    @Override
    public Optional<Executor> executor() {
        return http.executor();
    }

    @Override
    public <T> HttpResponse<T> send(
            final HttpRequest request, final HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        return dated(http.send(request, handler));
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
            final HttpRequest request, final HttpResponse.BodyHandler<T> handler) {
        return http.sendAsync(request, handler).thenApply(this::dated);
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
            final HttpRequest request,
            final HttpResponse.BodyHandler<T> handler,
            final HttpResponse.PushPromiseHandler<T> push) {
        return http.sendAsync(request, handler, push).thenApply(this::dated);
    }

    @Override
    public void close() {
        http.close();
    }

    private <T> HttpResponse<T> dated(final HttpResponse<T> served) {
        final Map<String, List<String>> headers = new LinkedHashMap<>();
        served.headers()
                .map()
                .forEach(
                        (name, values) -> {
                            if (!"date".equalsIgnoreCase(name)) {
                                headers.put(name, new ArrayList<>(values));
                            }
                        });
        headers.put(
                "date",
                List.of(
                        DateTimeFormatter.RFC_1123_DATE_TIME.format(
                                now.get()
                                        .truncatedTo(ChronoUnit.SECONDS)
                                        .atOffset(ZoneOffset.UTC))));
        final HttpHeaders dated = HttpHeaders.of(headers, (name, value) -> true);
        return new HttpResponse<>() {
            @Override
            public int statusCode() {
                return served.statusCode();
            }

            @Override
            public HttpRequest request() {
                return served.request();
            }

            @Override
            public Optional<HttpResponse<T>> previousResponse() {
                return served.previousResponse();
            }

            @Override
            public HttpHeaders headers() {
                return dated;
            }

            @Override
            public T body() {
                return served.body();
            }

            @Override
            public Optional<SSLSession> sslSession() {
                return served.sslSession();
            }

            @Override
            public URI uri() {
                return served.uri();
            }

            @Override
            public Version version() {
                return served.version();
            }
        };
    }
}
