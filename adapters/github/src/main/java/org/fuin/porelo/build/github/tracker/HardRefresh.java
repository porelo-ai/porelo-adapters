package org.fuin.porelo.build.github.tracker;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.IssueFailures;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.ParallelReads;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * The hard refresh: the GitHub project read anew into its cache, which it replaces whole only when
 * every read succeeded. It reads one look at the project, whose fields it takes, and the fields'
 * own read only when the cache holds no project id or the look holds part of the fields; every
 * item's time in the project's order, which gives the items there are and their order; beside it,
 * every item with its values alone a range of update days at a time ({@link ItemRanges}), every
 * issue of the items' repositories by REST with every state, each repository's list begun as soon
 * as an item names it, from which each repository's mark is taken, the organization's issue field
 * definitions, and the blockers and sub-issues of the issues whose lists count any, a hundred as
 * soon as the lists name them; then each item the ranges missed or read older than its time, by its
 * issue's id; and the parents and blockers that lie outside those repositories. Issues read by id
 * or number go a hundred a request, fewer while GitHub finds that too costly.
 */
final class HardRefresh {

    /** The most items, issues or ids one request asks for. */
    private static final int PAGE = 100;

    /** The most pages of one list read, far above any project or repository GitHub lets hold. */
    private static final int MOST_PAGES = 1_000;

    /** The most values an item page asks of each item; the rest are read item by item. */
    private static final int FIELD_VALUES = 50;

    /** How many reads the lanes run beside the caller's read of the items' times. */
    static final int LANES = 6;

    /**
     * How many of the lanes' reads may be GraphQL reads at once; with the caller's own, one more,
     * so at least one lane is always left to the repositories' lists.
     */
    static final int GRAPHQL_LANES = 5;

    private HardRefresh() {}

