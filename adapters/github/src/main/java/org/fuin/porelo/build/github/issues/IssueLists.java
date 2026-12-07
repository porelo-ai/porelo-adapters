package org.fuin.porelo.build.github.issues;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * Reads whole what GitHub's GraphQL reads cut: an issue's labels, sub-issues and blockers and its
 * item's values past their first page, and the reference of each parent named by node id.
 */
final class IssueLists {

    /**
     * The nested lists a page of the board takes at first; GitHub counts every one of them in a
     * page's cost, and the few issues with more are completed apart.
     */
    static final GitHubGraphQl.ItemLimits ITEM_LIMITS =
            new GitHubGraphQl.ItemLimits(10, 20, 10, 30);

    /**
     * The project id an issue read without a board asks with: GitHub names no project so, so the
     * issue reads with no item.
     */
    static final String NO_PROJECT = "no-project";

    /** The most pages of one list read, far above any list GitHub lets an issue hold. */
    static final int MOST_PAGES = 100;

    /** GitHub's words for a query that costs more than it answers. */
    private static final String TOO_COSTLY = "Resource limits for this query exceeded";

    private IssueLists() {}

    /**
     * One issue as a GraphQL read gave it, its lists perhaps cut.
     *
     * @param issue The issue.
     * @param itemId Its item on the board, or null when it has none there.
     * @param values Its item's first values.
     * @param valuesPage Whether more values follow.
     * @param archived Whether its item is archived; null without an item.
     */
    record Read(
            GitHubGraphQl.BoardIssue issue,
            @Nullable String itemId,
            List<GitHubGraphQl.ItemValue> values,
            GitHubGraphQl.PageInfo valuesPage,
            @Nullable Boolean archived) {

        /** Copies the values. */
        Read {
            values = List.copyOf(values);
        }

        /**
         * Takes an issue read by id.
         *
         * @param on The issue with its place on the board.
         * @param archived Whether its item is archived, where another read said; null without an
         *     item.
         * @return It.
         */
        static Read of(final GitHubGraphQl.IssueOnBoard on, final @Nullable Boolean archived) {
            return new Read(on.issue(), on.itemId(), on.values(), on.valuesPage(), archived);
        }

        /** {@return whether a list of it lies past what was read} */
        boolean incomplete() {
            return more(issue.subIssues().pageInfo())
                    || more(issue.blockedBy().pageInfo())
                    || more(issue.labelsPage())
                    || (itemId != null && more(valuesPage));
        }
    }

    /**
     * Answers whether a failure is GitHub's refusal of a query that costs too much, which a smaller
     * one may pass.
     *
     * @param failure What the client threw.
     * @return Whether it is.
     */
    static boolean tooCostly(final GitHubException failure) {
        final String words = failure.getMessage();
        return failure.resourceLimited() || (words != null && words.contains(TOO_COSTLY));
    }

    /**
     * Sends one read and names GitHub's failure as the contract does.
     *
     * @param call The call it is made for, whose instance and token the pace holds apart.
     * @param pace The pace.
     * @param read The request.
     * @param missing What GitHub not finding it means.
     * @param <T> What it answers.
     * @return Its answer.
     */
    static <T> T read(
            final IssueCall call,
            final Pace pace,
            final Supplier<T> read,
            final ForgeIssuesRefused.Reason missing) {
        try {
            return pace.read(call, read);
        } catch (final GitHubException e) {
            throw IssueFailures.of(e, missing, false);
        }
    }

