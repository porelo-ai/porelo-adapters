package org.fuin.porelo.build.github;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.GraphQlCost;
import org.jspecify.annotations.Nullable;

/**
 * A hand-written fake of the forge client's GraphQL interface of issues and projects: it answers
 * what a test scripted and records each call asked of it. It knows no query, URL or JSON.
 */
public final class FakeGitHubProjects implements GitHubProjects {

    private final FakeGitHub.Guard guard;

    /** The deadlines set with {@link #within}, in order. */
    public final List<Instant> deadlines = new ArrayList<>();

    /** Every scripted call asked, in order, as the REST fake records its calls. */
    public final List<FakeGitHub.Call> calls = new ArrayList<>();

    /** Failures to throw, by method; a method listed throws on every call. */
    public final Map<String, GitHubException> failing = new HashMap<>();

    /** Failures to throw once, by method, before the method answers. */
    public final Map<String, GitHubException> failingOnce = new HashMap<>();

    /** Methods whose every part GitHub refuses inside an answered batch. */
    public final Set<String> refusingParts = new HashSet<>();

    /**
     * Answers a batch method gives once, by method, in place of its own: a part refused for the
     * rate limit, a count of parts other than asked and the like.
     */
    public final Map<String, Batch<String>> batchesOnce = new HashMap<>();

    /**
     * Returns the calls of one method.
     *
     * @param method The method's name.
     * @return Them, in order.
     */
    public List<FakeGitHub.Call> calls(final String method) {
        return calls.stream().filter(call -> call.method().equals(method)).toList();
    }

    /**
     * Runs once a call is recorded, before it answers or fails, outside the fake's lock, with the
     * call; null for nothing.
     */
    public volatile @Nullable Consumer<FakeGitHub.Call> beforeAnswer;

    /** The calls that change GitHub. */
    private static final Set<String> WRITES =
            Set.of(
                    "changeIssues",
                    "changeIssuesReadBack",
                    "setFieldValues",
                    "addProjectItems",
                    "deleteProjectItems",
                    "closeIssues",
                    "reopenIssues");

    private void asked(final String method, final String token, final @Nullable Object... args) {
        final FakeGitHub.Call call =
                new FakeGitHub.Call(method, token, "", "", Arrays.asList(args));
        synchronized (this) {
            calls.add(call);
            reads.add(new Read(method, token, Arrays.asList(args)));
            guard.check(token, "", "");
            if (WRITES.contains(method)) {
                FakedCase.wrote("changeIssue");
            }
        }
        final @Nullable Consumer<FakeGitHub.Call> hook = beforeAnswer;
        if (hook != null) {
            hook.accept(call);
        }
        failIfScripted(method);
    }

    private synchronized void failIfScripted(final String method) {
        final GitHubException readOnce = readFailingOnce.remove(method);
        if (readOnce != null) {
            throw readOnce;
        }
        final GitHubException once = failingOnce.remove(method);
        if (once != null) {
            throw once;
        }
        final GitHubException always = failing.get(method);
        if (always != null) {
            throw always;
        }
    }

    private Batch<String> answered(final String method, final List<String> saved) {
        final Batch<String> scripted = batchesOnce.remove(method);
        if (scripted != null) {
            return scripted;
        }
        final List<Batch.Outcome<String>> outcomes = new ArrayList<>();
        for (final String value : saved) {
            outcomes.add(
                    refusingParts.contains(method)
                            ? Batch.Outcome.refused("refused by the fake")
                            : Batch.Outcome.of(value));
        }
        return new Batch<>(outcomes, null, Duration.ofSeconds(1));
    }

    private static <T> Batch<T> batch(final List<Batch.Outcome<T>> outcomes) {
        return new Batch<>(outcomes, null, Duration.ofSeconds(1));
    }

    /**
     * One read of issues and projects asked of the fake.
     *
     * @param method The interface's method.
     * @param token The token it carried.
     * @param arguments The further arguments, in order.
     */
    public record Read(String method, String token, List<@Nullable Object> arguments) {}

    /** Every read of issues and projects asked, in order. */
    public final List<Read> reads = new ArrayList<>();

    /** Failures to throw once, by method, before the method answers a read. */
    public final Map<String, GitHubException> readFailingOnce = new HashMap<>();