    /**
     * Reads the project anew into its cache.
     *
     * @param call The call.
     * @param pace The pace every request goes through.
     * @param project The project.
     * @param cache Its cache, replaced whole when every read succeeded and left as it was else.
     * @param progress Told how many issues were read so far.
     * @return The cache time every issue carries.
     * @throws ForgeIssuesRefused The error a failure of GitHub's names, with GitHub's own failure
     *     as its cause.
     */
    static long run(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final Cache cache,
            final IntConsumer progress) {
        final Start start = start(call, pace, project, cache.projectId());
        final String projectId = start.projectId();
        final @Nullable Instant answered = start.look().answeredAt();
        final List<String> filters =
                ItemRanges.of(
                        cache.heldItemTimes(),
                        answered == null ? start.look().projectUpdatedAt() : answered);
        final Map<String, Ranged> ranged = new ConcurrentHashMap<>();
        final Set<String> listing = ConcurrentHashMap.newKeySet();
        final Map<String, List<Issue>> listed = new ConcurrentHashMap<>();
        final List<IssueField> definitions = Collections.synchronizedList(new ArrayList<>());
        final LinkReads links = new LinkReads(call, pace, projectId);
        final List<GitHubGraphQl.ItemStamp> stamps;
        // The caller reads every item's time in the project's order, which gives the order and the
        // items there are; the lanes read the items' values a range of days each, each repository's
        // list from the moment a range first names it, and the links of its issues a hundred at a
        // time as the lists name them.
        try (ParallelReads.Lanes lanes =
                new ParallelReads(pace).open(call, call.deadline(), LANES, GRAPHQL_LANES)) {
            links.into(lanes);
            // The ranges and lists not yet ended: once none is left, no list can name a further
            // issue, and the last links, fewer than a hundred, go to a lane at once.
            final AtomicInteger reading = new AtomicInteger(filters.size());
            final Runnable ended =
                    () -> {
                        if (reading.decrementAndGet() == 0) {
                            links.flush();
                        }
                    };
            final Consumer<String> list =
                    repository -> {
                        if (listing.add(repository)) {
                            reading.incrementAndGet();
                            lanes.add(
                                    () -> {
                                        listed.put(
                                                repository,
                                                list(
                                                        call,
                                                        pace,
                                                        repository,
                                                        progress,
                                                        links::offer,
                                                        lanes::failed));
                                        ended.run();
                                    });
                        }
                    };
            lanes.add(() -> definitions.addAll(issueFields(call, pace, project.owner())));
            for (final String filter : filters) {
                lanes.addGraphQl(
                        () -> {
                            readRanged(
                                    call,
                                    pace,
                                    project,
                                    filter.isBlank() ? null : filter,
                                    lanes::failed,
                                    list,
                                    ranged);
                            ended.run();
                        });
            }
            try {
                stamps = stamps(call, pace, project, null, lanes::failed);
            } catch (final RuntimeException | Error e) {
                lanes.stop();
                throw e;
            }
            if (!lanes.finish()) {
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
        }
        links.into(null);
        final List<Ranged> chosen = inOrder(call, pace, projectId, stamps, ranged);
        final List<Cached.Item> items = new ArrayList<>();
        final Set<String> repositories = new LinkedHashSet<>();
        for (final Ranged one : chosen) {
            items.add(one.item());
            repositories.add(one.repository());
        }
        for (final String repository : repositories) {
            if (listing.add(repository)) {
                // Only an item no range held names it: read after the lanes.
                listed.put(repository, list(call, pace, repository, progress, links::offer, null));
            }
        }
        links.rest();
        final List<Cached.Field> issueFields = CacheParts.issueFields(definitions);
        final Map<String, Cached.Issue> issues = new LinkedHashMap<>();
        final Map<String, String> parentOf = new HashMap<>();
        final List<Cached.Repository> marks = new ArrayList<>();
        for (final String repository : repositories) {
            final List<Issue> ofIt = listed.getOrDefault(repository, List.of());
            for (final Issue issue : ofIt) {
                issues.put(issue.nodeId(), CacheParts.of(issue, repository, issueFields));
                final @Nullable String parent = CacheParts.reference(issue.parentIssueUrl());
                if (parent != null) {
                    parentOf.put(issue.nodeId(), parent);
                }
            }
            marks.add(mark(repository, ofIt));
        }
        links.applyTo(issues);
        parents(call, pace, projectId, issues, parentOf);
        outsideBlockers(call, pace, projectId, issues);
        restOfChildren(call, pace, projectId, issues);
        return cache.hardRefresh(
                projectId,
                CacheParts.time(start.look().projectUpdatedAt()),
                start.fields(),
                issueFields,
                marks,
                List.copyOf(issues.values()),
                items,
                start.look().itemCount(),
                (int) stamps.stream().filter(stamp -> !stamp.archived()).count());
    }

    /**
     * An item as a range read it, with what the merge needs beside the cached item.
     *
     * @param item The item.
     * @param repository Its issue's repository.
     * @param updatedAt When it last changed, as GitHub's answer gave it.
     */
    record Ranged(Cached.Item item, String repository, Instant updatedAt) {}

    /**
     * Reads the items one filter selects into the map by item id; an item two reads took is kept as
     * the later of its two times shows it.
     */
    private static void readRanged(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final @Nullable String filter,
            final BooleanSupplier stopped,
            final Consumer<String> found,
            final Map<String, Ranged> ranged) {
        pages(
                call,
                pace,
                project,
                filter,
                stopped,
                (item, issue, repository) -> {
                    found.accept(repository);
                    final Ranged one =
                            new Ranged(
                                    cached(call, pace, item, issue, stopped),
                                    repository,
                                    item.updatedAt());
                    ranged.merge(
                            item.id(),
                            one,
                            (held, read) ->
                                    read.updatedAt().isAfter(held.updatedAt()) ? read : held);
                });
    }

    /**
     * Puts the items the ranges read into the order the times' read gave, and reads by its issue's
     * id each item the times name that no range held, or held older than the times show. An item
     * the times show twice, moved while they were walked, keeps its first place and its latest
     * time. An item only the ranges hold was added after the times passed its place: the look
     * before the walk already dates the cache before it, so the next soft refresh takes it.
     */
    private static List<Ranged> inOrder(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final List<GitHubGraphQl.ItemStamp> stamps,
            final Map<String, Ranged> ranged) {
        final Map<String, Instant> latest = new HashMap<>();
        for (final GitHubGraphQl.ItemStamp stamp : stamps) {
            if (stamp.issueId() != null && !stamp.archived()) {
                latest.merge(stamp.id(), stamp.updatedAt(), (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        final List<String> missing = new ArrayList<>();
        final Map<String, Instant> times = new HashMap<>();
        for (final GitHubGraphQl.ItemStamp stamp : stamps) {
            final @Nullable String issue = stamp.issueId();
            if (issue == null || stamp.archived() || times.containsKey(issue)) {
                continue;
            }
            final Instant time = Objects.requireNonNull(latest.get(stamp.id()));
            final @Nullable Ranged held = ranged.get(stamp.id());
            if (held == null || held.updatedAt().isBefore(time)) {
                missing.add(issue);
                times.put(issue, time);
            }
        }
        final Map<String, Ranged> byIssue = new HashMap<>();
        for (final GitHubGraphQl.IssueOnBoard one : byId(call, pace, projectId, missing, null)) {
            final @Nullable String itemId = one.itemId();
            if (itemId == null || one.archived()) {
                // Taken off the project or archived since: an item list shows neither.
                continue;
            }
            final Instant time = Objects.requireNonNull(times.get(one.issue().id()));
            final List<GitHubGraphQl.ItemValue> values =
                    values(call, pace, itemId, one.values(), one.valuesPage(), null);
            byIssue.put(
                    one.issue().id(),
                    new Ranged(
                            new Cached.Item(
                                    itemId,
                                    one.issue().id(),
                                    false,
                                    CacheParts.time(time),
                                    CacheParts.values(values)),
                            one.issue().repository(),
                            time));
        }
        final List<Ranged> chosen = new ArrayList<>();
        final Set<String> taken = new HashSet<>();
        for (final GitHubGraphQl.ItemStamp stamp : stamps) {
            final @Nullable String issue = stamp.issueId();
            if (issue == null || stamp.archived() || !taken.add(issue)) {
                continue;
            }
            final @Nullable Ranged held = ranged.get(stamp.id());
            final @Nullable Ranged one =
                    held != null && !times.containsKey(issue) ? held : byIssue.get(issue);
            if (one != null) {
                chosen.add(one);
            }
        }
        return chosen;
    }

    /**
     * What the hard refresh starts from, read before the walk.
     *
     * @param projectId The project's node id.
     * @param look The quick check before the walk: a change during the walk then moves the
     *     project's time past the cache's, and the next soft refresh reads that change.
     * @param fields The project's fields.
     */
    private record Start(String projectId, GitHubGraphQl.Look look, List<Cached.Field> fields) {}

    /**
     * Reads the project's id, its time and its fields in one look when the cache knows the
     * project's id; the fields' own read follows only when the look holds part of them. Without an
     * id, or when GitHub finds no project of the id held because the project was made anew, the
     * fields' read names the id and one look follows, never more.
     *
     * @param held The project's node id the cache holds; blank for a cache that holds nothing.
     */
    private static Start start(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final String held) {
        if (!held.isBlank()) {
            final GitHubGraphQl.Look look;
            try {
                look =
                        pace.read(
                                call,
                                () ->
                                        call.projects()
                                                .look(call.token(), held, List.of(), List.of()));
            } catch (final GitHubException e) {
                if (e.kind() != FailureKind.NOT_FOUND) {
                    throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
                }
                return byNumber(call, pace, project);
            }
            return new Start(
                    held,
                    look,
                    look.moreFields()
                            ? CacheParts.fields(ProjectFieldsRead.read(call, project, pace))
                            : CacheParts.fields(look.fields()));
        }
        return byNumber(call, pace, project);
    }

    /** Reads the project's fields, which name its id, and then one look. */
    private static Start byNumber(
            final IssueCall call, final Pace pace, final References.Project project) {
        final ProjectFieldsRead fields = ProjectFieldsRead.read(call, project, pace);
        final GitHubGraphQl.Look look =
                read(
                        call,
                        pace,
                        () ->
                                call.projects()
                                        .look(
                                                call.token(),
                                                fields.projectId(),
                                                List.of(),
                                                List.of()));
        return new Start(fields.projectId(), look, CacheParts.fields(fields));
    }

    /**
     * Takes a repository's mark from its list as read: its newest issue time and its count of open
     * issues, pull requests left out as the list leaves them out. An issue changed while the list
     * was read can only leave the newest time older than GitHub's or the count off; the next soft
     * refresh's look finds that difference and reads the repository again.
     */
    private static Cached.Repository mark(final String repository, final List<Issue> listed) {
        @Nullable Instant newest = null;
        int open = 0;
        for (final Issue issue : listed) {
            final Instant updated = issue.updatedAt().toInstant();
            if (newest == null || updated.isAfter(newest)) {
                newest = updated;
            }
            if ("open".equals(issue.state())) {
                open++;
            }
        }
        return new Cached.Repository(
                repository, open, newest == null ? null : CacheParts.time(newest));
    }

    /** Reads every item of the project with all its values, in the project's order. */
    static int readItems(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final List<Cached.Item> items,
            final Set<String> repositories) {
        return pages(
                call,
                pace,
                project,
                null,
                null,
                (item, issue, repository) -> {
                    repositories.add(repository);
                    items.add(cached(call, pace, item, issue, null));
                });
    }

    /** What takes each item of an issue a read of item pages answers. */
    @FunctionalInterface
    private interface ItemSink {
        void take(GitHubGraphQl.ItemValues item, String issue, String repository);
    }

    /**
     * {@return an item as the cache keeps it, with every value, the rest read page by page; once a
     * read beside it failed, with those read so far}
     */
    private static Cached.Item cached(
            final IssueCall call,
            final Pace pace,
            final GitHubGraphQl.ItemValues item,
            final String issue,
            final @Nullable BooleanSupplier stopped) {
        final List<GitHubGraphQl.ItemValue> values =
                values(call, pace, item.id(), item.values(), item.valuesPage(), stopped);
        return new Cached.Item(
                item.id(),
                issue,
                item.archived(),
                CacheParts.time(item.updatedAt()),
                CacheParts.values(values));
    }

    /**
     * Reads the items GitHub's filter selects with all their values, in the project's order, a
     * hundred a page; half as many a page from then on each time GitHub finds a page too costly. An
     * item names its issue by id and repository alone: the issue's own parts come from the
     * repositories' lists.
     *
     * @param query GitHub's item filter; null for every item.
     * @param stopped Whether a read beside this one failed, so no further page is read; null for
     *     none.
     * @param sink Takes each item of an issue, drafts and pull requests left out.
     * @return How many items it read, drafts and pull requests among them, archived ones not.
     */
    private static int pages(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final @Nullable String query,
            final @Nullable BooleanSupplier stopped,
            final ItemSink sink) {
        int listed = 0;
        @Nullable String after = null;
        int size = PAGE;
        for (int page = 0; page < MOST_PAGES; ) {
            if (stopped(stopped)) {
                // A read beside it failed, whose failure the caller throws.
                return listed;
            }
            final @Nullable String cursor = after;
            final int first = size;
            final GitHubGraphQl.ProjectItemValues answer;
            try {
                answer =
                        pace.read(
                                call,
                                () ->
                                        call.projects()
                                                .projectItemValues(
                                                        call.token(),
                                                        project.owner(),
                                                        project.number(),
                                                        cursor,
                                                        first,
                                                        FIELD_VALUES,
                                                        query));
            } catch (final GitHubException e) {
                // A page GitHub finds too costly is asked again with half as many items.
                if (first > 1 && IssueFailures.tooCostly(e)) {
                    size = first / 2;
                    continue;
                }
                throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
            }
            page++;
            for (final GitHubGraphQl.ItemValues item : answer.items()) {
                listed += item.archived() ? 0 : 1;
                final @Nullable String issue = item.issueId();
                final @Nullable String repository = item.repository();
                if (issue == null || repository == null) {
                    // A draft or a pull request: no issue of the board's.
                    continue;
                }
                sink.take(item, issue, repository);
            }
            if (!Boolean.TRUE.equals(answer.pageInfo().hasNextPage())) {
                return listed;
            }
            after = answer.pageInfo().endCursor();
            if (after == null || after.isBlank()) {
                // A further page without a cursor cannot be read; the items so far are not all.
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
        }
        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    /**
     * Reads every page of the items' times GitHub's filter selects, in the project's order.
     *
     * @param query GitHub's item filter; null for every item.
     * @param stopped Whether a read beside this one failed, so no further page is read; null for
     *     none.
     * @return Each item's time, in the project's order.
     */
    static List<GitHubGraphQl.ItemStamp> stamps(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final @Nullable String query,
            final @Nullable BooleanSupplier stopped) {
        final List<GitHubGraphQl.ItemStamp> stamps = new ArrayList<>();
        @Nullable String after = null;
        int size = PAGE;
        for (int page = 0; page < MOST_PAGES; ) {
            if (stopped(stopped)) {
                // A read beside it failed, whose failure the caller throws.
                return stamps;
            }
            final @Nullable String cursor = after;
            final int first = size;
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
                                                        cursor,
                                                        first,
                                                        query,
                                                        false));
            } catch (final GitHubException e) {
                // A page GitHub finds too costly is asked again with half as many items.
                if (first > 1 && IssueFailures.tooCostly(e)) {
                    size = first / 2;
                    continue;
                }
                throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
            }
            page++;
            stamps.addAll(answer.items());
            if (!Boolean.TRUE.equals(answer.pageInfo().hasNextPage())) {
                return stamps;
            }
            after = answer.pageInfo().endCursor();
            if (after == null || after.isBlank()) {
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
        }
        // A walk cut short would drop every item it did not reach.
        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    /**
     * {@return an item's values, the first page as read and the rest page by page; once a read
     * beside it failed, those read so far}
     *
     * @param stopped Whether a read beside this one failed, so no further page is read; null for
     *     none.
     */
    static List<GitHubGraphQl.ItemValue> values(
            final IssueCall call,
            final Pace pace,
            final String itemId,
            final List<GitHubGraphQl.ItemValue> first,
            final GitHubGraphQl.PageInfo page,
            final @Nullable BooleanSupplier stopped) {
        final List<GitHubGraphQl.ItemValue> values = new ArrayList<>(first);
        @Nullable String more = next(page);
        for (int pages = 0; more != null && !stopped(stopped); pages++) {
            final String from = more;
            if (pages == MOST_PAGES) {
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
            final GitHubGraphQl.ListPage<GitHubGraphQl.ItemValue> next =
                    read(call, pace, () -> call.projects().itemValues(call.token(), itemId, from));
            values.addAll(next.nodes());
            more = next(next.pageInfo());
        }
        return values;
    }

    /**
     * Reads every issue of a repository, of every state, pull requests left out; once a read beside
     * it failed, those read so far.
     */
    private static List<Issue> list(
            final IssueCall call,
            final Pace pace,
            final String repository,
            final IntConsumer progress,
            final Consumer<String> linked,
            final @Nullable BooleanSupplier stopped) {
        final int slash = repository.indexOf('/');
        final References.Repository named =
                new References.Repository(
                        repository.substring(0, slash), repository.substring(slash + 1));
        final List<Issue> issues = new ArrayList<>();
        for (int page = 1; page <= MOST_PAGES; page++) {
            if (stopped(stopped)) {
                // A read beside it failed, whose failure the caller throws.
                return issues;
            }
            final int number = page;
            final Page<Issue> answer =
                    read(
                            call,
                            pace,
                            () ->
                                    call.rest()
                                            .issues(
                                                    call.token(),
                                                    named.owner(),
                                                    named.name(),
                                                    "all",
                                                    null,
                                                    null,
                                                    number,
                                                    PAGE));
            for (final Issue issue : answer.items()) {
                if (issue.pullRequest() == null) {
                    issues.add(issue);
                    if (CacheParts.linked(issue)) {
                        linked.accept(issue.nodeId());
                    }
                }
            }
            progress.accept(issues.size());
            if (!answer.more()) {
                return issues;
            }
        }
        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    /** Reads the organization's issue field definitions; an owner without them has none. */
    static List<IssueField> issueFields(final IssueCall call, final Pace pace, final String owner) {
        try {
            return pace.read(call, () -> call.rest().issueFields(call.token(), owner));
        } catch (final GitHubException e) {
            if (e.kind() == FailureKind.NOT_FOUND) {
                return List.of();
            }
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
        }
    }

    /**
     * Reads the order of all sub-issues of the issues read since the links that hold only GitHub's
     * first page of them: the parents and blockers outside the project's repositories.
     */
    private static void restOfChildren(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final Map<String, Cached.Issue> issues) {
        final List<String> partial =
                issues.values().stream()
                        .filter(i -> i.children().size() < i.subIssues())
                        .map(Cached.Issue::id)
                        .toList();
        for (final GitHubGraphQl.IssueOnBoard one : byId(call, pace, projectId, partial, null)) {
            final Cached.@Nullable Issue held = issues.get(one.issue().id());
            if (held != null) {
                issues.put(
                        held.id(),
                        Cache.withChildren(
                                held,
                                children(
                                        call,
                                        pace,
                                        one.issue().id(),
                                        one.issue().subIssues(),
                                        null)));
            }
        }
    }

    /**
     * Every blocker of an issue, the first page as read and the rest page by page; once a read
     * beside it failed, those read so far.
     */
    static List<String> blockedBy(
            final IssueCall call,
            final Pace pace,
            final String issueId,
            final GitHubGraphQl.IssueRefs first,
            final @Nullable BooleanSupplier stopped) {
        return pages(
                call,
                pace,
                first,
                from -> call.projects().issueBlockedBy(call.token(), issueId, from),
                stopped);
    }

    /**
     * Every sub-issue of an issue in GitHub's order, the first page as read, the rest by page; once
     * a read beside it failed, those read so far.
     */
    static List<String> children(
            final IssueCall call,
            final Pace pace,
            final String issueId,
            final GitHubGraphQl.IssueRefs first,
            final @Nullable BooleanSupplier stopped) {
        return pages(
                call,
                pace,
                first,
                from -> call.projects().issueSubIssues(call.token(), issueId, from),
                stopped);
    }

    private static List<String> pages(
            final IssueCall call,
            final Pace pace,
            final GitHubGraphQl.IssueRefs first,
            final Function<String, GitHubGraphQl.ListPage<GitHubGraphQl.IssueRef>> nextPage,
            final @Nullable BooleanSupplier stopped) {
        final List<String> ids = new ArrayList<>();
        first.nodes().forEach(ref -> ids.add(ref.id()));
        @Nullable String more = next(first.pageInfo());
        for (int page = 0; more != null && !stopped(stopped); page++) {
            final String from = more;
            if (page == MOST_PAGES) {
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
            final GitHubGraphQl.ListPage<GitHubGraphQl.IssueRef> next =
                    read(call, pace, () -> nextPage.apply(from));
            next.nodes().forEach(ref -> ids.add(ref.id()));
            more = next(next.pageInfo());
        }
        return ids;
    }

    /**
     * Names each issue's parent by its node id; a parent outside the project's repositories is read
     * by its number and kept as an issue outside.
     */
    private static void parents(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final Map<String, Cached.Issue> issues,
            final Map<String, String> parentOf) {
        final Map<String, String> byReference = new HashMap<>();
        issues.values().forEach(i -> byReference.put(i.reference(), i.id()));
        final List<String> missing = new ArrayList<>();
        for (final String reference : new LinkedHashSet<>(parentOf.values())) {
            if (!byReference.containsKey(reference)) {
                missing.add(reference);
            }
        }
        final List<GitHubGraphQl.IssueNumber> numbers = new ArrayList<>();
        for (final String reference : missing) {
            final References.Issue named = References.issue(reference);
            numbers.add(
                    new GitHubGraphQl.IssueNumber(
                            named.owner(), named.repository(), (int) named.number()));
        }
        for (final GitHubGraphQl.IssueOnBoard one :
                board(
                        call,
                        pace,
                        numbers,
                        some -> call.projects().issueBoardByNumber(call.token(), some, projectId),
                        null)) {
            final Cached.Issue outside = CacheParts.outside(one.issue(), call.web());
            issues.putIfAbsent(outside.id(), outside);
            byReference.put(outside.reference(), outside.id());
        }
        for (final Map.Entry<String, String> link : parentOf.entrySet()) {
            final Cached.@Nullable Issue held = issues.get(link.getKey());
            final @Nullable String parent = byReference.get(link.getValue());
            if (held != null && parent != null) {
                issues.put(held.id(), withLinks(held, parent, held.blockedBy()));
            }
        }
    }

    /** Reads the blockers outside the project's repositories by their node ids. */
    private static void outsideBlockers(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final Map<String, Cached.Issue> issues) {
        // Rounds until no blocker is missing: a chain through issues outside is read to its end.
        for (int round = 0; round < MOST_PAGES; round++) {
            if (!outsideBlockersOnce(call, pace, projectId, issues)) {
                return;
            }
        }
        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    /** {@return whether one round read a blocker outside the cache's issues} */
    private static boolean outsideBlockersOnce(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final Map<String, Cached.Issue> issues) {
        final Set<String> missing = new LinkedHashSet<>();
        for (final Cached.Issue issue : issues.values()) {
            for (final String blocker : issue.blockedBy()) {
                if (!issues.containsKey(blocker)) {
                    missing.add(blocker);
                }
            }
        }
        for (final GitHubGraphQl.IssueOnBoard one :
                byId(call, pace, projectId, List.copyOf(missing), null)) {
            final Cached.Issue outside = CacheParts.outside(one.issue(), call.web());
            issues.putIfAbsent(outside.id(), outside);
        }
        // An id GitHub does not answer stays missing; only a new issue warrants another round.
        return issues.keySet().stream().anyMatch(missing::contains);
    }

    /**
     * {@return the issues of the ids GitHub answers, read as {@link #board} reads them; once a read
     * beside it failed, those read so far}
     */
    static List<GitHubGraphQl.IssueOnBoard> byId(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final List<String> ids,
            final @Nullable BooleanSupplier stopped) {
        return board(
                call,
                pace,
                ids,
                some -> call.projects().issueBoard(call.token(), some, projectId),
                stopped);
    }

    /**
     * Reads issues with their places on the project, a hundred a request; when GitHub finds a
     * request too costly, half as many a request from then on, down to one issue.
     *
     * @param keys What names each issue to read.
     * @param request The request for some of the keys.
     * @param stopped Whether a read beside this one failed, so no further request is sent; null for
     *     none.
     * @param <K> What names an issue.
     * @return The issues GitHub answers, in the keys' order; a key GitHub answers none for is left
     *     out. Once a read beside it failed, those answered so far.
     */
    private static <K> List<GitHubGraphQl.IssueOnBoard> board(
            final IssueCall call,
            final Pace pace,
            final List<K> keys,
            final Function<List<K>, GitHubGraphQl.IssueBoard> request,
            final @Nullable BooleanSupplier stopped) {
        final List<GitHubGraphQl.IssueOnBoard> answered = new ArrayList<>();
        int size = PAGE;
        for (int from = 0; from < keys.size() && !stopped(stopped); ) {
            final List<K> some =
                    List.copyOf(keys.subList(from, Math.min(keys.size(), from + size)));
            final GitHubGraphQl.IssueBoard answer;
            try {
                answer = pace.read(call, () -> request.apply(some));
            } catch (final GitHubException e) {
                if (some.size() > 1 && IssueFailures.tooCostly(e)) {
                    size = Math.max(1, some.size() / 2);
                    continue;
                }
                throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
            }
            for (final GitHubGraphQl.@Nullable IssueOnBoard one : answer.issues()) {
                if (one != null) {
                    answered.add(one);
                }
            }
            from += some.size();
        }
        return answered;
    }

    /** {@return whether a read beside this one failed, so no further request is sent} */
    private static boolean stopped(final @Nullable BooleanSupplier stopped) {
        return stopped != null && stopped.getAsBoolean();
    }

    /**
     * {@return the cursor of the page after one, null after the last; a next page with none fails}
     */
    private static @Nullable String next(final GitHubGraphQl.PageInfo page) {
        if (!Boolean.TRUE.equals(page.hasNextPage())) {
            return null;
        }
        final @Nullable String cursor = page.endCursor();
        if (cursor == null || cursor.isBlank()) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        return cursor;
    }

    static Cached.Issue withLinks(
            final Cached.Issue issue, final @Nullable String parent, final List<String> blockedBy) {
        return new Cached.Issue(
                issue.id(),
                issue.repository(),
                issue.number(),
                issue.databaseId(),
                issue.url(),
                issue.title(),
                issue.body(),
                issue.state(),
                issue.stateReason(),
                issue.type(),
                issue.labels(),
                issue.assignees(),
                issue.author(),
                issue.authorStanding(),
                issue.updatedAt(),
                issue.createdAt(),
                issue.closedAt(),
                issue.comments(),
                issue.own(),
                parent,
                blockedBy,
                issue.children(),
                issue.subIssues(),
                issue.blockers(),
                issue.outside(),
                issue.at());
    }

    /** One read through the pace, a failure of GitHub's answered with its words. */
    private static <T> T read(
            final IssueCall call, final Pace pace, final java.util.function.Supplier<T> read) {
        try {
            return pace.read(call, read);
        } catch (final GitHubException e) {
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
        }
    }
}
