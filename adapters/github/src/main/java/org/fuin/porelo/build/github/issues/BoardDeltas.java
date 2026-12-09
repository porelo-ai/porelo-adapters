package org.fuin.porelo.build.github.issues;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.CursorPage;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.ProjectItemSummary;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * Answers a board read that comes with the change token of an earlier one by what changed since,
 * not by the whole board. GitHub is asked the board's fields (the look, by the caller) and, when
 * the board moved since the copy, its REST item list, each page with the tag the copy kept for it:
 * a page answered 304 is unchanged and costs no request of GitHub's limit, and on a page answered
 * anew the items whose summary differs from the copy's are read again by their numbers. Items the
 * list no longer names left the board. GitHub's search filter is never asked.
 *
 * <p>A delta is never believed on less than the board's own time: the newest time among the items
 * that changed must reach the project's time as just read, an item must have left the board, the
 * adapter's own writes must reach it, or the items' stamps must explain it; else the read answers
 * the whole board.
 */
final class BoardDeltas {

    /** The most references one delta answers as gone; a longer list is answered as a whole. */
    static final int MOST_GONE = 2000;

    /** The nested lists of a slim read, whose items only name themselves and their issues. */
    /**
     * The pages of the board's REST item list a delta asks at once with their tags: a 304 takes
     * about as long as a full page, about a second, and costs no request of the rate limit, and
     * GitHub's limit on requests in flight lies far above this, so 35 pages take about three
     * rounds.
     */
    static final int LIST_PAGES_AT_ONCE = 12;

    /** The items one page of the board's REST item list asks for, GitHub's most. */
    static final int PAGE = 100;

    private static final ForgeIssuesRefused.Reason MISSING =
            ForgeIssuesRefused.Reason.NO_SUCH_SCOPE;

    private final Pace pace;

    private final BoardChanges changes;

    private final BoardCopies copies;

    private final BoardReconciliation stamps;

    BoardDeltas(final Pace pace, final BoardChanges changes, final BoardCopies copies) {
        this.pace = pace;
        this.changes = changes;
        this.copies = copies;
        this.stamps = new BoardReconciliation(pace);
        copies.pager(
                (call, project) ->
                        walk(
                                        call,
                                        project,
                                        null,
                                        Instant.EPOCH,
                                        new BoardCopies.Held(Set.of(), Set.of()))
                                .pages());
    }

    /**
     * What a delta came to.
     *
     * @param copy The copy holding the delta; null when the whole board is to be answered.
     * @param why Why there is none, in a few words that hold times and counts only.
     */
    record Result(BoardCopies.@Nullable Copy copy, String why) {}

    /**
     * Reads what changed on a board since a token's read.
     *
     * @param call The call.
     * @param key The board read.
     * @param project The board.
     * @param since The token asked with.
     * @param look The board's fields as just read.
     * @param lookAt When they were read.
     * @return The copy holding the delta, or why the whole board must be answered: no token of this
     *     credential, scope and fields, no copy of the token's read, or a delta that cannot be
     *     believed.
     * @throws ForgeIssuesRefused NoSuchScope for a project GitHub no longer shows, or the error a
     *     failure of GitHub's names.
     */
    Result read(
            final IssueCall call,
            final BoardChanges.Key key,
            final References.Project project,
            final String since,
            final ProjectFieldsRead look,
            final Instant lookAt) {
        final BoardChanges.@Nullable Since token = changes.since(call, key, since, look);
        if (token == null) {
            return whole("token of another board, credential or fields, or none of this adapter");
        }
        final BoardCopies.@Nullable Copy base =
                copies.base(
                        call,
                        key.holder(),
                        project,
                        BoardChanges.structureDigest(look),
                        token.readAt());
        if (base == null) {
            return whole("token of another copy: no copy of its read " + token.readAt());
        }
        return fromBase(call, project, base, token.readAt(), look, lookAt);
    }

    /**
     * Brings a whole copy of a board up to date with the board as just looked at, by what changed
     * since the copy's own read.
     *
     * @param call The call.
     * @param project The board.
     * @param base The copy, finished, of the same structure of fields.
     * @param look The board's fields as just read.
     * @param lookAt When they were read.
     * @return The whole copy as the board is now, or why there is none.
     * @throws ForgeIssuesRefused The error a failure of GitHub's names.
     */
    BoardCopies.Updated update(
            final IssueCall call,
            final References.Project project,
            final BoardCopies.Copy base,
            final ProjectFieldsRead look,
            final Instant lookAt) {
        final Result result = fromBase(call, project, base, base.readAt(), look, lookAt);
        final BoardCopies.@Nullable Copy delta = result.copy();
        final BoardCopies.@Nullable Copy whole = delta == null ? null : copies.wholeOf(delta);
        return new BoardCopies.Updated(whole, result.why());
    }

