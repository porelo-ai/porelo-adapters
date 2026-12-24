package org.fuin.porelo.build.github.tracker;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.IssueFailures;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.jspecify.annotations.Nullable;

/**
 * The soft refresh: one quick check of the project and its repositories, then reads of only what
 * moved, each change taken into the cache under a fresh cache time. A quiet project costs the quick
 * check alone.
 *
 * <p>A repository whose newest issue moved is read with {@code since=}; one whose open count then
 * still differs from the cache's has its open issues' ids read, and an open issue the cache holds
 * that is not among them left. The project's fields read differently bring every item read anew
 * with its values; a project time that moved brings the times of the items GitHub's filter finds
 * changed since the day the cache's project time falls on, and by id the values of those newer than
 * the cache's or not held; an item it shows at or after the moved time explains it, the adapter's
 * own written item too. When it shows none, the time held stays for as long as GitHub's filter may
 * lag, so the next soft refresh asks it again and none waits; past that, an empty filter never
 * means nothing changed, and every item's time is read. Every item's time is read, and the items
 * whose time differs with their values, also when the item count fell, when the counts do not add
 * up, or when the items were last compared more than a week ago.
 */
final class SoftRefresh {

    /** How long the items may go without a whole comparison of their times. */
    static final Duration COMPARE_EVERY = Duration.ofDays(7);

    /**
     * How close to GitHub's answer a mark may lie and still miss a change GitHub's lists or filter
     * do not show yet: such a mark is not taken, so the next soft refresh reads its part again.
     */
    static final Duration SETTLING = Duration.ofSeconds(10);

    /**
     * How long GitHub's item filter may lag behind the project's time: a moved time the filter
     * shows no item for is held this long, so the filter is asked again; past it, every item's time
     * is read once and the time taken, so a change of no item (a project's title, a view) costs no
     * request at every poll after.
     */
    static final Duration FILTER_CATCH_UP = Duration.ofSeconds(60);

    /** The most items, issues or ids one request asks for. */
    private static final int PAGE = 100;

    /** The most pages of one list read. */
    private static final int MOST_PAGES = 1_000;

    private SoftRefresh() {}

    /**
     * Brings the cache up to date with GitHub.
     *
     * @param call The call.
     * @param pace The pace every request goes through.
     * @param project The project.
     * @param cache The cache, loaded.
     * @return The repositories whose read GitHub refused, each kept as it was for the next soft
     *     refresh.
     * @throws ForgeIssuesRefused When the quick check failed: nothing was taken.
     */
    static Map<ScopeRef, Failure> run(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final Cache cache) {
        return Refresh.SOFT.recorded(
                call, pace, project, cache, () -> refreshed(call, pace, project, cache));
    }

    private static Map<ScopeRef, Failure> refreshed(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final Cache cache) {
        cache.joinRepositories();
        final Map<String, Cached.Repository> held = cache.repositories();
        final List<String> outside = cache.outsideIds();
        final GitHubGraphQl.Look look =
                look(call, pace, cache.projectId(), List.copyOf(held.keySet()), outside);
        final Map<ScopeRef, Failure> failed = new LinkedHashMap<>();
        outside(call, pace, cache, outside, look);
        readAgain(call, pace, cache);
        for (final Map.Entry<String, Cached.Repository> one : held.entrySet()) {
            try {
                repository(call, pace, cache, one.getValue(), look);
            } catch (final ForgeIssuesRefused e) {
                // Its marks stay as they were, so the next soft refresh reads it again.
                final String scope = call.web().replaceAll("/+$", "") + "/" + one.getKey();
                failed.put(new ScopeRef(scope), Failures.failure(e, scope, call.token()));
            }
        }
        project(call, pace, project, cache, look);
        return failed;
    }

