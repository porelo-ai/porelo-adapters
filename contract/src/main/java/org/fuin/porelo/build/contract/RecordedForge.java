package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.JsonException;
import org.jspecify.annotations.Nullable;

final class RecordedForge implements AutoCloseable {

    record Exchange(
            String file,
            String method,
            String path,
            String host,
            @Nullable Object requestBody,
            int status,
            Map<String, String> headers,
            byte[] body) {}

    private final HttpServer server;
    private final @Nullable HttpsServer redirectSink;
    private final String token;
    private final String scheme;
    private final boolean strict;
    private final String apiPath;
    private final List<Exchange> exchanges;
    private final List<String> failures = new CopyOnWriteArrayList<>();
    private int next;

    RecordedForge(final Path directory, final String token, final String scheme)
            throws IOException {
        this(directory, token, scheme, null);
    }

    RecordedForge(
            final Path directory,
            final String token,
            final String scheme,
            final @Nullable SSLContext tls)
            throws IOException {
        this(directory, token, scheme, tls, "/api/v3");
    }

    /**
     * A forge whose exchanges are served over TLS when {@code tls} is given, its API at {@code
     * apiPath} on its origin.
     */
    RecordedForge(
            final Path directory,
            final String token,
            final String scheme,
            final @Nullable SSLContext tls,
            final String apiPath)
            throws IOException {
        if (!apiPath.isEmpty() && !apiPath.matches("(/[a-z0-9]+)+")) {
            throw new IllegalArgumentException("Invalid API path");
        }
        this.apiPath = apiPath;
        if (!scheme.matches("[A-Za-z][A-Za-z0-9+.-]*")) {
            throw new IllegalArgumentException("Invalid authorization scheme");
        }
        this.token = token;
        this.scheme = scheme;
        strict = tls != null;
        exchanges = read(directory);
        if (!strict && exchanges.isEmpty()) {
            throw new IOException("No exchanges in " + directory);
        }
        if (tls == null) {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            redirectSink = null;
        } else {
            for (final Exchange exchange : exchanges) {
                if (!exchange.method().equals("GET") && exchange.requestBody() == null) {
                    throw new IOException("A review write needs requestBody: " + exchange.file());
                }
            }
            final HttpsServer secure = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            secure.setHttpsConfigurator(new HttpsConfigurator(tls));
            server = secure;
            try {
                redirectSink = HttpsServer.create(new InetSocketAddress("127.0.0.2", 0), 0);
                redirectSink.setHttpsConfigurator(new HttpsConfigurator(tls));
                redirectSink.createContext("/", this::redirected);
                redirectSink.start();
            } catch (IOException | RuntimeException ex) {
                secure.stop(0);
                throw ex;
            }
        }
        server.createContext("/", this::serve);
        server.start();
    }

    List<Exchange> exchanges() {
        return exchanges;
    }

    String token() {
        return token;
    }

    String api() {
        return origin() + (strict ? apiPath : "");
    }

    String origin() {
        return (strict ? "https" : "http") + "://127.0.0.1:" + server.getAddress().getPort();
    }

    String substitute(final String text) {
        final HttpsServer sink = redirectSink;
        return text.replace("{{api}}", api())
                .replace("{{web}}", origin())
                .replace("{{blob}}", origin().replace("127.0.0.1", "localhost"))
                .replace(
                        "{{other}}",
                        sink == null ? "" : "https://127.0.0.2:" + sink.getAddress().getPort())
                .replace("{{token}}", token);
    }

    synchronized void verify() {
        assertThat(failures).as("recorded requests and token boundaries").isEmpty();
        assertThat(next).as("all recorded exchanges were requested").isEqualTo(exchanges.size());
    }

    /** Stops the loopback forge after its exchanges have been checked. */
    @Override
    public void close() {
        server.stop(0);
        if (redirectSink != null) {
            redirectSink.stop(0);
        }
    }

    private void redirected(final HttpExchange request) throws IOException {
        try (request) {
            failures.add("A redirect to another host was followed");
            if (!request.getRequestHeaders().getOrDefault("Authorization", List.of()).isEmpty()) {
                failures.add("Authorization left API origin");
            }
            request.sendResponseHeaders(404, -1);
        }
    }

