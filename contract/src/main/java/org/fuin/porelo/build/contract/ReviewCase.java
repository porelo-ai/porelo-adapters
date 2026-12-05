package org.fuin.porelo.build.contract;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.build.api.ReviewProtocol;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;

/**
 * One published review call: the forge whose adapter answers it on a faked client, and the function
 * of the review contract it exercises, so it runs only for an adapter of that forge whose describe
 * names it.
 */
record ReviewCase(
        String name,
        String method,
        String forge,
        String function,
        Map<String, Object> parameters,
        ReviewExpectation expected) {

    private static final String RESOURCES = "/org/fuin/porelo/build/contract/review/";

    /** The function each review method needs; a post's depends on its document. */
    private static final Map<String, String> FUNCTIONS =
            Map.of(
                    "PullRequest", "read",
                    "PullRequestOf", "read",
                    "Comments", "read",
                    "Post", "thread-open",
                    "Resolve", "thread-resolve",
                    "OpenPullRequest", "open",
                    "Approve", "approve",
                    "Merge", "merge",
                    "Account", "account",
                    "SignIn", "sign-in");

    static List<ReviewCase> all() throws IOException {
        final Object parsed = Json.parseExact(resource("cases.json"));
        if (!(parsed instanceof List<?> names) || names.isEmpty()) {
            throw new IOException("The review contract needs a nonempty case list");
        }
        final java.util.ArrayList<ReviewCase> cases = new java.util.ArrayList<>();
        for (final Object entry : names) {
            if (!(entry instanceof String name) || !name.matches("[a-z][a-z-]+")) {
                throw new IOException("Invalid review case name");
            }
            final Map<String, Object> definition =
                    object(Json.parseExact(resource(name + "/case.json")));
            if (!(definition.get("method") instanceof String method)
                    || !FUNCTIONS.containsKey(method)) {
                throw new IOException("Unknown review method in " + name);
            }
            if (!(definition.get("forge") instanceof String forge)
                    || !forge.matches("[a-z][a-z0-9-]*")) {
                throw new IOException(
                        "A review case names the forge whose adapter answers it: " + name);
            }
            final Map<String, Object> parameters = object(definition.get("parameters"));
            if (!definition.keySet().equals(Set.of("method", "forge", "parameters", "expected"))) {
                throw new IOException(
                        "A review case holds its method, forge, parameters and expected answer"
                                + " alone: "
                                + name);
            }
            cases.add(
                    new ReviewCase(
                            name,
                            ReviewProtocol.INTERFACE + "." + method,
                            forge,
                            function(method, parameters),
                            parameters,
                            ReviewExpectation.read(object(definition.get("expected")))));
        }
        return List.copyOf(cases);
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
        if (method.equals(ReviewProtocol.SIGN_IN)) {
            // A sign-in is asked before any token exists, at the instance's address the case names.
            if (!(call.get("api") instanceof String)) {
                throw new IOException("A sign-in case names the instance's address as its api");
            }
            return call;
        }
        // Every review call names the instance by its address; the adapter derives its API from it.
        call.put("api", forge.web());
        call.put("token", forge.token());
        return call;
    }

    static Map<String, Object> object(final @Nullable Object value) throws IOException {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IOException("Expected a review contract object");
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : map.entrySet()) {
            final Object field = entry.getValue();
            if (!(entry.getKey() instanceof String key) || field == null) {
                throw new IOException("Expected named, non-null review fields");
            }
            result.put(key, field);
        }
        return result;
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in = ReviewCase.class.getResourceAsStream(RESOURCES + name)) {
            if (in == null) {
                throw new IOException("Missing review contract resource: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
