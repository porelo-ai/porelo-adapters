package org.fuin.porelo.build.github.issues;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * Sends item changes as several mutations side by side: the changes of one issue stay together and
 * in their order, the issues are packed into parts of at most {@link #MOST_CHANGES} changes, or
 * {@link #MOST_READ_BACK_CHANGES} where the items are read back, and at most {@link
 * ParallelReads#AT_ONCE} parts are in flight. A rate limit, an answer that may or may not stand, or
 * a refused token stops every part not yet sent, which then reads as not sent.
 */
public final class SideBySideChanges {

    /** The most changes one part carries, which GitHub's client sends as one mutation. */
    public static final int MOST_CHANGES = GitHubGraphQl.MAX_ITEM_CHANGES;

    /**
     * What the client weighs a change of a field's value with its item read back, as it measured: 6
     * for the value, 4 for the read back. The client does not expose its weights.
     */
    private static final int READ_BACK_CHANGE_WEIGHT = 10;

    /**
     * The most changes a part holds whose items are read back: as many as one request's weight
     * carries, so the client sends each part whole, never split into more mutations.
     */
    public static final int MOST_READ_BACK_CHANGES =
            GitHubGraphQl.MAX_REQUEST_WEIGHT / READ_BACK_CHANGE_WEIGHT;

    private static final String STOPPED =
            "Not sent: an earlier part of the same write did not stand.";

    private SideBySideChanges() {}

    /**
     * What became of one change: GitHub's outcome with the answer it came in, or what its part
     * threw.
     *
     * @param outcome The change's outcome, or null when its part threw.
     * @param batch The answer of its part, whose rate limit names a wait; null when it threw.
     * @param thrown What its part threw, or null.
     * @param item The item GitHub read back with the saved change, or null.
     */
    public record Sent(
            Batch.@Nullable Outcome<String> outcome,
            @Nullable Batch<String> batch,
            @Nullable RuntimeException thrown,
            GitHubGraphQl.@Nullable ProjectItem item) {

        Sent(
                final Batch.@Nullable Outcome<String> outcome,
                final @Nullable Batch<String> batch,
                final @Nullable RuntimeException thrown) {
            this(outcome, batch, thrown, null);
        }
    }

    /**
     * What changes sent with their items read back left.
     *
     * @param sent One entry per change, in the order given.
     * @param projectUpdatedAt The board's latest time any saved part answered, the write's own
     *     time; null when none answered one.
     */
    public record ReadBack(List<Sent> sent, @Nullable Instant projectUpdatedAt) {}

    /** The changes of one part, by their place in the list given. */
    private record Part(List<Integer> places) {

        /**
         * Its changes in requests of at most {@link #MOST_CHANGES}, in order, so that each takes
         * its turn for the comments it holds. Only changes not read back may hold a comment.
         */
        List<Part> requests() {
            final List<Part> requests = new ArrayList<>();
            for (int from = 0; from < places.size(); from += MOST_CHANGES) {
                requests.add(
                        new Part(
                                places.subList(
                                        from, Math.min(from + MOST_CHANGES, places.size()))));
            }
            return requests;
        }
    }

    /**
     * Sends the changes.
     *
     * @param call The call, with its clients and token.
     * @param pace The pace every request goes through.
     * @param projectId The board's node id.
     * @param issues For each change, the issue it belongs to; changes of one issue keep their
     *     order.
     * @param changes The changes, no two of one target.
     * @return One entry per change, in the order given.
     */
    public static List<Sent> send(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final List<String> issues,
            final List<GitHubGraphQl.ItemChange> changes) {
        return send(call, pace, projectId, issues, changes, false).sent();
    }

    /**
     * Sends the changes as {@link #send} does, each mutation reading back the items it changed and
     * the board's time, so the write needs no read of its own after it.
     *
     * @param call The call, with its clients and token.
     * @param pace The pace every request goes through.
     * @param projectId The board's node id.
     * @param issues For each change, the issue it belongs to; changes of one issue keep their
     *     order.
     * @param changes The changes, no two of one target.
     * @return One entry per change, in the order given, and the board's time after the write.
     */
    public static ReadBack sendReadBack(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final List<String> issues,
            final List<GitHubGraphQl.ItemChange> changes) {
        return send(call, pace, projectId, issues, changes, true);
    }

    private static ReadBack send(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final List<String> issues,
            final List<GitHubGraphQl.ItemChange> changes,
            final boolean readBack) {
        if (issues.size() != changes.size()) {
            throw new IllegalArgumentException("one issue per change");
        }
        final Map<String, List<Integer>> byIssue = new LinkedHashMap<>();
        for (int at = 0; at < changes.size(); at++) {
            byIssue.computeIfAbsent(issues.get(at), key -> new ArrayList<>()).add(at);
        }
        final List<Part> parts = new ArrayList<>();
        final int most = readBack ? MOST_READ_BACK_CHANGES : MOST_CHANGES;
        List<Integer> open = new ArrayList<>();
        for (final List<Integer> own : byIssue.values()) {
            if (!open.isEmpty() && open.size() + own.size() > most) {
                parts.add(new Part(List.copyOf(open)));
                open = new ArrayList<>();
            }
            // An issue of more changes than a part holds goes alone, its requests one after the
            // other, in order.
            open.addAll(own);
        }
        if (!open.isEmpty()) {
            parts.add(new Part(List.copyOf(open)));
        }
        final Sent[] sent = new Sent[changes.size()];
        final AtomicReference<@Nullable Instant> latest = new AtomicReference<>();
        final AtomicBoolean stop = new AtomicBoolean();
        final ConcurrentLinkedQueue<Part> waiting = new ConcurrentLinkedQueue<>(parts);
        final Runnable worker =
                () -> {
                    for (Part part = waiting.poll(); part != null; part = waiting.poll()) {
                        boolean unsent = false;
                        for (final Part request : readBack ? List.of(part) : part.requests()) {
                            if (unsent) {
                                // A change never lands before one of its issue that did not go.
                                notSent(request, sent);
                                continue;
                            }
                            sendOne(
                                    call, pace, projectId, changes, readBack, request, stop, sent,
                                    latest);
                            unsent = request.places().stream().anyMatch(at -> isNotSent(sent[at]));
                        }
                    }
                };
        // Each worker counts its answers' bytes on the call's own meter, whichever thread it runs
        // on.
        final Runnable counted =
                () ->
                        call.meter()
                                .during(
                                        () -> {
                                            worker.run();
                                            return null;
                                        });
        if (parts.size() == 1) {
            counted.run();
        } else {
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int one = 0; one < Math.min(ParallelReads.AT_ONCE, parts.size()); one++) {
                    workers.execute(pace.carried().apply(counted));
                }
            }
        }
        final List<Sent> answer = new ArrayList<>();
        for (final Sent one : sent) {
            answer.add(Objects.requireNonNull(one));
        }
        return new ReadBack(List.copyOf(answer), latest.get());
    }

    private static void notSent(final Part part, final Sent[] sent) {
        for (final int at : part.places()) {
            sent[at] = new Sent(Batch.Outcome.notSent(STOPPED), null, null);
        }
    }

    private static boolean isNotSent(final Sent one) {
        final Batch.@Nullable Outcome<String> outcome = one.outcome();
        return outcome != null && outcome.isNotSent();
    }

    private static void sendOne(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final List<GitHubGraphQl.ItemChange> changes,
            final boolean readBack,
            final Part part,
            final AtomicBoolean stop,
            final Sent[] sent,
            final AtomicReference<@Nullable Instant> latest) {
        if (stop.get()) {
            notSent(part, sent);
            return;
        }
        final List<GitHubGraphQl.ItemChange> asked = new ArrayList<>();
        for (final int at : part.places()) {
            asked.add(changes.get(at));
        }
        final int comments =
                (int)
                        asked.stream()
                                .filter(GitHubGraphQl.ItemChange.Comment.class::isInstance)
                                .count();
        final Batch<String> answer;
        final List<GitHubGraphQl.@Nullable ProjectItem> items = new ArrayList<>();
        // An issue of more changes than a request takes goes in several, one after the other.
        final int most = readBack ? MOST_READ_BACK_CHANGES : MOST_CHANGES;
        final int requests = (asked.size() + most - 1) / most;
        try {
            if (readBack) {
                final GitHubGraphQl.Written written =
                        pace.write(
                                call,
                                () ->
                                        pace.writing(call, requests)
                                                .projects()
                                                .changeIssuesReadBack(
                                                        call.token(),
                                                        projectId,
                                                        List.copyOf(asked)),
                                comments);
                final @Nullable Instant at = written.projectUpdatedAt();
                if (at != null) {
                    latest.accumulateAndGet(
                            at, (one, other) -> one == null || other.isAfter(one) ? other : one);
                }
                answer = names(written.batch(), items);
            } else {
                answer =
                        pace.write(
                                call,
                                () ->
                                        pace.writing(call, requests)
                                                .projects()
                                                .changeIssues(
                                                        call.token(),
                                                        projectId,
                                                        List.copyOf(asked)),
                                comments);
            }
        } catch (final RuntimeException e) {
            if (stops(e)) {
                stop.set(true);
            }
            for (final int at : part.places()) {
                sent[at] = new Sent(null, null, e);
            }
            return;
        } catch (final OutOfMemoryError e) {
            // Told as the part's own failure: thrown on, it would end this thread without a word
            // while the others go on sending.
            stop.set(true);
            for (final int at : part.places()) {
                sent[at] =
                        new Sent(
                                null,
                                null,
                                new IllegalStateException("The adapter's memory ran short", e));
            }
            return;
        }
        if (answer.outcomes().size() != asked.size()) {
            // An answer of another count says nothing of any part: each may stand.
            stop.set(true);
            for (final int at : part.places()) {
                sent[at] =
                        new Sent(
                                Batch.Outcome.unknown("GitHub answered another count of parts."),
                                answer,
                                null);
            }
            return;
        }
        for (int index = 0; index < asked.size(); index++) {
            final Batch.Outcome<String> outcome = answer.outcomes().get(index);
            if (outcome.rateLimited() || outcome.isUnknown()) {
                stop.set(true);
            }
            sent[part.places().get(index)] =
                    new Sent(outcome, answer, null, index < items.size() ? items.get(index) : null);
        }
    }

    /**
     * The outcomes of changes read back, each saved one named by its item's id, and the items in
     * their order.
     */
    private static Batch<String> names(
            final Batch<GitHubGraphQl.ProjectItem> read,
            final List<GitHubGraphQl.@Nullable ProjectItem> items) {
        final List<Batch.Outcome<String>> outcomes = new ArrayList<>();
        for (final Batch.Outcome<GitHubGraphQl.ProjectItem> one : read.outcomes()) {
            final GitHubGraphQl.@Nullable ProjectItem item = one.value();
            items.add(item);
            if (one.saved()) {
                outcomes.add(Batch.Outcome.of(item == null ? "" : item.id()));
            } else {
                outcomes.add(
                        new Batch.Outcome<>(
                                null,
                                Objects.requireNonNullElse(one.error(), "GitHub gave no reason."),
                                one.kind()));
            }
        }
        return new Batch<>(outcomes, read.rateLimit(), read.rateLimitDelay());
    }

    /**
     * Whether a failure of one part stops the parts not yet sent: the rate limit, a refused token,
     * an answer that may stand, or the pace refusing before sending.
     */
    private static boolean stops(final RuntimeException e) {
        if (e instanceof ForgeIssuesRefused) {
            return true;
        }
        if (e instanceof GitHubException github) {
            return switch (github.kind()) {
                case REFUSED, NOT_FOUND -> false;
                default -> true;
            };
        }
        // A change the client refused before sending says nothing of the others.
        return !(e instanceof IllegalArgumentException);
    }
}
