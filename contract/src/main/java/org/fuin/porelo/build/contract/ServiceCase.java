package org.fuin.porelo.build.contract;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * One published call of a forge adapter's review, directory, administration or issues service, the
 * same for every forge: the service and the function of its contract it exercises, so it runs for
 * each adapter whose describe names that function, on the adapter's own faked client.
 *
 * <p>What differs from forge to forge stands as a named placeholder such as <code>{{pulls}}</code>
 * in the parameters or the expected answer, or as one of the outcomes the case lists by name; the
 * adapter's test gives both with {@link ServiceValues}, and {@link #with} settles them.
 *
 * <p>A case names its service in {@code service}, {@code review} when it names none. One that lends
 * no token, as the directory's profile and keys may be and its host keys are asked, says {@code
 * withoutToken}. One that sends a write names in {@code writes} the forge-client calls the write
 * makes, in order, and the suite holds the adapter to exactly those; a case without it leaves the
 * writes unchecked. An outcome that says {@code unsent} is reached before any write.
 *
 * @param unsent The names of the outcomes that send no write.
 */
record ServiceCase(
        String name,
        Contract contract,
        String method,
        String function,
        Map<String, Object> parameters,
        boolean withoutToken,
        @Nullable List<String> writes,
        Map<String, ServiceExpectation> outcomes,
        Set<String> unsent) {

    private static final String RESOURCES = "/org/fuin/porelo/build/contract/service/";

    /** The errors that refuse a call before any request. */
    private static final Set<String> UNSENT = Set.of("NotSupported", "NotInProfile");

    /** The methods whose cases must list the writes. */
    private static final Set<String> WRITING =
            Set.of("OpenPullRequest", "Post", "Resolve", "Execute", "Attach");

    /** The build service's functions, which the build cases exercise. */
    private static final Set<String> BUILD_FUNCTIONS = Set.of("read-status", "read-log");

    /** The services a case may name. */
    private static final List<String> SERVICES = List.of("review", "directory", "admin", "issues");

    /** The name of the outcome of a case that lists none by name. */
    static final String ONLY = "";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([a-z][A-Za-z]*)}}");

    /** What a value may be that is sent within an address. */
    private static final Pattern PATH = Pattern.compile("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*");

    /** What a value may be that is sent alone, as an issue's name is. */
    private static final Pattern NAME = Pattern.compile("[^\\s\\p{Cntrl}:@,]{1,200}");

    /** The placeholders the suite fills or judges itself, which no adapter's test may give. */
    private static final Set<String> RESERVED =
            Set.of("web", "token", "uuid", "changes", "opaque", "message");

    /** The methods that may be asked without a token. */
    private static final Set<String> TOKENLESS = Set.of("Profile", "Keys", "HostKeys");

    static List<ServiceCase> all() throws IOException {
        final Object parsed = Json.parseExact(resource("cases.json"));
        if (!(parsed instanceof List<?> names) || names.isEmpty()) {
            throw new IOException("The service contract needs a nonempty case list");
        }
        final List<ServiceCase> cases = new ArrayList<>();
        for (final Object entry : names) {
            if (!(entry instanceof String name) || !name.matches("[a-z][a-z-]+")) {
                throw new IOException("Invalid service case name");
            }
            final Map<String, Object> definition =
                    object(Json.parseExact(resource(name + "/case.json")));
            if (!(definition.get("method") instanceof String method)) {
                throw new IOException("A service case names its method: " + name);
            }
            final Map<String, Object> parameters = object(definition.get("parameters"));
            final Set<String> optional = Set.of("service", "withoutToken", "writes");
            final Set<String> required = Set.of("method", "parameters", "expected");
            if (!definition.keySet().containsAll(required)
                    || !required.containsAll(
                            definition.keySet().stream()
                                    .filter(key -> !optional.contains(key))
                                    .collect(java.util.stream.Collectors.toSet()))) {
                throw new IOException(
                        "A case holds its method, parameters and expected answer, and"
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
                throw new IOException(
                        "Only a profile, keys or host keys case lends no token: " + name);
            }
            final @Nullable List<String> writes = writes(definition.get("writes"), name);
            if (writes == null && WRITING.contains(method)) {
                // An answer alone would pass an adapter that wrote nothing, or wrote and refused.
                throw new IOException("A case of " + method + " lists its writes: " + name);
            }
            final Contract contract = HeldContracts.of(service);
            cases.add(
                    new ServiceCase(
                            name,
                            contract,
                            method,
                            function(contract, method, parameters),
                            parameters,
                            withoutToken,
                            writes,
                            outcomes(object(definition.get("expected")), name),
                            unsent(object(definition.get("expected")))));
        }
        return List.copyOf(cases);
    }

    private static Map<String, ServiceExpectation> outcomes(
            final Map<String, Object> expected, final String name) throws IOException {
        if (!expected.containsKey("outcomes")) {
            return Map.of(ONLY, ServiceExpectation.read(expected));
        }
        final Map<String, ServiceExpectation> outcomes = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> each : object(expected.get("outcomes")).entrySet()) {
            if (!each.getKey().matches("[a-z][a-z-]*")) {
                throw new IOException("A case names each of its outcomes: " + name);
            }
            final Map<String, Object> outcome = object(each.getValue());
            if (!Boolean.TRUE.equals(outcome.getOrDefault("unsent", Boolean.TRUE))) {
                throw new IOException("An outcome says unsent with true, or nothing: " + name);
            }
            outcome.remove("unsent");
            outcomes.put(each.getKey(), ServiceExpectation.read(outcome));
        }
        if (expected.size() != 1 || outcomes.size() < 2) {
            throw new IOException("A case lists two outcomes or more, or none: " + name);
        }
        return Collections.unmodifiableMap(outcomes);
    }

    /** The outcomes that say they are reached before any write. */
    private static Set<String> unsent(final Map<String, Object> expected) throws IOException {
        if (!expected.containsKey("outcomes")) {
            return Set.of();
        }
        final Set<String> unsent = new HashSet<>();
        for (final Map.Entry<String, Object> each : object(expected.get("outcomes")).entrySet()) {
            if (object(each.getValue()).containsKey("unsent")) {
                unsent.add(each.getKey());
            }
        }
        return Set.copyOf(unsent);
    }

    /**
     * The functions a describe names that no case exercises, over every service: the build cases
     * exercise the build service's, the given cases those of the others.
     *
     * @param declared The describe.
     * @param cases The published service cases.
     * @return Them, each as {@code <service> <function>}.
     */
    static List<String> uncovered(
            final AdapterDescription declared, final List<ServiceCase> cases) {
        final Set<String> covered = new HashSet<>();
        for (final ServiceCase each : cases) {
            covered.add(each.service() + " " + each.function());
        }
        for (final String each : BUILD_FUNCTIONS) {
            covered.add(ForgeContracts.BUILD.service() + " " + each);
        }
        return declared.services().stream()
                .flatMap(
                        service ->
                                service.functions().stream()
                                        .map(function -> service.name() + " " + function))
                .filter(each -> !covered.contains(each))
                .toList();
    }

    /**
     * The case as it stands at one forge: each placeholder replaced by its value, and the outcome
     * that holds alone.
     *
     * @param given What the adapter's test gives.
     * @return The case, with one outcome.
     * @throws AssertionError When a value or the outcome is missing, or one is given that the case
     *     does not ask for.
     */
    ServiceCase with(final ServiceValues given) {
        final String named = given.outcome();
        final ServiceExpectation holds = outcomes.get(named == null ? ONLY : named);
        if (holds == null) {
            throw new AssertionError(
                    name
                            + ": the adapter's test names the outcome "
                            + named
                            + ", the case has "
                            + (outcomes.containsKey(ONLY) ? "one alone" : outcomes.keySet()));
        }
        final Set<String> asked = new TreeSet<>();
        placeholders(parameters, asked);
        final Set<String> sent = Set.copyOf(asked);
        final Set<String> within = new HashSet<>();
        withinAddresses(parameters, within);
        placeholders(holds.fields(), asked);
        if (!asked.equals(given.values().keySet())) {
            throw new AssertionError(
                    name
                            + " asks the adapter's test for the values "
                            + asked
                            + ", it gives "
                            + new TreeSet<>(given.values().keySet()));
        }
        given.values()
                .forEach(
                        (key, value) -> {
                            // One placeholder in another's place would loosen what the case holds.
                            if (Json.write(value).contains("{{")) {
                                throw new AssertionError(
                                        name + ": the value " + key + " is a placeholder itself");
                            }
                        });
        for (final String each : sent) {
            // An address no adapter could take would be refused whatever the case is about.
            if (given.values().get(each) instanceof String value
                    && !(within.contains(each) ? PATH : NAME).matcher(value).matches()) {
                throw new AssertionError(
                        name
                                + ": the value "
                                + each
                                + (within.contains(each) ? " is no path" : " is no name"));
            }
        }
        return new ServiceCase(
                name,
                contract,
                method,
                function,
                filled(parameters, given.values()),
                withoutToken,
                writes != null && sendsNothing(named, holds) ? List.of() : writes,
                Map.of(
                        ONLY,
                        new ServiceExpectation(
                                holds.error(), filled(holds.fields(), given.values()))),
                Set.of());
    }

    /** Whether the outcome says so, or its error does, whatever the case's other outcomes write. */
    private boolean sendsNothing(final @Nullable String named, final ServiceExpectation holds) {
        return named != null && unsent.contains(named)
                || holds.error() != null && UNSENT.contains(holds.error());
    }

    /** What the case expects once {@link #with} settled it. */
    ServiceExpectation expected() {
        final ServiceExpectation only = outcomes.get(ONLY);
        if (only == null) {
            throw new IllegalStateException(name + " has several outcomes and none is settled");
        }
        return only;
    }

    private static void placeholders(final @Nullable Object value, final Set<String> found) {
        if (value instanceof Map<?, ?> map) {
            map.keySet().forEach(each -> placeholders(each, found));
            map.values().forEach(each -> placeholders(each, found));
        } else if (value instanceof List<?> list) {
            list.forEach(each -> placeholders(each, found));
        } else if (value instanceof String text) {
            final Matcher matcher = PLACEHOLDER.matcher(text);
            while (matcher.find()) {
                if (!RESERVED.contains(matcher.group(1))) {
                    found.add(matcher.group(1));
                }
            }
        }
    }

    /** Collects the placeholders that are a part of a longer text sent, such as an address. */
    private static void withinAddresses(final @Nullable Object value, final Set<String> found) {
        if (value instanceof Map<?, ?> map) {
            map.values().forEach(each -> withinAddresses(each, found));
        } else if (value instanceof List<?> list) {
            list.forEach(each -> withinAddresses(each, found));
        } else if (value instanceof String text && !PLACEHOLDER.matcher(text).matches()) {
            placeholders(text, found);
        }
    }

    private static Map<String, Object> filled(
            final Map<String, Object> members, final Map<String, Object> values) {
        final Map<String, Object> result = new LinkedHashMap<>();
        members.forEach(
                (key, value) -> result.put(text(filled(key, values)), filled(value, values)));
        return result;
    }

    private static Object filled(final Object value, final Map<String, Object> values) {
        if (value instanceof Map<?, ?> map) {
            final Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, each) -> result.put(text(filled(key, values)), filled(each, values)));
            return result;
        }
        if (value instanceof List<?> list) {
            final List<Object> result = new ArrayList<>();
            list.forEach(each -> result.add(filled(each, values)));
            return result;
        }
        if (value instanceof String text) {
            final Matcher alone = PLACEHOLDER.matcher(text);
            if (alone.matches()
                    && values.get(alone.group(1)) instanceof Object other
                    && !(other instanceof String)) {
                return read(other);
            }
            return PLACEHOLDER
                    .matcher(text)
                    .replaceAll(
                            found ->
                                    Matcher.quoteReplacement(
                                            text(
                                                    values.getOrDefault(
                                                            found.group(1), found.group()))));
        }
        return value;
    }

    /** A value as the suite reads an answer's, so a number of any Java type compares alike. */
    private static Object read(final Object value) {
        try {
            return Objects.requireNonNull(Json.parseExact(Json.write(value)));
        } catch (final JsonException ex) {
            throw new AssertionError("A value is no JSON value", ex);
        }
    }

    private static String text(final Object value) {
        if (!(value instanceof String text)) {
            throw new AssertionError("A value inside a longer text is a text itself: " + value);
        }
        return text;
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
        if (service().equals("issues")) {
            call.put("access", Map.of("api", forge.web(), "token", forge.token()));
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