    private static Result whole(final String why) {
        ReadFault.Provided.whole(why);
        return new Result(null, why);
    }

    /** Reads what changed on a board since a time a copy held it at, and lays it on the copy. */
    private Result fromBase(
            final IssueCall call,
            final References.Project project,
            final BoardCopies.Copy base,
            final Instant readAt,
            final ProjectFieldsRead look,
            final Instant lookAt) {
        final List<BoardCopies.Laid> laid = copies.laid(base);
        if (copies.laidOnly(base, look) != null) {
            // Nothing but the adapter's own writes moved the board since the token: they are the
            // delta, as read back after them, and GitHub's lagging filter is not asked.
            return done(
                    copies.deriveLaid(
                            call, base, look, lookAt, List.of(), Set.of(), Set.of(), laid));
        }
        if (laid.isEmpty() && !look.updatedAt().isAfter(base.fields().updatedAt())) {
            // The board did not move since the copy's own read: nothing is asked of GitHub. A
            // copy writes were laid on holds the board's time after them, which may cover
            // another's change made meanwhile, so its item list is walked.
            return done(
                    copies.deriveLaid(
                            call, base, look, lookAt, List.of(), Set.of(), Set.of(), laid));
        }
        if (project.user()) {
            return whole("a user's board has no item list to walk");
        }
        final BoardCopies.Held held = copies.held(base);
        final Instant since = readAt.minus(BoardChanges.SETTLING);
        final Walked walked = walk(call, project, base.listPages(), since, held);
        final Set<String> removedItems = new HashSet<>(held.items());
        removedItems.removeAll(walked.items());
        final Set<String> removedIssues = new HashSet<>(held.issues());
        removedIssues.removeAll(walked.issues());
        if (!believed(walked.changed(), look, removedItems)
                && !laidReach(laid, look)
                && !stampsExplain(call, project, look, readAt, walked.changed(), laid)) {
            return whole(
                    "not believed: board "
                            + look.updatedAt()
                            + ", token "
                            + readAt
                            + ", changed "
                            + walked.changed().size()
                            + ", laid "
                            + laid.stream().map(one -> one.at().toString()).toList());
        }
        if (removedIssues.size() > MOST_GONE) {
            return whole("too many gone");
        }
        final List<BoardCopies.Change> changed =
                answer(call, fresher(walked.changed(), laid), look, removedIssues);
        final Result result =
                done(
                        copies.deriveLaid(
                                call,
                                base,
                                look,
                                lookAt,
                                changed,
                                removedItems,
                                removedIssues,
                                laid));
        final BoardCopies.@Nullable Copy delta = result.copy();
        if (delta != null) {
            copies.paged(call, delta, walked.pages());
        }
        return result;
    }

    private static Result done(final BoardCopies.@Nullable Copy delta) {
        return delta == null
                ? whole("the copy brought up to date grew too large")
                : new Result(delta, "");
    }

    /**
     * Whether the items' own times, which only their stamps carry, account for the board's time,
     * and every item changed since the token is one the filter listed or the adapter's writes laid:
     * GitHub moves a board's time on with an item's, later than the item's fields show.
     */
    private boolean stampsExplain(
            final IssueCall call,
            final References.Project project,
            final ProjectFieldsRead look,
            final Instant readAt,
            final Map<String, ProjectItemSummary> listed,
            final List<BoardCopies.Laid> laid) {
        final Set<String> known = new HashSet<>(listed.keySet());
        laid.forEach(one -> known.add(one.itemId()));
        final Instant since = readAt.minus(BoardChanges.SETTLING);
        boolean reaches = false;
        for (final GitHubGraphQl.ItemStamp stamp : stamps.stamps(call, project, call.deadline())) {
            Instant at = stamp.updatedAt();
            final @Nullable Instant issueAt = stamp.issueUpdatedAt();
            if (issueAt != null && issueAt.isAfter(at)) {
                at = issueAt;
            }
            if (!at.isBefore(look.updatedAt())) {
                reaches = true;
            }
            if (!at.isBefore(since) && !known.contains(stamp.id())) {
                // A change the item list did not show: only a whole answer holds it.
                return false;
            }
        }
        return reaches;
    }

    /** Whether the adapter's own writes account for the board's time. */
    private static boolean laidReach(
            final List<BoardCopies.Laid> laid, final ProjectFieldsRead look) {
        for (final BoardCopies.Laid one : laid) {
            if (!one.at().isBefore(look.updatedAt())) {
                return true;
            }
        }
        return false;
    }

