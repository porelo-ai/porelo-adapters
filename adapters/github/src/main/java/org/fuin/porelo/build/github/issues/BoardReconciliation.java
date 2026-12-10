package org.fuin.porelo.build.github.issues;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Brings a finished copy of a board up to date with one cheap walk of the board's item stamps: an
 * item's time, its issue's time and the references of its sub-issues and blockers, a hundred items
 * a page. Only the issues the stamps show changed, new or gone are read again by id, so a board
 * nothing changed on costs the stamp pages alone.
 *
 * <p>The stamps are what lets a copy without a time bound stay right: GitHub moves no time for a
 * sub-issue or blocking issue linked, but the lists in the stamps show it. An issue whose list is
 * longer than the stamp holds counts as changed. The issues the copy already holds keep their
 * places; new ones follow them in the stamps' order.
 */
final class BoardReconciliation {

    /** The items one stamp page asks for, as many as GitHub gives. */
    static final int STAMP_PAGE = 100;

    /** How far an item's time may lie before the copy's and still count as after it. */
    static final Duration SKEW = Duration.ofMinutes(1);

    private static final ForgeIssuesRefused.Reason MISSING =
            ForgeIssuesRefused.Reason.NO_SUCH_SCOPE;

    /** A copy as it is held: its issues in order, each with its node id. */
    record Held(List<TrackerIssue> issues, List<String> ids, Instant checked) {}

    /**
     * What a reconciliation made of a copy.
     *
     * @param issues The issues, those held in their places and new ones after them.
     * @param ids Their node ids, in the same order.
     * @param read How many issues were read again by id.
     */
    record Result(
            List<TrackerIssue> issues,
            List<String> ids,
            int read,
            Set<String> items,
            Map<String, String> itemOf) {}

    /** One walk of stamps, of the whole board or of one repository's share. */
    private static final class Walk {

        private final @Nullable String query;

        private final List<GitHubGraphQl.ItemStamp> items = new ArrayList<>();

        private @Nullable String after;

        private int size = STAMP_PAGE;

        private int pages;

        private int total;

        private boolean done;

        private Walk(final @Nullable String query) {
            this.query = query;
        }
    }

    private final Pace pace;

    /**
     * Constructor.
     *
     * @param pace The pace every request goes through.
     */
    BoardReconciliation(final Pace pace) {
        this.pace = pace;
    }

    /**
     * Reconciles a copy with its board.
     *
     * @param call The call.
     * @param project The board.
     * @param projectId The board's project id.
     * @param board The board's fields, as the copy's issues are answered with them.
     * @param held The copy.
     * @param until When the walk of stamps must have ended.
     * @return The copy as the board shows it now.
     * @throws ForgeIssuesRefused A rate limit, or the error a failure of GitHub's names, or
     *     unreachable when the time ran out.
     */
    Result reconcile(
            final IssueCall call,
            final References.Project project,
            final String projectId,
            final IssueAnswers.Board board,
            final Held held,
            final Instant until) {
        final List<GitHubGraphQl.ItemStamp> stamps = walk(call, project, held, until);
        final Map<String, Integer> places = new HashMap<>();
        final Map<String, String> idOf = new HashMap<>();
        for (int at = 0; at < held.ids().size(); at++) {
            places.put(held.ids().get(at), at);
            idOf.put(held.issues().get(at).reference(), held.ids().get(at));
        }
        final Map<String, GitHubGraphQl.ItemStamp> shown = new LinkedHashMap<>();
        for (final GitHubGraphQl.ItemStamp stamp : stamps) {
            final @Nullable String id = stamp.issueId();
            // A draft or a pull request has no issue; an issue listed twice counts once.
            if (id != null) {
                shown.putIfAbsent(id, stamp);
            }
        }
        final Set<String> again = new LinkedHashSet<>();
        final Instant since = held.checked().minus(SKEW);
        for (final GitHubGraphQl.ItemStamp stamp : shown.values()) {
            final String id = Objects.requireNonNull(stamp.issueId());
            final @Nullable Integer at = places.get(id);
            if (at == null) {
                again.add(id);
                continue;
            }
            final TrackerIssue own = held.issues().get(at);
            if (changed(own, stamp, since)) {
                again.add(id);
                // The other end of a link made or undone is changed too, and no time shows it.
                linked(stamp.subIssues(), own.children(), idOf, again);
                linked(stamp.blockedBy(), own.blockedBy(), idOf, again);
            }
        }
        // Only issues held or shown are read; one whose end of a link is not on the board is left.
        again.removeIf(id -> !shown.containsKey(id));
        final Map<String, TrackerIssue> fresh = read(call, projectId, board, shown, again);
        final List<TrackerIssue> issues = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        for (int at = 0; at < held.ids().size(); at++) {
            final String id = held.ids().get(at);
            if (!shown.containsKey(id)) {
                continue;
            }
            final @Nullable TrackerIssue read = again.contains(id) ? fresh.get(id) : null;
            if (again.contains(id) && read == null) {
                continue;
            }
            issues.add(read != null ? read : held.issues().get(at));
            ids.add(id);
        }
        for (final String id : shown.keySet()) {
            final @Nullable TrackerIssue read = fresh.get(id);
            if (!places.containsKey(id) && read != null) {
                issues.add(read);
                ids.add(id);
            }
        }
        final Set<String> items = new HashSet<>();
        final Map<String, String> itemOf = new HashMap<>();
        for (final GitHubGraphQl.ItemStamp stamp : stamps) {
            items.add(stamp.id());
        }
        for (final String id : ids) {
            itemOf.put(id, Objects.requireNonNull(shown.get(id)).id());
        }
        return new Result(issues, ids, again.size(), Set.copyOf(items), Map.copyOf(itemOf));
    }

