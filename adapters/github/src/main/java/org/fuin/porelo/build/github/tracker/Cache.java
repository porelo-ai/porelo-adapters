package org.fuin.porelo.build.github.tracker;

import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Schema;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.Related;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.jspecify.annotations.Nullable;

/**
 * One GitHub project's cache for one credential: a plain list of its issues, each with the time its
 * last change entered the cache, with the project's items, fields and marks around them. After
 * loading it is the source every view answers from, with no GitHub request.
 *
 * <p>A cache time is the adapter's own clock, never GitHub's, and is never at or before a time
 * already handed out in a change token, even when the clock stands still or goes back, also after a
 * restart, since the last time handed out is kept with the rest. So a change that enters the cache
 * after an answer always lies after that answer's token.
 */
final class Cache {

    /** The form of a token this cache hands out: its cache time in milliseconds. */
    private static final Pattern TOKEN = Pattern.compile("t1:([0-9a-f-]{36}):(\\d{1,18})");

    private final InstantSource clock;

    private String projectId;
    private String projectUpdatedAt;
    private int itemCount;
    private long itemsComparedAt;
    private List<Cached.Field> fields;
    private List<Cached.Field> issueFields;
    private final Map<String, Cached.Repository> repositories = new LinkedHashMap<>();

    /**
     * The issues by node id. Its own type, so that the architecture test sees which methods walk
     * all of them: only those that run once per call.
     */
    private final Counted issues = new Counted();

    /** How often the issues changed; the indexes below are rebuilt when it moved. */
    private long issuesChanged;

    private long indexedAt = -1;
    private Map<String, List<Cached.Issue>> childrenOf = Map.of();

    /** The node ids of the issues each issue blocks. */
    private Map<String, List<String>> blocking = Map.of();

    private Map<String, String> idByReference = Map.of();
    private Map<String, String> idByLowerReference = Map.of();

    /** Each issue's model as last built, taken again while all it was built from is the same. */
    private final Map<String, Built> built = new HashMap<>();

    private @Nullable List<Cached.Field> boardFrom;
    private @Nullable List<Cached.Field> boardIssueFieldsFrom;
    private IssueModel.@Nullable Board boardBuilt;
    private final Map<String, Cached.Item> items = new LinkedHashMap<>();
    private final Map<String, Cached.Left> left = new LinkedHashMap<>();
    private final Set<String> readAgain = new LinkedHashSet<>();

    /**
     * How long after the adapter's own write a read that does not show it is taken to lag behind
     * it: GitHub's reads are seen to catch up within the soft refresh's filter catch-up.
     */
    static final java.time.Duration WRITE_WINDOW = java.time.Duration.ofSeconds(60);

    /**
     * How long GitHub's count may lack an item its lists show already; its lag is below five
     * seconds. A longer time would hide an item somebody else removed behind the adapter's own.
     */
    static final java.time.Duration COUNT_BEHIND = java.time.Duration.ofSeconds(10);

    /** The adapter's own writes still in their window, by the issue's node id; never stored. */
    private final Map<String, Written> written = new HashMap<>();

    /**
     * An issue as the adapter's own write left it: its parts that move a version, GitHub's time of
     * it then, its item then, and the end of the window a read that differs is refused in.
     */
    private record Written(
            Cached.Issue quiet,
            String updatedAt,
            Cached.@Nullable Item item,
            java.time.Instant until) {}

    /**
     * The items the adapter put on the board, by their issue's node id, while no list of GitHub's
     * has shown them or its count may lack them; never stored.
     */
    private final Map<String, Placed> placed = new HashMap<>();

    /**
     * The issues the adapter put on the board by a write that answered no item, since when: the
     * item a read by id brings is the adapter's own; never stored.
     */
    private final Map<String, java.time.Instant> placing = new HashMap<>();

    /**
     * An item the adapter put on the board.
     *
     * @param since When.
     * @param counted Whether GitHub's count has shown it.
     * @param listed Whether a list of GitHub's has shown it.
     */
    private record Placed(java.time.Instant since, boolean counted, boolean listed) {}

    /** Held while GitHub is read for this cache, so the views it answers never wait on GitHub. */
    private final Object refreshing = new Object();

    private long hardRefreshAt;
    private long lastStamped;
    private long lastHandedOut;
    private String cacheId;

    /** Whether the cache changed since it was last written. */
    private boolean dirty;

    /**
     * Makes a cache from what its file held.
     *
     * @param state What it holds.
     * @param clock The adapter's clock.
     */
    Cache(final Cached.State state, final InstantSource clock) {
        this.clock = clock;
        projectId = state.projectId();
        projectUpdatedAt = state.projectUpdatedAt();
        itemCount = state.itemCount();
        itemsComparedAt = state.itemsComparedAt();
        fields = state.fields();
        issueFields = state.issueFields();
        state.repositories().forEach(r -> repositories.put(r.repository(), r));
        state.issues().forEach(i -> issues.put(i.id(), i));
        state.items().forEach(i -> items.put(i.issue(), i));
        state.left().forEach(l -> left.put(l.id(), l));
        readAgain.addAll(state.readAgain());
        hardRefreshAt = state.hardRefreshAt();
        lastStamped = state.lastStamped();
        lastHandedOut = state.lastHandedOut();
        cacheId = state.cacheId();
        // An archived item is none; a file written before may hold one.
        state.items().stream()
                .filter(Cached.Item::archived)
                .forEach(archived -> dropItem(archived.issue()));
    }

    /** {@return what the cache holds, as its file keeps it} */
    synchronized Cached.State state() {
        return new Cached.State(
                projectId,
                projectUpdatedAt,
                itemCount,
                itemsComparedAt,
                fields,
                issueFields,
                new ArrayList<>(repositories.values()),
                new ArrayList<>(issues.values()),
                new ArrayList<>(items.values()),
                new ArrayList<>(left.values()),
                new ArrayList<>(readAgain),
                hardRefreshAt,
                lastStamped,
                lastHandedOut,
                cacheId);
    }

    /**
     * Empties the cache, as before its first hard refresh, once memory ran short in a change of it:
     * what it holds then may be half of a board, which must not be answered or stored as the whole.
     * The times handed out stay taken. Its file is left as it is.
     */
    synchronized void forget() {
        hardRefreshAt = 0;
        projectId = "";
        projectUpdatedAt = Cached.State.empty().projectUpdatedAt();
        itemCount = 0;
        itemsComparedAt = 0;
        fields = List.of();
        issueFields = List.of();
        repositories.clear();
        issues.clear();
        items.clear();
        left.clear();
        readAgain.clear();
        built.clear();
        namedByReference.clear();
        written.clear();
        placed.clear();
        placing.clear();
        dirty = false;
    }

    /** {@return whether a hard refresh ever filled the cache} */
    synchronized boolean loaded() {
        return hardRefreshAt > 0;
    }

    /**
     * Takes the time a change enters the cache by: the clock, but never before a time given to an
     * earlier change nor at or before a time handed out.
     *
     * @return The cache time.
     */
    private long stamp() {
        dirty = true;
        lastStamped = Math.max(Math.max(clock.millis(), lastStamped), lastHandedOut + 1);
        return lastStamped;
    }

    /**
     * What a hard refresh read, taken in whole in place of everything the cache held.
     *
     * @param projectId The project's node id.
     * @param projectUpdatedAt The project's {@code updatedAt}.
     * @param fields The project's fields.
     * @param issueFields The organization's issue field definitions.
     * @param repositories What was seen of each repository.
     * @param read The issues, the outside ones among them; their cache times are replaced.
     * @param items The project's items, in its order.
     * @return The cache time every issue carries.
     */
    synchronized long hardRefresh(
            final String projectId,
            final String projectUpdatedAt,
            final List<Cached.Field> fields,
            final List<Cached.Field> issueFields,
            final List<Cached.Repository> repositories,
            final List<Cached.Issue> read,
            final List<Cached.Item> items) {
        return hardRefresh(
                projectId,
                projectUpdatedAt,
                fields,
                issueFields,
                repositories,
                read,
                items,
                (int) items.stream().filter(i -> !i.archived()).count(),
                (int) items.stream().filter(i -> !i.archived()).count());
    }