    /** What a read costs, as GitHub tells it. */
    public static final GraphQlCost COST = new GraphQlCost(1, 4999, Instant.EPOCH);

    /** The projects' fields, one page each, by {@code org/number}. */
    public final Map<String, GitHubGraphQl.ProjectFields> projects = new HashMap<>();

    /** The projects' items, by {@code org/number}; paged by the size asked. */
    public final Map<String, List<GitHubGraphQl.ProjectItem>> items = new HashMap<>();

    /** The most items a page may ask before GitHub finds it too costly. */
    public int mostItemsPerPage = GitHubGraphQl.MAX_ITEMS;

    /**
     * A cursor every page of items answers with more to follow, as a GitHub that loops; null for
     * none.
     */
    public @Nullable String stuckCursor;

    /** The most issues a read by id may ask before GitHub finds it too costly. */
    public int mostIssuesPerRead = GitHubGraphQl.MAX_ISSUES;

    /** Issues read by id, by {@code projectId issueId}; one missing reads as null. */
    public final Map<String, GitHubGraphQl.IssueOnBoard> onBoard = new HashMap<>();

    /** The rest of issues' labels, by {@code issueId after}. */
    public final Map<String, GitHubGraphQl.ListPage<String>> labelPages = new HashMap<>();

    /** The rest of issues' sub-issues, by {@code issueId after}. */
    public final Map<String, GitHubGraphQl.ListPage<GitHubGraphQl.IssueRef>> subIssuePages =
            new HashMap<>();

    /** The rest of the issues' blockers, by {@code issueId after}. */
    public final Map<String, GitHubGraphQl.ListPage<GitHubGraphQl.IssueRef>> blockerPages =
            new HashMap<>();

    /** The rest of items' values, by {@code itemId after}. */
    public final Map<String, GitHubGraphQl.ListPage<GitHubGraphQl.ItemValue>> valuePages =
            new HashMap<>();

    /** Forgets the reads so far, so a test counts only what follows. */
    public synchronized void forgetReads() {
        reads.clear();
    }

    /**
     * Returns the reads of one method.
     *
     * @param method The method's name.
     * @return Them, in order.
     */
    public synchronized List<Read> reads(final String method) {
        return reads.stream().filter(read -> read.method().equals(method)).toList();
    }

