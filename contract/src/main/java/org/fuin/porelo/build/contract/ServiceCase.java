package org.fuin.porelo.build.contract;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * One published call of a forge adapter's review, directory, administration or issues service: the
 * forge whose adapter answers it on a faked client, the service and the function of its contract it
 * exercises, so it runs only for an adapter of that forge whose describe names it.
 *
 * <p>A case names its service in {@code service}, {@code review} when it names none. One that lends
 * no token, as the directory's profile and keys may be asked, says {@code withoutToken}. One that
 * sends a write names in {@code writes} the forge-client calls the write makes, in order, and the
 * suite holds the adapter to exactly those; a case without it leaves the writes unchecked.
 */
record ServiceCase(
        String name,
        Contract contract,
        String method,
        String forge,
        String function,
        Map<String, Object> parameters,
        boolean withoutToken,
        @Nullable List<String> writes,
        ServiceExpectation expected) {

    private static final String RESOURCES = "/org/fuin/porelo/build/contract/service/";

    /** The services a case may name. */
    private static final List<String> SERVICES = List.of("review", "directory", "admin", "issues");

    /** The methods that may be asked without a token. */
    private static final Set<String> TOKENLESS = Set.of("Profile", "Keys");

    static List<ServiceCase> all() throws IOException {
        final Object parsed = Json.parseExact(resource("cases.json"));
        if (!(parsed instanceof List<?> names) || names.isEmpty()) {
            throw new IOException("The service contract needs a nonempty case list");
        }
        final java.util.ArrayList<ServiceCase> cases = new java.util.ArrayList<>();
        for (final Object entry : names) {
            if (!(entry instanceof String name) || !name.matches("[a-z][a-z-]+")) {
                throw new IOException("Invalid service case name");
            }
            final Map<String, Object> definition =
                    object(Json.parseExact(resource(name + "/case.json")));
            if (!(definition.get("method") instanceof String method)) {
                throw new IOException("A service case names its method: " + name);
            }
            if (!(definition.get("forge") instanceof String forge)
                    || !forge.matches("[a-z][a-z0-9-]*")) {
                throw new IOException(
                        "A service case names the forge whose adapter answers it: " + name);
            }
            final Map<String, Object> parameters = object(definition.get("parameters"));
            final Set<String> optional = Set.of("service", "withoutToken", "writes");
            final Set<String> required = Set.of("method", "forge", "parameters", "expected");
            if (!definition.keySet().containsAll(required)
                    || !required.containsAll(
                            definition.keySet().stream()
                                    .filter(key -> !optional.contains(key))
                                    .collect(java.util.stream.Collectors.toSet()))) {
                throw new IOException(
                        "A case holds its method, forge, parameters and expected answer, and"
                                + " may name its service, say it lends no token and list its"
                                + " writes, alone: "
                                + name);
            }
            final Object named = definition.getOrDefault("service", "review");
            if (!(named instanceof String service) || !SERVICES.contains(service)) {
                throw new IOException(
                        "A case names the review, directory, admin or issues service: " + name);
            }
            final Object tokenless = definition.getOrDefault("withoutToken", Boolean.FALSE);
            if (!(tokenless instanceof Boolean withoutToken)) {
                throw new IOException("A case says withoutToken with true or false: " + name);
            }
            if (withoutToken && !TOKENLESS.contains(method)) {
                throw new IOException("Only a profile or keys case lends no token: " + name);
            }
            final @Nullable List<String> writes = writes(definition.get("writes"), name);
            final Contract contract = HeldContracts.of(service);
            cases.add(
                    new ServiceCase(
                            name,
                            contract,
                            method,
                            forge,
                            function(contract, method, parameters),
                            parameters,
                            withoutToken,
                            writes,
                            ServiceExpectation.read(object(definition.get("expected")))));
        }
        return List.copyOf(cases);
    }

    private static @Nullable List<String> writes(final @Nullable Object value, final String name)
            throws IOException {
        if (value == null) {
            return null;
        }
        if (!(value instanceof List<?> listed)
                || !listed.stream().allMatch(each -> each instanceof String)) {
            throw new IOException("A case lists its writes as client call names: " + name);
        }
        return listed.stream().map(String.class::cast).toList();
    }

    /**
     * The function a call needs, the one of the case's own contract that names the method: two
     * contracts may have a method of the same name. A post with {@code opens} false answers a
     * thread and needs {@code comment}, one with it true opens a thread and needs {@code
     * thread-open}.
     *
     * @throws IOException When the contract has no such method, or a post does not say whether it
     *     opens a thread.
     */
    static String function(
            final Contract contract, final String method, final Map<String, Object> parameters)
            throws IOException {
        final String function =
                contract.functions().stream()
                        .filter(each -> each.calls().contains(method))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new IOException(
                                                "The method "
                                                        + method
                                                        + " is no "
                                                        + contract.service()
                                                        + " method"))
                        .name();
        if (!method.equals("Post")) {
            return function;
        }
        if (!(parameters.get("opens") instanceof Boolean opens)) {
            throw new IOException("A post case says whether it opens a thread");
        }
        return opens ? "thread-open" : "comment";
    }

    /** The service the case belongs to, as a describe names it. */
    String service() {
        return contract.service();
    }

    /** Where the case is sent. */
    String route() {
        return "/" + contract.contract() + "/" + method;
    }

    Map<String, Object> call(final FakedInstance forge) throws IOException {
        final Map<String, Object> call =
                object(Json.parseExact(forge.substitute(Json.write(parameters))));
        final Object document = call.get("document");
        if (document != null) {
            call.put("document", Json.write(document));
        }
        if (method.equals("SignIn")) {
            // A sign-in is asked before any token exists, at the instance's address the case names.
            if (!(call.get("api") instanceof String)) {
                throw new IOException("A sign-in case names the instance's address as its api");
            }
            return call;
        }
        // Every service call names the instance by its address; the adapter derives its API from
        // it.
        call.put("api", forge.web());
        if (!withoutToken) {
            call.put("token", forge.token());
        }
        return call;
    }

    static Map<String, Object> object(final @Nullable Object value) throws IOException {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IOException("Expected a service contract object");
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : map.entrySet()) {
            final Object field = entry.getValue();
            if (!(entry.getKey() instanceof String key) || field == null) {
                throw new IOException("Expected named, non-null service fields");
            }
            result.put(key, field);
        }
        return result;
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in = ServiceCase.class.getResourceAsStream(RESOURCES + name)) {
            if (in == null) {
                throw new IOException("Missing service contract resource: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