    /**
     * What a walk of the board's REST item list found.
     *
     * @param pages The pages as now read.
     * @param items The node ids of every item on the board.
     * @param issues The node ids of every issue on the board.
     * @param changed The items that changed since the copy, by node id.
     */
    private record Walked(
            BoardCopies.Pages pages,
            Set<String> items,
            Set<String> issues,
            Map<String, ProjectItemSummary> changed) {}

    /**
     * Walks the board's REST item list. With the pages a copy kept, every page is asked side by
     * side with its tag, a page answered 304 is as it was, and on a page answered anew the items
     * whose summary differs from the kept one are the changed ones; without them, or past where the
     * kept pages no longer chain, the pages are walked one after another and an item changed when
     * its time or its issue's reaches the time given, or the copy did not hold it.
     */
    private Walked walk(
            final IssueCall call,
            final References.Project project,
            final BoardCopies.@Nullable Pages kept,
            final Instant since,
            final BoardCopies.Held held) {
        final List<BoardCopies.Page> pages = new ArrayList<>();
        final Map<String, String> before = new HashMap<>();
        final Map<String, ProjectItemSummary> changed = new LinkedHashMap<>();
        String after = "";
        if (kept != null && !kept.pages().isEmpty()) {
            kept.pages().forEach(page -> before.putAll(page.items()));
            final int count = kept.pages().size();
            final AtomicReferenceArray<Conditional<CursorPage<ProjectItemSummary>>> answers =
                    new AtomicReferenceArray<>(count);
            final AtomicBoolean refused = new AtomicBoolean();
            final List<Runnable> tasks = new ArrayList<>();
            for (int at = 0; at < count; at++) {
                final int index = at;
                final BoardCopies.Page page = kept.pages().get(index);
                tasks.add(
                        () -> {
                            if (answers.get(index) == null && !refused.get()) {
                                try {
                                    answers.set(
                                            index, page(call, project, page.after(), page.etag()));
                                } catch (final KeptCursorRefused e) {
                                    refused.set(true);
                                }
                            }
                        });
            }
            if (!new ParallelReads(pace, LIST_PAGES_AT_ONCE).run(call, tasks, call.deadline())) {
                // What the run left unbegun is asked one after another; the client's own
                // deadline ends it.
                tasks.forEach(Runnable::run);
            }
            // A kept cursor GitHub refuses, an empty page where the copy held items, or a page
            // listing an item an earlier one listed ends the kept pages: the list is walked anew
            // from its first page, never read as an empty board, as items gone, or as an error at
            // every later delta.
            boolean broken = refused.get();
            final Set<String> listed = new HashSet<>();
            for (int at = 0; at < count && !broken; at++) {
                final BoardCopies.Page page = kept.pages().get(at);
                if (!page.after().equals(after) && !onlyLost(kept, at, pages, after)) {
                    // The pages moved on: the rest is walked one after another.
                    break;
                }
                final Conditional<CursorPage<ProjectItemSummary>> answer =
                        Objects.requireNonNull(answers.get(at));
                if (answer.changed() && !chains(answer, page, listed)) {
                    broken = true;
                    break;
                }
                final BoardCopies.Page now =
                        answer.changed()
                                ? read(page.after(), answer, before, since, held, changed)
                                : page;
                listed.addAll(now.items().keySet());
                pages.add(now);
                after = now.next();
                if (after.isEmpty()) {
                    break;
                }
            }
            if (broken) {
                pages.clear();
                changed.clear();
            }
            if (pages.isEmpty()) {
                after = "";
            }
        }
        if (pages.isEmpty() || !pages.getLast().next().isEmpty()) {
            while (true) {
                if (pages.size() >= BoardCopies.MOST_ITEM_PAGES) {
                    throw IssueCall.unreachable();
                }
                final Conditional<CursorPage<ProjectItemSummary>> answer =
                        page(call, project, after, null);
                if (!answer.changed()) {
                    throw IssueCall.unreachable();
                }
                final BoardCopies.Page now = read(after, answer, before, since, held, changed);
                pages.add(now);
                after = now.next();
                if (after.isEmpty()) {
                    break;
                }
            }
        }
        final Set<String> items = new HashSet<>();
        final Set<String> issues = new HashSet<>();
        for (final BoardCopies.Page page : pages) {
            for (final Map.Entry<String, String> item : page.items().entrySet()) {
                items.add(item.getKey());
                final String issue = issueOf(item.getValue());
                if (!issue.isEmpty()) {
                    issues.add(issue);
                }
            }
        }
        return new Walked(new BoardCopies.Pages(List.copyOf(pages)), items, issues, changed);
    }