    /**
     * Takes a project read whole, as {@link #hardRefresh(String, String, List, List, List, List,
     * List)} does, with GitHub's own count of its items, drafts among them.
     *
     * <p>An item the adapter put on the board just now stays when the read lacks it; the project's
     * time held stays with it, so the next refresh compares again.
     *
     * @param itemCount GitHub's count of the project's items.
     * @param listed How many items GitHub listed, drafts among them.
     * @return The cache time every issue carries.
     */
    synchronized long hardRefresh(
            final String projectId,
            final String projectUpdatedAt,
            final List<Cached.Field> fields,
            final List<Cached.Field> issueFields,
            final List<Cached.Repository> repositories,
            final List<Cached.Issue> read,
            final List<Cached.Item> items,
            final int itemCount,
            final int listed) {
        final long at = stamp();
        final String heldTime = this.projectUpdatedAt;
        this.projectId = projectId;
        this.projectUpdatedAt = projectUpdatedAt;
        this.fields = List.copyOf(fields);
        this.issueFields = List.copyOf(issueFields);
        this.repositories.clear();
        repositories.forEach(r -> this.repositories.put(r.repository(), r));
        // A read that lags behind a copy the cache holds, or behind the adapter's own write in its
        // window, keeps the copy held.
        final Map<String, Cached.Issue> heldIssues = new HashMap<>(issues);
        final Map<String, Cached.Item> heldItems = new HashMap<>(this.items);
        issues.clear();
        for (final Cached.Issue issue : read) {
            final Cached.@Nullable Issue held = heldIssues.get(issue.id());
            issues.put(
                    issue.id(),
                    (held != null && lags(issue, held) ? held : made(issue, held)).at(at));
        }
        this.items.clear();
        for (final Cached.Item item : items) {
            final Cached.@Nullable Item held = heldItems.get(item.issue());
            this.items.put(item.issue(), held != null && lags(item, held) ? held : item);
        }
        listed(this.items.keySet());
        int kept = 0;
        for (final String own : placed.keySet()) {
            final Cached.@Nullable Item held = heldItems.get(own);
            if (held != null
                    && issues.containsKey(own)
                    && !java.util.Objects.requireNonNull(placed.get(own)).listed()
                    && inWindow(java.util.Objects.requireNonNull(placed.get(own)).since())) {
                this.items.put(own, held);
                kept++;
            }
        }
        if (kept > 0) {
            this.projectUpdatedAt = heldTime;
        }
        this.itemCount = countWith(itemCount, listed, kept, uncounted());
        itemsComparedAt = at;
        left.clear();
        readAgain.clear();
        hardRefreshAt = at;
        cacheId = java.util.UUID.randomUUID().toString();
        return at;
    }

    /**
     * Takes one issue's change, and its item's when it is one, under a fresh cache time; an item of
     * null leaves the issue's item as it is.
     *
     * @param issue The issue as GitHub now holds it.
     * @param item Its item as GitHub now holds it; null to keep the one held.
     * @return The cache time it carries.
     */
    synchronized long put(final Cached.Issue issue, final Cached.@Nullable Item item) {
        final Cached.@Nullable Issue held = issues.get(issue.id());
        if (held != null && lags(issue, held)) {
            if (item != null) {
                putItem(item);
            }
            return java.util.Objects.requireNonNull(issues.get(issue.id())).at();
        }
        return store(issue, item);
    }

    /**
     * Takes one issue, and its item when given, under a fresh cache time, as {@link #put} does for
     * a read, but with no read's check: the adapter's own write, or a read already checked.
     */
    private long store(final Cached.Issue issue, final Cached.@Nullable Item item) {
        final Cached.@Nullable Issue held = issues.get(issue.id());
        final long at = stamp();
        final Cached.@Nullable Issue before = held;
        final boolean linkableBefore = before != null && linkable(before, items.get(before.id()));
        if (before != null) {
            touchAround(before, issue, at);
        } else if (issue.parent() != null) {
            touch(issue.parent(), at);
        }
        issues.put(issue.id(), made(issue, held).at(at));
        if (item != null) {
            items.put(item.issue(), item);
        }
        if (before != null && linkableBefore != linkable(issue, items.get(issue.id()))) {
            // Closed while no item, or the reverse: its parent and blocked ones name it no more.
            touchNamers(issue.id(), issue.parent(), at);
        }
        left.remove(issue.id());
        readAgain.remove(issue.id());
        return at;
    }

    /**
     * Takes an issue whose version did not change, keeping its cache time, so it is told to no
     * caller again.
     *
     * @param issue The issue as GitHub now holds it.
     */
    synchronized void keep(final Cached.Issue issue) {
        final Cached.@Nullable Issue before = issues.get(issue.id());
        if (before != null && lags(issue, before)) {
            return;
        }
        final Cached.Issue kept = made(issue, before).at(before == null ? stamp() : before.at());
        if (kept.equals(before)) {
            return;
        }
        issues.put(issue.id(), kept);
        dirty = true;
    }

    /**
     * {@return a read with the creation time of the copy held where the read does not say it, as a
     * GraphQL read does not: the time an issue was made never changes}
     */
    private static Cached.Issue made(final Cached.Issue read, final Cached.@Nullable Issue held) {
        if (read.createdAt() != null || held == null || held.createdAt() == null) {
            return read;
        }
        return new Cached.Issue(
                read.id(),
                read.repository(),
                read.number(),
                read.databaseId(),
                read.url(),
                read.title(),
                read.body(),
                read.state(),
                read.stateReason(),
                read.type(),
                read.labels(),
                read.assignees(),
                read.author(),
                read.authorStanding(),
                read.updatedAt(),
                held.createdAt(),
                read.closedAt(),
                read.comments(),
                read.own(),
                read.parent(),
                read.blockedBy(),
                read.children(),
                read.subIssues(),
                read.blockers(),
                read.outside(),
                read.at());
    }

    /**
     * {@return whether GitHub's time of a copy read lies before that of the copy the cache holds:
     * the read lags behind it, and never replaces it}
     */
    private static boolean older(final @Nullable String read, final @Nullable String held) {
        return read != null && held != null && compared(read, held) < 0;
    }

    /** {@return whether GitHub's time of a copy read lies after that of a copy written} */
    private static boolean newer(final @Nullable String read, final @Nullable String written) {
        return read == null || written == null || compared(read, written) > 0;
    }

    /** Compares two of GitHub's times; one that is no time counts as the later, so it is taken. */
    private static int compared(final String one, final String other) {
        try {
            return java.time.Instant.parse(one).compareTo(java.time.Instant.parse(other));
        } catch (final java.time.format.DateTimeParseException e) {
            return 1;
        }
    }

    /**
     * {@return whether an issue read lags behind the copy held: GitHub's time of it lies before the
     * held one's, or the adapter's own write of it is in its window and the read neither shows it
     * nor carries a later time; GitHub keeps whole seconds, and a write of a link or by REST leaves
     * the copy's time as it was, so only the window tells such a read apart}
     */
    private boolean lags(final Cached.Issue read, final Cached.Issue held) {
        if (older(read.updatedAt(), held.updatedAt())) {
            return true;
        }
        final @Nullable Written own = writing(read.id());
        if (own == null) {
            return false;
        }
        if (newer(read.updatedAt(), own.updatedAt()) || read.quiet().equals(own.quiet())) {
            written.remove(read.id());
            return false;
        }
        // Read again by the next poll, until the window ends: a change of another's that moved no
        // time on GitHub is then taken, never left unread.
        if (readAgain.add(read.id())) {
            dirty = true;
        }
        return true;
    }

    /**
     * {@return whether an item read lags behind the item held, as {@link #lags} judges an issue}
     */
    private boolean lags(final Cached.Item read, final Cached.Item held) {
        if (older(read.updatedAt(), held.updatedAt())) {
            return true;
        }
        final @Nullable Written own = writing(read.issue());
        final Cached.@Nullable Item item = own == null ? null : own.item();
        return item != null && !newer(read.updatedAt(), item.updatedAt()) && !read.equals(item);
    }

    /** {@return the adapter's own write of an issue while its window lasts; null after it} */
    private @Nullable Written writing(final String id) {
        final @Nullable Written own = written.get(id);
        if (own != null && !clock.instant().isBefore(own.until())) {
            written.remove(id);
            return null;
        }
        return own;
    }

    /** Marks issues as the adapter's own write left them, opening each one's window. */
    private void wrote(final @Nullable String... ids) {
        final java.time.Instant at = clock.instant();
        written.values().removeIf(own -> !at.isBefore(own.until()));
        final java.time.Instant until = at.plus(WRITE_WINDOW);
        for (final @Nullable String id : ids) {
            final Cached.@Nullable Issue now = id == null ? null : issues.get(id);
            if (now != null) {
                written.put(
                        now.id(),
                        new Written(now.quiet(), now.updatedAt(), items.get(now.id()), until));
            }
        }
    }

    /**
     * Takes an item's change, moving its issue's cache time.
     *
     * @param item The item as GitHub now holds it.
     * @return The cache time its issue carries; 0 when the cache holds no such issue.
     */
    synchronized long putItem(final Cached.Item item) {
        final Cached.@Nullable Issue issue = issues.get(item.issue());
        if (issue == null) {
            return 0;
        }
        final Cached.@Nullable Item held = items.get(item.issue());
        if (held != null && lags(item, held)) {
            return issue.at();
        }
        items.put(item.issue(), item);
        final long at = stamp();
        issues.put(issue.id(), issue.at(at));
        if (linkable(issue, held) != linkable(issue, item)) {
            // A closed issue whose item came back, or went to the archive, is named by its parent
            // and blocked ones again, or no more.
            touchNamers(issue.id(), issue.parent(), at);
        }
        return at;
    }