    /** Whether the stamp shows the issue other than the copy holds it. */
    private static boolean changed(
            final TrackerIssue held, final GitHubGraphQl.ItemStamp stamp, final Instant since) {
        final @Nullable Instant issueTime = stamp.issueUpdatedAt();
        if (issueTime == null
                || stamp.updatedAt().isAfter(since)
                || !Boolean.valueOf(stamp.archived()).equals(held.archived())) {
            return true;
        }
        try {
            if (issueTime.truncatedTo(ChronoUnit.SECONDS).isAfter(Instant.parse(held.updated()))) {
                return true;
            }
        } catch (final DateTimeParseException e) {
            return true;
        }
        return cut(stamp.subIssues(), held.children()) || cut(stamp.blockedBy(), held.blockedBy());
    }

    /** Whether a list in a stamp is longer than it holds or names other issues than the copy's. */
    private static boolean cut(
            final GitHubGraphQl.@Nullable IssueRefs shown, final List<String> held) {
        if (shown == null) {
            return true;
        }
        return shown.totalCount() > shown.nodes().size()
                || !references(shown).equals(new HashSet<>(held));
    }

    private static Set<String> references(final GitHubGraphQl.IssueRefs refs) {
        final Set<String> references = new HashSet<>();
        for (final GitHubGraphQl.IssueRef ref : refs.nodes()) {
            references.add(IssueAnswers.reference(ref.repository(), ref.number()));
        }
        return references;
    }

    /** Names the issues at both ends of a list that differs, as far as the copy knows them. */
    private static void linked(
            final GitHubGraphQl.@Nullable IssueRefs shown,
            final List<String> held,
            final Map<String, String> idOf,
            final Set<String> again) {
        if (shown == null) {
            return;
        }
        final Set<String> now = references(shown);
        for (final GitHubGraphQl.IssueRef ref : shown.nodes()) {
            if (!held.contains(IssueAnswers.reference(ref.repository(), ref.number()))) {
                again.add(ref.id());
            }
        }
        for (final String reference : held) {
            final @Nullable String id = idOf.get(reference);
            if (id != null && !now.contains(reference)) {
                again.add(id);
            }
        }
    }

    /** Reads the issues again by id and answers them; one GitHub shows no item of is left out. */
    private Map<String, TrackerIssue> read(
            final IssueCall call,
            final String projectId,
            final IssueAnswers.Board board,
            final Map<String, GitHubGraphQl.ItemStamp> shown,
            final Set<String> again) {
        final Map<String, TrackerIssue> answered = new HashMap<>();
        if (again.isEmpty()) {
            return answered;
        }
        final Map<String, GitHubGraphQl.@Nullable IssueOnBoard> on =
                IssueLists.byId(call, pace, List.copyOf(again), projectId, MISSING);
        final List<IssueLists.Read> reads = new ArrayList<>();
        for (final String id : again) {
            final GitHubGraphQl.@Nullable IssueOnBoard issue = on.get(id);
            if (issue != null && issue.itemId() != null) {
                // Only the stamp, as the page of items did, tells whether an item is archived.
                reads.add(
                        IssueLists.Read.of(
                                issue, Objects.requireNonNull(shown.get(id)).archived()));
            }
        }
        for (final IssueAnswers.Whole whole : IssueLists.whole(call, pace, reads, MISSING)) {
            answered.put(whole.issue().id(), IssueAnswers.answer(call.web(), whole, board, null));
        }
        return answered;
    }