    /**
     * Asks the quick check in as many requests as GitHub's limits on repositories and issues need,
     * the project's own parts from the first.
     *
     * @return One look holding every mark.
     */
    static GitHubGraphQl.Look look(
            final IssueCall call,
            final Pace pace,
            final String projectId,
            final List<String> repositories,
            final List<String> issueIds) {
        final int repositoryParts =
                (repositories.size() + GitHubGraphQl.MAX_LOOK_REPOSITORIES - 1)
                        / GitHubGraphQl.MAX_LOOK_REPOSITORIES;
        final int issueParts =
                (issueIds.size() + GitHubGraphQl.MAX_ISSUES - 1) / GitHubGraphQl.MAX_ISSUES;
        final int parts = Math.max(1, Math.max(repositoryParts, issueParts));
        GitHubGraphQl.@Nullable Look first = null;
        final Map<String, GitHubGraphQl.RepositoryMark> marks = new LinkedHashMap<>();
        final Map<String, GitHubGraphQl.IssueMark> issues = new LinkedHashMap<>();
        for (int part = 0; part < parts; part++) {
            final List<String> some =
                    slice(repositories, part, GitHubGraphQl.MAX_LOOK_REPOSITORIES);
            final List<String> ids = slice(issueIds, part, GitHubGraphQl.MAX_ISSUES);
            final GitHubGraphQl.Look one =
                    read(
                            call,
                            pace,
                            () -> call.projects().look(call.token(), projectId, some, ids));
            marks.putAll(one.repositories());
            issues.putAll(one.issues());
            if (first == null) {
                first = one;
            }
        }
        final GitHubGraphQl.Look base = java.util.Objects.requireNonNull(first);
        return new GitHubGraphQl.Look(
                base.projectUpdatedAt(),
                base.itemCount(),
                base.fields(),
                base.moreFields(),
                marks,
                issues,
                base.cost(),
                base.answeredAt());
    }

    private static List<String> slice(final List<String> all, final int part, final int size) {
        final int from = Math.min(all.size(), part * size);
        return List.copyOf(all.subList(from, Math.min(all.size(), from + size)));
    }

    /**
     * Reads anew each issue outside the project's repositories whose mark moved; one GitHub no
     * longer shows left.
     */
    private static void outside(
            final IssueCall call,
            final Pace pace,
            final Cache cache,
            final List<String> ids,
            final GitHubGraphQl.Look look) {
        for (final String id : ids) {
            final GitHubGraphQl.@Nullable IssueMark mark = look.issues().get(id);
            final Cached.@Nullable Issue held = cache.issue(id);
            if (mark == null) {
                cache.leave(id);
            } else if (held == null
                    || !CacheParts.time(mark.updatedAt()).equals(held.updatedAt())) {
                outside(call, pace, cache, id);
            }
        }
    }

    /** Reads by node id the issues an unclear write left, with their items and values. */
    private static void readAgain(final IssueCall call, final Pace pace, final Cache cache) {
        final List<String> ids = List.copyOf(cache.readAgain());
        for (int from = 0; from < ids.size(); from += PAGE) {
            final List<String> some = ids.subList(from, Math.min(ids.size(), from + PAGE));
            final GitHubGraphQl.IssueBoard answer =
                    read(
                            call,
                            pace,
                            () ->
                                    call.projects()
                                            .issueBoard(call.token(), some, cache.projectId()));
            for (int at = 0; at < some.size(); at++) {
                final GitHubGraphQl.@Nullable IssueOnBoard one =
                        at < answer.issues().size() ? answer.issues().get(at) : null;
                if (one == null) {
                    cache.leave(some.get(at));
                    continue;
                }
                final @Nullable String itemId = one.itemId();
                final boolean lags = itemId == null && cache.justPlaced(one.issue().id());
                Cached.@Nullable Item item = null;
                if (itemId != null && !one.archived()) {
                    final Cached.@Nullable Item held = cache.item(one.issue().id());
                    item =
                            new Cached.Item(
                                    itemId,
                                    one.issue().id(),
                                    false,
                                    held == null
                                            ? CacheParts.time(one.issue().updatedAt())
                                            : held.updatedAt(),
                                    CacheParts.values(
                                            HardRefresh.values(
                                                    call,
                                                    pace,
                                                    itemId,
                                                    one.values(),
                                                    one.valuesPage(),
                                                    null)));
                } else if (!lags && cache.item(one.issue().id()) != null) {
                    cache.dropItem(one.issue().id());
                }
                cache.lay(one.issue(), item, call.web());
                if (lags) {
                    // The item kept may miss the write that marked it: read once more.
                    cache.markReadAgain(one.issue().id());
                }
            }
        }
    }