    /**
     * Drops an issue's item, as GitHub removed it from the project, moving the issue's cache time.
     *
     * @param issueId The issue's node id.
     */
    synchronized void dropItem(final String issueId) {
        final Cached.@Nullable Item item = items.remove(issueId);
        if (item != null) {
            final Cached.@Nullable Issue issue = issues.get(issueId);
            if (issue != null) {
                final long at = stamp();
                issues.put(issueId, issue.at(at));
                if (!linkable(issue, null)) {
                    // A closed issue archived or taken off leaves its parent's and blocked ones'
                    // answers.
                    touchNamers(issueId, issue.parent(), at);
                }
            }
        }
    }

    /**
     * Drops an issue that left: deleted, transferred or no longer covered.
     *
     * @param issueId The issue's node id.
     */
    synchronized void leave(final String issueId) {
        final Cached.@Nullable Issue issue = issues.remove(issueId);
        if (items.remove(issueId) != null) {
            // GitHub counts its item no more, or counts it again under the issue's new id.
            itemCount--;
        }
        readAgain.remove(issueId);
        if (issue != null) {
            final long at = stamp();
            left.put(issueId, new Cached.Left(issueId, issue.reference(), at));
            // Its parent no longer has it among its sub-issues.
            touch(issue.parent(), at);
        }
    }

    /**
     * Marks an issue to be read again, as a write to it ended unclear.
     *
     * @param issueId The issue's node id.
     */
    synchronized void markReadAgain(final String issueId) {
        readAgain.add(issueId);
        dirty = true;
    }

    /**
     * Marks an issue to be read again at the next refresh, named by its reference.
     *
     * @param reference The issue's reference, {@code owner/repository#number}.
     */
    synchronized void markReadAgainByReference(final String reference) {
        final @Nullable String id = idOf(reference, null);
        if (id != null) {
            markReadAgain(id);
        }
    }

    /** {@return the node ids of the issues to read again} */
    synchronized Set<String> readAgain() {
        return Set.copyOf(readAgain);
    }

    /** {@return one issue by its node id; null when the cache holds none} */
    synchronized Cached.@Nullable Issue issue(final String issueId) {
        return issues.get(issueId);
    }

    /** {@return the item of an issue; null when it is none} */
    synchronized Cached.@Nullable Item item(final String issueId) {
        return items.get(issueId);
    }

    /**
     * Names the node id of the issue a reference names, as the cache holds it.
     *
     * @param reference The reference, {@code owner/name#number}.
     * @param before The issue whose parent it is, as the cache held it; its parent stands when the
     *     cache holds no issue of the reference, so a parent outside is kept.
     * @return The node id; null when the cache holds none.
     */
    synchronized @Nullable String idOf(
            final String reference, final Cached.@Nullable Issue before) {
        final @Nullable String id = index().idByReference.get(reference);
        if (id != null) {
            return id;
        }
        return before == null ? null : before.parent();
    }

    /**
     * Names in an issue read from GitHub only the sub-issues and blockers an answer from the cache
     * names: an issue the cache holds as closed and no item is left out, so the issue has the
     * version its answer from the cache has.
     *
     * @param read The issue as read from GitHub.
     * @return The issue, its links as the cache's answer names them.
     */
    synchronized TrackerIssue linksAsHeld(final TrackerIssue read) {
        return linksAsHeld(read, java.util.Set.of());
    }

    /**
     * Keeps an issue's links as {@link #linksAsHeld(TrackerIssue)} does, and those to the issues
     * given, which a write names.
     *
     * @param read The issue as read.
     * @param named The issues whose links stay, by lower-case reference.
     * @return It with the links kept.
     */
    synchronized TrackerIssue linksAsHeld(
            final TrackerIssue read, final java.util.Set<String> named) {
        final List<String> children = linkableOf(read.children(), named);
        final List<String> blockedBy = linkableOf(read.blockedBy(), named);
        if (children.size() == read.children().size()
                && blockedBy.size() == read.blockedBy().size()) {
            return read;
        }
        return new TrackerIssue(
                read.reference(),
                read.url(),
                read.title(),
                read.body(),
                read.state(),
                read.transitions(),
                read.type(),
                read.labels(),
                read.assignees(),
                read.fields(),
                read.fieldKinds(),
                read.parent(),
                children,
                blockedBy,
                read.version(),
                read.updated(),
                read.created(),
                read.author(),
                read.authorStanding(),
                read.archived(),
                read.closed(),
                read.fieldsSet(),
                read.scope(),
                read.number());
    }

    private List<String> linkableOf(
            final List<String> references, final java.util.Set<String> named) {
        final List<String> kept = new ArrayList<>(references.size());
        for (final String reference : references) {
            @Nullable String id = index().idByReference.get(reference);
            if (id == null) {
                id = index().idByLowerReference.get(reference.toLowerCase(java.util.Locale.ROOT));
            }
            final Cached.@Nullable Issue held = id == null ? null : issues.get(id);
            if (held == null
                    || linkable(held, items.get(held.id()))
                    || named.contains(reference.toLowerCase(java.util.Locale.ROOT))) {
                kept.add(reference);
            }
        }
        return kept;
    }

    /** {@return the node ids of a repository's open issues the cache holds} */
    synchronized List<String> openIds(final String repository) {
        final List<String> open = new ArrayList<>();
        for (final Cached.Issue issue : issues.values()) {
            if (!issue.outside()
                    && issue.repository().equals(repository)
                    && "open".equals(issue.state())) {
                open.add(issue.id());
            }
        }
        return open;
    }

    /**
     * What a write needs of an issue the cache holds: its model, node id, item and the node ids of
     * the issues it links to.
     *
     * @param model The issue as the interface's model holds it.
     * @param node Its node id.
     * @param item Its item's id; null when it is no item.
     * @param links The node ids of its parent, children and blockers, by reference in lower case.
     */
    record Known(Issue model, String node, @Nullable String item, Map<String, String> links) {}

    /**
     * Names what a write needs of an issue, from the cache.
     *
     * @param reference The issue, {@code owner/name#number}.
     * @return It; null when the cache holds no such issue, or holds it to be read again.
     */
    synchronized @Nullable Known knownFor(final String reference) {
        final String wanted = reference.toLowerCase(java.util.Locale.ROOT);
        final @Nullable String wantedId = index().idByLowerReference.get(wanted);
        final Cached.@Nullable Issue found = wantedId == null ? null : issues.get(wantedId);
        if (found != null) {
            final Cached.Issue issue = found;
            if (readAgain.contains(issue.id())) {
                return null;
            }
            final Map<String, String> links = new LinkedHashMap<>();
            final java.util.function.Consumer<@Nullable String> link =
                    id -> {
                        final Cached.@Nullable Issue other = id == null ? null : issues.get(id);
                        if (other != null) {
                            links.put(
                                    other.reference().toLowerCase(java.util.Locale.ROOT),
                                    other.id());
                        }
                    };
            link.accept(issue.parent());
            issue.blockedBy().forEach(link);
            for (final Cached.Issue other : childrenOf.getOrDefault(issue.id(), List.of())) {
                link.accept(other.id());
            }
            final Cached.@Nullable Item item = items.get(issue.id());
            return new Known(
                    model(issue, modelBoard()), issue.id(), item == null ? null : item.id(), links);
        }
        return null;
    }

    /**
     * Answers one issue as the cache now holds it.
     *
     * @param id Its node id.
     * @return It; null when the cache holds no such issue.
     */
    synchronized @Nullable Issue answer(final String id) {
        final Cached.@Nullable Issue issue = issues.get(id);
        return issue == null ? null : model(issue, modelBoard());
    }

    /**
     * Takes what a write's answer shows of an issue on the project, under a fresh cache time: its
     * issue's parts as GitHub answered them and its item with all its values.
     *
     * @param issue The issue as the answer shows it.
     * @param item Its item; null to keep the item held.
     * @param web The instance's web root.
     * @return Whether it was taken; false when the cache holds no such issue.
     */
    synchronized boolean lay(
            final GitHubGraphQl.BoardIssue issue,
            final Cached.@Nullable Item item,
            final String web) {
        return lay(issue, item, web, false);
    }

    /**
     * Takes what the answer of the adapter's own write shows of an issue on the project, as {@link
     * #lay(GitHubGraphQl.BoardIssue, Cached.Item, String)} takes a read, and opens its window.
     *
     * @param issue The issue as the answer shows it.
     * @param item Its item; null to keep the item held.
     * @param web The instance's web root.
     * @param added Whether the write itself put the issue on the board.
     * @return Whether it was taken; false when the cache holds no such issue.
     */
    synchronized boolean layWritten(
            final GitHubGraphQl.BoardIssue issue,
            final Cached.@Nullable Item item,
            final String web,
            final boolean added) {
        if (added) {
            placedUnanswered(issue.id());
        }
        return lay(issue, item, web, true);
    }