    /**
     * Walks the stamps of a whole board, one page of a hundred after another.
     *
     * @param call The call.
     * @param project The board.
     * @param until When the walk must have ended.
     * @return Every item's stamp.
     * @throws ForgeIssuesRefused The error a failure of GitHub's names; Unreachable past the time.
     */
    List<GitHubGraphQl.ItemStamp> stamps(
            final IssueCall call, final References.Project project, final Instant until) {
        return walk(call, project, new Held(List.of(), List.of(), Instant.EPOCH), until);
    }

    /** Walks the board's stamps, by repository side by side when the copy spans several. */
    private List<GitHubGraphQl.ItemStamp> walk(
            final IssueCall call,
            final References.Project project,
            final Held held,
            final Instant until) {
        final Walk whole = new Walk(null);
        step(call, project, whole);
        final Set<String> repositories = new LinkedHashSet<>();
        for (final TrackerIssue issue : held.issues()) {
            final String reference = issue.reference();
            repositories.add(reference.substring(0, Math.max(0, reference.indexOf('#'))));
        }
        if (!whole.done && repositories.size() >= 2) {
            final List<Walk> parts = new ArrayList<>();
            for (final String repository : repositories) {
                parts.add(new Walk("repo:" + repository));
            }
            final List<Runnable> tasks = new ArrayList<>();
            for (final Walk part : parts) {
                tasks.add(() -> run(call, project, part, until));
            }
            final boolean ran = new ParallelReads(pace).run(call, tasks, until);
            if (!ran || !parts.stream().allMatch(part -> part.done)) {
                throw IssueCall.unreachable();
            }
            final List<GitHubGraphQl.ItemStamp> all = new ArrayList<>();
            for (final Walk part : parts) {
                all.addAll(part.items);
            }
            // Items of a repository the copy does not name, or drafts, leave the sum short: the
            // whole board is walked then, as no stamp may be missed.
            if (all.size() == whole.total) {
                return all;
            }
        }
        run(call, project, whole, until);
        return whole.items;
    }

    private void run(
            final IssueCall call,
            final References.Project project,
            final Walk walk,
            final Instant until) {
        while (!walk.done) {
            if (!pace.clock().instant().isBefore(until)) {
                throw IssueCall.unreachable();
            }
            step(call, project, walk);
        }
    }

    /** Reads the next page of a walk; a page GitHub finds too costly is asked smaller. */
    private void step(final IssueCall call, final References.Project project, final Walk walk) {
        if (walk.pages >= BoardCopies.MOST_ITEM_PAGES) {
            throw IssueCall.unreachable();
        }
        final int first = walk.size;
        final @Nullable String from = walk.after;
        final GitHubGraphQl.ItemStamps answer;
        try {
            answer =
                    pace.read(
                            call,
                            () ->
                                    call.projects()
                                            .projectItemStamps(
                                                    call.token(),
                                                    project.owner(),
                                                    project.number(),
                                                    from,
                                                    first,
                                                    walk.query,
                                                    true));
        } catch (final GitHubException e) {
            if (first > 1 && IssueLists.tooCostly(e)) {
                walk.size = first / 2;
                return;
            }
            throw IssueFailures.of(e, MISSING, false);
        }
        if (answer.items().size() > first) {
            throw IssueCall.unreachable();
        }
        walk.pages++;
        if (walk.pages == 1) {
            walk.total = answer.totalCount();
        }
        walk.items.addAll(answer.items());
        walk.after = next(answer.pageInfo(), from, answer.items().size());
        walk.done = walk.after == null;
    }

    private static @Nullable String next(
            final GitHubGraphQl.PageInfo page, final @Nullable String after, final int read) {
        if (!Boolean.TRUE.equals(page.hasNextPage())) {
            return null;
        }
        final String next = page.endCursor();
        if (next == null || next.isBlank() || read == 0 || next.equals(after)) {
            // A page without a way on would read forever.
            throw IssueCall.unreachable();
        }
        return next;
    }
}
