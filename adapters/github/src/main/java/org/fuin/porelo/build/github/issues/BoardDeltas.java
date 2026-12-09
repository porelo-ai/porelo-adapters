package org.fuin.porelo.build.github.issues;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * Answers a board read that comes with the change token of an earlier one by what changed since,
 * not by the whole board. GitHub is asked the board's fields (the look, by the caller), the items
 * its filter says changed since the token's day, and, to find what left the board, how many items
 * it holds; only when that count is lower than what the copy of the token's read and the new items
 * add up to are all item ids walked, slim, to find which left.
 *
 * <p>A delta is never believed on less than the board's own time: the newest time among the items
 * read again must reach the project's time as just read, or an item must have left the board, else
 * the read answers the whole board. The forge client gives no time of an item itself, so an item's
 * time here is the later of its issue's and its field values'.
 */
final class BoardDeltas {

    /** The most references one delta answers as gone; a longer list is answered as a whole. */
    static final int MOST_GONE = 2000;

    /** The nested lists of a slim read, whose items only name themselves and their issues. */
    private static final GitHubGraphQl.ItemLimits SLIM = new GitHubGraphQl.ItemLimits(1, 1, 1, 1);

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
    }

    /**
     * Reads what changed on a board since a token's read.
     *
     * @param call The call.
     * @param key The board read.
     * @param project The board.
     * @param since The token asked with.
     * @param look The board's fields as just read.
     * @param lookAt When they were read.
     * @return The copy holding the delta, or null when the whole board must be answered: no token
     *     of this credential, scope and fields, no copy of the token's read, or a delta that cannot
     *     be believed.
     * @throws ForgeIssuesRefused NoSuchScope for a project GitHub no longer shows, or the error a
     *     failure of GitHub's names.
     */
    BoardCopies.@Nullable Copy read(
            final IssueCall call,
            final BoardChanges.Key key,
            final References.Project project,
            final String since,
            final ProjectFieldsRead look,
            final Instant lookAt) {
        final BoardChanges.@Nullable Since token = changes.since(call, key, since, look);
        if (token == null) {
            ReadFault.Provided.whole("no token of these fields; board " + look.updatedAt());
            return null;
        }
        final BoardCopies.@Nullable Copy base =
                copies.base(
                        call,
                        key.holder(),
                        project,
                        BoardChanges.structureDigest(look),
                        token.readAt());
        if (base == null) {
            ReadFault.Provided.whole(
                    "no copy of the token's read "
                            + token.readAt()
                            + "; board "
                            + look.updatedAt()
                            + "; copies "
                            + copies.describe());
            return null;
        }
        final List<BoardCopies.Laid> laid = copies.laid(base);
        if (copies.laidOnly(base, look) != null) {
            // Nothing but the adapter's own writes moved the board since the token: they are the
            // delta, as read back after them, and GitHub's lagging filter is not asked.
            return copies.deriveLaid(base, look, lookAt, List.of(), Set.of(), Set.of(), laid);
        }
        final BoardCopies.Held held = copies.held(base);
        // A day, not a time, is what GitHub's filter takes, so the day the token's read began on,
        // taken a settling earlier in case its clock ran behind.
        final String query =
                "updated:>="
                        + LocalDate.ofInstant(
                                token.readAt().minus(BoardChanges.SETTLING), ZoneOffset.UTC);
        final List<GitHubGraphQl.ProjectItem> listed = filtered(call, project, query);
        int added = 0;
        for (final GitHubGraphQl.ProjectItem item : listed) {
            if (!held.items().contains(item.id())) {
                added++;
            }
        }
        final int total = total(call, project);
        final int expected = held.items().size() + added;
        final Set<String> removedItems = new HashSet<>();
        final Set<String> removedIssues = new HashSet<>();
        if (total > expected) {
            // An item came that the filter did not show: the filter cannot be trusted here.
            ReadFault.Provided.whole(
                    "count " + total + " above " + held.items().size() + "+" + added);
            return null;
        }
        if (total < expected) {
            final Set<String> nowItems = new HashSet<>();
            final Set<String> nowIssues = new HashSet<>();
            if (!walk(call, project, total, nowItems, nowIssues)) {
                ReadFault.Provided.whole("walk of item ids failed");
                return null;
            }
            removedItems.addAll(held.items());
            removedItems.removeAll(nowItems);
            removedIssues.addAll(held.issues());
            removedIssues.removeAll(nowIssues);
        }
        if (!believed(listed, look, removedItems)
                && !laidReach(laid, look)
                && !stampsExplain(call, project, look, token.readAt(), listed, laid)) {
            ReadFault.Provided.whole(
                    "not believed: board "
                            + look.updatedAt()
                            + ", token "
                            + token.readAt()
                            + ", listed "
                            + listed.size()
                            + ", laid "
                            + laid.stream().map(one -> one.at().toString()).toList());
            return null;
        }
        final List<GitHubGraphQl.ProjectItem> fresher =
                since(
                        fresher(listed, laid),
                        token.readAt().minus(BoardChanges.SETTLING),
                        held.items());
        final List<BoardCopies.Change> changed =
                answer(call, fresher, look, removedItems, removedIssues);
        if (removedIssues.size() > MOST_GONE) {
            ReadFault.Provided.whole("too many gone");
            return null;
        }
        final BoardCopies.@Nullable Copy delta =
                copies.deriveLaid(base, look, lookAt, changed, removedItems, removedIssues, laid);
        if (delta == null) {
            ReadFault.Provided.whole("copy too large");
        }
        return delta;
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
            final List<GitHubGraphQl.ProjectItem> listed,
            final List<BoardCopies.Laid> laid) {
        final Set<String> known = new HashSet<>();
        listed.forEach(item -> known.add(item.id()));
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
                // A change the filter did not list: only a whole answer holds it.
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
     * Leaves out the items the filter listed of issues the adapter's writes laid and that changed
     * no later than the read back after them: GitHub's filter may still show them as before.
     */
    /**
     * The items listed that changed since a time: GitHub's filter takes only a day, so it lists
     * every item changed that day. An item new to the copy, or with a value GitHub gives no time
     * for, is kept, as its time cannot tell it unchanged.
     */
    private static List<GitHubGraphQl.ProjectItem> since(
            final List<GitHubGraphQl.ProjectItem> listed,
            final Instant since,
            final Set<String> held) {
        final List<GitHubGraphQl.ProjectItem> kept = new ArrayList<>();
        for (final GitHubGraphQl.ProjectItem item : listed) {
            if (!held.contains(item.id())
                    || item.issue() == null
                    || untimed(item)
                    || !newest(item).isBefore(since)) {
                kept.add(item);
            }
        }
        return kept;
    }

    private static boolean untimed(final GitHubGraphQl.ProjectItem item) {
        for (final GitHubGraphQl.ItemValue value : item.values()) {
            if (value.updatedAt() == null) {
                return true;
            }
        }
        return false;
    }

    private static List<GitHubGraphQl.ProjectItem> fresher(
            final List<GitHubGraphQl.ProjectItem> listed, final List<BoardCopies.Laid> laid) {
        if (laid.isEmpty()) {
            return listed;
        }
        final Map<String, Instant> laidAt = new HashMap<>();
        laid.forEach(one -> laidAt.put(one.issueId(), one.at()));
        final List<GitHubGraphQl.ProjectItem> kept = new ArrayList<>();
        for (final GitHubGraphQl.ProjectItem item : listed) {
            final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
            final @Nullable Instant at = issue == null ? null : laidAt.get(issue.id());
            if (at == null || newest(item).isAfter(at)) {
                kept.add(item);
            }
        }
        return kept;
    }

    /** Whether the items read again account for the board's time, or one of them left it. */
    private static boolean believed(
            final List<GitHubGraphQl.ProjectItem> listed,
            final ProjectFieldsRead look,
            final Set<String> removedItems) {
        if (!removedItems.isEmpty()) {
            return true;
        }
        for (final GitHubGraphQl.ProjectItem item : listed) {
            if (!newest(item).isBefore(look.updatedAt())) {
                return true;
            }
        }
        return false;
    }

    private static Instant newest(final GitHubGraphQl.ProjectItem item) {
        Instant newest = Instant.EPOCH;
        final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
        if (issue != null) {
            newest = issue.updatedAt();
        }
        for (final GitHubGraphQl.ItemValue value : item.values()) {
            final @Nullable Instant at = value.updatedAt();
            if (at != null && at.isAfter(newest)) {
                newest = at;
            }
        }
        return newest;
    }

    private List<BoardCopies.Change> answer(
            final IssueCall call,
            final List<GitHubGraphQl.ProjectItem> listed,
            final ProjectFieldsRead look,
            final Set<String> removedItems,
            final Set<String> removedIssues) {
        final Map<String, IssueLists.Read> reads = new LinkedHashMap<>();
        final List<BoardCopies.Change> changed = new ArrayList<>();
        for (final GitHubGraphQl.ProjectItem item : listed) {
            final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
            if (issue == null) {
                changed.add(new BoardCopies.Change(item.id(), null, null));
            } else if (!removedIssues.contains(issue.id())) {
                // An issue that left the board after the filtered read is gone, not changed.
                reads.putIfAbsent(
                        issue.id(),
                        new IssueLists.Read(
                                issue,
                                item.id(),
                                item.values(),
                                item.valuesPage(),
                                item.archived()));
            }
        }
        final IssueAnswers.Board board = IssueAnswers.Board.of(look);
        final List<IssueLists.Read> refreshed =
                IssueLists.refresh(
                        call, pace, List.copyOf(reads.values()), look.projectId(), MISSING);
        final List<IssueAnswers.Whole> wholes = IssueLists.whole(call, pace, refreshed, MISSING);
        for (int at = 0; at < wholes.size(); at++) {
            final IssueLists.Read read = refreshed.get(at);
            changed.add(
                    new BoardCopies.Change(
                            read.itemId() == null ? "" : read.itemId(),
                            read.issue().id(),
                            IssueAnswers.answer(call.web(), wholes.get(at), board, null)));
        }
        return changed;
    }

    /** Reads every page of the items GitHub's filter selects. */
    private List<GitHubGraphQl.ProjectItem> filtered(
            final IssueCall call, final References.Project project, final String query) {
        final List<GitHubGraphQl.ProjectItem> listed = new ArrayList<>();
        @Nullable String after = null;
        int size = BoardCopies.ITEM_PAGE;
        int pages = 0;
        while (true) {
            if (++pages > BoardCopies.MOST_ITEM_PAGES) {
                throw IssueCall.unreachable();
            }
            final GitHubGraphQl.ProjectItems answer =
                    items(call, project, after, size, query, null);
            if (answer == null) {
                size = Math.max(1, size / 2);
                continue;
            }
            listed.addAll(answer.items());
            after = BoardCopies.next(answer.pageInfo(), after, answer.items().size());
            if (after == null) {
                return listed;
            }
        }
    }

    /** Asks how many items the board holds, one item's page. */
    private int total(final IssueCall call, final References.Project project) {
        final GitHubGraphQl.ProjectItems answer = items(call, project, null, 1, null, SLIM);
        if (answer == null) {
            throw IssueCall.unreachable();
        }
        return answer.totalCount();
    }

    /**
     * Walks every item of the board, naming only the items and their issues.
     *
     * @return Whether the walk found as many items as GitHub counted.
     */
    private boolean walk(
            final IssueCall call,
            final References.Project project,
            final int total,
            final Set<String> nowItems,
            final Set<String> nowIssues) {
        @Nullable String after = null;
        int size = BoardCopies.ITEM_PAGE;
        int pages = 0;
        while (true) {
            if (++pages > BoardCopies.MOST_ITEM_PAGES) {
                throw IssueCall.unreachable();
            }
            final GitHubGraphQl.ProjectItems answer = items(call, project, after, size, null, SLIM);
            if (answer == null) {
                size = Math.max(1, size / 2);
                continue;
            }
            for (final GitHubGraphQl.ProjectItem item : answer.items()) {
                nowItems.add(item.id());
                if (item.issue() != null) {
                    nowIssues.add(item.issue().id());
                }
            }
            after = BoardCopies.next(answer.pageInfo(), after, answer.items().size());
            if (after == null) {
                return nowItems.size() == total;
            }
        }
    }

    /** One page of items; null when GitHub found it too costly and a smaller one may pass. */
    private GitHubGraphQl.@Nullable ProjectItems items(
            final IssueCall call,
            final References.Project project,
            final @Nullable String after,
            final int first,
            final @Nullable String query,
            final GitHubGraphQl.@Nullable ItemLimits slim) {
        final GitHubGraphQl.ItemLimits limits = slim != null ? slim : IssueLists.ITEM_LIMITS;
        try {
            final GitHubGraphQl.ProjectItems answer =
                    pace.read(
                            call,
                            () ->
                                    call.projects()
                                            .projectItems(
                                                    call.token(),
                                                    project.owner(),
                                                    project.number(),
                                                    after,
                                                    first,
                                                    limits,
                                                    query));
            if (answer.items().size() > first) {
                throw IssueCall.unreachable();
            }
            return answer;
        } catch (final GitHubException e) {
            if (first > 1 && IssueLists.tooCostly(e)) {
                return null;
            }
            throw IssueFailures.of(e, MISSING, false);
        }
    }
}