    private boolean lay(
            final GitHubGraphQl.BoardIssue issue,
            final Cached.@Nullable Item item,
            final String web,
            final boolean own) {
        final Cached.@Nullable Issue held = issues.get(issue.id());
        if (held == null) {
            return false;
        }
        final Cached.Issue read = CacheParts.outside(issue, web);
        // A first page of blockers short of their count keeps the list held.
        final List<String> blockedBy =
                read.blockedBy().size() < read.blockers() ? held.blockedBy() : read.blockedBy();
        // So does a first page of sub-issues short of their count.
        final List<String> children =
                read.children().size() < read.subIssues() ? held.children() : read.children();
        final Cached.Issue now =
                new Cached.Issue(
                        held.id(),
                        held.repository(),
                        held.number(),
                        held.databaseId(),
                        held.url(),
                        read.title(),
                        read.body(),
                        read.state(),
                        read.stateReason(),
                        read.type(),
                        read.labels(),
                        read.assignees(),
                        held.author(),
                        held.authorStanding(),
                        read.updatedAt(),
                        held.createdAt(),
                        read.closedAt(),
                        held.comments(),
                        held.own(),
                        read.parent(),
                        blockedBy,
                        children,
                        read.subIssues(),
                        read.blockers(),
                        held.outside(),
                        0);
        final boolean off = !items.containsKey(now.id());
        if (own) {
            store(now, item);
            wrote(now.id());
        } else {
            put(now, item);
        }
        if (off) {
            count(now.id());
        }
        return true;
    }

    /** Counts an item just laid, as GitHub does, when the adapter itself put it on the board. */
    private void count(final String id) {
        final java.time.@Nullable Instant since = placing.get(id);
        final Cached.@Nullable Item item = items.get(id);
        if (since != null && inWindow(since) && item != null && !item.archived()) {
            itemCount++;
            placed.put(id, new Placed(since, false, false));
            placing.remove(id);
        }
    }

    /** {@return whether a write of then is in its window; not once the clock went back past it} */
    private boolean inWindow(final java.time.Instant since) {
        final java.time.Instant at = clock.instant();
        return !at.isBefore(since) && at.isBefore(since.plus(WRITE_WINDOW));
    }

    /**
     * Remembers that the adapter's own write put an issue on the board, until its item is laid;
     * nothing when the cache holds its item.
     *
     * @param id The issue's node id.
     */
    synchronized void placedUnanswered(final String id) {
        if (!items.containsKey(id)) {
            placing.put(id, clock.instant());
        }
    }

    /**
     * {@return whether an issue's item is one the adapter put on the board so short ago that a read
     * of GitHub's without it lags: no list has shown it yet}
     *
     * @param id The issue's node id.
     */
    synchronized boolean justPlaced(final String id) {
        final @Nullable Placed own = placed.get(id);
        return own != null && !own.listed() && inWindow(own.since()) && items.containsKey(id);
    }

    /** {@return how many items GitHub's count may lack, as the adapter put them there just now} */
    synchronized int uncounted() {
        placed.values().removeIf(own -> !inWindow(own.since()));
        placing.values().removeIf(since -> !inWindow(since));
        return (int)
                placed.entrySet().stream()
                        .filter(own -> behind(own.getValue()) && items.containsKey(own.getKey()))
                        .count();
    }

    /** {@return how many of {@link #uncounted()} no list of GitHub's has shown either} */
    synchronized int unshown() {
        final int lacking = uncounted();
        return Math.min(
                lacking,
                (int)
                        placed.entrySet().stream()
                                .filter(own -> !own.getValue().listed())
                                .filter(own -> !own.getValue().counted())
                                .filter(own -> items.containsKey(own.getKey()))
                                .count());
    }

    /** {@return whether GitHub's count may lack an item the adapter put on the board} */
    private boolean behind(final Placed own) {
        return !own.counted()
                && (!own.listed() || clock.instant().isBefore(own.since().plus(COUNT_BEHIND)));
    }

    /** Takes that GitHub's count holds every item the adapter put on the board. */
    synchronized void counted() {
        placed.values().removeIf(Placed::listed);
        placed.replaceAll((id, own) -> new Placed(own.since(), true, false));
    }

    /**
     * Takes that a list of GitHub's names items: each is like any other from now on, but that
     * GitHub's count may lack it a moment longer.
     *
     * @param ids Their issues' node ids.
     */
    synchronized void listed(final java.util.Collection<String> ids) {
        for (final String id : ids) {
            placed.computeIfPresent(
                    id, (key, own) -> own.counted() ? null : new Placed(own.since(), false, true));
        }
    }

    /**
     * {@return the count of items to keep after a whole list: GitHub's count, and those of the
     * adapter's own it lacks, like the list or behind it}
     *
     * @param count GitHub's count.
     * @param listed How many items the list showed, drafts among them.
     * @param kept How many it lacked.
     * @param uncounted How many GitHub's count may lack.
     */
    static int countWith(final int count, final int listed, final int kept, final int uncounted) {
        return count + Math.clamp((long) listed + kept - count, 0, Math.max(kept, uncounted));
    }

    /**
     * Takes one value of an issue's item as a write set it, where GitHub answered no item.
     *
     * @param id The issue's node id.
     * @param field The project field's id.
     * @param value The value; null when the write cleared it.
     * @return Whether it was taken; false when the cache holds no item of the issue.
     */
    synchronized boolean layValue(
            final String id, final String field, final Cached.@Nullable Value value) {
        final Cached.@Nullable Issue issue = issues.get(id);
        final Cached.@Nullable Item item = items.get(id);
        if (issue == null || item == null) {
            return false;
        }
        final List<Cached.Value> values = new ArrayList<>();
        item.values().stream().filter(v -> !v.fieldId().equals(field)).forEach(values::add);
        if (value != null) {
            values.add(value);
        }
        store(issue, new Cached.Item(item.id(), id, item.archived(), item.updatedAt(), values));
        wrote(id);
        return true;
    }

    /**
     * Takes a REST update GitHub saved, as the write set it, under a fresh cache time; a part of
     * null stays as held.
     *
     * @param id The issue's node id.
     * @param state {@code open} or {@code closed}; null to keep it.
     * @param reason Why it was closed, as GitHub names it; read only with a state.
     * @param labels Its labels; null to keep them.
     * @param assignees Its assignees' logins; null to keep them.
     * @param type Its type's name, {@code ""} for none; null to keep it.
     * @return Whether it was taken; false when the cache holds no such issue.
     */
    synchronized boolean layRest(
            final String id,
            final @Nullable String state,
            final @Nullable String reason,
            final @Nullable List<String> labels,
            final @Nullable List<String> assignees,
            final @Nullable String type) {
        final Cached.@Nullable Issue held = issues.get(id);
        if (held == null) {
            return false;
        }
        final boolean closing = "closed".equals(state) && !"closed".equals(held.state());
        store(
                new Cached.Issue(
                        held.id(),
                        held.repository(),
                        held.number(),
                        held.databaseId(),
                        held.url(),
                        held.title(),
                        held.body(),
                        state == null ? held.state() : state,
                        state == null ? held.stateReason() : "open".equals(state) ? null : reason,
                        type == null ? held.type() : type.isEmpty() ? null : type,
                        labels == null ? held.labels() : labels,
                        assignees == null ? held.assignees() : assignees,
                        held.author(),
                        held.authorStanding(),
                        held.updatedAt(),
                        held.createdAt(),
                        closing
                                ? clock.instant().toString()
                                : "open".equals(state) ? null : held.closedAt(),
                        held.comments(),
                        held.own(),
                        held.parent(),
                        held.blockedBy(),
                        held.children(),
                        held.subIssues(),
                        held.blockers(),
                        held.outside(),
                        0),
                null);
        wrote(id);
        return true;
    }

    /**
     * Takes a title or body a write set, under a fresh cache time.
     *
     * @param id The issue's node id.
     * @param title Its title; null to keep it.
     * @param body Its body; null to keep it.
     */
    synchronized void layText(
            final String id, final @Nullable String title, final @Nullable String body) {
        final Cached.@Nullable Issue held = issues.get(id);
        if (held != null) {
            store(
                    with(
                            held,
                            title == null ? held.title() : title,
                            body == null ? held.body() : body,
                            held.parent(),
                            held.blockedBy()),
                    null);
            wrote(id);
        }
    }

    /**
     * Takes a parent a write set, under a fresh cache time for the issue and both parents.
     *
     * @param id The issue's node id.
     * @param parent Its parent's node id; null for none.
     */
    synchronized void layParent(final String id, final @Nullable String parent) {
        final Cached.@Nullable Issue held = issues.get(id);
        if (held == null || java.util.Objects.equals(held.parent(), parent)) {
            return;
        }
        final @Nullable String before = held.parent();
        if (before != null && issues.get(before) instanceof Cached.Issue old) {
            issues.put(before, counted(old, -1, id));
        }
        if (parent != null && issues.get(parent) instanceof Cached.Issue now) {
            issues.put(parent, counted(now, 1, id));
        }
        // The issue's put moves the cache times of both parents as well.
        store(with(held, held.title(), held.body(), parent, held.blockedBy()), null);
        wrote(id, before, parent);
    }