    /** Takes a page answered anew, noting its items that changed. */
    private static BoardCopies.Page read(
            final String after,
            final Conditional<CursorPage<ProjectItemSummary>> answer,
            final Map<String, String> before,
            final Instant since,
            final BoardCopies.Held held,
            final Map<String, ProjectItemSummary> changed) {
        final CursorPage<ProjectItemSummary> page = Objects.requireNonNull(answer.value());
        final Map<String, String> items = new LinkedHashMap<>();
        for (final ProjectItemSummary item : page.items()) {
            final String summary = summary(item);
            items.put(item.id(), summary);
            final boolean differs =
                    before.isEmpty()
                            ? !held.items().contains(item.id()) || !newest(item).isBefore(since)
                            : !summary.equals(before.get(item.id()));
            if (differs) {
                changed.put(item.id(), item);
            }
        }
        final @Nullable String next = page.after();
        final @Nullable String etag = answer.etag();
        return new BoardCopies.Page(
                after, etag == null ? "" : etag, next == null ? "" : next, Map.copyOf(items));
    }

    /**
     * Whether the page before a kept one only lost items and took on items the kept pages hold, so
     * the kept page's cursor still goes on from where it ended: GitHub serves a cursor whose item
     * was removed as if it still stood, and a removal changes no other page; the first items after
     * it are then listed twice, which a walk takes once.
     */
    private static boolean onlyLost(
            final BoardCopies.Pages kept,
            final int at,
            final List<BoardCopies.Page> pages,
            final String after) {
        if (at == 0 || after.isEmpty() || pages.size() != at) {
            return false;
        }
        final BoardCopies.Page before = kept.pages().get(at - 1);
        if (!kept.pages().get(at).after().equals(before.next())) {
            return false;
        }
        final Set<String> held = new HashSet<>();
        kept.pages().forEach(page -> held.addAll(page.items().keySet()));
        return held.containsAll(pages.getLast().items().keySet());
    }

    /**
     * Whether a kept page's new answer continues the list: it holds items where the copy held some,
     * and none an earlier page listed.
     */
    private static boolean chains(
            final Conditional<CursorPage<ProjectItemSummary>> answer,
            final BoardCopies.Page kept,
            final Set<String> listed) {
        final CursorPage<ProjectItemSummary> page = Objects.requireNonNull(answer.value());
        if (page.items().isEmpty() && !kept.items().isEmpty()) {
            return false;
        }
        for (final ProjectItemSummary item : page.items()) {
            if (listed.contains(item.id())) {
                return false;
            }
        }
        return true;
    }