    private static GitHubException missing() {
        return GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null);
    }

    /**
     * Constructor.
     *
     * @param guard What every call must carry, shared with the scene's REST fake.
     */
    public FakeGitHubProjects(final FakeGitHub.Guard guard) {
        this.guard = guard;
    }

    /** {@return the guard every call must pass} */
    public FakeGitHub.Guard guard() {
        return guard;
    }

    @Override
    public GitHubProjects within(final Instant deadline) {
        deadlines.add(deadline);
        return this;
    }

    @Override
    public GitHubProjects withMostAnswerBytes(final int mostAnswerBytes) {
        return this;
    }

    /**
     * The pages of the project's fields, in order: the first answers no cursor, each further one
     * the cursor {@code p<index>}; a project named in {@link #projects} answers its one page.
     */
    public final List<GitHubGraphQl.ProjectFields> fieldPages = new ArrayList<>();

    @Override
    public GitHubGraphQl.ProjectFields projectFields(
            final String token,
            final String org,
            final int projectNumber,
            final @Nullable String after) {
        asked("projectFields", token, org, projectNumber, after);
        final GitHubGraphQl.ProjectFields named = projects.get(org + "/" + projectNumber);
        if (named != null) {
            return named;
        }
        final int index = after == null ? 0 : Integer.parseInt(after.substring(1));
        if (index >= fieldPages.size()) {
            throw GitHubException.of(FailureKind.NOT_FOUND, "Could not resolve to a project", null);
        }
        return fieldPages.get(index);
    }

    /** Not scripted in this fake yet: the part that needs it scripts it. */
    @Override
    public GitHubGraphQl.ProjectItems projectItems(
            final String a0, final String a1, final int a2, final String a3) {
        throw new UnsupportedOperationException("projectItems is not scripted in this fake");
    }

    /** Not scripted in this fake yet: the part that needs it scripts it. */
    @Override
    public GitHubGraphQl.ProjectItems projectItems(
            final String a0, final String a1, final int a2, final String a3, final int a4) {
        throw new UnsupportedOperationException("projectItems is not scripted in this fake");
    }

    /** The time of each item as GitHub shows it, by item id; an item not named is at the epoch. */
    public final Map<String, Instant> itemTimes = new HashMap<>();

    /**
     * Reads a page of the stamps of the items of {@link #items} GitHub's filter selects, as {@link
     * #selected} tells; each cursor counts places in the items asked for.
     */
    @Override
    public GitHubGraphQl.ItemStamps projectItemStamps(
            final String token,
            final String org,
            final int number,
            final @Nullable String after,
            final int first,
            final @Nullable String query,
            final boolean relations) {
        asked("projectItemStamps", token, org, number, after, first, query);
        if (first > mostItemsPerPage) {
            throw GitHubException.of(
                    FailureKind.REFUSED, "Resource limits for this query exceeded", null);
        }
        final List<GitHubGraphQl.ProjectItem> board = items.get(org + "/" + number);
        if (board == null) {
            throw missing();
        }
        final List<GitHubGraphQl.ProjectItem> all = selected(board, query);
        final int from =
                after == null || !after.startsWith("i") ? 0 : Integer.parseInt(after.substring(1));
        final int to = Math.min(all.size(), from + first);
        final boolean more = to < all.size();
        final List<GitHubGraphQl.ItemStamp> stamps = new ArrayList<>();
        final List<GitHubGraphQl.ProjectItem> page = new ArrayList<>(all.subList(from, to));
        if (!more) {
            // An item moved while the pages were walked shows again on a later page.
            all.stream()
                    .filter(item -> movedDuringTheWalk.containsKey(item.id()))
                    .forEach(page::add);
        }
        final Set<String> shown = new HashSet<>();
        for (final GitHubGraphQl.ProjectItem item : page) {
            final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
            final Instant time =
                    shown.add(item.id())
                            ? itemTimes.getOrDefault(item.id(), Instant.EPOCH)
                            : movedDuringTheWalk.getOrDefault(item.id(), Instant.EPOCH);
            stamps.add(
                    issue == null
                            ? new GitHubGraphQl.ItemStamp(
                                    item.id(), item.archived(), time, null, null, null, null)
                            : new GitHubGraphQl.ItemStamp(
                                    item.id(),
                                    item.archived(),
                                    time,
                                    issue.id(),
                                    issue.updatedAt(),
                                    issue.subIssues(),
                                    issue.blockedBy()));
        }
        return new GitHubGraphQl.ItemStamps(
                stamps, new GitHubGraphQl.PageInfo(more, more ? "i" + to : null), COST, all.size());
    }

    /**
     * Items the times' read shows a second time on its last page, as GitHub does for an item moved
     * while the pages are walked, by item id with the time the second showing carries.
     */
    public final Map<String, Instant> movedDuringTheWalk = new HashMap<>();

    /**
     * The time each item last changed, by item id; an item named here is filtered by it, one not
     * named by the later of its issue's and its values' times.
     */
    public final Map<String, Instant> itemUpdatedAt = new HashMap<>();

    private Instant updatedAt(final GitHubGraphQl.ProjectItem item) {
        final @Nullable Instant named = itemUpdatedAt.get(item.id());
        if (named != null) {
            return named;
        }
        Instant newest = item.issue() == null ? Instant.EPOCH : item.issue().updatedAt();
        for (final GitHubGraphQl.ItemValue value : item.values()) {
            if (value.updatedAt() != null && value.updatedAt().isAfter(newest)) {
                newest = value.updatedAt();
            }
        }
        return newest;
    }

    /** The ids of the items no filtered read selects, as a filter that lags would miss them. */
    public final Set<String> missedByFilters = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * {@return the items GitHub's filter selects: every item for none; else those every term
     * selects, as GitHub combines them, each {@code updated:} with {@code >=} or {@code <} before a
     * day, {@code repo:} with repositories joined by commas, or {@code -repo:} for every item of
     * none of them; a term it does not understand selects nothing}
     */
    private List<GitHubGraphQl.ProjectItem> selected(
            final List<GitHubGraphQl.ProjectItem> board, final @Nullable String query) {
        if (query == null) {
            return board;
        }
        List<GitHubGraphQl.ProjectItem> left =
                board.stream().filter(item -> !missedByFilters.contains(item.id())).toList();
        for (final String term : query.trim().split("\\s+")) {
            left = left.stream().filter(item -> selects(term, item)).toList();
        }
        return left;
    }

    private boolean selects(final String term, final GitHubGraphQl.ProjectItem item) {
        if (term.startsWith("updated:>=") || term.startsWith("updated:<")) {
            final boolean since = term.startsWith("updated:>=");
            final Instant day =
                    java.time.LocalDate.parse(term.substring(since ? 10 : 9))
                            .atStartOfDay(java.time.ZoneOffset.UTC)
                            .toInstant();
            return since ? !updatedAt(item).isBefore(day) : updatedAt(item).isBefore(day);
        }
        final boolean negated = term.startsWith("-repo:");
        if (negated || term.startsWith("repo:")) {
            final List<String> named = List.of(term.substring(negated ? 6 : 5).split(","));
            final boolean in = item.issue() != null && named.contains(item.issue().repository());
            return negated ? item.issue() != null && !in : in;
        }
        return false;
    }

    /**
     * A refusal the next page asked by a {@code repo:} query throws once, as GitHub's secondary
     * rate limit; null for none.
     */
    public volatile @Nullable GitHubException partRefusedOnce;

    @Override
    public GitHubGraphQl.ProjectItems projectItems(
            final String token,
            final String org,
            final int number,
            final @Nullable String after,
            final int first,
            final GitHubGraphQl.ItemLimits limits) {
        return projectItems(token, org, number, after, first, limits, null);
    }

    /** Not scripted in this fake: the adapter asks with its item limits. */
    @Override
    public GitHubGraphQl.ProjectItems projectItems(
            final String a0,
            final String a1,
            final int a2,
            final @Nullable String a3,
            final int a4,
            final @Nullable String a5) {
        throw new UnsupportedOperationException("projectItems is not scripted in this fake");
    }

    /**
     * Reads a page of the items GitHub's filter selects, as {@link #selected} tells; each cursor
     * counts places in the items asked for.
     */
    @Override
    public GitHubGraphQl.ProjectItems projectItems(
            final String token,
            final String org,
            final int number,
            final @Nullable String after,
            final int first,
            final GitHubGraphQl.ItemLimits limits,
            final @Nullable String query) {
        return itemPage("projectItems", token, org, number, after, first, limits, query);
    }

    /**
     * Reads a page of the items as {@link #projectItems} does, each naming its issue by id and
     * repository alone.
     */
    @Override
    public GitHubGraphQl.ProjectItemValues projectItemValues(
            final String token,
            final String org,
            final int number,
            final @Nullable String after,
            final int first,
            final int fieldValues,
            final @Nullable String query) {
        final GitHubGraphQl.ProjectItems page =
                itemPage(
                        "projectItemValues",
                        token,
                        org,
                        number,
                        after,
                        first,
                        new GitHubGraphQl.ItemLimits(1, 1, 1, fieldValues),
                        query);
        final List<GitHubGraphQl.ItemValues> items = new ArrayList<>();
        for (final GitHubGraphQl.ProjectItem item : page.items()) {
            final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
            items.add(
                    new GitHubGraphQl.ItemValues(
                            item.id(),
                            item.archived(),
                            item.updatedAt(),
                            issue == null ? null : issue.id(),
                            issue == null ? null : issue.repository(),
                            item.values(),
                            item.valuesPage()));
        }
        return new GitHubGraphQl.ProjectItemValues(
                items, page.pageInfo(), page.cost(), page.totalCount());
    }

    private GitHubGraphQl.ProjectItems itemPage(
            final String method,
            final String token,
            final String org,
            final int number,
            final @Nullable String after,
            final int first,
            final GitHubGraphQl.ItemLimits limits,
            final @Nullable String query) {
        if (query == null) {
            asked(method, token, org, number, after, first);
        } else {
            asked(method, token, org, number, after, first, query);
            final GitHubException refused = partRefusedOnce;
            if (refused != null) {
                synchronized (this) {
                    if (partRefusedOnce == refused) {
                        partRefusedOnce = null;
                        throw refused;
                    }
                }
            }
        }
        if (first > mostItemsPerPage) {
            throw GitHubException.of(
                    FailureKind.REFUSED, "Resource limits for this query exceeded", null);
        }
        final List<GitHubGraphQl.ProjectItem> board = items.get(org + "/" + number);
        if (board == null) {
            throw missing();
        }
        final List<GitHubGraphQl.ProjectItem> all = selected(board, query);
        final int from =
                after == null || !after.startsWith("i") ? 0 : Integer.parseInt(after.substring(1));
        final int to = Math.min(all.size(), from + first);
        final boolean more = to < all.size() || stuckCursor != null;
        final String next = stuckCursor != null ? stuckCursor : "i" + to;
        final GitHubGraphQl.ProjectItems page =
                new GitHubGraphQl.ProjectItems(
                        all.subList(from, to).stream().map(item -> limited(item, limits)).toList(),
                        new GitHubGraphQl.PageInfo(more, more ? next : null),
                        COST,
                        all.size());
        final @Nullable Consumer<@Nullable String> answered = afterItemPage;
        if (answered != null) {
            answered.accept(after);
        }
        return page;
    }

    /**
     * {@return an item as a page asked with the limits given shows it: its issue's sub-issues and
     * blockers cut to their first page, with a cursor when more follow}
     */
    private static GitHubGraphQl.ProjectItem limited(
            final GitHubGraphQl.ProjectItem item, final GitHubGraphQl.ItemLimits limits) {
        final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
        if (issue == null) {
            return item;
        }
        return new GitHubGraphQl.ProjectItem(
                item.id(),
                item.archived(),
                item.updatedAt(),
                new GitHubGraphQl.BoardIssue(
                        issue.id(),
                        issue.databaseId(),
                        issue.number(),
                        issue.title(),
                        issue.body(),
                        issue.state(),
                        issue.stateReason(),
                        issue.updatedAt(),
                        issue.repository(),
                        issue.labels(),
                        issue.parent(),
                        firstPage(issue.subIssues(), limits.subIssues()),
                        firstPage(issue.blockedBy(), limits.blockedBy()),
                        issue.labelsPage(),
                        issue.issueType(),
                        issue.closedAt(),
                        issue.fieldOptions(),
                        issue.labelCount(),
                        issue.assignees(),
                        issue.author(),
                        issue.authorAssociation()),
                item.values(),
                item.valuesPage(),
                item.valueCount());
    }

    private static GitHubGraphQl.IssueRefs firstPage(
            final GitHubGraphQl.IssueRefs refs, final int most) {
        if (refs.nodes().size() <= most) {
            return refs;
        }
        return new GitHubGraphQl.IssueRefs(
                refs.nodes().subList(0, most),
                new GitHubGraphQl.PageInfo(true, "r" + most),
                refs.totalCount());
    }

    /**
     * Runs once an item page's answer stands, before it is returned, with the cursor the page was
     * asked after, null for a first page; null for nothing.
     */
    public volatile @Nullable Consumer<@Nullable String> afterItemPage;

    @Override
    public GitHubGraphQl.IssueBoard issueBoard(
            final String token, final List<String> issueIds, final String projectId) {
        asked("issueBoard", token, List.copyOf(issueIds), projectId);
        if (issueIds.size() > mostIssuesPerRead) {
            throw GitHubException.of(
                    FailureKind.REFUSED, "Resource limits for this query exceeded", null);
        }
        final List<GitHubGraphQl.@Nullable IssueOnBoard> read = new ArrayList<>();
        for (final String id : issueIds) {
            final GitHubGraphQl.IssueOnBoard onThisBoard = onBoard.get(projectId + " " + id);
            read.add(onThisBoard != null ? onThisBoard : onBoard.getOrDefault(id, listed(id)));
        }
        return new GitHubGraphQl.IssueBoard(read, COST);
    }

    /** The issue as {@link #items} lists it, with its item; null where no item holds it. */
    private GitHubGraphQl.@Nullable IssueOnBoard listed(final String id) {
        for (final List<GitHubGraphQl.ProjectItem> board : items.values()) {
            for (final GitHubGraphQl.ProjectItem item : board) {
                final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
                if (issue != null && issue.id().equals(id)) {
                    return new GitHubGraphQl.IssueOnBoard(
                            issue,
                            item.id(),
                            item.values(),
                            item.valuesPage(),
                            item.valueCount(),
                            item.archived());
                }
            }
        }
        return null;
    }

    /**
     * Issues read by number, by {@code owner/repository#number}; one missing, or a pull request's
     * number, reads as null.
     */
    public final Map<String, GitHubGraphQl.IssueOnBoard> byNumber = new HashMap<>();

    @Override
    public GitHubGraphQl.IssueBoard issueBoardByNumber(
            final String token,
            final List<GitHubGraphQl.IssueNumber> issues,
            final String projectId) {
        asked("issueBoardByNumber", token, List.copyOf(issues), projectId);
        if (issues.size() > mostIssuesPerRead) {
            throw GitHubException.of(
                    FailureKind.REFUSED, "Resource limits for this query exceeded", null);
        }
        final List<GitHubGraphQl.@Nullable IssueOnBoard> read = new ArrayList<>();
        for (final GitHubGraphQl.IssueNumber issue : issues) {
            read.add(byNumber.get(issue.owner() + "/" + issue.repository() + "#" + issue.number()));
        }
        return new GitHubGraphQl.IssueBoard(read, COST);
    }

    /** Answers each issue added with the item id {@code PVTI_<issue id>}. */
    @Override
    public Batch<String> addProjectItems(
            final String token, final String projectId, final List<String> contentIds) {
        asked("addProjectItems", token, projectId, List.copyOf(contentIds));
        return answered("addProjectItems", contentIds.stream().map(id -> "PVTI_" + id).toList());
    }

    /** Answers each item deleted with its own id, unless the parts are scripted otherwise. */
    @Override
    public Batch<String> deleteProjectItems(
            final String token, final String projectId, final List<String> itemIds) {
        asked("deleteProjectItems", token, projectId, List.copyOf(itemIds));
        return answered("deleteProjectItems", List.copyOf(itemIds));
    }

    /** The field ids whose values GitHub refuses as a batch's part. */
    public final Set<String> refusedFieldIds = new HashSet<>();

    /** Whether a batch of field values is answered without the outcome of its last value. */
    public boolean droppingLastFieldOutcome;

    @Override
    public Batch<String> setFieldValues(
            final String token,
            final String projectId,
            final List<GitHubGraphQl.FieldValue> values) {
        asked("setFieldValues", token, projectId, List.copyOf(values));
        final Batch<String> scripted = batchesOnce.remove("setFieldValues");
        if (scripted != null) {
            return scripted;
        }
        final List<GitHubGraphQl.FieldValue> answered =
                droppingLastFieldOutcome && !values.isEmpty()
                        ? values.subList(0, values.size() - 1)
                        : values;
        return batch(
                answered.stream()
                        .map(
                                value ->
                                        refusingParts.contains("setFieldValues")
                                                        || refusedFieldIds.contains(value.fieldId())
                                                ? Batch.Outcome.<String>refused(
                                                        "refused by the fake")
                                                : Batch.Outcome.of(value.itemId()))
                        .toList());
    }

    /** Not scripted in this fake yet: the part that needs it scripts it. */
    @Override
    public Batch<String> changeItems(
            final String a0, final String a1, final List<GitHubGraphQl.ItemChange> a2) {
        throw new UnsupportedOperationException("changeItems is not scripted in this fake");
    }

    /** Not scripted in this fake yet: the part that needs it scripts it. */
    @Override
    public GitHubGraphQl.FieldOptions setFieldOptions(
            final String a0, final String a1, final List<GitHubGraphQl.NewOption> a2) {
        throw new UnsupportedOperationException("setFieldOptions is not scripted in this fake");
    }

    /** Not scripted in this fake yet: the part that needs it scripts it. */
    @Override
    public GitHubGraphQl.StatusChanges statusChanges(
            final String a0, final String a1, final String a2) {
        throw new UnsupportedOperationException("statusChanges is not scripted in this fake");
    }

    @Override
    public GitHubGraphQl.ListPage<String> issueLabels(
            final String token, final String id, final @Nullable String after) {
        asked("issueLabels", token, id, after);
        final GitHubGraphQl.ListPage<String> page = labelPages.get(id + " " + after);
        if (page == null) {
            throw missing();
        }
        return page;
    }

    @Override
    public GitHubGraphQl.ListPage<GitHubGraphQl.IssueRef> issueSubIssues(
            final String token, final String id, final @Nullable String after) {
        asked("issueSubIssues", token, id, after);
        final GitHubGraphQl.ListPage<GitHubGraphQl.IssueRef> page =
                subIssuePages.get(id + " " + after);
        if (page == null) {
            throw missing();
        }
        return page;
    }

    @Override
    public GitHubGraphQl.ListPage<GitHubGraphQl.IssueRef> issueBlockedBy(
            final String token, final String id, final @Nullable String after) {
        asked("issueBlockedBy", token, id, after);
        final GitHubGraphQl.ListPage<GitHubGraphQl.IssueRef> page =
                blockerPages.get(id + " " + after);
        if (page == null) {
            throw missing();
        }
        return page;
    }

    @Override
    public GitHubGraphQl.ListPage<GitHubGraphQl.ItemValue> itemValues(
            final String token, final String id, final @Nullable String after) {
        asked("itemValues", token, id, after);
        final GitHubGraphQl.ListPage<GitHubGraphQl.ItemValue> page =
                valuePages.get(id + " " + after);
        if (page == null) {
            throw missing();
        }
        return page;
    }

    /** Not scripted in this fake yet: the part that needs it scripts it. */
    @Override
    public Batch<GitHubGraphQl.CreatedIssue> createIssues(
            final String a0, final List<GitHubGraphQl.NewIssue> a1) {
        throw new UnsupportedOperationException("createIssues is not scripted in this fake");
    }

    /** Answers each issue closed as saved, unless the parts are scripted otherwise. */
    @Override
    public Batch<String> closeIssues(
            final String token, final List<GitHubGraphQl.IssueClose> closes) {
        asked("closeIssues", token, closes);
        return answered(
                "closeIssues", closes.stream().map(GitHubGraphQl.IssueClose::issueId).toList());
    }

    /** Answers each issue reopened as saved, unless the parts are scripted otherwise. */
    @Override
    public Batch<String> reopenIssues(final String token, final List<String> issueIds) {
        asked("reopenIssues", token, issueIds);
        return answered("reopenIssues", List.copyOf(issueIds));
    }

    /** Not scripted in this fake yet: the part that needs it scripts it. */
    @Override
    public Batch<String> addComments(final String a0, final List<GitHubGraphQl.NewComment> a1) {
        throw new UnsupportedOperationException("addComments is not scripted in this fake");
    }

    /** Not scripted in this fake yet: the part that needs it scripts it. */
    @Override
    public Map<String, List<GitHubGraphQl.IssueComment>> issueComments(
            final String a0, final List<String> a1) {
        throw new UnsupportedOperationException("issueComments is not scripted in this fake");
    }

    /**
     * How the next {@code changeIssues} calls answer, one function per call, in order; with none
     * left, every change is saved with no value.
     */
    public final java.util.Deque<
                    java.util.function.Function<List<GitHubGraphQl.ItemChange>, Batch<String>>>
            changeAnswers = new java.util.ArrayDeque<>();

    @Override
    public Batch<String> changeIssues(
            final String token,
            final String projectId,
            final List<GitHubGraphQl.ItemChange> changes) {
        asked("changeIssues", token, projectId, List.copyOf(changes));
        final var answer = changeAnswers.poll();
        if (answer != null) {
            return answer.apply(changes);
        }
        final List<Batch.Outcome<String>> outcomes = new ArrayList<>();
        for (int i = 0; i < changes.size(); i++) {
            outcomes.add(Batch.Outcome.of(""));
        }
        return new Batch<>(outcomes, null, Duration.ofSeconds(1));
    }

    /** The node ids of each repository's open issues, keyed {@code owner/name}. */
    public final Map<String, List<String>> openIds = new HashMap<>();

    @Override
    public GitHubGraphQl.OpenIssueIds openIssueIds(
            final String token,
            final String repository,
            final @Nullable String after,
            final int first) {
        asked("openIssueIds", token, repository, after, first);
        final List<String> ids = openIds.get(repository);
        if (ids == null) {
            throw missing();
        }
        return new GitHubGraphQl.OpenIssueIds(
                ids, ids.size(), new GitHubGraphQl.PageInfo(false, null), COST);
    }

    /** How the next {@code look} calls answer, one function per call, in order. */
    public final java.util.Deque<java.util.function.Supplier<GitHubGraphQl.Look>> lookAnswers =
            new java.util.ArrayDeque<>();

    @Override
    public GitHubGraphQl.Look look(
            final String token,
            final String projectId,
            final List<String> repositories,
            final List<String> issueIds) {
        asked("look", token, projectId, List.copyOf(repositories), List.copyOf(issueIds));
        final var answer = lookAnswers.poll();
        if (answer == null) {
            throw new UnsupportedOperationException("look is not scripted in this test");
        }
        final GitHubGraphQl.Look look = answer.get();
        if (issueIds.isEmpty() || !look.issues().isEmpty()) {
            return look;
        }
        // An answer that names no issue marks those asked as the issues read by id stand.
        final Map<String, GitHubGraphQl.IssueMark> marks = new HashMap<>();
        for (final String id : issueIds) {
            for (final Map.Entry<String, GitHubGraphQl.IssueOnBoard> on : onBoard.entrySet()) {
                if (on.getKey().endsWith(" " + id)) {
                    final GitHubGraphQl.BoardIssue issue = on.getValue().issue();
                    marks.put(
                            id,
                            new GitHubGraphQl.IssueMark(
                                    issue.updatedAt(), "OPEN".equals(issue.state())));
                }
            }
        }
        return new GitHubGraphQl.Look(
                look.projectUpdatedAt(),
                look.itemCount(),
                look.fields(),
                look.moreFields(),
                look.repositories(),
                marks,
                look.cost(),
                look.answeredAt());
    }

    /**
     * How the next {@code changeIssuesReadBack} calls answer, one function per call, in order; a
     * test that writes through it scripts its read-back.
     */
    public final java.util.Deque<
                    java.util.function.Function<
                            List<GitHubGraphQl.ItemChange>, GitHubGraphQl.Written>>
            readBackAnswers = new java.util.ArrayDeque<>();

    @Override
    public GitHubGraphQl.Written changeIssuesReadBack(
            final String token,
            final String projectId,
            final List<GitHubGraphQl.ItemChange> changes) {
        asked("changeIssuesReadBack", token, projectId, List.copyOf(changes));
        final var answer = readBackAnswers.poll();
        if (answer == null) {
            throw new UnsupportedOperationException(
                    "changeIssuesReadBack is not scripted in this test");
        }
        return answer.apply(changes);
    }

    /**
     * The board's items as GitHub's REST item list summarizes them: an item's time is the latest of
     * its issue's and its values', as this fake keeps no time of the item itself.
     *
     * @param board The board, {@code <org>/<number>}.
     * @return Its items in order.
     */
    public List<org.fuin.porelo.forge.github.ProjectItemSummary> summaries(final String board) {
        final List<org.fuin.porelo.forge.github.ProjectItemSummary> list = new ArrayList<>();
        for (final GitHubGraphQl.ProjectItem item : items.getOrDefault(board, List.of())) {
            final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
            Instant at = issue == null ? Instant.EPOCH : issue.updatedAt();
            // An item's own time, as GitHub's item list shows it, moves its summary too.
            final @Nullable Instant own = itemTimes.get(item.id());
            if (own != null && own.isAfter(at)) {
                at = own;
            }
            final List<org.fuin.porelo.forge.github.ProjectItemSummary.ValueSummary> values =
                    new ArrayList<>();
            for (final GitHubGraphQl.ItemValue value : item.values()) {
                if (value.updatedAt() != null && value.updatedAt().isAfter(at)) {
                    at = value.updatedAt();
                }
                values.add(
                        new org.fuin.porelo.forge.github.ProjectItemSummary.ValueSummary(
                                value.fieldId() == null ? 0 : value.fieldId().hashCode(),
                                "single_select",
                                value.optionId(),
                                value.text(),
                                value.number()));
            }
            list.add(
                    new org.fuin.porelo.forge.github.ProjectItemSummary(
                            item.id(),
                            at,
                            item.archived(),
                            issue == null ? "DraftIssue" : "Issue",
                            issue == null
                                    ? null
                                    : new org.fuin.porelo.forge.github.ProjectItemSummary
                                            .IssueSummary(
                                            issue.id(),
                                            issue.repository(),
                                            issue.number(),
                                            issue.updatedAt(),
                                            issue.state().toLowerCase(java.util.Locale.ROOT),
                                            null,
                                            null),
                            values));
        }
        return list;
    }
}