    /**
     * Takes the order of an issue's sub-issues the adapter's own write set, under a fresh cache
     * time, and opens its window; the parent links still say which issues are its children.
     *
     * @param id The issue's node id.
     * @param children Its sub-issues' node ids, in GitHub's order.
     */
    synchronized void layChildren(final String id, final List<String> children) {
        final Cached.@Nullable Issue held = issues.get(id);
        if (held != null && !held.children().equals(children)) {
            store(withChildren(held, children), null);
            wrote(id);
        }
    }

    /**
     * Takes the order of an issue's sub-issues as GitHub's read of it shows it, unless the read
     * lags behind the adapter's own write of it.
     *
     * @param id The issue's node id.
     * @param children Its sub-issues' node ids, in GitHub's order.
     */
    synchronized void takeChildren(final String id, final List<String> children) {
        final Cached.@Nullable Issue held = issues.get(id);
        if (held != null && !held.children().equals(children)) {
            put(withChildren(held, children), null);
        }
    }

    /** {@return an issue with another order of its sub-issues} */
    static Cached.Issue withChildren(final Cached.Issue held, final List<String> children) {
        return new Cached.Issue(
                held.id(),
                held.repository(),
                held.number(),
                held.databaseId(),
                held.url(),
                held.title(),
                held.body(),
                held.state(),
                held.stateReason(),
                held.type(),
                held.labels(),
                held.assignees(),
                held.author(),
                held.authorStanding(),
                held.updatedAt(),
                held.createdAt(),
                held.closedAt(),
                held.comments(),
                held.own(),
                held.parent(),
                held.blockedBy(),
                children,
                held.subIssues(),
                held.blockers(),
                held.outside(),
                0);
    }

    /**
     * Takes the blockers a write set, under a fresh cache time.
     *
     * @param id The issue's node id.
     * @param blockedBy Its blockers' node ids.
     */
    synchronized void layBlockers(final String id, final List<String> blockedBy) {
        final Cached.@Nullable Issue held = issues.get(id);
        if (held != null) {
            store(with(held, held.title(), held.body(), held.parent(), blockedBy), null);
            wrote(id);
        }
    }

    /** {@return the node ids of an issue's children, as the cache holds them} */
    synchronized List<String> childrenOf(final String id) {
        final List<String> children = new ArrayList<>();
        for (final Cached.Issue issue : index().childrenOf.getOrDefault(id, List.of())) {
            children.add(issue.id());
        }
        return children;
    }

    private static Cached.Issue with(
            final Cached.Issue held,
            final String title,
            final String body,
            final @Nullable String parent,
            final List<String> blockedBy) {
        return new Cached.Issue(
                held.id(),
                held.repository(),
                held.number(),
                held.databaseId(),
                held.url(),
                title,
                body,
                held.state(),
                held.stateReason(),
                held.type(),
                held.labels(),
                held.assignees(),
                held.author(),
                held.authorStanding(),
                held.updatedAt(),
                held.createdAt(),
                held.closedAt(),
                held.comments(),
                held.own(),
                parent,
                blockedBy,
                held.children(),
                held.subIssues(),
                blockers(held, blockedBy),
                held.outside(),
                0);
    }

    /**
     * {@return the count of an issue's blockers after its list changed; a list shorter than its
     * count holds only the first of them, so the count moves by as many as the list did}
     */
    private static int blockers(final Cached.Issue held, final List<String> blockedBy) {
        if (blockedBy.equals(held.blockedBy())) {
            return held.blockers();
        }
        return held.blockedBy().size() < held.blockers()
                ? Math.max(0, held.blockers() + blockedBy.size() - held.blockedBy().size())
                : blockedBy.size();
    }

    /**
     * {@return an issue with its count of sub-issues moved by one, and one sub-issue taken from or
     * put at the end of its order, as GitHub appends a sub-issue it adds}
     *
     * @param held The parent as held.
     * @param by One more or one fewer.
     * @param child The sub-issue's node id.
     */
    private static Cached.Issue counted(final Cached.Issue held, final int by, final String child) {
        final List<String> children = new ArrayList<>(held.children());
        children.remove(child);
        if (by > 0) {
            children.add(child);
        }
        return new Cached.Issue(
                held.id(),
                held.repository(),
                held.number(),
                held.databaseId(),
                held.url(),
                held.title(),
                held.body(),
                held.state(),
                held.stateReason(),
                held.type(),
                held.labels(),
                held.assignees(),
                held.author(),
                held.authorStanding(),
                held.updatedAt(),
                held.createdAt(),
                held.closedAt(),
                held.comments(),
                held.own(),
                held.parent(),
                held.blockedBy(),
                children,
                Math.max(0, held.subIssues() + by),
                held.blockers(),
                held.outside(),
                held.at());
    }

    /** {@return the project's fields as a write names them} */
    synchronized ProjectFieldsRead fieldsRead() {
        final Map<String, ProjectFieldsRead.Field> named = new LinkedHashMap<>();
        for (final Cached.Field field : fields) {
            final Map<String, String> options = new LinkedHashMap<>();
            for (int at = 0; at < field.optionNames().size(); at++) {
                options.put(field.optionNames().get(at), field.optionIds().get(at));
            }
            named.put(
                    field.name(),
                    new ProjectFieldsRead.Field(
                            field.id(), field.databaseId(), field.dataType(), options));
        }
        return new ProjectFieldsRead(projectId, java.time.Instant.parse(projectUpdatedAt), named);
    }

    /** {@return the time on the cache's clock} */
    java.time.Instant now() {
        return clock.instant();
    }

    /** {@return what a refresh holds while it reads GitHub, one refresh of a cache at a time} */
    Object refreshing() {
        return refreshing;
    }

    /** {@return the node ids of the issues outside the project's repositories} */
    synchronized List<String> outsideIds() {
        return issues.values().stream()
                .filter(Cached.Issue::outside)
                .map(Cached.Issue::id)
                .toList();
    }

    /** {@return each held item's time and its issue's repository, for cutting a read by them} */
    synchronized List<ItemRanges.Held> heldItemTimes() {
        final List<ItemRanges.Held> held = new ArrayList<>();
        for (final Cached.Item item : items.values()) {
            final Cached.@Nullable Issue issue = issues.get(item.issue());
            if (issue != null) {
                held.add(
                        new ItemRanges.Held(
                                java.time.Instant.parse(item.updatedAt()), issue.repository()));
            }
        }
        return held;
    }

    /** {@return the node ids of the issues that are items} */
    synchronized List<String> itemIssues() {
        return List.copyOf(items.keySet());
    }

    /** {@return the project's node id} */
    synchronized String projectId() {
        return projectId;
    }

    /** {@return the project's fields} */
    synchronized List<Cached.Field> fields() {
        return fields;
    }

    /** {@return the organization's issue field definitions} */
    synchronized List<Cached.Field> issueFields() {
        return issueFields;
    }

    /**
     * Takes the organization's issue field definitions as read anew.
     *
     * @param read The definitions.
     */
    synchronized void issueFields(final List<Cached.Field> read) {
        issueFields = List.copyOf(read);
        dirty = true;
    }

    /**
     * Takes the organization issue field values an update gave an issue, under a fresh cache time.
     *
     * @param id The issue's node id.
     * @param own Every value the issue now holds.
     */
    synchronized void layOwn(final String id, final List<Cached.Own> own) {
        final Cached.@Nullable Issue held = issues.get(id);
        if (held == null) {
            return;
        }
        store(
                new Cached.Issue(
                        held.id(),
                        held.repository(),
                        held.number(),
                        held.databaseId(),
                        held.url(),
                        held.title(),
                        held.body(),
                        held.state(),
                        held.stateReason(),
                        held.type(),
                        held.labels(),
                        held.assignees(),
                        held.author(),
                        held.authorStanding(),
                        held.updatedAt(),
                        held.createdAt(),
                        held.closedAt(),
                        held.comments(),
                        own,
                        held.parent(),
                        held.blockedBy(),
                        held.children(),
                        held.subIssues(),
                        held.blockers(),
                        held.outside(),
                        0),
                null);
        wrote(id);
    }

    /**
     * {@return the board a write's issues are typed by: the fields it writes with, and the
     * organization's issue fields the project has none of}
     *
     * @param read The project's fields the write is sent on.
     */
    synchronized IssueModel.Board modelBoard(
            final org.fuin.porelo.build.github.issues.ProjectFieldsRead read) {
        final Map<String, org.fuin.porelo.build.github.issues.ProjectFieldsRead.Field> all =
                new LinkedHashMap<>(read.fields());
        for (final Cached.Field own : issueFields) {
            if (!all.containsKey(own.name())) {
                final Map<String, String> options = new LinkedHashMap<>();
                for (int i = 0; i < own.optionNames().size(); i++) {
                    options.put(own.optionNames().get(i), own.optionIds().get(i));
                }
                all.put(
                        own.name(),
                        new org.fuin.porelo.build.github.issues.ProjectFieldsRead.Field(
                                own.id(), own.databaseId(), own.dataType(), options));
            }
        }
        return Schemas.board(
                new org.fuin.porelo.build.github.issues.ProjectFieldsRead(
                        read.projectId(), read.updatedAt(), all));
    }