    /**
     * Reads again by id the issues whose lists a page cut, so each comes with GitHub's larger
     * lists; an issue whose item is gone from the board meanwhile is left out.
     *
     * @param call The call.
     * @param pace The pace.
     * @param reads The issues as read, in order.
     * @param projectId The board's project.
     * @param missing What GitHub not finding what was asked means.
     * @return The issues, the incomplete ones read again, in order.
     */
    static List<Read> refresh(
            final IssueCall call,
            final Pace pace,
            final List<Read> reads,
            final String projectId,
            final ForgeIssuesRefused.Reason missing) {
        final List<String> ids = new ArrayList<>();
        for (final Read read : reads) {
            if (read.incomplete() && !ids.contains(read.issue().id())) {
                ids.add(read.issue().id());
            }
        }
        final Map<String, GitHubGraphQl.@Nullable IssueOnBoard> again =
                byId(call, pace, ids, projectId, missing);
        final List<Read> refreshed = new ArrayList<>();
        for (final Read read : reads) {
            if (!again.containsKey(read.issue().id())) {
                refreshed.add(read);
                continue;
            }
            final GitHubGraphQl.IssueOnBoard on = again.get(read.issue().id());
            if (on != null && on.itemId() != null && on.itemId().equals(read.itemId())) {
                // Only the page of items tells whether an item is archived.
                refreshed.add(Read.of(on, read.archived()));
            }
        }
        return refreshed;
    }

    /**
     * Reads issues by node id in reads of at most a hundred, a read GitHub finds too costly asked
     * again smaller.
     *
     * @param call The call.
     * @param pace The pace.
     * @param ids The issues' node ids, distinct.
     * @param projectId The project whose items they are read with.
     * @param missing What GitHub not finding what was asked means.
     * @return Each id's issue, null where GitHub shows none.
     */
    static Map<String, GitHubGraphQl.@Nullable IssueOnBoard> byId(
            final IssueCall call,
            final Pace pace,
            final List<String> ids,
            final String projectId,
            final ForgeIssuesRefused.Reason missing) {
        final Map<String, GitHubGraphQl.@Nullable IssueOnBoard> read = new LinkedHashMap<>();
        int size = GitHubGraphQl.MAX_ISSUES;
        for (int from = 0; from < ids.size(); ) {
            final List<String> chunk =
                    List.copyOf(ids.subList(from, Math.min(ids.size(), from + size)));
            final GitHubGraphQl.IssueBoard answer;
            try {
                answer =
                        pace.read(
                                call,
                                () -> call.projects().issueBoard(call.token(), chunk, projectId));
            } catch (final GitHubException e) {
                if (chunk.size() > 1 && tooCostly(e)) {
                    size = Math.max(1, chunk.size() / 2);
                    continue;
                }
                throw IssueFailures.of(e, missing, false);
            }
            if (answer.issues().size() != chunk.size()) {
                throw IssueCall.unreachable();
            }
            for (int at = 0; at < chunk.size(); at++) {
                read.put(chunk.get(at), answer.issues().get(at));
            }
            from += chunk.size();
        }
        return read;
    }

    /**
     * Reads every list of the issues whole and names each one's parent by its reference.
     *
     * @param call The call.
     * @param pace The pace.
     * @param reads The issues.
     * @param projectId The project a parent is read with.
     * @param missing What GitHub not finding what was asked means.
     * @return The issues whole, in order.
     */
    static List<IssueAnswers.Whole> whole(
            final IssueCall call,
            final Pace pace,
            final List<Read> reads,
            final String projectId,
            final ForgeIssuesRefused.Reason missing) {
        final Map<String, String> known = new LinkedHashMap<>();
        final List<Lists> lists = new ArrayList<>();
        for (final Read read : reads) {
            final Lists whole = lists(call, pace, read, missing);
            lists.add(whole);
            final GitHubGraphQl.BoardIssue issue = read.issue();
            known.put(issue.id(), IssueAnswers.reference(issue.repository(), issue.number()));
            for (final List<GitHubGraphQl.IssueRef> refs :
                    List.of(whole.children, whole.blockedBy)) {
                refs.forEach(
                        ref ->
                                known.put(
                                        ref.id(),
                                        IssueAnswers.reference(ref.repository(), ref.number())));
            }
        }
        final Set<String> parents = new LinkedHashSet<>();
        for (final Read read : reads) {
            final String parent = read.issue().parentId();
            if (parent != null && !known.containsKey(parent)) {
                parents.add(parent);
            }
        }
        byId(call, pace, List.copyOf(parents), projectId, missing)
                .forEach(
                        (id, on) -> {
                            if (on != null) {
                                known.put(
                                        id,
                                        IssueAnswers.reference(
                                                on.issue().repository(), on.issue().number()));
                            }
                        });
        final List<IssueAnswers.Whole> wholes = new ArrayList<>();
        for (int at = 0; at < reads.size(); at++) {
            final Read read = reads.get(at);
            final Lists whole = lists.get(at);
            final String parent = read.issue().parentId();
            wholes.add(
                    new IssueAnswers.Whole(
                            read.issue(),
                            whole.labels,
                            whole.children,
                            whole.blockedBy,
                            whole.values,
                            // A parent the token may not see is left out, as GitHub shows none.
                            parent == null ? null : known.get(parent),
                            read.itemId() == null ? null : read.archived()));
        }
        return wholes;
    }

