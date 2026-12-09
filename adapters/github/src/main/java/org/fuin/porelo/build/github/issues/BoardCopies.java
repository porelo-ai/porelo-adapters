package org.fuin.porelo.build.github.issues;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * The adapter's copies of boards, one per credential and project, each read once per change of the
 * board and answering every read of it after: a board read's pages are cut from it, and a
 * repository's read of its issues not on the board takes the board's issues from it.
 *
 * <p>A copy is made by one walk of the board's items, a hundred a page, the issues whose lists a
 * page cut read again by id a hundred at a time. The walk goes on where it stopped: a call takes it
 * as far as its own time allows, one call at a time, and the next call that needs the copy takes it
 * further, so no copy waits on one call's deadline. A copy holds while the board's fields and
 * GitHub's time of its last change are as read before its walk began and that time had settled; a
 * copy of a board changed within {@link BoardChanges#SETTLING} before holds only for {@link
 * BoardChanges#SHARED_FOR}. A write through the adapter lays the issues it touched, read back, on
 * the finished copies of its credential and ends every other copy for new reads.
 *
 * <p>A copy stays readable for the reads that began on it, named by a random id that only the
 * credential which made it can use, until it is dropped: past {@link #MOST_COPIES} copies or {@link
 * #MOST_ALL_BYTES}, the least recently used first, or {@link #KEPT_FOR} after its last use. A copy
 * past {@link #MOST_COPY_BYTES} is dropped while it is made, and its board is read page by page
 * from GitHub for {@link #TOO_LARGE_FOR}. At most {@link #MOST_BUILDS} copies are made at once, one
 * per credential. The lock covers only what is kept, never a request to GitHub.
 */
class BoardCopies {

    /**
     * The most copies kept that a token can name, and apart from them the most kept only for the
     * pages of an answer begun on them: a delta's or a superseded one.
     */
    static final int MOST_COPIES = 8;

    /** The most answered issues one copy holds, in the bytes a page would carry them in. */
    static final long MOST_COPY_BYTES = 64L << 20;

    /** The most answered issues all copies hold together. */
    static final long MOST_ALL_BYTES = 128L << 20;

    /** The most copies being made at once. */
    static final int MOST_BUILDS = 2;

    /** The most item pages one copy walks, far above any board GitHub lets hold its items. */
    static final int MOST_ITEM_PAGES = 400;

    /** The items one page of the walk asks for, as many as GitHub gives. */
    static final int ITEM_PAGE = 100;

    /**
     * The incomplete issues gathered before they are read again by id, as many as one read asks.
     */
    static final int REFRESH_BATCH = GitHubGraphQl.MAX_ISSUES;

    /** The most issues read and not yet answered, so a long walk's memory stays bounded. */
    static final int MOST_PENDING = 5 * ITEM_PAGE;

    /** How long a copy is kept after its last use. */
    static final Duration KEPT_FOR = Duration.ofMinutes(10);

    /**
     * How long a finished copy answers a whole board read before its stamps are compared with the
     * board again; GitHub shows no time for a sub-issue or blocking issue linked, so this bounds
     * how long such a link may go unseen.
     */
    static final Duration RECONCILE_EVERY = Duration.ofHours(1);

    /** How long a board whose copy grew too large is read page by page instead. */
    static final Duration TOO_LARGE_FOR = Duration.ofMinutes(10);

    /** Reads one page of a board's items; the seam a read by repository parts goes through. */
    @FunctionalInterface
    interface ItemPages {

        /**
         * Reads a page of a board's items.
         *
         * @param call The call.
         * @param org The project's owner.
         * @param number The project's number.
         * @param after The cursor to go on from, or null for the first page.
         * @param first How many items at most.
         * @param query GitHub's search of the items, such as {@code repo:owner/name}, or null for
         *     every item.
         * @return The page.
         */
        GitHubGraphQl.ProjectItems page(
                IssueCall call,
                String org,
                int number,
                @Nullable String after,
                int first,
                @Nullable String query);
    }

    /** The pages as the client reads them, a part of the board by GitHub's search of its items. */
    private static final ItemPages WHOLE =
            (call, org, number, after, first, query) ->
                    call.projects()
                            .projectItems(
                                    call.token(),
                                    org,
                                    number,
                                    after,
                                    first,
                                    IssueLists.ITEM_LIMITS,
                                    query);

    private static final ForgeIssuesRefused.Reason MISSING =
            ForgeIssuesRefused.Reason.NO_SUCH_SCOPE;

    /**
     * Whose board a copy is.
     *
     * @param web The instance's web root.
     * @param holder The salted digest of the credential that made it.
     * @param owner The project's owner.
     * @param number The project's number.
     */
    record Owner(String web, String holder, String owner, int number) {}

    /** One board's copy, made as far as its walk has come. */
    static final class Copy {

        private final String id;

        private final Owner owner;

        private final long generation;

        private final ProjectFieldsRead fields;

        private final Instant readAt;

        /** The read of the board's REST item list begun beside the walk; null before. */
        private @Nullable CompletableFuture<Pages> listing;

        /** The board's REST item list as last read, page by page; null when none was. */
        private volatile @Nullable Pages listPages;

        /**
         * When the copy was last known to match the board: its walk, or its last reconciliation.
         */
        private volatile Instant checked;

        /** Whether the copy came from its file and no reconciliation has checked it yet. */
        private volatile boolean unchecked;

        /** The node ids of the answered issues, in the order of {@link #issues}. */
        private final List<String> ids = new ArrayList<>();

        private final IssueAnswers.Board board;

        private final ReentrantLock lock = new ReentrantLock();

        /** Where the walk goes on; null before the first page and after the last. */
        private @Nullable String after;

        private int size = ITEM_PAGE;

        private int pages;

        private volatile boolean done;

        private volatile boolean exact = true;

        /** Whether its file was written, or it came from one. */
        private boolean persisted;

        private long bytes;

        /** How many items the board holds, as its first page said; 0 before it. */
        private int total;

        /** The repositories the issues walked so far lie in, in the order they were met. */
        private final Set<String> repositories = new LinkedHashSet<>();

        /** The parts of the board's walk by repository, or null while it is not walked by them. */
        private @Nullable List<PartWalk> parts;

        /** Whether the board's walk by parts was tried, and fell back to the serial walk. */
        private boolean partsGaveUp;

        /** The issues read but not yet answered, as their lists may need a read by id. */
        private final List<IssueLists.Read> pending = new ArrayList<>();

        private final Set<String> seenIssues = new HashSet<>();

        private final List<TrackerIssue> issues = new ArrayList<>();

        /** The node ids of the issues with an item on the board, archived ones among them. */
        private final Set<String> members = new HashSet<>();

        /** The ids of every item the walk read, drafts and pull requests among them. */
        private final Set<String> itemIds = new HashSet<>();

        /** The item of each issue on the board, by the issue's node id. */
        private final Map<String, String> itemOf = new HashMap<>();

        /** Whether it holds only what changed since a token, and the references that left. */
        private boolean delta;

        /**
         * Whether a check found the board otherwise and a newer copy answers in its place; it is
         * kept as it was for the reads under way on it. Under the lock of {@link BoardCopies}.
         */
        private boolean superseded;

        private List<String> gone = List.of();

        /** For a delta copy, the whole copy of the board it was laid on; null for any other. */
        private @Nullable Copy whole;

        private volatile Instant used;

        /**
         * The issues writes through the adapter laid on this copy since {@link #readAt}, by node
         * id: a read with that time's token is told them as its delta.
         */
        private final Map<String, Laid> laid = new LinkedHashMap<>();

        /** Whether nothing but those writes changed the board since {@link #readAt}. */
        private boolean sure = true;

        /**
         * Whether the copy writes were laid on held the board when they came, so this one holds it
         * too: its issues past the walk were read back after the writes.
         */
        private boolean laidOnHeld;

        /**
         * Whether the copy was begun while a write through the adapter ran, so it may hold the
         * board before it: a base for the token its read gave, never the answer to a read without
         * one.
         */
        private volatile boolean stale;

        /** Counts the copies made, so one begun during a write is known after it. */
        private static final AtomicLong BIRTHS = new AtomicLong();

        /** When the copy was begun, counted among all copies. */
        private final long born = BIRTHS.incrementAndGet();

        private Copy(
                final String id,
                final Owner owner,
                final long generation,
                final ProjectFieldsRead fields,
                final Instant readAt) {
            this.id = id;
            this.owner = owner;
            this.generation = generation;
            this.fields = fields;
            this.readAt = readAt;
            this.checked = readAt;
            this.board = IssueAnswers.Board.of(fields);
            this.used = readAt;
        }

        /**
         * Takes on what a file held, as a copy whose walk has ended: its issues, the writes laid on
         * it and when it was last checked, so a token of its read places in it as it did before.
         */
        private void fromFile(final BoardCopyFiles.Loaded loaded) {
            issues.addAll(loaded.issues());
            ids.addAll(loaded.members());
            members.addAll(loaded.members());
            seenIssues.addAll(loaded.members());
            itemIds.addAll(loaded.items());
            itemOf.putAll(loaded.itemOf());
            for (final Laid one : loaded.laid()) {
                laid.put(one.issueId(), one);
            }
            sure = loaded.sure();
            laidOnHeld = loaded.laidOnHeld();
            listPages = loaded.pages();
            checked = loaded.checkedAt();
            unchecked = false;
            bytes = loaded.bytes();
            done = true;
            persisted = true;
        }

        /** {@return the id a cursor names it by} */
        String id() {
            return id;
        }

        /** {@return the board's fields as read before the walk began} */
        ProjectFieldsRead fields() {
            return fields;
        }

        /** {@return when they were read} */
        Instant readAt() {
            return readAt;
        }

        /** {@return whether it answers a delta, not the board} */
        boolean delta() {
            return delta;
        }

        /** {@return the board's REST item list as last read; null when none was} */
        @Nullable Pages listPages() {
            return listPages;
        }
    }

    /** One repository's share of a board's items, walked with a cursor of its own. */
    private static final class PartWalk {

        private final String query;

        private final List<GitHubGraphQl.ProjectItem> items = new ArrayList<>();

        private @Nullable String after;

        private int size = ITEM_PAGE;

        private int pages;

        private boolean done;

        private PartWalk(final String repository) {
            this.query = "repo:" + repository;
        }
    }

    /**
     * What a copy holds of the board's items, as a delta compares it with GitHub's.
     *
     * @param items The ids of every item, drafts and pull requests among them.
     * @param issues The node ids of the issues.
     */
    record Held(Set<String> items, Set<String> issues) {}

    /**
     * One page of a board's REST item list as last read.
     *
     * @param after The cursor it was asked with; empty for the first page.
     * @param etag GitHub's tag of the page, which a request names to be answered 304 when
     *     unchanged.
     * @param next The cursor of the page after it; empty for the last page.
     * @param items What each item on it was, by the item's node id: its issue's node id, a tab and
     *     the summary GitHub gave of it.
     */
    record Page(String after, String etag, String next, Map<String, String> items) {}

    /**
     * A board's REST item list as last read, page by page.
     *
     * @param pages The pages, in order.
     */
    record Pages(List<Page> pages) {

        /** Every page's text in a file: four lines, then one line per item. */
        List<String> lines() {
            final List<String> lines = new ArrayList<>();
            for (final Page page : pages) {
                final StringBuilder text =
                        new StringBuilder()
                                .append(page.after())
                                .append('\n')
                                .append(page.etag())
                                .append('\n')
                                .append(page.next())
                                .append('\n')
                                .append(page.items().size());
                for (final Map.Entry<String, String> item : page.items().entrySet()) {
                    text.append('\n').append(item.getKey()).append('\n').append(item.getValue());
                }
                lines.add(text.toString());
            }
            return lines;
        }

        /** {@return the pages a file held; null when it held none or they do not read} */
        static @Nullable Pages parse(final List<String> lines) {
            if (lines.isEmpty()) {
                return null;
            }
            final List<Page> pages = new ArrayList<>();
            for (final String line : lines) {
                final String[] parts = line.split("\n", -1);
                if (parts.length < 4) {
                    return null;
                }
                final int count;
                try {
                    count = Integer.parseInt(parts[3]);
                } catch (final NumberFormatException e) {
                    return null;
                }
                if (parts.length != 4 + 2 * count) {
                    return null;
                }
                final Map<String, String> items = new LinkedHashMap<>();
                for (int at = 0; at < count; at++) {
                    items.put(parts[4 + 2 * at], parts[5 + 2 * at]);
                }
                pages.add(new Page(parts[0], parts[1], parts[2], Map.copyOf(items)));
            }
            return new Pages(List.copyOf(pages));
        }
    }

    /**
     * One item of a board as a delta read it again.
     *
     * @param itemId The item's id.
     * @param issueId The issue's node id; null for a draft or a pull request.
     * @param issue The issue as answered; null for a draft or a pull request.
     */
    record Change(String itemId, @Nullable String issueId, @Nullable TrackerIssue issue) {}

    /**
     * An issue a write through the adapter left as read back: on the board with its answer, or gone
     * from it (issue null); at the board's time as read after the write.
     *
     * @param issueId The issue's node id.
     * @param itemId Its item on the board, or "" when gone.
     * @param reference Its reference.
     * @param issue Its answer, or null when it left the board.
     * @param at The board's time as read after the write.
     */
    record Laid(
            String issueId,
            String itemId,
            String reference,
            @Nullable TrackerIssue issue,
            Instant at) {}

    /**
     * A copy a write through the adapter is laid on afterwards.
     *
     * @param copy The copy.
     * @param sure Whether the board's time before the write was the copy's own, so nothing but the
     *     adapter's writes changed it since.
     */
    record Target(Copy copy, boolean sure) {}

    /**
     * A write through the adapter under way: the copies it lays its issues on, and the last copy
     * begun before it, so a copy walked while it ran is ended after it.
     *
     * @param web GitHub's address.
     * @param holder The salted digest of the write's credential.
     * @param mark The birth of the last copy begun before the write.
     * @param targets The copies to lay the write's issues on.
     */
    record Write(String web, String holder, long mark, List<Target> targets) {}

    /**
     * Part of a copy, as one page answers it.
     *
     * @param issues The issues, in the board's order.
     * @param more Whether more follow.
     * @param exact Whether the walk answered every item it found, known once it ended.
     */
    record Part(List<TrackerIssue> issues, boolean more, boolean exact) {}

    /**
     * Returns the references a delta copy answers as gone; asks GitHub nothing.
     *
     * @param copy The copy.
     * @return Them; none for a copy of the whole board.
     */
    List<String> gone(final Copy copy) {
        return copy.gone;
    }

    private final Pace pace;

    private final BoardIssueReads backReads;

    private final BoardCopyFiles files;

    private final ItemPages pages;

    private final boolean byParts;

    private final SecureRandom random = new SecureRandom();

    private final Map<String, Copy> copies = new LinkedHashMap<>(16, 0.75f, true);

    /** Why the last finished copy was not written to its file, until it is told; null for none. */
    private volatile @Nullable String unkept;

    /** The most notes of dropped copies and files kept until a read's line tells them. */
    static final int MOST_NOTES = 16;

    /** Copies and files dropped, and why, until a read's line tells them. */
    private final List<String> notes = new ArrayList<>();

    /**
     * {@return why the last finished copy was not written to its file and which copies or files
     * were dropped and why, once, each in a few words; null for none}
     */
    @Nullable String takeUnkept() {
        final List<String> told = new ArrayList<>();
        final @Nullable String why = unkept;
        unkept = null;
        if (why != null) {
            told.add("board copy not kept in its file: " + why);
        }
        synchronized (notes) {
            notes.forEach(one -> told.add("board " + one));
            notes.clear();
        }
        return told.isEmpty() ? null : String.join("; ", told);
    }

    /**
     * The birth of the newest copy written to each board's file, so an older one never replaces it.
     */
    private final Map<Owner, Long> written = new HashMap<>();

    private final Map<Owner, Instant> tooLarge = new LinkedHashMap<>();

    private long generation;

    /**
     * Constructor.
     *
     * @param pace The pace every request goes through.
     * @param files The files finished copies are kept in, so a restarted adapter takes them on.
     */
    /**
     * Issues a write's read back could not lay, and whether only the adapter's writes had changed
     * the board before them.
     */
    private record Owed(List<String> references, boolean sure) {}

    /** Issues of a board a write's read back could not lay, by board, to read at its next look. */
    private final Map<Owner, Owed> owed = new LinkedHashMap<>();

    BoardCopies(final Pace pace, final BoardCopyFiles files) {
        // The planner orders a board itself, so the parts' order after the first page does no harm.
        this(pace, files, WHOLE, true);
    }

    /**
     * Constructor.
     *
     * @param pace The pace every request goes through.
     * @param files The files finished copies are kept in.
     * @param pages How a page of items is read.
     * @param byParts Whether a board is walked by its repositories side by side, once its first
     *     page names them. The parts give no place in the board's order, so the items of the parts
     *     follow the first page's in the order of the repositories, not the board's.
     */
    BoardCopies(
            final Pace pace,
            final BoardCopyFiles files,
            final ItemPages pages,
            final boolean byParts) {
        this.pace = pace;
        this.backReads = new BoardIssueReads(pace);
        this.files = files;
        this.pages = pages;
        this.byParts = byParts;
    }

    /**
     * Brings a copy that no longer holds the board up to date with it, by what changed since the
     * copy's read; asks GitHub only what a delta asks.
     */
    @FunctionalInterface
    interface Updater {

        /**
         * Brings a copy up to date.
         *
         * @param base A whole copy of the board, finished, of the same structure of fields.
         * @return The whole copy of the board as it is now, or why there is none.
         */
        Updated update(Copy base);
    }

    /**
     * What an update of a copy came to.
     *
     * @param whole The whole copy of the board as it is now; null when the update was not believed.
     * @param why Why there is none, in a few words; empty when there is one.
     */
    record Updated(@Nullable Copy whole, String why) {}

    /** An updater that never updates: the board is walked when no copy holds it. */
    static final Updater NEVER = base -> new Updated(null, "no update asked");

    /**
     * What a read of a board found to answer from.
     *
     * @param copy The copy; null when the board is read page by page from GitHub instead.
     * @param how How it came to be, in a few words for the log.
     */
    record Found(@Nullable Copy copy, String how) {}

    /**
     * Returns the copy a new read of a board takes: one that holds for the board as just looked at,
     * or a new one whose walk has not begun.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @param project The board.
     * @param look The board's fields as just read.
     * @param lookAt When they were read.
     * @return The copy, or null when the board is read page by page instead: it grew too large to
     *     copy lately, or as many copies are being made as may be.
     */
    @Nullable Copy forRead(
            final IssueCall call,
            final String holder,
            final References.Project project,
            final ProjectFieldsRead look,
            final Instant lookAt) {
        return find(call, holder, project, look, lookAt, NEVER).copy();
    }

    /**
     * Returns the copy a new read of a board takes: one that holds for the board as just looked at,
     * kept or from its file; else the newest copy kept or the file, brought up to date by the
     * updater; else, only when there is no copy at all or none could be brought up to date, a new
     * one whose walk has not begun.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @param project The board.
     * @param look The board's fields as just read.
     * @param lookAt When they were read.
     * @param update Brings an older copy up to date.
     * @return The copy and how it came to be; no copy when the board is read page by page instead:
     *     it grew too large to copy lately, or as many copies are being made as may be.
     */
    Found find(
            final IssueCall call,
            final String holder,
            final References.Project project,
            final ProjectFieldsRead look,
            final Instant lookAt,
            final Updater update) {
        final Owner owner = new Owner(call.web(), holder, project.owner(), project.number());
        final long before;
        final @Nullable Copy newest;
        synchronized (this) {
            final Pick pick = pick(owner, look);
            if (!pick.make()) {
                return found(pick, "the copy in memory holds the board");
            }
            before = generation;
            newest = newest(owner, BoardChanges.structureDigest(look));
        }
        // The file is read outside the lock, which covers only what is kept.
        final BoardCopyFiles.@Nullable Loaded loaded =
                fresh(
                        newest != null
                                ? null
                                : files.load(
                                        call.web(),
                                        project.owner(),
                                        project.number(),
                                        call.token(),
                                        look,
                                        MOST_COPY_BYTES,
                                        this::note));
        @Nullable Copy base = newest;
        String from = "the copy in memory";
        synchronized (this) {
            final Pick pick = pick(owner, look);
            if (!pick.make()) {
                return found(pick, "the copy in memory holds the board");
            }
            // A file read before a write through the adapter is no longer to be trusted.
            if (loaded != null
                    && loaded.members().size() == loaded.issues().size()
                    && before == generation) {
                final Instant now = pace.clock().instant();
                final Copy file =
                        new Copy(newId(), owner, generation, loaded.fields(), loaded.readAt());
                file.fromFile(loaded);
                file.used = now;
                final byte[] structure = BoardChanges.structureDigest(look);
                if (Arrays.equals(
                                        BoardChanges.fieldsDigest(file.fields),
                                        BoardChanges.fieldsDigest(look))
                                && holds(file, now)
                        || laidReaches(file, look, structure)) {
                    copies.put(file.id, file);
                    drop(now);
                    return new Found(file, "the copy file holds the board");
                }
                base = file;
                from = "the copy file";
            } else if (loaded != null) {
                note("copy file dropped: a write through the adapter came while it was read");
            }
        }
        String why = "no copy yet";
        if (base != null) {
            // A copy there is is brought up to date, never walked anew.
            final Updated updated = update.update(base);
            final @Nullable Copy whole = updated.whole();
            if (whole != null) {
                return new Found(whole, from + " of " + base.readAt + " brought up to date");
            }
            why =
                    from
                            + " of "
                            + base.readAt
                            + " could not be brought up to date: "
                            + updated.why();
        }
        synchronized (this) {
            final Pick pick = pick(owner, look);
            if (!pick.make()) {
                return found(pick, "the copy in memory holds the board");
            }
            final Instant now = pace.clock().instant();
            final Copy made = new Copy(newId(), owner, generation, look, lookAt);
            copies.put(made.id, made);
            drop(now);
            return new Found(made, why + "; the board is walked");
        }
    }

    /** What a pick that makes no copy found, and how. */
    private static Found found(final Pick pick, final String how) {
        return pick.copy() == null
                ? new Found(null, "no copy may be made now")
                : new Found(pick.copy(), how);
    }

    /**
     * The newest finished whole copy kept of a board, of the same structure of fields, that a delta
     * may bring up to date; under the lock.
     */
    private @Nullable Copy newest(final Owner owner, final byte[] structure) {
        @Nullable Copy newest = null;
        for (final Copy copy : copies.values()) {
            if (copy.owner.equals(owner)
                    && !copy.delta
                    && !copy.superseded
                    && !copy.stale
                    && copy.done
                    && copy.exact
                    && copy.generation == generation
                    && Arrays.equals(BoardChanges.structureDigest(copy.fields), structure)
                    && (newest == null || copy.born > newest.born)) {
                newest = copy;
            }
        }
        if (newest != null) {
            newest.used = pace.clock().instant();
        }
        return newest;
    }

    /** Notes a dropped copy or file, told in the next read's line. */
    private void note(final String what) {
        synchronized (notes) {
            if (notes.size() < MOST_NOTES) {
                notes.add(what);
            }
        }
    }

    /**
     * Returns the newest whole copy of a board this process holds, or that its file holds, and when
     * its read began; asks GitHub nothing, so it may hold the board as it was.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @param project The board.
     * @return The copy, finished; null when there is none.
     */
    /**
     * {@return whether a copy of the board in memory holds writes through the adapter laid on it;
     * asks GitHub nothing}
     *
     * @param call The call.
     * @param holder The credential's holder.
     * @param project The board.
     */
    boolean anyLaid(final IssueCall call, final String holder, final References.Project project) {
        final Owner owner = new Owner(call.web(), holder, project.owner(), project.number());
        synchronized (this) {
            for (final Copy copy : copies.values()) {
                if (copy.owner.equals(owner) && !copy.delta && !copy.laid.isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    @Nullable Copy latest(
            final IssueCall call, final String holder, final References.Project project) {
        final Owner owner = new Owner(call.web(), holder, project.owner(), project.number());
        synchronized (this) {
            @Nullable Copy newest = null;
            for (final Copy copy : copies.values()) {
                if (copy.owner.equals(owner)
                        && !copy.delta
                        && !copy.superseded
                        && !copy.stale
                        && copy.done
                        && copy.exact
                        && copy.generation == generation
                        && (newest == null || copy.born > newest.born)) {
                    newest = copy;
                }
            }
            if (newest != null) {
                return newest;
            }
        }
        final BoardCopyFiles.@Nullable Loaded loaded =
                fresh(
                        files.loadAny(
                                call.web(),
                                project.owner(),
                                project.number(),
                                call.token(),
                                MOST_COPY_BYTES,
                                this::note));
        if (loaded == null || loaded.members().size() != loaded.issues().size()) {
            return null;
        }
        synchronized (this) {
            final Copy file =
                    new Copy(newId(), owner, generation, loaded.fields(), loaded.readAt());
            file.fromFile(loaded);
            file.used = pace.clock().instant();
            copies.put(file.id, file);
            drop(file.used);
            return file;
        }
    }

    /**
     * Whether a copy writes through the adapter were laid on still holds the board as it is: the
     * same fields, and a board time no later than the latest issue laid, which GitHub may show only
     * after the read back. Under this lock; a copy's laid issues never change once kept.
     */
    private static boolean laidReaches(
            final Copy copy, final ProjectFieldsRead look, final byte[] structure) {
        return !copy.laid.isEmpty()
                && copy.done
                && copy.sure
                && Arrays.equals(BoardChanges.structureDigest(copy.fields), structure)
                && !look.updatedAt().isAfter(known(copy));
    }

    /** What a read of a board finds kept: a copy to take, nothing to wait for, or one to make. */
    private record Pick(@Nullable Copy copy, boolean make) {}

    /** Looks for a copy that holds for the board as just looked at; under the lock. */
    private Pick pick(final Owner owner, final ProjectFieldsRead look) {
        final Instant now = pace.clock().instant();
        drop(now);
        final @Nullable Instant large = tooLarge.get(owner);
        if (large != null) {
            if (now.isBefore(large.plus(TOO_LARGE_FOR))) {
                return new Pick(null, false);
            }
            tooLarge.remove(owner);
        }
        final byte[] digest = BoardChanges.fieldsDigest(look);
        final byte[] structure = BoardChanges.structureDigest(look);
        int building = 0;
        for (final Copy copy : copies.values()) {
            if (copy.owner.equals(owner)
                    && !copy.delta
                    && !copy.superseded
                    && !copy.stale
                    && copy.generation == generation
                    && (Arrays.equals(BoardChanges.fieldsDigest(copy.fields), digest)
                            || laidReaches(copy, look, structure))
                    && holds(copy, now)) {
                copy.used = now;
                return new Pick(copy, false);
            }
            // A copy a write ended or a newer generation passed is never finished, so it holds up
            // no other.
            if (!copy.done && !copy.superseded && !copy.delta && copy.generation == generation) {
                if (copy.owner.holder().equals(owner.holder())) {
                    return new Pick(null, false);
                }
                building++;
            }
        }
        return building >= MOST_BUILDS ? new Pick(null, false) : new Pick(null, true);
    }

    /**
     * Returns the copy a later page of a read names.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @param project The board the read is of.
     * @param id The copy's id.
     * @return The copy, or null when none of that id is kept for this credential and board.
     */
    synchronized @Nullable Copy named(
            final IssueCall call,
            final String holder,
            final References.Project project,
            final String id) {
        final @Nullable Copy copy = copies.get(id);
        if (copy == null
                || !copy.owner.equals(
                        new Owner(call.web(), holder, project.owner(), project.number()))) {
            return null;
        }
        copy.used = pace.clock().instant();
        return copy;
    }

    private String newId() {
        final byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * Returns the copy a token's read was answered from, which a delta is laid on.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @param project The board.
     * @param structure The digest of the board's fields as now, without their time.
     * @param readAt When the token's read looked at the board's fields.
     * @return The copy, whole, in this generation and of the same fields; null when none is kept.
     */
    @Nullable Copy base(
            final IssueCall call,
            final String holder,
            final References.Project project,
            final byte[] structure,
            final Instant readAt) {
        final Owner owner = new Owner(call.web(), holder, project.owner(), project.number());
        final long before;
        synchronized (this) {
            final @Nullable Copy kept = kept(owner, structure, readAt);
            if (kept != null) {
                return kept;
            }
            before = generation;
        }
        // A restarted adapter takes on the file the token's read left; read outside the lock.
        final BoardCopyFiles.@Nullable Loaded loaded =
                fresh(
                        files.loadFor(
                                call.web(),
                                project.owner(),
                                project.number(),
                                call.token(),
                                structure,
                                readAt,
                                MOST_COPY_BYTES,
                                this::note));
        // A file whose board time had not settled is still a base: a delta reads again whatever
        // changed within a settling of its read.
        if (loaded == null || loaded.members().size() != loaded.issues().size()) {
            return null;
        }
        synchronized (this) {
            final @Nullable Copy kept = kept(owner, structure, readAt);
            if (kept != null || before != generation) {
                return kept;
            }
            final Instant now = pace.clock().instant();
            final Copy made =
                    new Copy(newId(), owner, generation, loaded.fields(), loaded.readAt());
            made.fromFile(loaded);
            made.used = now;
            copies.put(made.id, made);
            drop(now);
            return made;
        }
    }

    /** A finished copy kept in memory a token's read was answered from; under this lock. */
    private @Nullable Copy kept(final Owner owner, final byte[] structure, final Instant readAt) {
        for (final Copy copy : copies.values()) {
            if (copy.owner.equals(owner)
                    && !copy.delta
                    && !copy.superseded
                    && copy.generation == generation
                    && copy.readAt.getEpochSecond() == readAt.getEpochSecond()
                    && Arrays.equals(BoardChanges.structureDigest(copy.fields), structure)) {
                // Read without the copy's lock, which is never taken under this one: a walk holding
                // it waits for this lock in turn.
                if (copy.done && copy.exact) {
                    copy.used = pace.clock().instant();
                    return copy;
                }
            }
        }
        return null;
    }

    /**
     * Returns what a copy holds of the board's items.
     *
     * @param copy A copy whose walk has ended.
     * @return The ids.
     */
    Held held(final Copy copy) {
        copy.lock.lock();
        try {
            return new Held(Set.copyOf(copy.itemIds), Set.copyOf(copy.members));
        } finally {
            copy.lock.unlock();
        }
    }

    /**
     * Lays what changed on a whole copy: keeps a new copy of the board as it is now, the changed
     * issues replacing the held ones, those added after them and those gone dropped, and returns a
     * delta copy holding the changed issues and the references that left. A copy an issue was added
     * to stands out of the board's order.
     *
     * @param call The call, whose credential names the copy's file.
     * @param base The copy the token's read was answered from.
     * @param look The board's fields as just read.
     * @param lookAt When they were read.
     * @param changed The items read again, each issue answered.
     * @param removedItems The items of the copy that left the board.
     * @param removedIssues The issues of the copy that left the board.
     * @return The delta copy, or null when the new copy would be larger than a copy may be.
     */
    @Nullable Copy derive(
            final IssueCall call,
            final Copy base,
            final ProjectFieldsRead look,
            final Instant lookAt,
            final List<Change> changed,
            final Set<String> removedItems,
            final Set<String> removedIssues) {
        final Copy whole = new Copy(newId(), base.owner, base.generation, look, lookAt);
        final Copy delta = new Copy(newId(), base.owner, base.generation, look, lookAt);
        final Map<String, Change> byIssue = new LinkedHashMap<>();
        for (final Change change : changed) {
            if (change.issueId() != null && change.issue() != null) {
                byIssue.put(change.issueId(), change);
            }
        }
        final List<String> gone = new ArrayList<>();
        base.lock.lock();
        try {
            for (int at = 0; at < base.issues.size(); at++) {
                final String id = base.ids.get(at);
                if (removedIssues.contains(id)) {
                    gone.add(base.issues.get(at).reference());
                    continue;
                }
                final @Nullable Change change = byIssue.get(id);
                final @Nullable TrackerIssue replaced = change == null ? null : change.issue();
                add(whole, id, replaced != null ? replaced : base.issues.get(at));
            }
            whole.itemIds.addAll(base.itemIds);
            whole.itemOf.putAll(base.itemOf);
            // What a delta read again holds no link made with no time moving: the check stays due.
            whole.checked = base.checked;
            whole.unchecked = base.unchecked;
            whole.stale = base.stale;
            whole.listPages = base.listPages;
        } finally {
            base.lock.unlock();
        }
        whole.itemIds.removeAll(removedItems);
        whole.itemOf.values().removeAll(removedItems);
        whole.itemOf.keySet().removeAll(removedIssues);
        for (final Change change : changed) {
            whole.itemIds.add(change.itemId());
            final @Nullable String id = change.issueId();
            if (id != null) {
                whole.itemOf.put(id, change.itemId());
            }
            final @Nullable TrackerIssue issue = change.issue();
            if (id != null && issue != null) {
                if (!whole.seenIssues.contains(id)) {
                    // The planner orders a board itself, so an issue added stands at the end.
                    add(whole, id, issue);
                }
                add(delta, id, issue);
            }
        }
        if (whole.bytes > MOST_COPY_BYTES) {
            return null;
        }
        whole.done = true;
        delta.done = true;
        delta.delta = true;
        delta.gone = List.copyOf(gone);
        delta.whole = whole;
        final boolean ended;
        synchronized (this) {
            // A write laid its issues on the base meanwhile, or ended every copy: the copy brought
            // up to date lacks them, so it answers this read only and is neither kept nor written.
            ended = base.superseded || base.generation != generation;
            if (ended) {
                // Nor written when the item list's pages are laid on it.
                whole.superseded = true;
            } else {
                copies.put(whole.id, whole);
            }
            copies.put(delta.id, delta);
            drop(pace.clock().instant());
        }
        if (!ended) {
            // The file follows every change the copy takes on, so a restart places the token
            // this delta answers.
            whole.lock.lock();
            try {
                persist(call, whole);
            } finally {
                whole.lock.unlock();
            }
        }
        return delta;
    }

    /**
     * Answers a delta of what writes through the adapter laid on a copy, as {@link #derive} does,
     * the issues gone among them answered as gone.
     *
     * @param call The call, whose credential names the copy's file.
     * @param base The copy the token's read was answered from.
     * @param look The board's fields as just read.
     * @param lookAt When they were read.
     * @param changed The items read again besides, each issue answered.
     * @param removedItems The items of the copy that left the board besides.
     * @param removedIssues The issues of the copy that left the board besides.
     * @param laid What the writes laid, which wins over an item read again no later than it.
     * @return The delta copy, or null when the new copy would be larger than a copy may be.
     */
    @Nullable Copy deriveLaid(
            final IssueCall call,
            final Copy base,
            final ProjectFieldsRead look,
            final Instant lookAt,
            final List<Change> changed,
            final Set<String> removedItems,
            final Set<String> removedIssues,
            final List<Laid> laid) {
        final Map<String, Change> merged = new LinkedHashMap<>();
        for (final Change change : changed) {
            merged.put(
                    change.issueId() == null ? "item:" + change.itemId() : change.issueId(),
                    change);
        }
        final List<String> goneLaid = new ArrayList<>();
        for (final Laid one : laid) {
            if (merged.containsKey(one.issueId())) {
                // Only an item changed after the read back is listed still: GitHub's is newer.
                continue;
            }
            final @Nullable TrackerIssue issue = one.issue();
            if (issue == null) {
                merged.remove(one.issueId());
                if (!removedIssues.contains(one.issueId())) {
                    goneLaid.add(one.reference());
                }
            } else {
                merged.put(one.issueId(), new Change(one.itemId(), one.issueId(), issue));
            }
        }
        final @Nullable Copy delta =
                derive(
                        call,
                        base,
                        look,
                        lookAt,
                        List.copyOf(merged.values()),
                        removedItems,
                        removedIssues);
        if (delta != null && !goneLaid.isEmpty()) {
            final List<String> gone = new ArrayList<>(delta.gone);
            goneLaid.stream().filter(one -> !gone.contains(one)).forEach(gone::add);
            delta.gone = List.copyOf(gone);
        }
        return delta;
    }

    /** When a write through this adapter last ended every copy; null before the first. */
    private @Nullable Instant forgotAt;

    /** How long a walk whose call's deadline passed still waits on the item list beside it. */
    static final Duration LIST_GRACE = Duration.ofSeconds(2);

    /** The name of the thread that reads a board's REST item list beside its walk. */
    static final String LIST_THREAD = "board-item-list";

    /** Reads a board's REST item list whole, for a copy a walk made. */
    interface Pager {
        /**
         * Reads the list.
         *
         * @param call The call.
         * @param project The board.
         * @return Its pages.
         */
        Pages read(IssueCall call, References.Project project);
    }

    private volatile @Nullable Pager pager;

    /**
     * Names what reads a board's REST item list once a walk made a copy of it.
     *
     * @param pager What reads it.
     */
    void pager(final Pager pager) {
        this.pager = pager;
    }

    /**
     * The item list read beside a walk, every item the copy may hold otherwise than the list
     * blanked with its page's tag, so the next delta reads it again: one missing on either side, or
     * whose time on the list differs from the issue's the walk read, where the list's is later than
     * the walk's start or earlier than the walk's.
     */
    private static Pages matched(final Copy copy, final Pages pages) {
        final Map<String, Instant> walked = new HashMap<>();
        for (int at = 0; at < copy.issues.size(); at++) {
            final @Nullable String item = copy.itemOf.get(copy.ids.get(at));
            if (item != null) {
                try {
                    walked.put(item, Instant.parse(copy.issues.get(at).updated()));
                } catch (final DateTimeParseException e) {
                    // A time that does not read is no time to compare: the list's summary holds.
                }
            }
        }
        final Instant since = copy.readAt.minus(BoardChanges.SETTLING);
        final List<Page> kept = new ArrayList<>();
        for (final Page page : pages.pages()) {
            final Map<String, String> items = new LinkedHashMap<>();
            boolean blanked = false;
            for (final Map.Entry<String, String> item : page.items().entrySet()) {
                final String summary = item.getValue();
                final int tab = summary.indexOf('\t');
                final int last = summary.lastIndexOf('\t');
                // The walk's times are whole seconds, as the contract writes them.
                final Instant listed =
                        last > tab
                                ? Instant.parse(summary.substring(last + 1))
                                        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                                : Instant.EPOCH;
                final @Nullable Instant read = walked.get(item.getKey());
                // An item changed since the walk began may stand in the copy as before, the same
                // second included, so it is read again.
                final boolean differs =
                        !copy.itemIds.contains(item.getKey())
                                || !listed.isBefore(since)
                                || (read != null && read.isAfter(listed));
                if (differs) {
                    blanked = true;
                    items.put(item.getKey(), summary.substring(0, Math.max(0, tab)) + "\t");
                } else {
                    items.put(item.getKey(), summary);
                }
            }
            kept.add(
                    new Page(
                            page.after(),
                            blanked ? "" : page.etag(),
                            page.next(),
                            Map.copyOf(items)));
        }
        return new Pages(List.copyOf(kept));
    }

    /** Takes on the item list read beside a copy's walk once it came, and writes the file. */
    private void listed(
            final IssueCall call,
            final Copy copy,
            final @Nullable Pages pages,
            final @Nullable Throwable failed) {
        if (pages == null) {
            note(
                    "board item list not read with the walk: "
                            + (failed == null ? "unknown" : failed.getClass().getSimpleName()));
            return;
        }
        copy.lock.lock();
        try {
            if (copy.listPages == null) {
                copy.listPages = pages;
                copy.persisted = false;
                persist(call, copy);
            }
        } finally {
            copy.lock.unlock();
        }
    }

    /**
     * Keeps the board's REST item list as just read with the whole copy a delta was laid on, and
     * writes that copy to its file again.
     *
     * @param call The call, whose credential names the copy's file.
     * @param delta The delta copy.
     * @param pages The item list's pages.
     */
    void paged(final IssueCall call, final Copy delta, final Pages pages) {
        final @Nullable Copy whole = delta.whole;
        final Copy target = whole == null ? delta : whole;
        target.lock.lock();
        try {
            target.listPages = pages;
            target.persisted = false;
            persist(call, target);
        } finally {
            target.lock.unlock();
        }
    }

    /**
     * {@return the whole copy of the board a delta copy was laid on, which holds the board as the
     * delta's look found it; null for a copy that is no delta}
     *
     * @param delta The delta copy.
     */
    @Nullable Copy wholeOf(final Copy delta) {
        return delta.whole;
    }

    private static void add(final Copy copy, final String id, final TrackerIssue issue) {
        copy.ids.add(id);
        copy.issues.add(issue);
        copy.members.add(id);
        copy.seenIssues.add(id);
        copy.bytes += IssueAnswers.bytes(issue);
    }

    /**
     * {@return a file's copy unless it was read before a write through this adapter ended every
     * copy; a restarted adapter takes it on and brings it up to date as any other}
     */
    private BoardCopyFiles.@Nullable Loaded fresh(final BoardCopyFiles.@Nullable Loaded loaded) {
        final @Nullable Instant ended;
        synchronized (this) {
            ended = forgotAt;
        }
        return loaded == null || ended == null || loaded.readAt().isAfter(ended) ? loaded : null;
    }

    /**
     * Ends every copy in memory for new reads, as a write through the adapter may have changed any
     * board; the files stay, so a restarted adapter brings them up to date as any other.
     */
    void forget() {
        synchronized (this) {
            generation++;
            // A label rename moves no time GitHub shows: this process never takes a file read
            // before it again.
            forgotAt = pace.clock().instant();
        }
    }

    /**
     * Readies the copies of a credential for a write through the adapter: of each board, its newest
     * finished copy is kept, with whether the board's time is still its own; every other copy of
     * the credential, older, unfinished or a base of an older token, and every copy of another
     * credential, ends for new reads. The files stay: the copies kept are laid on and written to
     * them again after the write.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @return The write, with the copies to lay its issues on, one per board.
     */
    Write beforeWrite(final IssueCall call, final String holder) {
        // A look before a REST write cannot tell a change someone else made between it and the
        // write, older than the issue written: the write is never taken as the board's only
        // change, and the next delta walks the item list by its tags.
        return beforeWrite(call, holder, false);
    }

    /**
     * Readies the copies of a credential for a write, as {@link #beforeWrite(IssueCall, String)}
     * does; without asking the board's time, a copy kept is not sure that only the adapter's writes
     * changed its board, so the next look asks the board what changed.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @param ask Whether each kept copy's board time is read, one request each.
     * @return The write, with the copies to lay its issues on.
     */
    Write beforeWrite(final IssueCall call, final String holder, final boolean ask) {
        final Map<Owner, Copy> heads = new LinkedHashMap<>();
        final long mark;
        synchronized (this) {
            mark = Copy.BIRTHS.get();
            for (final Copy copy : copies.values()) {
                if (copy.superseded || copy.delta) {
                    continue;
                }
                if (copy.owner.web().equals(call.web())
                        && copy.owner.holder().equals(holder)
                        && copy.done
                        && copy.exact
                        && !copy.stale
                        && copy.generation == generation) {
                    final @Nullable Copy head = heads.get(copy.owner);
                    if (head == null || copy.born > head.born) {
                        heads.put(copy.owner, copy);
                    }
                }
            }
            for (final Copy copy : copies.values()) {
                if (!copy.delta && !heads.containsValue(copy)) {
                    // A copy the write is not laid on holds the board before it.
                    copy.superseded = true;
                }
            }
        }
        final List<Target> targets = new ArrayList<>();
        for (final Copy copy : heads.values()) {
            if (!ask) {
                targets.add(new Target(copy, false));
                continue;
            }
            boolean sure;
            try {
                final ProjectFieldsRead now =
                        ProjectFieldsRead.read(
                                call,
                                new References.Project(
                                        copy.owner.owner(), false, copy.owner.number()),
                                pace);
                sure = !now.updatedAt().isAfter(known(copy));
            } catch (final ForgeIssuesRefused e) {
                sure = false;
            }
            targets.add(new Target(copy, sure));
        }
        return new Write(call.web(), holder, mark, List.copyOf(targets));
    }

    /**
     * Lays issues a write left, as read back, on a copy: keeps a new copy holding them in the old
     * one's place, which stays as it was for the reads under way on it, and writes it to its file.
     *
     * @param call The call.
     * @param target The copy and whether only the adapter's writes changed its board.
     * @param look The board's fields as read after the write.
     * @param references The issues written.
     * @param placed What the read back found of each, in order; null where GitHub shows none.
     * @return Whether they were laid, or need not be; false when the copy was replaced meanwhile.
     */
    boolean lay(
            final IssueCall call,
            final Target target,
            final ProjectFieldsRead look,
            final List<String> references,
            final List<BoardIssueReads.@Nullable Placed> placed) {
        final Copy old = target.copy();
        final Map<String, BoardIssueReads.Placed> byId = new LinkedHashMap<>();
        final Map<String, Instant> goneAt = new HashMap<>();
        final Set<String> goneIds = new HashSet<>();
        final Set<String> goneReferences = new HashSet<>();
        for (int at = 0; at < references.size(); at++) {
            final BoardIssueReads.@Nullable Placed one = placed.get(at);
            if (one == null) {
                goneReferences.add(references.get(at).toLowerCase(Locale.ROOT));
            } else if (one.itemId() == null) {
                goneIds.add(one.issueId());
                goneAt.put(one.issueId(), later(look.updatedAt(), one.newest()));
            } else {
                byId.put(one.issueId(), one);
            }
        }
        // The board's time after the write is the write's own only when it did not move or the
        // issues read back reach it; else someone else may have changed the board meanwhile,
        // which only GitHub's item list can tell, so the next delta walks it. An issue put on the
        // board is no exception: GitHub shows no time of its item here.
        Instant newest = Instant.EPOCH;
        boolean any = false;
        for (final BoardIssueReads.@Nullable Placed one : placed) {
            if (one != null) {
                newest = later(newest, one.newest());
                any = true;
            }
        }
        // Only a target known to hold the board right before the write can take the issues read
        // back as all that moved it: a change someone else made before the write, older than the
        // issues written, sits below their time too.
        final boolean explained =
                !look.updatedAt().isAfter(old.fields.updatedAt())
                        || (target.sure() && any && !look.updatedAt().isAfter(newest));
        final Instant at = explained ? look.updatedAt() : Instant.EPOCH;
        for (final Map.Entry<String, Instant> gone : goneAt.entrySet()) {
            gone.setValue(explained ? gone.getValue() : later(at, newestOf(placed, gone.getKey())));
        }
        final Instant now = pace.clock().instant();
        final Copy made = new Copy(newId(), old.owner, old.generation, look, old.readAt);
        old.lock.lock();
        try {
            if (old.superseded) {
                return false;
            }
            made.laid.putAll(old.laid);
            for (int index = 0; index < old.issues.size(); index++) {
                final String id = old.ids.get(index);
                final TrackerIssue issue = old.issues.get(index);
                final BoardIssueReads.@Nullable Placed one = byId.get(id);
                if (one != null) {
                    add(made, id, one.issue());
                } else if (goneIds.contains(id)
                        || goneReferences.contains(issue.reference().toLowerCase(Locale.ROOT))) {
                    made.laid.put(
                            id,
                            new Laid(id, "", issue.reference(), null, goneAt.getOrDefault(id, at)));
                } else {
                    add(made, id, issue);
                }
            }
            made.itemIds.addAll(old.itemIds);
            made.itemOf.putAll(old.itemOf);
            for (final Laid one : made.laid.values()) {
                if (one.issue() == null) {
                    // An issue that left the board leaves its item too, so counts still match.
                    final @Nullable String item = made.itemOf.remove(one.issueId());
                    if (item != null) {
                        made.itemIds.remove(item);
                    }
                }
            }
            made.checked = old.checked;
            made.unchecked = old.unchecked;
            made.sure = old.sure && target.sure() && explained;
            made.laidOnHeld = holds(old, now);
            made.listPages = old.listPages;
            made.stale = old.stale;
        } finally {
            old.lock.unlock();
        }
        for (final BoardIssueReads.Placed one : byId.values()) {
            final String itemId = Objects.requireNonNull(one.itemId());
            if (!made.seenIssues.contains(one.issueId())) {
                // The planner orders a board itself, so an issue added stands at the end.
                add(made, one.issueId(), one.issue());
            }
            made.itemIds.add(itemId);
            made.itemOf.put(one.issueId(), itemId);
            made.laid.put(
                    one.issueId(),
                    new Laid(
                            one.issueId(),
                            itemId,
                            one.issue().reference(),
                            one.issue(),
                            later(at, one.newest())));
        }
        made.done = true;
        made.used = now;
        if (made.bytes > MOST_COPY_BYTES) {
            tooLarge(old);
            return true;
        }
        made.lock.lock();
        try {
            synchronized (this) {
                if (old.generation != generation) {
                    return true;
                }
                if (old.superseded) {
                    return false;
                }
                old.superseded = true;
                copies.put(made.id, made);
                drop(now);
            }
            persist(call, made);
        } finally {
            made.lock.unlock();
        }
        return true;
    }

    /** The newest time the read back found of an issue, by its node id; the epoch for none. */
    private static Instant newestOf(
            final List<BoardIssueReads.@Nullable Placed> placed, final String issueId) {
        for (final BoardIssueReads.@Nullable Placed one : placed) {
            if (one != null && one.issueId().equals(issueId)) {
                return one.newest();
            }
        }
        return Instant.EPOCH;
    }

    /**
     * Lays the issues a write through the adapter touched on every copy kept for it, each read back
     * with its board once, 100 a request; a copy they could not be read back for owes them, and the
     * next look at its board reads them by name before it answers.
     *
     * @param call The call.
     * @param targets The copies {@link #beforeWrite} kept.
     * @param references The issues written.
     */
    void afterWrite(final IssueCall call, final Write write, final List<String> references) {
        if (!references.isEmpty()) {
            for (final Target target : write.targets()) {
                boolean laid;
                try {
                    laid = readBack(call, target, references);
                } catch (final RuntimeException e) {
                    // The write's answer stands; the next read asks again and fails with GitHub's
                    // words.
                    laid = false;
                }
                if (!laid) {
                    owe(target.copy().owner, references, target.sure());
                }
            }
        }
        markBegunDuring(write);
    }

    /**
     * {@return the fields a copy kept for a write holds of a board, or null when none is kept}
     *
     * @param write The write.
     * @param project The board.
     */
    @Nullable ProjectFieldsRead keptFields(final Write write, final References.Project project) {
        for (final Target target : write.targets()) {
            if (of(target.copy(), project)) {
                return target.copy().fields;
            }
        }
        return null;
    }

    /**
     * Whether a look right before a write found the board as a copy holds it: changed no later than
     * the copy knows, with as many items.
     */
    private static boolean stoodAsHeld(final Copy copy, final @Nullable BoardBefore before) {
        if (before == null) {
            return false;
        }
        copy.lock.lock();
        try {
            return !before.at().isAfter(known(copy)) && before.items() == copy.itemIds.size();
        } finally {
            copy.lock.unlock();
        }
    }

    private static boolean of(final Copy copy, final References.Project project) {
        return copy.owner.owner().equalsIgnoreCase(project.owner())
                && copy.owner.number() == project.number();
    }

    /**
     * Lays issues a write left, known from the read before it and the changes GitHub saved, on the
     * copies of its board without reading them back; the issues whose outcome is not known, and
     * those written on another board's copy, are owed, so the next look reads them by name.
     *
     * @param call The call.
     * @param write The write.
     * @param project The board written.
     * @param references The issues laid.
     * @param placed Each one as the write left it, in order.
     * @param unsure The issues whose outcome is not known.
     * @param look The board's fields as read after the write, or null to keep the copy's own.
     * @param before The board as a look found it right before the write; null when none did.
     */
    void afterLaidWrite(
            final IssueCall call,
            final Write write,
            final References.Project project,
            final List<String> references,
            final List<BoardIssueReads.@Nullable Placed> placed,
            final List<String> unsure,
            final @Nullable ProjectFieldsRead look,
            final @Nullable BoardBefore before) {
        for (final Target target : write.targets()) {
            final Copy copy = target.copy();
            boolean laid = references.isEmpty();
            if (!laid && of(copy, project)) {
                // The old and new parents and the sub-issues gained or lost are not written but
                // changed, and the board's time does not tell of them: they are read by name.
                final List<String> linked = relinked(copy, references, placed);
                if (!linked.isEmpty()) {
                    // Only the adapter's own write changed them: the copy stays as sure as it was.
                    owe(copy.owner, linked, true);
                }
                try {
                    // The board's time GitHub gave this write is the copy's own: a look that
                    // finds it later finds what others changed since, one that finds it equal
                    // finds nothing new. That holds only when nobody else changed the board
                    // between the copy and the write, as the look right before it shows.
                    laid =
                            lay(
                                    call,
                                    look != null && stoodAsHeld(copy, before)
                                            ? new Target(copy, true)
                                            : target,
                                    look == null ? copy.fields : look,
                                    references,
                                    placed);
                } catch (final RuntimeException e) {
                    // The write's answer stands; the issues are owed and read by name.
                    laid = false;
                }
            }
            if (!laid) {
                owe(copy.owner, references, false);
            }
            if (!unsure.isEmpty()) {
                owe(copy.owner, unsure, false);
            }
        }
        markBegunDuring(write);
    }

    private synchronized void owe(
            final Owner owner, final List<String> references, final boolean sure) {
        final @Nullable Owed before = owed.get(owner);
        final List<String> owes = new ArrayList<>(before == null ? List.of() : before.references());
        references.stream().filter(one -> !owes.contains(one)).forEach(owes::add);
        owed.put(owner, new Owed(List.copyOf(owes), sure && (before == null || before.sure())));
    }

    /**
     * Keeps the copies of a write's credential begun while it ran from answering a read without a
     * token: they may hold the board before it. A token their reads gave still finds them.
     */
    private synchronized void markBegunDuring(final Write write) {
        for (final Copy copy : copies.values()) {
            if (copy.born > write.mark()
                    && copy.laid.isEmpty()
                    && copy.owner.web().equals(write.web())
                    && copy.owner.holder().equals(write.holder())) {
                copy.stale = true;
            }
        }
    }

    /**
     * Reads by name what a board's copies owe from a write whose read back failed, and lays it on
     * them, before a read answers from them.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @param project The board.
     * @throws ForgeIssuesRefused The error a failure of GitHub's names; they stay owed.
     */
    void settle(final IssueCall call, final String holder, final References.Project project) {
        final Owner owner = new Owner(call.web(), holder, project.owner(), project.number());
        final Owed owes;
        final List<Copy> kept = new ArrayList<>();
        synchronized (this) {
            final @Nullable Owed listed = owed.get(owner);
            if (listed == null) {
                return;
            }
            owes = listed;
            for (final Copy copy : copies.values()) {
                if (copy.owner.equals(owner) && !copy.superseded && !copy.delta && copy.done) {
                    kept.add(copy);
                }
            }
        }
        boolean laid = true;
        for (final Copy copy : kept) {
            laid &= readBack(call, new Target(copy, owes.sure()), owes.references());
        }
        if (laid) {
            synchronized (this) {
                // Issues owed by a write that failed meanwhile stay owed.
                owed.remove(owner, owes);
            }
        }
    }

    private boolean readBack(
            final IssueCall call, final Target target, final List<String> references) {
        final Copy copy = target.copy();
        final ProjectFieldsRead look =
                ProjectFieldsRead.read(
                        call,
                        new References.Project(copy.owner.owner(), false, copy.owner.number()),
                        pace);
        final List<BoardIssueReads.@Nullable Placed> placed =
                backReads.readBack(call, look, references);
        final List<String> related = related(copy, references, placed);
        if (related.isEmpty()) {
            return lay(call, target, look, references, placed);
        }
        final List<String> all = new ArrayList<>(references);
        all.addAll(related);
        final List<BoardIssueReads.@Nullable Placed> both = new ArrayList<>(placed);
        both.addAll(backReads.readBack(call, look, related));
        return lay(call, target, look, all, both);
    }

    /**
     * The issues on a copy a write's link changes reached without writing them: the old and the new
     * parent of an issue whose parent changed, and the sub-issues it gained or lost. Unlike {@link
     * #related}, a parent that stayed is left out, since nothing of it changed.
     *
     * @param copy The copy written to.
     * @param references The issues written.
     * @param placed What the write left of each, in order; null where GitHub shows none.
     * @return Their references as the copy holds them, each once, none of those written.
     */
    static List<String> relinked(
            final Copy copy,
            final List<String> references,
            final List<BoardIssueReads.@Nullable Placed> placed) {
        final Set<String> written = new HashSet<>();
        for (final String reference : references) {
            written.add(reference.toLowerCase(Locale.ROOT));
        }
        final Map<String, TrackerIssue> held = new HashMap<>();
        copy.lock.lock();
        try {
            for (final TrackerIssue issue : copy.issues) {
                held.put(issue.reference().toLowerCase(Locale.ROOT), issue);
            }
        } finally {
            copy.lock.unlock();
        }
        final Set<String> reached = new LinkedHashSet<>();
        for (final BoardIssueReads.@Nullable Placed one : placed) {
            if (one == null) {
                continue;
            }
            final TrackerIssue now = one.issue();
            final @Nullable TrackerIssue before =
                    held.get(now.reference().toLowerCase(Locale.ROOT));
            if (before == null) {
                continue;
            }
            final List<@Nullable String> touched = new ArrayList<>();
            if (!Objects.equals(before.parent(), now.parent())) {
                touched.add(before.parent());
                touched.add(now.parent());
            }
            final Set<String> children = new LinkedHashSet<>(now.children());
            for (final String child : before.children()) {
                if (!children.remove(child)) {
                    children.add(child);
                }
            }
            touched.addAll(children);
            for (final @Nullable String reference : touched) {
                if (reference == null) {
                    continue;
                }
                final String key = reference.toLowerCase(Locale.ROOT);
                final @Nullable TrackerIssue on = held.get(key);
                if (on != null && !written.contains(key)) {
                    reached.add(on.reference());
                }
            }
        }
        return List.copyOf(reached);
    }

    /**
     * The issues on a copy whose sub-issues a write changed without being written itself: the old
     * and the new parent of each issue read back, and the sub-issues it gained or lost. GitHub's
     * board time does not move for a link, so nothing else would tell the next look of them.
     *
     * @param copy The copy written to.
     * @param references The issues written.
     * @param placed What the read back found of each, in order; null where GitHub shows none.
     * @return Their references as the copy holds them, each once, none of those written.
     */
    static List<String> related(
            final Copy copy,
            final List<String> references,
            final List<BoardIssueReads.@Nullable Placed> placed) {
        final Set<String> written = new HashSet<>();
        for (final String reference : references) {
            written.add(reference.toLowerCase(Locale.ROOT));
        }
        final Map<String, TrackerIssue> held = new HashMap<>();
        copy.lock.lock();
        try {
            for (final TrackerIssue issue : copy.issues) {
                held.put(issue.reference().toLowerCase(Locale.ROOT), issue);
            }
        } finally {
            copy.lock.unlock();
        }
        final Set<String> related = new LinkedHashSet<>();
        for (final BoardIssueReads.@Nullable Placed one : placed) {
            if (one == null) {
                continue;
            }
            final TrackerIssue now = one.issue();
            final @Nullable TrackerIssue before =
                    held.get(now.reference().toLowerCase(Locale.ROOT));
            final List<@Nullable String> touched = new ArrayList<>();
            touched.add(now.parent());
            final Set<String> children = new LinkedHashSet<>(now.children());
            if (before != null) {
                touched.add(before.parent());
                for (final String child : before.children()) {
                    // A sub-issue on both sides is no change; one on a single side is.
                    if (!children.remove(child)) {
                        children.add(child);
                    }
                }
            }
            touched.addAll(children);
            for (final @Nullable String reference : touched) {
                if (reference == null) {
                    continue;
                }
                final String key = reference.toLowerCase(Locale.ROOT);
                final @Nullable TrackerIssue on = held.get(key);
                if (on != null && !written.contains(key)) {
                    related.add(on.reference());
                }
            }
        }
        return List.copyOf(related);
    }

    /**
     * Returns what writes through the adapter laid on a copy since its time, when nothing else
     * changed the board meanwhile and its time is still the one read after the last of them.
     *
     * @param copy The copy a token's read was answered from.
     * @param look The board's fields as just read.
     * @return The issues laid, or null when the board must be asked what changed.
     */
    @Nullable List<Laid> laidOnly(final Copy copy, final ProjectFieldsRead look) {
        copy.lock.lock();
        try {
            if (copy.laid.isEmpty() || !copy.sure || look.updatedAt().isAfter(known(copy))) {
                return null;
            }
            return List.copyOf(copy.laid.values());
        } finally {
            copy.lock.unlock();
        }
    }

    /**
     * The board's latest time a copy accounts for: its fields' time, or that of the latest issue a
     * write through the adapter laid on it; GitHub may show the board's own time later than the
     * read back after a write saw it. Under the copy's lock or on a copy no longer changed.
     */
    private static Instant known(final Copy copy) {
        Instant known = copy.fields.updatedAt();
        for (final Laid one : copy.laid.values()) {
            known = later(known, one.at());
        }
        return known;
    }

    private static Instant later(final Instant one, final Instant other) {
        return other.isAfter(one) ? other : one;
    }

    /**
     * {@return what writes through the adapter laid on a copy since its time}
     *
     * @param copy The copy.
     */
    List<Laid> laid(final Copy copy) {
        copy.lock.lock();
        try {
            return List.copyOf(copy.laid.values());
        } finally {
            copy.lock.unlock();
        }
    }

    /**
     * Takes a copy's walk on until it holds the issues asked for or has ended, while the time given
     * allows; waits for another call taking it on meanwhile.
     *
     * @param call The call.
     * @param copy The copy.
     * @param want How many issues are asked for.
     * @param until When this call stops taking it on.
     * @return Whether it holds them, or its walk has ended.
     * @throws ForgeIssuesRefused NoSuchScope for a project GitHub no longer shows, or the error a
     *     failure of GitHub's names; the walk goes on from where it stood at the next call.
     */
    boolean advance(final IssueCall call, final Copy copy, final int want, final Instant until) {
        if (!lock(copy, until)) {
            return false;
        }
        try {
            final @Nullable Pager reads = pager;
            if (reads != null && !copy.done && copy.listPages == null && copy.listing == null) {
                // The item list's tags are read beside the walk, so the first delta asks GitHub
                // only for the pages that changed since, and the walk waits on them no longer.
                final References.Project project =
                        new References.Project(copy.owner.owner(), false, copy.owner.number());
                copy.listing =
                        CompletableFuture.supplyAsync(
                                () -> reads.read(call, project),
                                task -> Thread.ofVirtual().name(LIST_THREAD).start(task));
            }
            boolean once = false;
            while (copy.issues.size() < want && !copy.done) {
                // Every call takes the walk at least one page on, so a slow board still ends.
                if (once && !pace.clock().instant().isBefore(until)) {
                    break;
                }
                if (byParts
                        && copy.pages == 1
                        && !copy.partsGaveUp
                        && want > copy.seenIssues.size()) {
                    if (!walkParts(call, copy, want, until)) {
                        break;
                    }
                    continue;
                }
                once = walkOn(call, copy, want);
                if (copy.bytes > MOST_COPY_BYTES) {
                    break;
                }
            }
            // What the walk read is answered before the call ends, so its page holds it.
            answer(call, copy);
            if (copy.bytes > MOST_COPY_BYTES) {
                tooLarge(copy);
                return false;
            }
            final @Nullable CompletableFuture<Pages> listing = copy.listing;
            if (copy.done && copy.listPages == null && listing != null) {
                try {
                    // The walk waits on the item list read beside it, so the copy and its file
                    // hold the list's tags before the copy answers a delta.
                    // It waits no longer than the call may, or a short grace past a deadline
                    // already passed, as the walk too takes one page on in every call.
                    final long left = Duration.between(pace.clock().instant(), until).toMillis();
                    copy.listPages =
                            matched(
                                    copy,
                                    listing.get(
                                            left > 0 ? left : LIST_GRACE.toMillis(),
                                            TimeUnit.MILLISECONDS));
                    copy.persisted = false;
                } catch (final TimeoutException e) {
                    // The list is taken on by a later call; the file is written without it now.
                } catch (final ExecutionException e) {
                    // Without the tags the first delta reads the whole item list.
                    final @Nullable Throwable cause = e.getCause();
                    listed(call, copy, null, cause == null ? e : cause);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            persist(call, copy);
            return copy.issues.size() >= want || copy.done;
        } finally {
            copy.lock.unlock();
            synchronized (this) {
                drop(pace.clock().instant());
            }
        }
    }

    /**
     * Brings a finished copy up to date with its board before a whole board read answers from it,
     * when it came from its file or was last checked {@link #RECONCILE_EVERY} ago or more; a copy
     * still being walked is left to its walk.
     *
     * @param call The call.
     * @param copy The copy.
     * @param until When the check must have ended.
     * @return The copy that answers now: the one given when nothing was due or the check found it
     *     as the board is, else a new one holding what the check found, the old one kept as it was
     *     for the reads under way on it; null when the check failed and the copy was dropped, so
     *     the next look makes a new one and walks the board anew.
     * @throws ForgeIssuesRefused A rate limit; the copy is kept for the next try.
     */
    @Nullable Copy reconcile(final IssueCall call, final Copy copy, final Instant until) {
        if (!lock(copy, until)) {
            throw IssueCall.unreachable();
        }
        try {
            final Instant start = pace.clock().instant();
            if (!copy.done || !due(copy, start)) {
                return copy;
            }
            final References.Project project =
                    new References.Project(copy.owner.owner(), false, copy.owner.number());
            final BoardReconciliation.Result result;
            try {
                result =
                        new BoardReconciliation(pace)
                                .reconcile(
                                        call,
                                        project,
                                        copy.fields.projectId(),
                                        copy.board,
                                        new BoardReconciliation.Held(
                                                List.copyOf(copy.issues),
                                                List.copyOf(copy.ids),
                                                copy.checked),
                                        until);
            } catch (final ForgeIssuesRefused e) {
                if (e.reason() == ForgeIssuesRefused.Reason.RATE_LIMITED) {
                    throw e;
                }
                discard(call, copy, "its check failed, " + e.reason());
                return null;
            }
            if (result.issues().equals(copy.issues) && result.ids().equals(copy.ids)) {
                copy.checked = start;
                copy.unchecked = false;
                // The file is written again with the copy's own read time, so a token of that read
                // still places in it after a restart.
                copy.persisted = false;
                persist(call, copy);
                return copy;
            }
            return replace(call, copy, result, start);
        } finally {
            copy.lock.unlock();
        }
    }

    /**
     * Names repositories a copy still to be walked holds items of, beside those its first page
     * names, so a board ordered by repository is walked by them side by side too; a repository
     * named but absent only costs a part that finds nothing, and one missed falls back to the
     * serial walk as the parts' sum then falls short.
     *
     * @param copy The copy.
     * @param repositories The repositories, {@code owner/name}.
     */
    void expect(final Copy copy, final List<String> repositories) {
        if (repositories.isEmpty()) {
            return;
        }
        copy.lock.lock();
        try {
            if (copy.done || copy.parts != null) {
                return;
            }
            for (final String repository : repositories) {
                // GitHub's filter takes a repository in any case, so one part each.
                if (copy.repositories.stream().noneMatch(repository::equalsIgnoreCase)) {
                    copy.repositories.add(repository);
                }
            }
        } finally {
            copy.lock.unlock();
        }
    }

    /** {@return whether a copy's walk of the board has ended} */
    boolean finished(final Copy copy) {
        return copy.done;
    }

    /** Whether a copy is to be checked against the board's stamps before it answers. */
    private static boolean due(final Copy copy, final Instant now) {
        return copy.unchecked || !now.isBefore(copy.checked.plus(RECONCILE_EVERY));
    }

    /**
     * Whether a read with a token is to look at the board whole first, as no copy of it was checked
     * within {@link #RECONCILE_EVERY}: a link made with no time moving shows only there.
     *
     * @param call The call.
     * @param holder The salted digest of the call's credential.
     * @param project The board.
     * @return Whether no finished copy of the board was checked lately.
     */
    synchronized boolean checkDue(
            final IssueCall call, final String holder, final References.Project project) {
        final Owner owner = new Owner(call.web(), holder, project.owner(), project.number());
        final Instant now = pace.clock().instant();
        final @Nullable Instant large = tooLarge.get(owner);
        if (large != null && now.isBefore(large.plus(TOO_LARGE_FOR))) {
            // No copy is kept of this board, so there is none to check.
            return false;
        }
        for (final Copy copy : copies.values()) {
            if (copy.owner.equals(owner)
                    && !copy.delta
                    && !copy.superseded
                    && copy.generation == generation) {
                if (copy.done && !due(copy, now)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Puts a new copy of what a check found in the place of the old one, which stays as it was for
     * the reads under way on it; under the old one's lock.
     *
     * @return The new copy, or null when it is larger than a copy may be.
     */
    private @Nullable Copy replace(
            final IssueCall call,
            final Copy old,
            final BoardReconciliation.Result result,
            final Instant start) {
        final Copy made = new Copy(newId(), old.owner, old.generation, old.fields, start);
        for (int at = 0; at < result.ids().size(); at++) {
            add(made, result.ids().get(at), result.issues().get(at));
        }
        made.itemIds.addAll(result.items());
        made.itemOf.putAll(result.itemOf());
        made.done = true;
        made.used = start;
        if (made.bytes > MOST_COPY_BYTES) {
            tooLarge(old);
            return null;
        }
        made.lock.lock();
        try {
            synchronized (this) {
                old.superseded = true;
                copies.put(made.id, made);
                drop(start);
            }
            persist(call, made);
        } finally {
            made.lock.unlock();
        }
        return made;
    }

    /** Drops a copy whose check failed, and its file, so the next look walks the board anew. */
    private void discard(final IssueCall call, final Copy copy, final String why) {
        synchronized (this) {
            copies.remove(copy.id);
        }
        note("copy and its file dropped: " + why);
        files.delete(call.web(), copy.owner.owner(), copy.owner.number(), call.token());
    }

    /**
     * Writes a copy whose walk has ended to its file, once, with its own read time, so a token of
     * its read places in it after a restart; never over the file of a newer copy of the board.
     * Under its lock.
     */
    private void persist(final IssueCall call, final Copy copy) {
        if (!copy.done || copy.persisted || copy.delta) {
            return;
        }
        copy.persisted = true;
        // The check and the file's move are one step under the files' lock, so no older copy and
        // no copy a write ended meanwhile lands over the file.
        synchronized (files) {
            final boolean current;
            synchronized (this) {
                current = copy.generation == generation && !copy.superseded;
                final @Nullable Long newer = written.get(copy.owner);
                if (current && newer != null && newer > copy.born) {
                    return;
                }
                if (current && copy.exact) {
                    written.put(copy.owner, copy.born);
                }
            }
            // A copy an item vanished from, or one a write ended, is never kept for a later start.
            if (!copy.exact) {
                unkept = "an item vanished while the board was read";
            } else if (!current) {
                unkept = "a write through the adapter came meanwhile";
            } else {
                unkept =
                        files.store(
                                call.web(),
                                copy.owner.owner(),
                                copy.owner.number(),
                                call.token(),
                                new BoardCopyFiles.Kept(
                                        copy.fields,
                                        copy.readAt,
                                        copy.checked,
                                        copy.issues,
                                        new LinkedHashSet<>(copy.ids),
                                        copy.itemIds,
                                        copy.itemOf,
                                        List.copyOf(copy.laid.values()),
                                        copy.sure,
                                        copy.laidOnHeld,
                                        copy.listPages),
                                () -> {
                                    synchronized (this) {
                                        return copy.generation == generation && !copy.superseded;
                                    }
                                });
            }
        }
    }

    /**
     * Returns part of a copy's issues; asks GitHub nothing.
     *
     * @param copy The copy.
     * @param from The first issue's place.
     * @param count How many at most.
     * @return The part.
     */
    Part part(final Copy copy, final int from, final int count) {
        copy.lock.lock();
        try {
            final int end = Math.min(copy.issues.size(), from + count);
            final List<TrackerIssue> part =
                    from >= end ? List.of() : List.copyOf(copy.issues.subList(from, end));
            return new Part(part, end < copy.issues.size() || !copy.done, copy.exact);
        } finally {
            copy.lock.unlock();
        }
    }

    /**
     * Returns the issues on a copy's board, once its walk has ended; asks GitHub nothing.
     *
     * @param copy The copy.
     * @return Their node ids, or null while its walk goes on.
     */
    @Nullable Set<String> members(final Copy copy) {
        copy.lock.lock();
        try {
            return copy.done ? Set.copyOf(copy.members) : null;
        } finally {
            copy.lock.unlock();
        }
    }

    /** Whether a copy holds for a board looked at now: its time had settled when it was read. */
    private static boolean holds(final Copy copy, final Instant now) {
        return copy.laidOnHeld
                || BoardChanges.settled(copy.fields.updatedAt(), copy.readAt)
                || now.isBefore(copy.readAt.plus(BoardChanges.SHARED_FOR));
    }

    private boolean lock(final Copy copy, final Instant until) {
        try {
            final long wait = Duration.between(pace.clock().instant(), until).toMillis();
            return copy.lock.tryLock(Math.max(0, wait), TimeUnit.MILLISECONDS);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Reads the next page of a copy's items and answers what can be answered; under its lock.
     *
     * @return Whether a page was read; false when GitHub found it too costly and it is asked
     *     smaller next.
     */
    private boolean walkOn(final IssueCall call, final Copy copy, final int want) {
        if (copy.pages >= MOST_ITEM_PAGES) {
            throw IssueCall.unreachable();
        }
        final References.Project project =
                new References.Project(copy.owner.owner(), false, copy.owner.number());
        final GitHubGraphQl.ProjectItems answer;
        final int first = copy.size;
        final @Nullable String from = copy.after;
        try {
            answer =
                    pace.read(
                            call,
                            () ->
                                    pages.page(
                                            call,
                                            project.owner(),
                                            project.number(),
                                            from,
                                            first,
                                            null));
        } catch (final GitHubException e) {
            if (first > 1 && IssueLists.tooCostly(e)) {
                // A smaller page of the same items costs GitHub less, read from the same cursor.
                copy.size = first / 2;
                return false;
            }
            throw IssueFailures.of(e, MISSING, false);
        }
        if (answer.items().size() > first) {
            throw IssueCall.unreachable();
        }
        copy.pages++;
        if (copy.pages == 1) {
            copy.total = answer.totalCount();
            if (answer.items().stream().anyMatch(item -> item.issue() == null)) {
                // A draft lies in no repository, so the parts would never add up to the board and
                // every item would be read twice: once by the parts, once by the serial walk.
                copy.partsGaveUp = true;
            }
        }
        take(copy, answer.items());
        final @Nullable String next = next(answer.pageInfo(), from, answer.items().size());
        final boolean ended = next == null;
        // The cursor moves on only once the page is answered: a failure while it is leaves the walk
        // to read this page again, its issues seen counted once, never to start from the first.
        settle(call, copy, ended, want);
        copy.after = next;
        copy.done = ended;
        return true;
    }

    /** Takes the issues of items read into the pending ones; under the copy's lock. */
    private static void take(final Copy copy, final List<GitHubGraphQl.ProjectItem> items) {
        for (final GitHubGraphQl.ProjectItem item : items) {
            copy.itemIds.add(item.id());
            final GitHubGraphQl.@Nullable BoardIssue issue = item.issue();
            // A draft or a pull request has no issue; an issue listed twice counts once.
            if (issue != null && copy.seenIssues.add(issue.id())) {
                copy.itemOf.put(issue.id(), item.id());
                copy.members.add(issue.id());
                if (copy.repositories.stream().noneMatch(issue.repository()::equalsIgnoreCase)) {
                    copy.repositories.add(issue.repository());
                }
                copy.pending.add(
                        new IssueLists.Read(
                                issue,
                                item.id(),
                                item.values(),
                                item.valuesPage(),
                                item.archived()));
            }
        }
    }

    /** Answers the pending issues when enough are read or the walk ended; under the lock. */
    private void settle(
            final IssueCall call, final Copy copy, final boolean ended, final int want) {
        final long incomplete = copy.pending.stream().filter(IssueLists.Read::incomplete).count();
        if (ended
                || incomplete >= REFRESH_BATCH
                || copy.pending.size() >= MOST_PENDING
                || copy.issues.size() + copy.pending.size() >= want) {
            answer(call, copy);
        }
    }

    /**
     * Walks the rest of the board by its repositories side by side, once the first page named them.
     * It falls back to the serial walk when fewer than two are named or the parts do not add up to
     * the board's items, as an issue of a repository the first page did not name would be lost.
     *
     * @return Whether the walk goes on in this call: it ended, or fell back to the serial walk.
     */
    private boolean walkParts(
            final IssueCall call, final Copy copy, final int want, final Instant until) {
        List<PartWalk> parts = copy.parts;
        if (parts == null) {
            if (copy.repositories.size() < 2) {
                copy.partsGaveUp = true;
                return true;
            }
            parts = new ArrayList<>();
            for (final String repository : copy.repositories) {
                parts.add(new PartWalk(repository));
            }
            copy.parts = parts;
        }
        final List<PartWalk> walking = parts;
        final List<Runnable> tasks = new ArrayList<>();
        for (final PartWalk part : walking) {
            if (!part.done) {
                tasks.add(() -> walkPart(call, copy, part, until));
            }
        }
        new ParallelReads(pace).run(call, tasks, until);
        if (!walking.stream().allMatch(part -> part.done)) {
            return false;
        }
        int sum = 0;
        for (final PartWalk part : walking) {
            sum += part.items.size();
        }
        if (sum != copy.total) {
            // Items of repositories the first page did not name, drafts or a board that changed.
            copy.parts = null;
            copy.partsGaveUp = true;
            return true;
        }
        for (final PartWalk part : walking) {
            for (int from = 0; from < part.items.size(); from += ITEM_PAGE) {
                take(copy, part.items.subList(from, Math.min(part.items.size(), from + ITEM_PAGE)));
                settle(call, copy, false, Integer.MAX_VALUE);
            }
            part.items.clear();
        }
        copy.parts = null;
        copy.after = null;
        copy.done = true;
        settle(call, copy, true, want);
        return true;
    }

    /** Walks one part on until it ends or the time is spent; halves a page GitHub finds costly. */
    private void walkPart(
            final IssueCall call, final Copy copy, final PartWalk part, final Instant until) {
        boolean tried = false;
        while (!part.done && (!tried || pace.clock().instant().isBefore(until))) {
            tried = true;
            if (part.pages >= MOST_ITEM_PAGES) {
                throw IssueCall.unreachable();
            }
            final int first = part.size;
            final @Nullable String from = part.after;
            final GitHubGraphQl.ProjectItems answer;
            try {
                answer =
                        pace.read(
                                call,
                                () ->
                                        pages.page(
                                                call,
                                                copy.owner.owner(),
                                                copy.owner.number(),
                                                from,
                                                first,
                                                part.query));
            } catch (final GitHubException e) {
                if (first > 1 && IssueLists.tooCostly(e)) {
                    part.size = first / 2;
                    continue;
                }
                throw IssueFailures.of(e, MISSING, false);
            }
            if (answer.items().size() > first) {
                throw IssueCall.unreachable();
            }
            part.pages++;
            part.items.addAll(answer.items());
            part.after = next(answer.pageInfo(), from, answer.items().size());
            part.done = part.after == null;
        }
    }

    /** Answers the issues read so far, those a page cut read again by id; under its lock. */
    private void answer(final IssueCall call, final Copy copy) {
        if (copy.pending.isEmpty()) {
            return;
        }
        final List<IssueLists.Read> refreshed =
                IssueLists.refresh(
                        call, pace, List.copyOf(copy.pending), copy.fields.projectId(), MISSING);
        if (refreshed.size() < copy.pending.size()) {
            // An item gone while the board was read: the next look reads the board anew.
            copy.exact = false;
        }
        for (final IssueAnswers.Whole whole : IssueLists.whole(call, pace, refreshed, MISSING)) {
            final TrackerIssue answered = IssueAnswers.answer(call.web(), whole, copy.board, null);
            copy.ids.add(whole.issue().id());
            copy.issues.add(answered);
            copy.bytes += IssueAnswers.bytes(answered);
        }
        copy.pending.clear();
    }

    static @Nullable String next(
            final GitHubGraphQl.PageInfo page, final @Nullable String after, final int read) {
        if (!Boolean.TRUE.equals(page.hasNextPage())) {
            return null;
        }
        final String next = page.endCursor();
        if (next == null || next.isBlank() || read == 0 || next.equals(after)) {
            // A page without a way on, an empty one with more to follow, or one leading back to
            // itself would read forever.
            throw IssueCall.unreachable();
        }
        return next;
    }

    /** Drops a copy grown too large and reads its board page by page for a while. */
    private synchronized void tooLarge(final Copy copy) {
        note("copy dropped: larger than a copy may be");
        copies.remove(copy.id);
        tooLarge.put(copy.owner, pace.clock().instant());
    }

    /** Drops what the bounds no longer let keep, the least recently used first; under the lock. */
    /** The copies kept, each by its times and state only, for a test build's record. */
    synchronized String describe() {
        final StringBuilder all = new StringBuilder().append(copies.size()).append(':');
        for (final Copy copy : copies.values()) {
            all.append(" [read ")
                    .append(copy.readAt)
                    .append(" board ")
                    .append(copy.fields.updatedAt())
                    .append(copy.delta ? " delta" : "")
                    .append(copy.superseded ? " superseded" : "")
                    .append(copy.stale ? " stale" : "")
                    .append(copy.done ? "" : " walking")
                    .append(copy.exact ? "" : " inexact")
                    .append(copy.generation == generation ? "" : " old")
                    .append(copy.laid.isEmpty() ? "" : " laid " + copy.laid.size())
                    .append(']');
        }
        return all.toString();
    }

    /** Whether a copy serves only the pages of answers begun on it, never a token's next look. */
    private static boolean paging(final Copy copy) {
        return copy.delta || copy.superseded;
    }

    private void drop(final Instant now) {
        long all = 0;
        int bases = 0;
        int aside = 0;
        for (final Copy copy : copies.values()) {
            all += copy.bytes;
            if (paging(copy)) {
                aside++;
            } else {
                bases++;
            }
        }
        final Iterator<Copy> eldest = copies.values().iterator();
        while (eldest.hasNext()) {
            final Copy copy = eldest.next();
            final boolean stale = !now.isBefore(copy.used.plus(KEPT_FOR));
            final boolean paging = paging(copy);
            final boolean over = paging ? aside > MOST_COPIES : bases > MOST_COPIES;
            if (stale || over || all > MOST_ALL_BYTES) {
                all -= copy.bytes;
                if (paging) {
                    aside--;
                } else {
                    bases--;
                }
                eldest.remove();
            }
        }
        tooLarge.entrySet().removeIf(entry -> !now.isBefore(entry.getValue().plus(TOO_LARGE_FOR)));
    }
}