    /**
     * {@return the board the cache's issues are typed by: its project fields, and the
     * organization's issue fields the project has none of}
     */
    synchronized IssueModel.Board modelBoard() {
        final IssueModel.@Nullable Board was = boardBuilt;
        if (was != null && boardFrom == fields && boardIssueFieldsFrom == issueFields) {
            return was;
        }
        final IssueModel.Board made = madeBoard();
        boardFrom = fields;
        boardIssueFieldsFrom = issueFields;
        boardBuilt = made;
        return made;
    }

    private IssueModel.Board madeBoard() {
        final List<Cached.Field> all = new ArrayList<>(fields);
        all.addAll(organizationFields());
        return board(all);
    }

    /**
     * The organization's issue fields that a write to their name reaches: the project's field of a
     * name, of whatever kind, comes before the organization's.
     */
    private List<Cached.Field> organizationFields() {
        return issueFields.stream()
                .filter(
                        each ->
                                fields.stream()
                                        .noneMatch(field -> field.name().equals(each.name())))
                .toList();
    }

    /** {@return the project's {@code updatedAt} as last seen} */
    synchronized String projectUpdatedAt() {
        return projectUpdatedAt;
    }

    /** {@return the project's count of items as last seen} */
    synchronized int itemCount() {
        return itemCount;
    }

    /** {@return when the items were last compared with GitHub's, on the adapter's clock} */
    synchronized long itemsComparedAt() {
        return itemsComparedAt;
    }

    /** {@return what the last quick check saw of each repository, by {@code owner/name}} */
    synchronized Map<String, Cached.Repository> repositories() {
        return Map.copyOf(repositories);
    }

    /**
     * Takes each repository that holds an issue with a live item and is not among those read, with
     * no mark, so the next read lists all of it. GitHub's names know no letter case and a caller
     * writes one as it likes, so it is taken by the name in the issue's address, GitHub's own.
     */
    synchronized void joinRepositories() {
        final Set<String> known = new HashSet<>();
        for (final String name : repositories.keySet()) {
            known.add(name.toLowerCase(java.util.Locale.ROOT));
        }
        for (final Cached.Item item : items.values()) {
            final Cached.@Nullable Issue issue = issues.get(item.issue());
            if (issue != null
                    && !item.archived()
                    && known.add(issue.repository().toLowerCase(java.util.Locale.ROOT))) {
                repository(new Cached.Repository(gitHubsName(issue), 0, null));
            }
        }
    }

    private static String gitHubsName(final Cached.Issue issue) {
        final String before = issue.url().replaceFirst("/issues/\\d+$", "");
        final int from = before.length() - issue.repository().length();
        return from > 0 && before.substring(from).equalsIgnoreCase(issue.repository())
                ? before.substring(from)
                : issue.repository();
    }

    /**
     * Keeps what a quick check saw of the project.
     *
     * @param updatedAt The project's {@code updatedAt}.
     * @param count Its count of items.
     * @param fields Its fields; null to keep those held.
     */
    synchronized void project(
            final String updatedAt, final int count, final @Nullable List<Cached.Field> fields) {
        // The file keeps these too: a restart then starts from the marks taken, not older ones.
        if (!updatedAt.equals(projectUpdatedAt) || count != itemCount) {
            dirty = true;
        }
        projectUpdatedAt = updatedAt;
        itemCount = count;
        if (fields != null && !fields.equals(this.fields)) {
            dirty = true;
            this.fields = List.copyOf(fields);
            // Every item's values are typed and named by the fields, so each item's answer moved.
            final long at = stamp();
            for (final String id : items.keySet()) {
                touch(id, at);
            }
        }
    }

    /**
     * Moves the cache time of the issues whose answer an issue's change alters beside its own: its
     * old and new parent, whose sub-issues it is, and a blocker outside it no longer waits on,
     * which leaves the board's view.
     */
    private void touchAround(final Cached.Issue before, final Cached.Issue after, final long at) {
        if (!java.util.Objects.equals(before.parent(), after.parent())) {
            touch(before.parent(), at);
            touch(after.parent(), at);
        }
        for (final String blocker : before.blockedBy()) {
            final Cached.@Nullable Issue was = issues.get(blocker);
            if (!after.blockedBy().contains(blocker) && was != null && was.outside()) {
                touch(blocker, at);
            }
        }
        for (final String blocker : after.blockedBy()) {
            if (!before.blockedBy().contains(blocker)) {
                touch(blocker, at);
            }
        }
    }

    /**
     * Moves the cache time of the issues whose answer names an issue: its parent, by its
     * sub-issues, and the issues it blocks.
     */
    private void touchNamers(final String issueId, final @Nullable String parent, final long at) {
        // Taken before the first touch, which moves the issues and so their index.
        final List<String> blocked = index().blocking.getOrDefault(issueId, List.of());
        touch(parent, at);
        for (final String id : blocked) {
            touch(id, at);
        }
    }

    private void touch(final @Nullable String issueId, final long at) {
        final Cached.@Nullable Issue issue = issueId == null ? null : issues.get(issueId);
        if (issue != null && issue.at() < at) {
            issues.put(issue.id(), issue.at(at));
        }
    }

    /** Keeps that the items were compared with GitHub's just now. */
    synchronized void itemsCompared() {
        itemsComparedAt = clock.millis();
        dirty = true;
    }

    /**
     * Keeps what a quick check saw of a repository.
     *
     * @param repository What it saw.
     */
    synchronized void repository(final Cached.Repository repository) {
        if (!repository.equals(repositories.put(repository.repository(), repository))) {
            dirty = true;
        }
    }

    /**
     * Hands out the cache's time in a token: every change in the cache lies at or before it, and
     * every later one after it.
     *
     * @return The token.
     */
    private ChangeToken handOut() {
        if (lastStamped > lastHandedOut) {
            dirty = true;
        }
        lastHandedOut = Math.max(lastStamped, lastHandedOut);
        return new ChangeToken("t1:" + cacheId + ":" + lastHandedOut);
    }

    /**
     * Answers the whole board: the items in the project's order, then the open issues of its
     * repositories that are no items, then the issues outside that an item waits on.
     *
     * @return The board, with a token of the cache's time.
     */
    synchronized BoardContent board() {
        return new BoardContent(boardIssues(), handOut());
    }

    /**
     * Answers what changed since a token.
     *
     * @param since The token.
     * @return The issues whose cache time lies after the token's and the issues that left since;
     *     the whole board when the token lies before the last hard refresh or is none this cache
     *     handed out.
     */
    synchronized Changes changedSince(final ChangeToken since) {
        final long time = time(since);
        if (time < hardRefreshAt || time > lastHandedOut) {
            return new Changes(handOut(), boardIssues(), List.of(), true, Map.of());
        }
        final Set<String> shown = shown();
        final IssueModel.Board board = modelBoard();
        final List<Issue> changed = new ArrayList<>();
        for (final Cached.Issue issue : issues.values()) {
            if (issue.at() > time && shown.contains(issue.id())) {
                changed.add(model(issue, board));
            }
        }
        final List<IssueRef> gone = new ArrayList<>();
        for (final Cached.Left one : left.values()) {
            if (one.at() > time) {
                gone.add(new IssueRef(one.reference()));
            }
        }
        for (final Cached.Issue issue : issues.values()) {
            // A closed issue that is no item and was answered before leaves the board's view.
            if (issue.at() > time && !shown.contains(issue.id())) {
                gone.add(new IssueRef(issue.reference()));
            }
        }
        return new Changes(handOut(), changed, gone, false, Map.of());
    }

    /**
     * Answers the open issues of the project's repositories that are no items.
     *
     * @return Them, all.
     */
    synchronized UnlistedContent unlisted() {
        final IssueModel.Board board = modelBoard();
        final List<Issue> answer = new ArrayList<>();
        for (final Cached.Issue issue : issues.values()) {
            if (unlisted(issue)) {
                answer.add(model(issue, board));
            }
        }
        return new UnlistedContent(answer, Map.of());
    }

    /** {@return whether the cache changed since this was last asked, and so must be written} */
    /** Marks the cache as not written, so the next save writes it again. */
    synchronized void markDirty() {
        dirty = true;
    }

    synchronized boolean takeDirty() {
        final boolean was = dirty;
        dirty = false;
        return was;
    }

    /**
     * Answers issues by name with the issues around them a rule needs, all from the cache.
     *
     * @param refs The issues named.
     * @param with The issues around each that are answered as well.
     * @return Them; null when one named is not in the cache or is to be read again, so the caller
     *     reads GitHub.
     */
    synchronized @Nullable IssueSet named(final List<IssueRef> refs, final Set<Related> with) {
        final Map<String, Cached.Issue> byReference = new LinkedHashMap<>();
        issues.values().forEach(i -> byReference.put(i.reference(), i));
        final IssueModel.Board board = modelBoard();
        final Map<IssueRef, Issue> answer = new LinkedHashMap<>();
        for (final IssueRef ref : refs) {
            final Cached.@Nullable Issue issue = byReference.get(ref.value());
            if (issue == null || readAgain.contains(issue.id())) {
                return null;
            }
            answer.put(ref, model(issue, board));
            for (final Cached.Issue around : around(issue, with)) {
                if (readAgain.contains(around.id())) {
                    return null;
                }
                answer.putIfAbsent(new IssueRef(around.reference()), model(around, board));
            }
        }
        return new IssueSet(answer, List.of());
    }