    /** GitHub refused a cursor the copy kept, as one naming an item removed since. */
    private static final class KeptCursorRefused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        KeptCursorRefused() {
            super("kept cursor refused", null, false, false);
        }
    }

    /** One page of the board's REST item list, asked with the tag it had. */
    private Conditional<CursorPage<ProjectItemSummary>> page(
            final IssueCall call,
            final References.Project project,
            final String after,
            final @Nullable String etag) {
        try {
            return pace.read(
                    call,
                    () ->
                            call.rest()
                                    .projectItemsIfChanged(
                                            call.token(),
                                            project.owner(),
                                            project.number(),
                                            after.isEmpty() ? null : after,
                                            PAGE,
                                            etag == null || etag.isEmpty() ? null : etag));
        } catch (final GitHubException e) {
            if (etag != null
                    && (e.kind() == FailureKind.NOT_FOUND || e.kind() == FailureKind.REFUSED)) {
                throw new KeptCursorRefused();
            }
            throw IssueFailures.of(e, MISSING, false);
        }
    }

    /** An item's issue's node id and a digest of all GitHub said of it, a tab between. */
    private static String summary(final ProjectItemSummary item) {
        final StringBuilder text =
                new StringBuilder()
                        .append(item.updatedAt())
                        .append('|')
                        .append(item.archived())
                        .append('|')
                        .append(item.contentType());
        final ProjectItemSummary.@Nullable IssueSummary issue = item.issue();
        if (issue != null) {
            text.append('|')
                    .append(issue.updatedAt())
                    .append('|')
                    .append(issue.state())
                    .append('|')
                    .append(issue.subIssues())
                    .append('|')
                    .append(issue.blockedBy());
        }
        for (final ProjectItemSummary.ValueSummary value : item.values()) {
            text.append('|')
                    .append(value.fieldId())
                    .append(':')
                    .append(value.optionId())
                    .append(':')
                    .append(value.text())
                    .append(':')
                    .append(value.number());
        }
        final String digest;
        try {
            digest =
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(text.toString().getBytes(UTF_8)));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return (issue == null ? "" : issue.id()) + "\t" + digest + "\t" + newest(item);
    }

    private static String issueOf(final String summary) {
        final int tab = summary.indexOf('\t');
        return tab < 0 ? "" : summary.substring(0, tab);
    }

    private static Map<String, ProjectItemSummary> fresher(
            final Map<String, ProjectItemSummary> changed, final List<BoardCopies.Laid> laid) {
        if (laid.isEmpty()) {
            return changed;
        }
        final Map<String, Instant> laidAt = new HashMap<>();
        laid.forEach(one -> laidAt.put(one.issueId(), one.at()));
        final Map<String, ProjectItemSummary> kept = new LinkedHashMap<>();
        for (final ProjectItemSummary item : changed.values()) {
            final ProjectItemSummary.@Nullable IssueSummary issue = item.issue();
            final @Nullable Instant at = issue == null ? null : laidAt.get(issue.id());
            if (at == null || newest(item).isAfter(at)) {
                kept.put(item.id(), item);
            }
        }
        return kept;
    }

    /** Whether the items that changed account for the board's time, or one of them left it. */
    private static boolean believed(
            final Map<String, ProjectItemSummary> changed,
            final ProjectFieldsRead look,
            final Set<String> removedItems) {
        if (!removedItems.isEmpty()) {
            return true;
        }
        for (final ProjectItemSummary item : changed.values()) {
            if (!newest(item).isBefore(look.updatedAt())) {
                return true;
            }
        }
        return false;
    }

    private static Instant newest(final ProjectItemSummary item) {
        final ProjectItemSummary.@Nullable IssueSummary issue = item.issue();
        return issue != null && issue.updatedAt().isAfter(item.updatedAt())
                ? issue.updatedAt()
                : item.updatedAt();
    }

    /** Reads the issues of the items that changed again, by their node ids. */
    private List<BoardCopies.Change> answer(
            final IssueCall call,
            final Map<String, ProjectItemSummary> changed,
            final ProjectFieldsRead look,
            final Set<String> removedIssues) {
        final List<BoardCopies.Change> answered = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        for (final ProjectItemSummary item : changed.values()) {
            final ProjectItemSummary.@Nullable IssueSummary issue = item.issue();
            if (issue == null) {
                answered.add(new BoardCopies.Change(item.id(), null, null));
            } else if (!removedIssues.contains(issue.id())) {
                ids.add(issue.id());
            }
        }
        final Map<String, IssueLists.Read> reads = new LinkedHashMap<>();
        int size = GitHubGraphQl.MAX_ISSUES;
        for (int from = 0; from < ids.size(); ) {
            final List<String> chunk =
                    List.copyOf(ids.subList(from, Math.min(ids.size(), from + size)));
            final List<GitHubGraphQl.@Nullable IssueOnBoard> read;
            try {
                read =
                        pace.read(
                                        call,
                                        () ->
                                                call.projects()
                                                        .issueBoard(
                                                                call.token(),
                                                                chunk,
                                                                look.projectId()))
                                .issues();
            } catch (final GitHubException e) {
                if (chunk.size() > 1 && IssueLists.tooCostly(e)) {
                    size = Math.max(1, chunk.size() / 2);
                    continue;
                }
                throw IssueFailures.of(e, MISSING, false);
            }
            for (final GitHubGraphQl.@Nullable IssueOnBoard on : read) {
                if (on != null) {
                    reads.putIfAbsent(
                            on.issue().id(),
                            new IssueLists.Read(
                                    on.issue(),
                                    on.itemId(),
                                    on.values(),
                                    on.valuesPage(),
                                    on.archived()));
                }
            }
            from += chunk.size();
        }
        final IssueAnswers.Board board = IssueAnswers.Board.of(look);
        final List<IssueLists.Read> refreshed =
                IssueLists.refresh(
                        call, pace, List.copyOf(reads.values()), look.projectId(), MISSING);
        final List<IssueAnswers.Whole> wholes = IssueLists.whole(call, pace, refreshed, MISSING);
        for (int at = 0; at < wholes.size(); at++) {
            final IssueLists.Read read = refreshed.get(at);
            answered.add(
                    new BoardCopies.Change(
                            read.itemId() == null ? "" : read.itemId(),
                            read.issue().id(),
                            IssueAnswers.answer(call.web(), wholes.get(at), board, null)));
        }
        return answered;
    }
}
