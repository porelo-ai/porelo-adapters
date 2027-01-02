package org.fuin.porelo.simulated.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.fuin.porelo.simulated.model.Answers.Answer;
import org.fuin.porelo.simulated.model.Answers.Beside;
import org.fuin.porelo.simulated.model.Answers.Conversation;
import org.fuin.porelo.simulated.model.Answers.RefusedConversation;
import org.fuin.porelo.simulated.model.Answers.RefusedKey;
import org.jspecify.annotations.Nullable;

/** Chooses the answer for each request and records it before it goes out. */
final class Model {

    /** How much of the newest message's start, and of its end, is told. */
    private static final int SHOWN = 400;

    private final Answers answers;
    private final Results results;
    private final Set<Object> used = new HashSet<>();
    private @Nullable String firstMissing;

    Model(final Answers answers, final Results results) {
        this.answers = answers;
        this.results = results;
    }

    /** One at a time, so that the list ends with the first missing answer. */
    synchronized Wire.Reply answer(final Request request) {
        if (firstMissing != null) {
            return refused("Nothing is answered after the first missing answer. " + firstMissing);
        }
        try {
            return chosen(request);
        } catch (final Missing missing) {
            return missing(request, missing);
        } catch (final IOException failed) {
            return unwritten(failed);
        }
    }

    /** A request that is not in the list must not pass as one that never came. */
    private Wire.Reply unwritten(final IOException failed) {
        final String message =
                "The simulated model cannot write its results: "
                        + failed.getClass().getSimpleName()
                        + ".";
        firstMissing = message;
        System.err.println(message);
        return refused(message);
    }

    private Wire.Reply chosen(final Request request) throws Missing, IOException {
        for (final RefusedKey refusal : answers.refusedKeys()) {
            if (refusal.key().equals(request.key())) {
                return turnedAway(refusal.name());
            }
        }
        final RefusedConversation refusal =
                only(
                        answers.refusedConversations().stream()
                                .filter(one -> request.opening().contains(one.first()))
                                .toList(),
                        RefusedConversation::name);
        if (refusal != null) {
            return turnedAway(refusal.name());
        }
        final Beside beside =
                only(
                        answers.besides().stream().filter(one -> fits(one, request)).toList(),
                        Beside::name);
        if (beside != null) {
            use(beside, beside.name(), beside.repeat(), null, null);
            results.request(null, null, beside.name());
            return reply(beside, request);
        }
        if (!request.toMessages()) {
            throw new Missing(null, null, "no entry of \"requests\" fits");
        }
        if (!request.readable()) {
            throw new Missing(null, null, "its body is not a JSON object");
        }
        return inConversation(request);
    }

    private Wire.Reply inConversation(final Request request) throws Missing, IOException {
        final Conversation conversation =
                only(
                        answers.conversations().stream()
                                .filter(one -> request.opening().contains(one.first()))
                                .toList(),
                        Conversation::name);
        if (conversation == null) {
            throw new Missing(null, null, "no conversation fits");
        }
        final String name = conversation.name();
        final int number = request.answersHeld() + 1;
        final List<Answer> all = conversation.answers();
        if (number > all.size() && !all.getLast().repeat()) {
            throw new Missing(name, number, "the conversation has " + all.size() + " answers");
        }
        final Answer answer = all.get(Math.min(number, all.size()) - 1);
        if (!request.newest().contains(answer.newest())) {
            throw new Missing(
                    name,
                    number,
                    "the newest message does not hold \""
                            + answer.newest()
                            + "\", which the answer \""
                            + answer.name()
                            + "\" expects");
        }
        use(List.of(name, answer.name()), answer.name(), answer.repeat(), name, number);
        final Answers.Content content;
        try {
            content = Values.filled(answer, request.newest());
        } catch (final Values.NotFound notFound) {
            throw new Missing(name, number, notFound.reason());
        }
        results.request(name, number, answer.name());
        return Wire.content(request, content, number);
    }

    private static boolean fits(final Beside beside, final Request request) {
        if (!beside.method().equals(request.method()) || !beside.path().equals(request.path())) {
            return false;
        }
        final String holds = beside.holds();
        return holds == null || !request.offersTools() && request.everything().contains(holds);
    }

    private static Wire.Reply reply(final Beside beside, final Request request) {
        final Answers.Content content = beside.content();
        if (content != null) {
            return Wire.content(request, content, 1);
        }
        final JsonNode json = beside.json();
        return json == null ? Wire.nothing() : Wire.json(json);
    }

    private void use(
            final Object answer,
            final String answerName,
            final boolean repeat,
            final @Nullable String conversation,
            final @Nullable Integer number)
            throws Missing {
        if (!used.add(answer) && !repeat) {
            throw new Missing(
                    conversation,
                    number,
                    "the answer \""
                            + answerName
                            + "\" was used already and has no \"repeat: true\"");
        }
    }

    private Wire.Reply turnedAway(final String refusal) throws IOException {
        results.request(null, null, refusal);
        return Wire.error(401, "authentication_error", "invalid x-api-key");
    }

    private static Wire.Reply refused(final String message) {
        return Wire.error(400, "invalid_request_error", message);
    }

    private Wire.Reply missing(final Request request, final Missing missing) {
        final StringBuilder told =
                new StringBuilder("The simulated model has no answer for ")
                        .append(request.method())
                        .append(' ')
                        .append(request.path());
        if (missing.conversation != null) {
            told.append(" (conversation \"")
                    .append(missing.conversation)
                    .append("\", request ")
                    .append(missing.number)
                    .append(')');
        }
        final String message =
                withoutKeys(
                        told.append(": ").append(missing.reason).append('.').toString(), request);
        firstMissing = message;
        final ObjectNode file =
                Wire.object()
                        .put("method", request.method())
                        .put("path", withoutKeys(request.path(), request))
                        .put("conversation", missing.conversation)
                        .put("number", missing.number)
                        .put("newest", shortened(withoutKeys(request.newest(), request)))
                        .put("message", message);
        try {
            results.request(missing.conversation, missing.number, null);
            results.missing(file);
        } catch (final IOException failed) {
            return unwritten(failed);
        }
        return refused(message);
    }

    /** An agent program can repeat a key in what it says. */
    private String withoutKeys(final String text, final Request request) {
        String clean = text;
        for (final RefusedKey refusal : answers.refusedKeys()) {
            clean = clean.replace(refusal.key(), "<key>");
        }
        final String key = request.key();
        return key == null || key.isBlank() ? clean : clean.replace(key, "<key>");
    }

    private static String shortened(final String text) {
        return text.length() <= 2 * SHOWN
                ? text
                : text.substring(0, SHOWN) + " [...] " + text.substring(text.length() - SHOWN);
    }

    private static <T> @Nullable T only(final List<T> fitting, final Function<T, String> name)
            throws Missing {
        if (fitting.size() > 1) {
            throw new Missing(
                    null,
                    null,
                    "several entries fit: "
                            + fitting.stream().map(name).collect(Collectors.joining(", ")));
        }
        return fitting.isEmpty() ? null : fitting.getFirst();
    }

    /** That a request has no answer, and why. */
    private static final class Missing extends Exception {

        private static final long serialVersionUID = 1L;

        private final @Nullable String conversation;
        private final @Nullable Integer number;
        private final String reason;

        Missing(
                final @Nullable String conversation,
                final @Nullable Integer number,
                final String reason) {
            super(reason);
            this.conversation = conversation;
            this.number = number;
            this.reason = reason;
        }
    }
}