    /** An issue as last answered, and the same one under the names the board's callers use. */
    private record Named(Issue model, Issue named) {}

    private final Map<String, Named> namedByReference = new HashMap<>();

    /**
     * Names an issue for the board's callers, the very same object for the same issue answered
     * again, so the issues service writes and measures it for the wire once.
     *
     * @param model The issue under GitHub's full names.
     * @param naming Names it.
     * @return It, named.
     */
    synchronized Issue named(
            final Issue model, final java.util.function.UnaryOperator<Issue> naming) {
        final String reference = model.ref().value();
        final @Nullable Named was = namedByReference.get(reference);
        if (was != null && was.model == model) {
            return was.named;
        }
        final Issue named = naming.apply(model);
        if (namedByReference.size() > 2 * issues.size() + 64) {
            namedByReference.clear();
        }
        namedByReference.put(reference, new Named(model, named));
        return named;
    }

    /**
     * {@return a full name in the case the cache holds it; as given when it holds no such issue}
     */
    synchronized String asHeld(final String reference) {
        final @Nullable String id =
                index().idByLowerReference.get(reference.toLowerCase(java.util.Locale.ROOT));
        final Cached.@Nullable Issue issue = id == null ? null : issues.get(id);
        return issue == null ? reference : issue.reference();
    }

    /** {@return whether the body of an issue, as the cache holds it, links an address} */
    synchronized boolean links(final IssueRef ref, final String address) {
        final @Nullable String id = index().idByReference.get(ref.value());
        final Cached.@Nullable Issue issue = id == null ? null : issues.get(id);
        return issue != null && BodyLinks.text(issue.body(), address).isPresent();
    }

    /** {@return the node ids of the issues named, those the cache does not hold left out} */
    synchronized Map<String, IssueRef> byId(final List<IssueRef> refs) {
        final Map<String, IssueRef> named = new LinkedHashMap<>();
        for (final IssueRef ref : refs) {
            final @Nullable String id = index().idByReference.get(ref.value());
            if (id != null) {
                named.put(id, ref);
            }
        }
        return named;
    }

    /** {@return the issues around one a rule needs, as the cache holds them} */
    private List<Cached.Issue> around(final Cached.Issue issue, final Set<Related> with) {
        final Map<String, Cached.Issue> around = new LinkedHashMap<>();
        final @Nullable String parentId = issue.parent();
        final Cached.@Nullable Issue parent = parentId == null ? null : issues.get(parentId);
        // Siblings are told through their parent, so it comes with them.
        if ((with.contains(Related.PARENT) || with.contains(Related.SIBLINGS)) && parent != null) {
            around.put(parent.id(), parent);
        }
        // From the index of children, so naming many issues costs no walk of all issues each.
        final Map<String, List<Cached.Issue>> childrenOf = index().childrenOf;
        if (with.contains(Related.CHILDREN)) {
            for (final Cached.Issue child : childrenOf.getOrDefault(issue.id(), List.of())) {
                around.put(child.id(), child);
            }
        }
        if (with.contains(Related.SIBLINGS) && parentId != null) {
            for (final Cached.Issue sibling : childrenOf.getOrDefault(parentId, List.of())) {
                if (!sibling.id().equals(issue.id())) {
                    around.put(sibling.id(), sibling);
                }
            }
        }
        if (with.contains(Related.BLOCKERS)) {
            // The chain to its end: a rule judged on a chain cut short frees an issue still
            // waiting.
            final java.util.Deque<String> next = new java.util.ArrayDeque<>(issue.blockedBy());
            while (!next.isEmpty()) {
                final String id = next.poll();
                final Cached.@Nullable Issue blocker = issues.get(id);
                if (blocker != null
                        && !blocker.id().equals(issue.id())
                        && around.putIfAbsent(id, blocker) == null) {
                    next.addAll(blocker.blockedBy());
                }
            }
        }
        return List.copyOf(around.values());
    }

    /**
     * Answers the board's schema from the cache's fields and the issues the board shows.
     *
     * @param attachments Whether the instance takes attachments.
     * @return The schema.
     */
    synchronized Schema schema(final boolean attachments) {
        final List<BoardField> board = new ArrayList<>();
        for (final Cached.Field field : fields) {
            final BoardField.@Nullable Kind kind = kind(field.dataType());
            if (kind != null) {
                board.add(
                        new BoardField(
                                field.name(),
                                kind,
                                kind == BoardField.Kind.SELECT ? field.optionNames() : List.of()));
            }
        }
        final IssueModel.Board model = modelBoard();
        final List<TrackerIssue> shown = new ArrayList<>();
        for (final String id : shown()) {
            final Cached.@Nullable Issue issue = issues.get(id);
            if (issue != null) {
                shown.add(tracked(issue, items.get(id)));
            }
        }
        return Schemas.schema(board, shown, organizationFields(), attachments);
    }

    private static BoardField.@Nullable Kind kind(final String dataType) {
        return switch (dataType) {
            case "TEXT" -> BoardField.Kind.TEXT;
            case "NUMBER" -> BoardField.Kind.NUMBER;
            case "SINGLE_SELECT" -> BoardField.Kind.SELECT;
            case "DATE" -> BoardField.Kind.DATE;
            case "ITERATION" -> BoardField.Kind.ITERATION;
            default -> null;
        };
    }

    /** {@return the cache time a token names; -1 for one of another form or another cache} */
    private long time(final ChangeToken token) {
        final Matcher matcher = TOKEN.matcher(token.value());
        return matcher.matches() && matcher.group(1).equals(cacheId)
                ? Long.parseLong(matcher.group(2))
                : -1;
    }

    /**
     * {@return whether an answer names an issue the cache holds among another's sub-issues or
     * blockers: an issue outside, an open one and an item not archived do, a closed issue that is
     * no item or whose item is archived does not, since no answer holds it}
     */
    private static boolean linkable(final Cached.Issue issue, final Cached.@Nullable Item item) {
        return issue.outside()
                || "open".equals(issue.state())
                || (item != null && !item.archived());
    }

    private boolean unlisted(final Cached.Issue issue) {
        return !issue.outside() && !items.containsKey(issue.id()) && "open".equals(issue.state());
    }

    /** {@return the node ids of the issues the board shows, in its order} */
    private Set<String> shown() {
        final Set<String> shown = new LinkedHashSet<>();
        for (final Cached.Item item : items.values()) {
            if (!item.archived() && issues.containsKey(item.issue())) {
                shown.add(item.issue());
            }
        }
        for (final Cached.Issue issue : issues.values()) {
            if (unlisted(issue)) {
                shown.add(issue.id());
            }
        }
        final Set<String> waitedOn = new HashSet<>();
        for (final String id : List.copyOf(shown)) {
            final Cached.@Nullable Issue issue = issues.get(id);
            if (issue != null && items.containsKey(id)) {
                waitedOn.addAll(issue.blockedBy());
            }
        }
        for (final String id : waitedOn) {
            final Cached.@Nullable Issue issue = issues.get(id);
            if (issue != null && issue.outside()) {
                shown.add(id);
            }
        }
        return shown;
    }

    private List<Issue> boardIssues() {
        final IssueModel.Board board = modelBoard();
        final List<Issue> answer = new ArrayList<>();
        for (final String id : shown()) {
            final Cached.@Nullable Issue issue = issues.get(id);
            if (issue != null) {
                answer.add(model(issue, board));
            }
        }
        return answer;
    }

    private Issue model(final Cached.Issue issue, final IssueModel.Board board) {
        final Cached.@Nullable Item item = items.get(issue.id());
        final List<Cached.Issue> around = around(issue);
        final List<Cached.@Nullable Item> aroundItems = new ArrayList<>(around.size());
        for (final Cached.Issue each : around) {
            aroundItems.add(items.get(each.id()));
        }
        final @Nullable Built was = built.get(issue.id());
        if (was != null
                && was.issue == issue
                && was.item == item
                && was.board == board
                && same(was.around, around)
                && same(was.aroundItems, aroundItems)) {
            return was.model;
        }
        final Issue made = IssueModel.of(tracked(issue, item), item != null, board);
        if (built.size() > 2 * issues.size() + 64) {
            built.clear();
        }
        built.put(issue.id(), new Built(issue, item, board, around, aroundItems, made));
        return made;
    }