    private synchronized void serve(final HttpExchange request) throws IOException {
        try (request) {
            final String asked =
                    (request.getRequestMethod() + " " + request.getRequestURI())
                            .replace(token, "[redacted]");
            final boolean blob =
                    !("127.0.0.1:" + server.getAddress().getPort())
                            .equalsIgnoreCase(request.getRequestHeaders().getFirst("Host"));
            final List<String> authorization =
                    request.getRequestHeaders().getOrDefault("Authorization", List.of());
            if (blob
                    ? !authorization.isEmpty()
                    : !authorization.equals(List.of(scheme + " " + token))) {
                failures.add(
                        blob
                                ? "Authorization left API origin: " + asked
                                : "API token missing or wrong: " + asked);
            }
            final int index =
                    !strict
                                    && !exchanges.isEmpty()
                                    && next == exchanges.size()
                                    && exchanges.getLast().status() == 0
                                    && exchanges.getLast().method().equals("GET")
                            ? next - 1
                            : next;
            if (index >= exchanges.size() || !matches(exchanges.get(index), request, blob)) {
                failures.add("Unrecorded request: " + asked);
                request.sendResponseHeaders(404, -1);
                return;
            }
            final Exchange exchange = exchanges.get(index);
            final String received =
                    new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!bodyMatches(exchange, received)) {
                failures.add("Request body differs from " + exchange.file() + ": " + asked);
                request.sendResponseHeaders(400, -1);
                return;
            }
            // A closed GET may be retried before HttpClient reports the transport failure.
            next = index + 1;
            if (exchange.status() == 0) {
                return;
            }
            exchange.headers()
                    .forEach(
                            (name, value) ->
                                    request.getResponseHeaders().set(name, substitute(value)));
            final byte[] response =
                    strict
                            ? substitute(new String(exchange.body(), StandardCharsets.UTF_8))
                                    .getBytes(StandardCharsets.UTF_8)
                            : exchange.body();
            request.sendResponseHeaders(
                    exchange.status(), response.length == 0 ? -1 : response.length);
            request.getResponseBody().write(response);
        } catch (IOException ex) {
            failures.add("Recording response failed: " + ex.getClass().getSimpleName());
            throw ex;
        }
    }

    private boolean bodyMatches(final Exchange exchange, final String received) {
        final Object expected = exchange.requestBody();
        if (expected == null) {
            return !strict || received.isEmpty();
        }
        try {
            return java.util.Objects.equals(
                    Json.parseNumberTypes(substitute(Json.write(expected))),
                    Json.parseNumberTypes(received));
        } catch (JsonException ex) {
            return false;
        }
    }

    private static boolean matches(
            final Exchange exchange, final HttpExchange request, final boolean blob) {
        return exchange.method().equals(request.getRequestMethod())
                && exchange.path().equals(request.getRequestURI().toString())
                && exchange.host().equals(blob ? "blob" : "api");
    }

    static List<Exchange> read(final Path directory) throws IOException {
        try (Stream<Path> paths = Files.list(directory)) {
            final List<Path> files =
                    paths.filter(path -> path.getFileName().toString().matches("[0-9]+\\.json"))
                            .sorted()
                            .toList();
            final List<Exchange> result = new ArrayList<>();
            for (final Path path : files) {
                // Whole numbers stay whole, so a write sending 12.0 for 12 is not the recorded one.
                final Object parsed = Json.parseExact(Files.readString(path));
                if (!(parsed instanceof Map<?, ?> map)) {
                    throw new IOException("Expected an exchange object: " + path);
                }
                final List<Map<?, ?>> expanded = expand(map);
                for (int index = 0; index < expanded.size(); index++) {
                    final String reference =
                            path.getFileName() + (map.containsKey("repeat") ? "#" + index : "");
                    result.add(readExchange(expanded.get(index), directory, path, reference));
                }
            }
            return List.copyOf(result);
        }
    }

    private static List<Map<?, ?>> expand(final Map<?, ?> map) throws IOException {
        if (!map.containsKey("repeat")) {
            return List.of(map);
        }
        final int count = count(map, "repeat");
        if (!(map.get("exchanges") instanceof List<?> templates) || templates.isEmpty()) {
            throw new IOException("A repeat needs a nonempty exchanges array");
        }
        final List<Map<?, ?>> result = new ArrayList<>();
        for (int id = 1; id <= count; id++) {
            for (final Object template : templates) {
                if (!(template instanceof Map<?, ?> exchange) || exchange.containsKey("repeat")) {
                    throw new IOException(
                            "A repeat contains only exchange objects, without nested repeats");
                }
                result.add(
                        (Map<?, ?>)
                                Json.parseExact(
                                        Json.write(exchange)
                                                .replace("{{id}}", Integer.toString(id))));
            }
        }
        return result;
    }

    private static Exchange readExchange(
            final Map<?, ?> map, final Path directory, final Path path, final String reference)
            throws IOException {
        final String method = text(map, "method");
        final String requestPath = text(map, "path");
        final String host = map.containsKey("host") ? text(map, "host") : "api";
        final int status = integer(map, "status");
        if (!method.matches("[A-Z]+")
                || !requestPath.startsWith("/")
                || !List.of("api", "blob").contains(host)
                || status != 0 && (status < 100 || status > 599)) {
            throw new IOException("Invalid method, path, host, or status: " + path);
        }
        final Map<String, String> headers = new LinkedHashMap<>();
        if (!(map.get("headers") instanceof Map<?, ?> supplied)) {
            throw new IOException("Expected headers object: " + path);
        }
        for (final Map.Entry<?, ?> header : supplied.entrySet()) {
            if (!(header.getKey() instanceof String name)
                    || !(header.getValue() instanceof String value)
                    || !name.matches("[A-Za-z0-9-]+")
                    || value.contains("\r")
                    || value.contains("\n")) {
                throw new IOException("Invalid response header: " + path);
            }
            headers.put(name, value);
        }
        return new Exchange(
                reference,
                method,
                requestPath,
                host,
                map.get("requestBody"),
                status,
                Map.copyOf(headers),
                body(map, directory));
    }

    private static byte[] body(final Map<?, ?> map, final Path directory) throws IOException {
        final long forms =
                Stream.of("body", "bodyFile", "bodyBytes", "bodyGenerated")
                        .filter(map::containsKey)
                        .count();
        if (forms != 1) {
            throw new IOException(
                    "An exchange needs exactly one of body, bodyFile, bodyBytes, bodyGenerated");
        }
        if (map.containsKey("body")) {
            return text(map, "body").getBytes(StandardCharsets.UTF_8);
        }
        if (map.containsKey("bodyBytes")) {
            final int bytes = integer(map, "bodyBytes");
            if (bytes < 4 || bytes > 16 * 1024 * 1024) {
                throw new IOException("bodyBytes must be between 4 and 16777216");
            }
            return ContractCase.generatedTail(bytes);
        }
        if (map.containsKey("bodyGenerated")) {
            return generatedBody(map.get("bodyGenerated"));
        }
        final Path root = directory.toRealPath();
        final Path file = root.resolve(text(map, "bodyFile")).toRealPath();
        if (!file.startsWith(root)) {
            throw new IOException("bodyFile leaves its case directory");
        }
        return Files.readAllBytes(file);
    }

    /** What each kind of generated body lists its entries under. */
    private static final Map<String, String> GENERATED_LISTS =
            Map.of("github-jobs", "jobs", "workflow-runs", "workflow_runs");

    private static byte[] generatedBody(final Object value) throws IOException {
        if (!(value instanceof Map<?, ?> generated)
                || !(generated.get("kind") instanceof String kind)
                || !GENERATED_LISTS.containsKey(kind)
                || !(generated.get("template") instanceof Map<?, ?> template)) {
            throw new IOException(
                    "bodyGenerated needs a kind of "
                            + GENERATED_LISTS.keySet()
                            + " and a template object");
        }
        final int count = count(generated, "count");
        // A page of a longer list: the whole list's length, as the forge reports it on every page.
        final int total =
                generated.containsKey("totalCount") ? integer(generated, "totalCount") : count;
        if (total < count) {
            throw new IOException("totalCount " + total + " must be at least count " + count);
        }
        final int first = integer(template, "id");
        if (first < 1 || first > Integer.MAX_VALUE - count) {
            throw new IOException("Generated IDs must be positive and fit an integer");
        }
        final List<Map<String, @Nullable Object>> entries = new ArrayList<>();
        for (int offset = 0; offset < count; offset++) {
            final String id = Integer.toString(first + offset);
            final Map<String, @Nullable Object> entry = new LinkedHashMap<>();
            for (final Map.Entry<?, ?> field : template.entrySet()) {
                if (!(field.getKey() instanceof String key)) {
                    throw new IOException("Generated field names must be strings");
                }
                entry.put(
                        key,
                        field.getValue() instanceof String text
                                ? text.replace("{{id}}", id)
                                : field.getValue());
            }
            entry.put("id", first + offset);
            if (offset == count - 1 && generated.containsKey("lastConclusion")) {
                entry.put("conclusion", text(generated, "lastConclusion"));
            }
            entries.add(entry);
        }
        return Json.write(Map.of("total_count", total, GENERATED_LISTS.get(kind), entries))
                .getBytes(StandardCharsets.UTF_8);
    }

    private static int count(final Map<?, ?> map, final String key) throws IOException {
        final int count = integer(map, key);
        if (count < 1 || count > 256) {
            throw new IOException(key + " must be between 1 and 256; got " + count);
        }
        return count;
    }

    private static String text(final Map<?, ?> map, final String key) throws IOException {
        if (map.get(key) instanceof String value) {
            return value;
        }
        throw new IOException("Expected string field " + key);
    }

    private static int integer(final Map<?, ?> map, final String key) throws IOException {
        if (map.get(key) instanceof Number value && value.doubleValue() == value.intValue()) {
            return value.intValue();
        }
        throw new IOException("Expected integer field " + key);
    }
}
