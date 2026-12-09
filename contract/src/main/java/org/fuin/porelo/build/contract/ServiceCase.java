package org.fuin.porelo.build.contract;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.ServiceContract;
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
        String service,
        String method,
        String forge,
        String function,
        Map<String, Object> parameters,
        boolean withoutToken,
        @Nullable List<String> writes,
        ServiceExpectation expected) {

    private static final String RESOURCES = "/org/fuin/porelo/build/contract/service/";

    /** The function each service method needs; a post's depends on its document. */
    private static final Map<String, String> FUNCTIONS =
            Map.ofEntries(
                    Map.entry("PullRequest", "read"),
                    Map.entry("PullRequestOf", "read"),
                    Map.entry("Comments", "read"),
                    Map.entry("Post", "thread-open"),
                    Map.entry("Resolve", "thread-resolve"),
                    Map.entry("OpenPullRequest", "open"),
                    Map.entry("Approve", "approve"),
                    Map.entry("Merge", "merge"),
                    Map.entry("Account", "account"),
                    Map.entry("SignIn", "sign-in"),
                    Map.entry("PullRequests", "list"),
                    Map.entry("Close", "close"),
                    Map.entry("Fork", "fork"),
                    Map.entry("Profile", "profile"),
                    Map.entry("Keys", "keys"),
                    Map.entry("Membership", "membership"),
                    Map.entry("Reach", "reach"),
                    Map.entry("Repositories", "repositories"),
                    Map.entry("Installation", "installation"),
                    Map.entry("Revision", "revision"),
                    Map.entry("DeployKeys", "deploy-keys"),
                    Map.entry("AddDeployKey", "deploy-keys"),
                    Map.entry("RemoveDeployKey", "deploy-keys"),
                    Map.entry("CreateRepository", "repository-create"));

    /**
     * The function each issues method needs; kept apart, since Account, SignIn and Comments are
     * also review methods.
     */
    private static final Map<String, String> ISSUE_FUNCTIONS =
            Map.ofEntries(
                    Map.entry("Issue", "read"),
                    Map.entry("Create", "create"),
                    Map.entry("Edit", "edit"),
                    Map.entry("Comment", "comment"),
                    Map.entry("Comments", "comment"),
                    Map.entry("Board", "board"),
                    Map.entry("Unlisted", "board"),
                    Map.entry("BoardIssues", "board"),
                    Map.entry("BoardWrite", "board"),
                    Map.entry("Labels", "labels"),
                    Map.entry("AddLabel", "labels"),
                    Map.entry("DeleteLabel", "label-edit"),
                    Map.entry("UpdateLabel", "label-edit"),
                    Map.entry("Account", "account"),
                    Map.entry("SignIn", "sign-in"));

    /** The services a case may name. */
    private static final List<String> SERVICES = List.of("review", "directory", "admin", "issues");

    /** The directory service's methods; the administration service's follow. */
    private static final Set<String> DIRECTORY =
            Set.of(
                    "Profile",
                    "Keys",
                    "Membership",
                    "Reach",
                    "Repositories",
                    "Installation",
                    "Revision");

    private static final Set<String> ADMIN =
            Set.of("DeployKeys", "AddDeployKey", "RemoveDeployKey", "CreateRepository");

    /** The methods that may be asked without a token. */
    private static final Set<String> TOKENLESS = Set.of("Profile", "Keys");

    private static String serviceOf(final String method) {
        return DIRECTORY.contains(method)
                ? "directory"
                : ADMIN.contains(method) ? "admin" : "review";
    }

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
            final boolean issues = "issues".equals(definition.get("service"));
            if (!(definition.get("method") instanceof String method)
                    || !(issues ? ISSUE_FUNCTIONS : FUNCTIONS).containsKey(method)) {
                throw new IOException("Unknown service method in " + name);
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
            if (!issues && !service.equals(serviceOf(method))) {
                throw new IOException(
                        "The method " + method + " is no " + service + " method: " + name);
            }
            if (withoutToken && !TOKENLESS.contains(method)) {
                throw new IOException("Only a profile or keys case lends no token: " + name);
            }
            final @Nullable List<String> writes = writes(definition.get("writes"), name);
            final String iface =
                    ServiceContract.named(HeldContracts.ALL, service)
                            .orElseThrow(() -> new IOException("Unknown service " + service))
                            .varlinkInterface();
            cases.add(
                    new ServiceCase(
                            name,
                            service,
                            iface + "." + method,
                            forge,
                            issues
                                    ? ISSUE_FUNCTIONS.getOrDefault(method, "")
                                    : function(method, parameters),
                            parameters,
                            withoutToken,
                            writes,
                            ServiceExpectation.read(object(definition.get("expected")), iface)));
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
     * The function a call needs: a post with {@code opens} false answers a thread and needs {@code
     * comment}, one with it true opens a thread and needs {@code thread-open}.
     *
     * @throws IOException When a post does not say whether it opens a thread.
     */
    static String function(final String method, final Map<String, Object> parameters)
            throws IOException {
        if (!method.equals("Post")) {
            return FUNCTIONS.getOrDefault(method, "");
        }
        if (!(parameters.get("opens") instanceof Boolean opens)) {
            throw new IOException("A post case says whether it opens a thread");
        }
        return opens ? "thread-open" : "comment";
    }

    Map<String, Object> call(final FakedInstance forge) throws IOException {
        final Map<String, Object> call =
                object(Json.parseExact(forge.substitute(Json.write(parameters))));
        final Object document = call.get("document");
        if (document != null) {
            call.put("document", Json.write(document));
        }
        if (method.endsWith(".SignIn")) {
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