    /** {@return the issues an issue's model names: its parent, its children, its blockers} */
    private List<Cached.Issue> around(final Cached.Issue issue) {
        final List<Cached.Issue> around = new ArrayList<>();
        final @Nullable String parent = issue.parent();
        final Cached.@Nullable Issue up = parent == null ? null : issues.get(parent);
        if (up != null) {
            around.add(up);
        }
        around.addAll(index().childrenOf.getOrDefault(issue.id(), List.of()));
        for (final String id : issue.blockedBy()) {
            final Cached.@Nullable Issue blocker = issues.get(id);
            if (blocker != null) {
                around.add(blocker);
            }
        }
        for (final String id : issue.children()) {
            final Cached.@Nullable Issue child = issues.get(id);
            if (child != null) {
                around.add(child);
            }
        }
        return around;
    }

    private static <T extends @Nullable Object> boolean same(final List<T> a, final List<T> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    /** {@return the indexes of the issues, rebuilt when the issues changed since} */
    private Cache index() {
        if (indexedAt != issuesChanged) {
            final Map<String, List<Cached.Issue>> children = new HashMap<>();
            final Map<String, List<String>> blocks = new HashMap<>();
            final Map<String, String> byReference = new HashMap<>();
            final Map<String, String> byLower = new HashMap<>();
            for (final Cached.Issue each : issues.values()) {
                final @Nullable String parent = each.parent();
                if (parent != null) {
                    children.computeIfAbsent(parent, k -> new ArrayList<>()).add(each);
                }
                for (final String blocker : each.blockedBy()) {
                    blocks.computeIfAbsent(blocker, k -> new ArrayList<>()).add(each.id());
                }
                byReference.putIfAbsent(each.reference(), each.id());
                byLower.putIfAbsent(each.reference().toLowerCase(java.util.Locale.ROOT), each.id());
            }
            childrenOf = children;
            blocking = blocks;
            idByReference = byReference;
            idByLowerReference = byLower;
            indexedAt = issuesChanged;
        }
        return this;
    }

    /** An issue's model with all it was built from, compared by identity. */
    private record Built(
            Cached.Issue issue,
            Cached.@Nullable Item item,
            IssueModel.Board board,
            List<Cached.Issue> around,
            List<Cached.@Nullable Item> aroundItems,
            Issue model) {}

    /** The issues by node id, counting each change so the indexes know when to be rebuilt. */
    private final class Counted extends LinkedHashMap<String, Cached.Issue> {
        private static final long serialVersionUID = 1L;

        @Override
        public Cached.@Nullable Issue put(final String key, final Cached.Issue value) {
            issuesChanged++;
            return super.put(key, value);
        }

        @Override
        public Cached.@Nullable Issue remove(final Object key) {
            issuesChanged++;
            return super.remove(key);
        }

        @Override
        public void clear() {
            issuesChanged++;
            super.clear();
        }
    }

    /** {@return an issue as the interface's model takes it} */
    private TrackerIssue tracked(final Cached.Issue issue, final Cached.@Nullable Item item) {
        final Map<String, String> values = new LinkedHashMap<>();
        final Map<String, String> set = new LinkedHashMap<>();
        final Map<String, Field.Kind> kinds = new LinkedHashMap<>();
        if (item != null) {
            final Map<String, Cached.Field> byId = fieldsById();
            for (final Cached.Value value : item.values()) {
                final Cached.@Nullable Field field = byId.get(value.fieldId());
                final @Nullable String text = text(value);
                if (field != null && known(field.dataType()) && text != null) {
                    values.put(field.name(), text);
                    final @Nullable String at = value.updatedAt();
                    if (at != null) {
                        set.put(field.name(), at);
                    }
                }
            }
        }
        for (final Cached.Own own : issue.own()) {
            final @Nullable String text = own.text();
            if (text != null && !"MULTI_SELECT".equals(own.dataType())) {
                values.put(own.name(), text);
                final BoardField.@Nullable Kind kind = kind(own.dataType());
                if (kind != null) {
                    kinds.put(own.name(), Schemas.kind(kind));
                }
                // The issue's own value stands for the board's, so the board's time is not its.
                set.remove(own.name());
            }
        }
        final List<String> children = new ArrayList<>();
        for (final Cached.Issue other : index().childrenOf.getOrDefault(issue.id(), List.of())) {
            if (linkable(other, items.get(other.id()))) {
                children.add(other.reference());
            }
        }
        // GitHub's order as last read or written; a child it does not name yet follows, by
        // reference, so one fixed order keeps answers alike.
        final Map<String, Integer> position = new HashMap<>();
        for (final String id : issue.children()) {
            final Cached.@Nullable Issue child = issues.get(id);
            if (child != null) {
                position.putIfAbsent(child.reference(), position.size());
            }
        }
        children.sort(
                Comparator.<String>comparingInt(
                                reference -> position.getOrDefault(reference, Integer.MAX_VALUE))
                        .thenComparing(Comparator.naturalOrder()));
        final List<String> blockedBy = new ArrayList<>();
        for (final String id : issue.blockedBy()) {
            final Cached.@Nullable Issue blocker = issues.get(id);
            if (blocker != null && linkable(blocker, items.get(blocker.id()))) {
                blockedBy.add(blocker.reference());
            }
        }
        final @Nullable String parentId = issue.parent();
        final Cached.@Nullable Issue parent = parentId == null ? null : issues.get(parentId);
        final boolean open = "open".equals(issue.state());
        final String state =
                open
                        ? "open"
                        : "not_planned".equals(issue.stateReason())
                                        || "duplicate".equals(issue.stateReason())
                                ? "not planned"
                                : "completed";
        return new TrackerIssue(
                issue.reference(),
                issue.url(),
                issue.title(),
                issue.body(),
                state,
                open ? List.of("completed", "not planned") : List.of("open"),
                issue.type(),
                issue.labels(),
                issue.assignees(),
                values,
                kinds,
                parent == null ? null : parent.reference(),
                children,
                blockedBy,
                "c" + issue.at(),
                issue.updatedAt(),
                issue.createdAt(),
                issue.author(),
                standing(issue.authorStanding()),
                item == null ? null : item.archived(),
                open ? null : issue.closedAt(),
                set,
                scopeOf(issue),
                (long) issue.number());
    }

    /**
     * {@return the repository an issue lies in, on the instance its address names: on an Enterprise
     * Server as on github.com, so the board's own repositories are named as the board is}
     *
     * @throws IllegalStateException When the issue's address is no address of an issue of that
     *     number in a repository: a scope guessed on another host would put the issue outside its
     *     project.
     */
    static String scopeOf(final Cached.Issue issue) {
        final String suffix = "/issues/" + issue.number();
        final String url = issue.url();
        // The address names the repository as GitHub does now: in its own case, and after a
        // transfer the new one.
        final String scope =
                url.endsWith(suffix) ? url.substring(0, url.length() - suffix.length()) : "";
        final int repo = scope.lastIndexOf('/');
        final int owner = repo < 0 ? -1 : scope.lastIndexOf('/', repo - 1);
        if (owner < 0
                || owner + 1 == repo
                || repo + 1 == scope.length()
                || !scope.contains("://")) {
            throw new IllegalStateException(
                    "Issue " + issue.repository() + "#" + issue.number() + " has no issue address");
        }
        return scope;
    }

    private @Nullable List<Cached.Field> byIdFrom;
    private Map<String, Cached.Field> byIdBuilt = Map.of();

    private Map<String, Cached.Field> fieldsById() {
        if (byIdFrom != fields) {
            final Map<String, Cached.Field> byId = new LinkedHashMap<>();
            fields.forEach(f -> byId.put(f.id(), f));
            byIdBuilt = byId;
            byIdFrom = fields;
        }
        return byIdBuilt;
    }

    private static TrackerIssue.@Nullable Standing standing(final @Nullable String name) {
        if (name == null) {
            return null;
        }
        try {
            return TrackerIssue.Standing.valueOf(name);
        } catch (final IllegalArgumentException e) {
            return TrackerIssue.Standing.NONE;
        }
    }

    private static @Nullable String text(final Cached.Value value) {
        final @Nullable Double number = value.number();
        if (number != null) {
            return number == Math.rint(number) && Math.abs(number) < 1e15
                    ? Long.toString(number.longValue())
                    : number.toString();
        }
        return value.text();
    }

    private static boolean known(final String dataType) {
        return switch (dataType) {
            case "TEXT", "NUMBER", "SINGLE_SELECT", "DATE", "ITERATION" -> true;
            default -> false;
        };
    }

    /** {@return the board's facts an issue's values are typed by} */
    static IssueModel.Board board(final List<Cached.Field> fields) {
        final Map<String, org.fuin.porelo.build.github.issues.ProjectFieldsRead.Field> read =
                new LinkedHashMap<>();
        for (final Cached.Field field : fields) {
            final Map<String, String> options = new LinkedHashMap<>();
            for (int i = 0; i < field.optionNames().size(); i++) {
                options.put(field.optionNames().get(i), field.optionIds().get(i));
            }
            read.put(
                    field.name(),
                    new org.fuin.porelo.build.github.issues.ProjectFieldsRead.Field(
                            field.id(), field.databaseId(), field.dataType(), options));
        }
        return Schemas.board(
                new org.fuin.porelo.build.github.issues.ProjectFieldsRead(
                        "", java.time.Instant.EPOCH, read));
    }
}