    /** Reads what moved in one repository. */
    private static void repository(
            final IssueCall call,
            final Pace pace,
            final Cache cache,
            final Cached.Repository held,
            final GitHubGraphQl.Look look) {
        final GitHubGraphQl.@Nullable RepositoryMark mark =
                look.repositories().get(held.repository());
        if (mark == null) {
            // GitHub no longer shows it: its issues are kept until a hard refresh.
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        final @Nullable Instant newest = mark.newestUpdated();
        final @Nullable String now = newest == null ? null : CacheParts.time(newest);
        if (!Objects.equals(now, held.newest())) {
            since(call, pace, cache, held);
        }
        if (open(cache, held.repository()) != mark.openCount()) {
            openIds(call, pace, cache, held.repository());
        }
        cache.repository(
                new Cached.Repository(
                        held.repository(),
                        mark.openCount(),
                        newest != null && recent(newest, look) ? held.newest() : now));
    }

    /** {@return whether a time lies so close to GitHub's answer that a change may not show yet} */
    private static boolean recent(final Instant time, final GitHubGraphQl.Look look) {
        final @Nullable Instant answered = look.answeredAt();
        return answered != null && time.isAfter(answered.minus(SETTLING));
    }

    /** Reads a repository's issues changed at or after the newest time the cache saw. */
    private static void since(
            final IssueCall call,
            final Pace pace,
            final Cache cache,
            final Cached.Repository held) {
        final @Nullable String from = held.newest();
        final @Nullable Instant since = from == null ? null : Instant.parse(from);
        final int slash = held.repository().indexOf('/');
        final String owner = held.repository().substring(0, slash);
        final String name = held.repository().substring(slash + 1);
        final List<Issue> changed = new ArrayList<>();
        for (int page = 1; page <= MOST_PAGES; page++) {
            final int number = page;
            final Page<Issue> answer =
                    read(
                            call,
                            pace,
                            () ->
                                    call.rest()
                                            .issues(
                                                    call.token(),
                                                    owner,
                                                    name,
                                                    "all",
                                                    null,
                                                    since,
                                                    number,
                                                    PAGE));
            answer.items().stream().filter(i -> i.pullRequest() == null).forEach(changed::add);
            if (!answer.more()) {
                break;
            }
            if (page == MOST_PAGES) {
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
        }
        final List<String> blockersMoved = new ArrayList<>();
        final List<String> childrenMoved = new ArrayList<>();
        // A parent may come after its sub-issue in this list, and not be in the cache yet.
        final Map<Integer, String> listed = new HashMap<>();
        for (final Issue issue : changed) {
            listed.put(issue.number(), issue.nodeId());
        }
        for (final Issue issue : changed) {
            final Cached.Issue read = CacheParts.of(issue, held.repository(), cache.issueFields());
            final Cached.@Nullable Issue before = cache.issue(read.id());
            final @Nullable String parentRef = CacheParts.reference(issue.parentIssueUrl());
            final @Nullable String inList =
                    parentRef == null ? null : listedId(parentRef, held.repository(), listed);
            final @Nullable String parent =
                    parentRef == null || inList != null ? inList : cache.idOf(parentRef, before);
            final List<String> blockedBy = before == null ? List.of() : before.blockedBy();
            final Cached.Issue now =
                    Cache.withChildren(
                            HardRefresh.withLinks(read, parent, blockedBy),
                            before == null ? List.of() : before.children());
            // A blocker swapped keeps the count, so every issue moved that has or had one.
            if (now.blockers() > 0 || before != null && before.blockers() > 0) {
                blockersMoved.add(now.id());
            }
            // A sub-issue added, dropped or moved changes its parent: its order is read anew, and
            // so is that of a parent an issue was given, which GitHub may not list as changed.
            if (now.subIssues() > 0) {
                childrenMoved.add(now.id());
            }
            final @Nullable String parentNow = now.parent();
            if (parentNow != null
                    && (before == null || !parentNow.equals(before.parent()))
                    && !childrenMoved.contains(parentNow)) {
                childrenMoved.add(parentNow);
            }
            if (before == null || !now.quiet().equals(before.quiet())) {
                cache.put(now, null);
            } else if (!now.at(0).equals(before.at(0))) {
                // A comment or GitHub's time alone moves no version: kept, never told as a change.
                cache.keep(now);
            }
        }
        links(call, pace, cache, blockersMoved, childrenMoved);
    }

    /** {@return the node id of an issue a repository's list holds; null for any other} */
    private static @Nullable String listedId(
            final String reference, final String repository, final Map<Integer, String> listed) {
        final int hash = reference.indexOf('#');
        return reference.substring(0, hash).equalsIgnoreCase(repository)
                ? listed.get(Integer.valueOf(reference.substring(hash + 1)))
                : null;
    }

    /**
     * Reads anew, in one read of a hundred issues at a time, the blockers of the issues whose
     * blocker count moved and the order of the sub-issues of the issues whose sub-issues may have.
     */
    private static void links(
            final IssueCall call,
            final Pace pace,
            final Cache cache,
            final List<String> blockersMoved,
            final List<String> childrenMoved) {
        final List<String> ids =
                List.copyOf(new LinkedHashSet<>(concat(blockersMoved, childrenMoved)));
        for (int from = 0; from < ids.size(); from += PAGE) {
            final List<String> some = ids.subList(from, Math.min(ids.size(), from + PAGE));
            final GitHubGraphQl.IssueBoard answer =
                    read(
                            call,
                            pace,
                            () ->
                                    call.projects()
                                            .issueBoard(call.token(), some, cache.projectId()));
            for (final GitHubGraphQl.@Nullable IssueOnBoard one : answer.issues()) {
                if (one == null) {
                    continue;
                }
                if (childrenMoved.contains(one.issue().id())) {
                    cache.takeChildren(
                            one.issue().id(),
                            HardRefresh.children(
                                    call, pace, one.issue().id(), one.issue().subIssues(), null));
                }
                if (!blockersMoved.contains(one.issue().id())) {
                    continue;
                }
                final List<String> blockedBy =
                        HardRefresh.blockedBy(
                                call, pace, one.issue().id(), one.issue().blockedBy(), null);
                final Cached.@Nullable Issue held = cache.issue(one.issue().id());
                if (held != null && !held.blockedBy().equals(blockedBy)) {
                    for (final String id : blockedBy) {
                        if (cache.issue(id) == null) {
                            outside(call, pace, cache, id);
                        }
                    }
                    cache.put(HardRefresh.withLinks(held, held.parent(), blockedBy), null);
                }
            }
        }
    }

    /** Reads one issue outside the project's repositories into the cache. */
    private static void outside(
            final IssueCall call, final Pace pace, final Cache cache, final String id) {
        final GitHubGraphQl.IssueBoard answer =
                read(
                        call,
                        pace,
                        () ->
                                call.projects()
                                        .issueBoard(call.token(), List.of(id), cache.projectId()));
        for (final GitHubGraphQl.@Nullable IssueOnBoard one : answer.issues()) {
            if (one != null) {
                final Cached.Issue read = CacheParts.outside(one.issue(), call.web());
                final Cached.@Nullable Issue held = cache.issue(read.id());
                if (held != null && held.quiet().equals(read.quiet())) {
                    cache.keep(read);
                } else {
                    cache.put(read, null);
                }
            }
        }
    }

    /** {@return how many open issues of a repository the cache holds} */
    private static int open(final Cache cache, final String repository) {
        return cache.openIds(repository).size();
    }

    /** Reads a repository's open issues' ids; an open issue the cache holds and GitHub not left. */
    private static void openIds(
            final IssueCall call, final Pace pace, final Cache cache, final String repository) {
        final Set<String> ids = new HashSet<>();
        @Nullable String after = null;
        for (int page = 0; page < MOST_PAGES; page++) {
            final @Nullable String cursor = after;
            final GitHubGraphQl.OpenIssueIds answer =
                    read(
                            call,
                            pace,
                            () ->
                                    call.projects()
                                            .openIssueIds(call.token(), repository, cursor, PAGE));
            ids.addAll(answer.ids());
            if (!Boolean.TRUE.equals(answer.pageInfo().hasNextPage())) {
                for (final String held : cache.openIds(repository)) {
                    if (!ids.contains(held)) {
                        cache.leave(held);
                    }
                }
                return;
            }
            after = answer.pageInfo().endCursor();
            if (after == null || after.isBlank()) {
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
        }
        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    /** Reads what moved in the project. */
    private static void project(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final Cache cache,
            final GitHubGraphQl.Look look) {
        final String updatedAt = CacheParts.time(look.projectUpdatedAt());
        final List<Cached.Field> fields =
                look.moreFields()
                        ? CacheParts.fields(ProjectFieldsRead.read(call, project, pace))
                        : CacheParts.fields(look.fields());
        if (!fields.equals(cache.fields())) {
            // Options set anew get new ids and empty every value of their field: all items anew.
            final List<Cached.Item> items = new ArrayList<>();
            final int listed =
                    HardRefresh.readItems(
                            call, pace, project, items, new java.util.LinkedHashSet<>());
            final String before = cache.projectUpdatedAt();
            cache.project(updatedAt, look.itemCount(), fields);
            final int kept = replaceItems(call, pace, cache, items);
            if (kept > 0) {
                cache.project(
                        before,
                        Cache.countWith(look.itemCount(), listed, kept, cache.uncounted()),
                        null);
            }
            cache.itemsCompared();
            return;
        }
        final Instant compared = Instant.ofEpochMilli(cache.itemsComparedAt());
        final boolean stale = compared.plus(COMPARE_EVERY).isBefore(cache.now());
        if (stale) {
            // A week without a whole comparison: every item's time instead of the filter.
            final Walk walk = stamps(call, pace, project, cache, look);
            cache.project(
                    walk.kept() > 0 || recent(look.projectUpdatedAt(), look)
                            ? cache.projectUpdatedAt()
                            : updatedAt,
                    walk.count(),
                    null);
            return;
        }
        if (updatedAt.equals(cache.projectUpdatedAt())) {
            if (look.itemCount() == cache.itemCount()) {
                cache.counted();
            }
            return;
        }
        // GitHub's count may lack the items the adapter put on the board just now.
        final int grew = look.itemCount() - cache.itemCount();
        final boolean fell = grew + cache.uncounted() < 0;
        final int heldBefore = cache.itemIssues().size();
        final boolean found = !fell && filtered(call, pace, project, cache);
        // An item swapped for another keeps the count, and the filter shows only the new one:
        // GitHub's count must have moved by as many items as the filter brought.
        final int brought = cache.itemIssues().size() - heldBefore;
        final int missing = brought - grew;
        // The count may lack one of the adapter's own a moment after the filter showed it; beside
        // items of others the same number may mean that one was removed.
        final boolean counted =
                missing >= 0 && missing <= (brought > 0 ? cache.unshown() : cache.uncounted());
        if (missing == 0) {
            cache.counted();
        }
        boolean lacks = counted && missing > 0;
        int count = look.itemCount() + (lacks ? missing : 0);
        if (!fell && counted && !found && lagging(look)) {
            // GitHub's filter lags behind a change: the time held stays, so the next soft refresh
            // asks the filter again instead of waiting for it now.
            cache.project(cache.projectUpdatedAt(), count, null);
            return;
        }
        if (fell || !counted || !found) {
            // An empty filter past its lag never means nothing changed: every item's time.
            final Walk walk = stamps(call, pace, project, cache, look);
            lacks = walk.kept() > 0;
            count = walk.count();
        }
        // A project time within the filter's lag may hide another change the filter does not show
        // yet, beside the one it showed: the time held stays, so the next soft refresh asks the
        // filter again. So it does while GitHub's count or list lacks an item: somebody else may
        // have removed one, which shows once the adapter's own are past their lag.
        cache.project(lacks || lagging(look) ? cache.projectUpdatedAt() : updatedAt, count, null);
    }

    /** {@return whether the moved project time lies within the filter's lag of the answer} */
    private static boolean lagging(final GitHubGraphQl.Look look) {
        final Instant answered = look.answeredAt();
        return answered != null && look.projectUpdatedAt().isAfter(answered.minus(FILTER_CATCH_UP));
    }

    /**
     * Reads the times of the items GitHub's filter finds changed since the day the cache's project
     * time falls on, then by id the values of those newer than the cache's or not held, and takes
     * them; every other item of the day costs only its line in the times.
     *
     * @return Whether one was newer, or at or after the project time held.
     */
    private static boolean filtered(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final Cache cache) {
        final LocalDate day =
                Instant.parse(cache.projectUpdatedAt()).atZone(ZoneOffset.UTC).toLocalDate();
        final Instant since = Instant.parse(cache.projectUpdatedAt());
        final Map<String, Instant> times = new HashMap<>();
        final List<String> newer = new ArrayList<>();
        boolean found = false;
        for (final GitHubGraphQl.ItemStamp stamp :
                HardRefresh.stamps(call, pace, project, "updated:>=" + day, null)) {
            final @Nullable String issue = stamp.issueId();
            if (issue == null) {
                continue;
            }
            // Compared to the second, as the cache keeps a time.
            final Instant time = Instant.parse(CacheParts.time(stamp.updatedAt()));
            cache.listed(List.of(issue));
            final Cached.@Nullable Item held = cache.item(issue);
            // An item at or after the project time held is what moved the project, taken or not.
            found |= time.isAfter(since);
            if (held == null || time.isAfter(Instant.parse(held.updatedAt()))) {
                found = true;
                if (!times.containsKey(issue)) {
                    newer.add(issue);
                }
                times.put(issue, time);
            }
        }
        readById(call, pace, cache, newer, times);
        return found;
    }

    /** Takes an item, reading its issue first when the cache does not hold it. */
    private static void takeItem(
            final IssueCall call, final Pace pace, final Cache cache, final Cached.Item item) {
        if (cache.issue(item.issue()) == null) {
            outsideOrNew(call, pace, cache, item.issue());
        }
        cache.putItem(item);
    }

    /** Reads an issue the cache does not hold by its node id. */
    private static void outsideOrNew(
            final IssueCall call, final Pace pace, final Cache cache, final String id) {
        outside(call, pace, cache, id);
    }

    /**
     * What a walk of every item left.
     *
     * @param kept How many items it kept as {@link #dropUnlisted} says.
     * @param count The count of items to keep with them.
     */
    private record Walk(int kept, int count) {}

    /**
     * Reads every item's time, then the items whose time differs from the cache's with their
     * values; an item GitHub no longer lists is no item any more.
     *
     * @param look The quick check, whose count of items the walk completes.
     */
    private static Walk stamps(
            final IssueCall call,
            final Pace pace,
            final References.Project project,
            final Cache cache,
            final GitHubGraphQl.Look look) {
        final Map<String, Instant> times = new HashMap<>();
        int listed = 0;
        for (final GitHubGraphQl.ItemStamp stamp :
                HardRefresh.stamps(call, pace, project, null, null)) {
            final @Nullable String issue = stamp.issueId();
            listed += stamp.archived() ? 0 : 1;
            if (issue != null && !stamp.archived()) {
                times.put(issue, stamp.updatedAt());
            }
        }
        final List<String> differ = new ArrayList<>();
        times.forEach(
                (issue, time) -> {
                    final Cached.@Nullable Item held = cache.item(issue);
                    if (held == null
                            || held.archived()
                            || !CacheParts.time(time).equals(held.updatedAt())) {
                        differ.add(issue);
                    }
                });
        final int kept = dropUnlisted(cache, times.keySet());
        readById(call, pace, cache, differ, times);
        cache.itemsCompared();
        final int count = Cache.countWith(look.itemCount(), listed, kept, cache.uncounted());
        if (count == look.itemCount()) {
            cache.counted();
        }
        return new Walk(kept, count);
    }

    /**
     * Drops the items GitHub's whole list does not show: archived or removed, both leave the board.
     * One the adapter put there just now is kept, as the list lags behind it.
     *
     * @return How many it kept.
     */
    private static int dropUnlisted(final Cache cache, final Set<String> listed) {
        cache.listed(listed);
        int kept = 0;
        for (final String issue : cache.itemIssues()) {
            if (listed.contains(issue)) {
                continue;
            }
            if (cache.justPlaced(issue)) {
                kept++;
            } else {
                cache.dropItem(issue);
            }
        }
        return kept;
    }

    /**
     * Reads issues' items with their values by the issues' ids, a hundred a request, and takes each
     * at the time given for its issue; an issue no item of the project holds is passed over.
     */
    private static void readById(
            final IssueCall call,
            final Pace pace,
            final Cache cache,
            final List<String> issues,
            final Map<String, Instant> times) {
        // A hundred a request, fewer while GitHub finds that too costly.
        for (final GitHubGraphQl.IssueOnBoard one :
                HardRefresh.byId(call, pace, cache.projectId(), issues, null)) {
            final @Nullable String itemId = one.itemId();
            if (itemId == null) {
                continue;
            }
            if (one.archived()) {
                // Archived since its time was read: no item any more, as GitHub's list has it.
                cache.dropItem(one.issue().id());
                continue;
            }
            final Instant time = Objects.requireNonNull(times.get(one.issue().id()));
            final List<GitHubGraphQl.ItemValue> values =
                    HardRefresh.values(call, pace, itemId, one.values(), one.valuesPage(), null);
            takeItem(
                    call,
                    pace,
                    cache,
                    new Cached.Item(
                            itemId,
                            one.issue().id(),
                            false,
                            CacheParts.time(time),
                            CacheParts.values(values)));
        }
    }

    /**
     * Takes a whole read of the items in place of the cache's.
     *
     * @return How many items it kept as {@link #dropUnlisted} says.
     */
    private static int replaceItems(
            final IssueCall call,
            final Pace pace,
            final Cache cache,
            final List<Cached.Item> items) {
        final Set<String> read = new HashSet<>();
        for (final Cached.Item item : items) {
            read.add(item.issue());
            final Cached.@Nullable Item held = cache.item(item.issue());
            if (held == null || !held.equals(item)) {
                takeItem(call, pace, cache, item);
            }
        }
        return dropUnlisted(cache, read);
    }

    private static <T> T read(
            final IssueCall call, final Pace pace, final java.util.function.Supplier<T> read) {
        try {
            return pace.read(call, read);
        } catch (final GitHubException e) {
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
        }
    }

    private static List<String> concat(final List<String> first, final List<String> second) {
        final List<String> both = new ArrayList<>(first);
        both.addAll(second);
        return both;
    }
}