    private record Lists(
            List<String> labels,
            List<GitHubGraphQl.IssueRef> children,
            List<GitHubGraphQl.IssueRef> blockedBy,
            List<GitHubGraphQl.ItemValue> values) {}

    private static Lists lists(
            final IssueCall call,
            final Pace pace,
            final Read read,
            final ForgeIssuesRefused.Reason missing) {
        final GitHubGraphQl.BoardIssue issue = read.issue();
        final String token = call.token();
        final List<String> labels =
                rest(
                        issue.labels(),
                        issue.labelsPage(),
                        after ->
                                read(
                                        call,
                                        pace,
                                        () -> call.projects().issueLabels(token, issue.id(), after),
                                        missing));
        final List<GitHubGraphQl.IssueRef> children =
                rest(
                        issue.subIssues().nodes(),
                        issue.subIssues().pageInfo(),
                        after ->
                                read(
                                        call,
                                        pace,
                                        () ->
                                                call.projects()
                                                        .issueSubIssues(token, issue.id(), after),
                                        missing));
        final List<GitHubGraphQl.IssueRef> blockedBy =
                rest(
                        issue.blockedBy().nodes(),
                        issue.blockedBy().pageInfo(),
                        after ->
                                read(
                                        call,
                                        pace,
                                        () ->
                                                call.projects()
                                                        .issueBlockedBy(token, issue.id(), after),
                                        missing));
        final String itemId = read.itemId();
        final List<GitHubGraphQl.ItemValue> values =
                itemId == null
                        ? List.of()
                        : rest(
                                read.values(),
                                read.valuesPage(),
                                after ->
                                        read(
                                                call,
                                                pace,
                                                () ->
                                                        call.projects()
                                                                .itemValues(token, itemId, after),
                                                missing));
        return new Lists(labels, children, blockedBy, values);
    }

    private static <T> List<T> rest(
            final List<T> first,
            final GitHubGraphQl.PageInfo page,
            final Function<String, GitHubGraphQl.ListPage<T>> next) {
        final List<T> whole = new ArrayList<>(first);
        final Set<String> cursors = new HashSet<>();
        GitHubGraphQl.PageInfo info = page;
        for (int pages = 0; more(info); pages++) {
            final String after = info.endCursor();
            if (after == null || !cursors.add(after) || pages >= MOST_PAGES) {
                // A list without a way on, or one that turns in a circle, is GitHub's fault.
                throw IssueCall.unreachable();
            }
            final GitHubGraphQl.ListPage<T> answer = next.apply(after);
            whole.addAll(answer.nodes());
            info = answer.pageInfo();
        }
        return whole;
    }

    private static boolean more(final GitHubGraphQl.PageInfo page) {
        return Boolean.TRUE.equals(page.hasNextPage());
    }
}
