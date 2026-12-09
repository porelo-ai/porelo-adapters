package org.fuin.porelo.build.github.tracker;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.issues.GitHubIssues;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.IssuesProtocol;
import org.fuin.porelo.issues.api.IssuesReader;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.UnlistedList;
import org.fuin.porelo.issues.api.UnlistedPage;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.Changes;
import org.jspecify.annotations.Nullable;

/**
 * Answers what changed on a board since a token, in one call: the board's items, the open issues of
 * its scopes that are no items, and the issues off the board that an item waits on. The three parts
 * are looked at side by side, each against its own mark in the token, so a quiet board costs the
 * longest of the three looks and answers the token it was given.
 *
 * <p>A failure of a look - GitHub's rate limit, a 5xx, a cut connection - fails the whole answer
 * and the token given stands, so nothing is dropped and nothing is walked for it. Only a scope
 * whose list GitHub refuses (it does not show it, or the token may not read it) is answered in
 * {@code failed}, keeping its old mark; the rest answers.
 *
 * <p>Every board item answered is read by name first, so none is older than that read would show
 * it; one that read shows off the board, or not at all, is not answered as on it.
 */
public final class ChangedSinceReads {

    /** How long a caller is told to wait when GitHub did not say. */
    private static final Duration RATE_LIMIT_WAIT = Duration.ofMinutes(1);

    /** The most pages of one list an answer takes; a reader past it is not believed. */
    private static final int MOST_PAGES = 1_000;

    /** The most repositories one look asks. */
    private static final int MOST_LOOKED = 50;

    /**
     * Marks the token this class makes: a short handle of the marks it stands for, which are kept
     * beside the board's copy, since a token the planner takes is at most 256 characters.
     */
    private static final String PREFIX = "cs2.";

    /** The characters of a token's digest of its marks. */
    private static final int DIGEST_CHARACTERS = 32;

    private ChangedSinceReads() {}

    /** Turns an issue as GitHub's reader answers it into the interface's issue. */
    @FunctionalInterface
    public interface Model {

        /**
         * Makes one issue.
         *
         * @param issue The issue as read.
         * @param onBoard Whether it is an item of the board.
         * @return The interface's issue.
         */
        Issue of(TrackerIssue issue, boolean onBoard);

        /**
         * Takes the board's fields as a whole read's first page carries them, so none is read again
         * to make its issues.
         *
         * @param fields The board's fields.
         */
        default void fields(final List<BoardField> fields) {}
    }

    /**
     * One scope's list as a token holds it: its mark, and the numbers of the issues it answered, so
     * a list GitHub answers whole tells by them what left it.
     *
     * @param mark The list's token.
     * @param numbers The numbers of its issues.
     * @param newest When its newest open issue last changed, in epoch milliseconds, as GitHub's
     *     look saw it once it had settled; -1 when not known.
     * @param count Its open issues as that look counted them; -1 when not known.
     */
    record Listed(String mark, Set<Long> numbers, long newest, int count) {

        /** Copies the numbers. */
        Listed {
            numbers = Set.copyOf(numbers);
        }

        /**
         * A list not yet seen by a look.
         *
         * @param mark The list's token.
         * @param numbers The numbers of its issues.
         */
        Listed(final String mark, final Set<Long> numbers) {
            this(mark, numbers, -1, -1);
        }
    }

    /**
     * An issue off the board that items wait on, as last read.
     *
     * @param version Its version; empty while not read yet.
     * @param scope Its repository; empty while not read yet.
     * @param open Whether it was open.
     * @param waiters The items that wait on it, by reference.
     */
    record Blocker(String version, String scope, boolean open, Set<String> waiters) {

        /** Copies the set. */
        Blocker {
            waiters = Set.copyOf(waiters);
        }
    }

    /**
     * The marks a token holds: the board's own token, each scope's list, and the version of each
     * issue off the board that an item waits on.
     *
     * @param board The board's token.
     * @param project The project's node id; empty when not known.
     * @param boardAt The project's last change as GitHub's look saw it once settled, in epoch
     *     milliseconds; -1 when not known.
     * @param items The project's items as that look counted them; -1 when not known.
     * @param lists Each scope's list.
     * @param blockers Each off-board blocker an item waits on, by reference.
     */
    record Marks(
            String board,
            String project,
            long boardAt,
            int items,
            Map<String, Listed> lists,
            Map<String, Blocker> blockers) {

        /** Copies the maps. */
        Marks {
            lists = Map.copyOf(lists);
            blockers = Map.copyOf(blockers);
        }

        /** {@return the marks as text, the same for the same marks} */
        String text() {
            final StringBuilder lines = new StringBuilder("b\t").append(board).append('\n');
            lines.append("p\t")
                    .append(project)
                    .append('\t')
                    .append(boardAt)
                    .append('\t')
                    .append(items)
                    .append('\n');
            new TreeMap<>(lists)
                    .forEach(
                            (scope, list) ->
                                    lines.append("l\t")
                                            .append(scope)
                                            .append('\t')
                                            .append(list.mark())
                                            .append('\t')
                                            .append(
                                                    String.join(
                                                            ",",
                                                            new java.util.TreeSet<>(list.numbers())
                                                                    .stream()
                                                                            .map(String::valueOf)
                                                                            .toList()))
                                            .append('\t')
                                            .append(list.newest())
                                            .append('\t')
                                            .append(list.count())
                                            .append('\n'));
            new TreeMap<>(blockers)
                    .forEach(
                            (ref, blocker) ->
                                    lines.append("x\t")
                                            .append(ref)
                                            .append('\t')
                                            .append(blocker.version())
                                            .append('\t')
                                            .append(blocker.scope())
                                            .append('\t')
                                            .append(blocker.open() ? 1 : 0)
                                            .append('\t')
                                            .append(
                                                    String.join(
                                                            ",",
                                                            new java.util.TreeSet<>(
                                                                    blocker.waiters())))
                                            .append('\n'));
            return lines.toString();
        }

        /** {@return the digest of the marks' text that a token carries} */
        String digest() {
            try {
                return Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(
                                java.security.MessageDigest.getInstance("SHA-256")
                                        .digest(text().getBytes(StandardCharsets.UTF_8)))
                        .substring(0, DIGEST_CHARACTERS);
            } catch (final java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException("no SHA-256 in this runtime", e);
            }
        }

        /**
         * Reads the marks a token stands for, as {@link #text} wrote them; a damaged text is taken
         * as the token itself, which no copy can place.
         */
        static Marks of(final String text, final String token) {
            String board = token;
            String project = "";
            long boardAt = -1;
            int items = -1;
            final Map<String, Listed> lists = new LinkedHashMap<>();
            final Map<String, Blocker> blockers = new LinkedHashMap<>();
            try {
                for (final String line : text.split("\n")) {
                    final String[] parts = line.split("\t", -1);
                    if (parts.length == 2 && "b".equals(parts[0])) {
                        board = parts[1];
                    } else if (parts.length == 4 && "p".equals(parts[0])) {
                        project = parts[1];
                        boardAt = Long.parseLong(parts[2]);
                        items = Integer.parseInt(parts[3]);
                    } else if (parts.length == 6 && "l".equals(parts[0])) {
                        final Set<Long> numbers = new HashSet<>();
                        for (final String number : parts[3].split(",")) {
                            if (!number.isEmpty()) {
                                numbers.add(Long.parseLong(number));
                            }
                        }
                        lists.put(
                                parts[1],
                                new Listed(
                                        parts[2],
                                        numbers,
                                        Long.parseLong(parts[4]),
                                        Integer.parseInt(parts[5])));
                    } else if (parts.length == 6 && "x".equals(parts[0])) {
                        final Set<String> waiters = new LinkedHashSet<>();
                        for (final String waiter : parts[5].split(",")) {
                            if (!waiter.isEmpty()) {
                                waiters.add(waiter);
                            }
                        }
                        blockers.put(
                                parts[1],
                                new Blocker(parts[2], parts[3], "1".equals(parts[4]), waiters));
                    } else if (!line.isEmpty()) {
                        throw new IllegalArgumentException("a line no token holds");
                    }
                }
            } catch (final RuntimeException e) {
                // A damaged token is one no copy can place: the board answers it whole.
                return new Marks(token, "", -1, -1, Map.of(), Map.of());
            }
            for (final String scope : lists.keySet()) {
                if (!repository(scope)) {
                    return new Marks(token, "", -1, -1, Map.of(), Map.of());
                }
            }
            return new Marks(board, project, boardAt, items, lists, blockers);
        }
    }

    /**
     * Asks GitHub in one request whether anything a poll watches has changed: the project's last
     * change and item count, and each repository's open issues counted with the time of the newest.
     */
    public interface Looker {

        /**
         * Answers the project's node id.
         *
         * @return The id.
         */
        String projectId();

        /**
         * Looks once.
         *
         * @param projectId The project's node id.
         * @param repositories At most 50 repositories, each {@code owner/name}.
         * @return What GitHub answered.
         */
        GitHubGraphQl.Look look(String projectId, List<String> repositories);

        /**
         * Answers the short versions of the open issues the board's lists answered, as kept beside
         * its copy: each generation under the key of its list and the mark its answer came with,
         * oldest first; none when nothing is kept, so every issue a list answers anew is told.
         *
         * @return Each generation's short versions by reference, under its key.
         */
        default Map<String, Map<String, String>> listedVersions() {
            return Map.of();
        }

        /**
         * Keeps the generations of short versions of the open issues the board's lists answered.
         *
         * @param generations Each generation's short versions by reference, under its key, oldest
         *     first.
         */
        default void keepListed(final Map<String, Map<String, String>> generations) {}
    }

    /**
     * Keeps marks beside the board's copy and answers the short token that stands for them, the
     * same for the same marks.
     */
    private static ChangeToken issued(
            final GitHubIssues issues,
            final ForgeAccess access,
            final String board,
            final Marks marks) {
        final String digest = marks.digest();
        try {
            issues.keepMarks(access, board, digest, marks.text());
        } catch (final java.io.IOException | RuntimeException e) {
            // A token whose marks are not kept would be read whole at the next poll, unexplained:
            // the poll fails and the caller keeps its token.
            final String said = String.valueOf(e.getMessage());
            throw new TrackerException(
                    new Failure.Internal(
                            "The marks of the change token could not be kept: "
                                    + e.getClass().getSimpleName()
                                    + ": "
                                    + (access.token().isEmpty()
                                            ? said
                                            : said.replace(access.token(), "[token]"))));
        }
        return new ChangeToken(PREFIX + digest);
    }

    /**
     * Places a token: the marks it stands for, as kept beside the board's copy. A token this class
     * did not make is taken as a board's own token, with no list or blocker marked; one whose marks
     * are not kept here, dropped or of another credential, as a token no copy can place, so the
     * board answers it whole.
     */
    private static Marks placed(
            final GitHubIssues issues,
            final ForgeAccess access,
            final String board,
            final String token) {
        if (!token.startsWith(PREFIX)) {
            return new Marks(token, "", -1, -1, Map.of(), Map.of());
        }
        final @Nullable String text = issues.marks(access, board, token.substring(PREFIX.length()));
        return text == null
                ? new Marks(token, "", -1, -1, Map.of(), Map.of())
                : Marks.of(text, token);
    }

    /**
     * Answers every change since a token across the board, its scopes' lists and its off-board
     * blockers.
     *
     * @param issues Reads the board, the lists and named issues; its copies make the answer cheap.
     * @param access The tracker's API and the token lent for this call.
     * @param board The board's address.
     * @param scopes The board's scopes, whose open issues off the board are covered.
     * @param since The token of an earlier whole board or answer.
     * @param model Turns an issue as read into the interface's issue.
     * @param looker Looks at the board and its repositories in one request; null where none is at
     *     hand, and then the board and every list are asked each time.
     * @return What changed; whole when the board's token could not be placed.
     * @throws TrackerException When a look failed; the token given then still stands.
     */
    public static Changes read(
            final GitHubIssues issues,
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final ChangeToken since,
            final Model model,
            final @Nullable Looker looker) {
        return run(
                issues,
                access,
                board,
                scopes,
                placed(issues, access, board, since.value()),
                model,
                looker,
                read -> {},
                false);
    }

    /**
     * Answers the whole board the way a question with a token no copy can place is answered: the
     * board's items, the open issues of its repositories that are no items, and the issues off the
     * board its items wait on, with the token that follows all of them from then on.
     *
     * @param issues Reads the board, the lists and named issues.
     * @param access The tracker's API and the token lent for this call.
     * @param board The board's address.
     * @param model Turns an issue as read into the interface's issue.
     * @param looker Looks at the board and its repositories in one request; null where none is at
     *     hand.
     * @param progress Told how many of the board's items are read so far.
     * @return The whole board.
     * @throws TrackerException When a read failed.
     */
    public static Changes whole(
            final GitHubIssues issues,
            final ForgeAccess access,
            final String board,
            final Model model,
            final @Nullable Looker looker,
            final java.util.function.IntConsumer progress) {
        return run(
                issues,
                access,
                board,
                List.of(),
                new Marks("", "", -1, -1, Map.of(), Map.of()),
                model,
                looker,
                progress,
                true);
    }

    private static Changes run(
            final GitHubIssues issues,
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final Marks marks,
            final Model model,
            final @Nullable Looker looker,
            final java.util.function.IntConsumer progress,
            final boolean named) {
        try {
            return Pace.oneLook(
                    () -> answer(issues, access, board, scopes, marks, model, looker, progress));
        } catch (final ForgeIssuesRefused e) {
            if (named) {
                // The board's own read: its failure names the board, as every read of it does.
                throw Failures.of(e, board, access.token());
            }
            // No cause: GitHub's own failure may carry the token; its words are in the message.
            throw new TrackerException(failure(e, access.token()));
        } catch (final GitHubException e) {
            // The one-request look's own failure: never a change, the token given stands.
            throw new TrackerException(failure(e, access.token()));
        }
    }

    /**
     * Answers every change since a token, its issues made by {@link IssueModel}.
     *
     * @param issues Reads the board, the lists and named issues.
     * @param access The tracker's API and the token lent for this call.
     * @param board The board's address.
     * @param scopes The board's scopes.
     * @param since The token of an earlier whole board or answer.
     * @param fields The board's fields, from the schema.
     * @return What changed; whole when the board's token could not be placed.
     * @throws TrackerException When a look failed; the token given then still stands.
     */
    static Changes read(
            final GitHubIssues issues,
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final ChangeToken since,
            final IssueModel.Board fields) {
        return read(
                issues,
                access,
                board,
                scopes,
                since,
                (issue, onBoard) -> IssueModel.of(issue, onBoard, fields),
                null);
    }

    /** What the board's look found. */
    private record BoardPart(
            String token, boolean whole, List<TrackerIssue> changed, Set<String> gone) {}

    /** What the lists' look found. */
    private record ListPart(
            Map<String, Listed> tokens,
            List<TrackerIssue> changed,
            Set<String> gone,
            Map<ScopeRef, Failure> failed,
            List<TrackerIssue> read,
            Set<String> unchanged) {}

    /** What the blockers' look found. */
    private record BlockerPart(
            Map<String, Blocker> versions,
            List<TrackerIssue> changed,
            Set<String> onBoard,
            Set<String> vanished) {}

    private static Changes answer(
            final GitHubIssues issues,
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final Marks marks,
            final Model model,
            final @Nullable Looker looker,
            final java.util.function.IntConsumer progress) {
        final Set<String> covered = new LinkedHashSet<>(scopes);
        covered.addAll(new TreeMap<>(marks.lists()).keySet());
        final List<String> lists = List.copyOf(covered);
        final String project =
                looker == null
                        ? ""
                        : marks.project().isEmpty() ? looker.projectId() : marks.project();
        // A blocker the look cannot vouch for, closed or in a repository it does not see, is read
        // by name beside it; an open one in a repository it sees waits for what the look says.
        final Set<String> early = new LinkedHashSet<>();
        for (final Map.Entry<String, Blocker> each : marks.blockers().entrySet()) {
            final Blocker blocker = each.getValue();
            if (looker == null || !blocker.open() || !covered.contains(blocker.scope())) {
                early.add(each.getKey());
            }
        }
        final @Nullable Seen seen;
        final BlockerPart earlyPart;
        try (ExecutorService looks = Executors.newVirtualThreadPerTaskExecutor()) {
            final Future<BlockerPart> earlyLook =
                    looks.submit(() -> blockerPart(issues, access, board, early, marks.blockers()));
            seen = looker == null ? null : seen(looker, project, lists);
            earlyPart = joined(earlyLook);
        }
        final List<String> toRead = new ArrayList<>();
        final Map<String, Listed> kept = new LinkedHashMap<>();
        for (final String scope : lists) {
            final @Nullable Listed held = marks.lists().get(scope);
            final @Nullable Listed now = seen == null ? null : seen.lists().get(scope);
            if (held != null
                    && !held.mark().isEmpty()
                    && held.newest() >= 0
                    && now != null
                    && now.newest() == held.newest()
                    && now.count() == held.count()) {
                // Nothing moved in the repository: its list stands as marked, whatever the board
                // did.
                kept.put(scope, held);
            } else {
                toRead.add(scope);
            }
        }
        // An open blocker in a repository whose mark stands has not changed: an edit would have
        // moved the newest, a close the count. Every other is read by name, beside the board.
        final Set<String> toCheck = new LinkedHashSet<>();
        for (final Map.Entry<String, Blocker> each : marks.blockers().entrySet()) {
            final Blocker blocker = each.getValue();
            if (!early.contains(each.getKey())
                    && !(blocker.open() && kept.containsKey(blocker.scope()))) {
                toCheck.add(each.getKey());
            }
        }
        final BoardPart boardPart;
        final BlockerPart blockerPart;
        try (ExecutorService looks = Executors.newVirtualThreadPerTaskExecutor()) {
            final Future<BlockerPart> blockerLook =
                    looks.submit(
                            () ->
                                    joinedParts(
                                            earlyPart,
                                            blockerPart(
                                                    issues,
                                                    access,
                                                    board,
                                                    toCheck,
                                                    marks.blockers())));
            // No change of a field or its options moves the board's time, as measured on GitHub:
            // every poll reads the board's fields once and compares them with its token's.
            boardPart = boardPart(issues, access, board, marks.board(), progress, model);
            blockerPart = joined(blockerLook);
        }
        final long listsBegan = System.nanoTime();
        // The versions of the issues the lists last answered: a list answered anew tells only the
        // issues it did not hold or whose version moved.
        // A list the look saw move is read anew at once: asking it by its tag first would only be
        // told what the look already said.
        final Set<String> movedLists = new HashSet<>();
        for (final String scope : toRead) {
            final @Nullable Listed held = marks.lists().get(scope);
            final @Nullable Listed now = seen == null ? null : seen.lists().get(scope);
            if (held != null
                    && held.newest() >= 0
                    && now != null
                    && (now.newest() != held.newest() || now.count() != held.count())) {
                movedLists.add(scope);
            }
        }
        // The versions each list's mark saw, kept under that mark: a list answered anew tells only
        // the issues the caller's mark did not hold or whose version moved since.
        final Map<String, Map<String, String>> versionsKept =
                looker == null || toRead.isEmpty() ? Map.of() : looker.listedVersions();
        final ListPart listPart =
                boardPart.whole()
                        // A whole answer replaces what the caller held: every list is read whole.
                        ? listPart(
                                issues, access, board, lists, Map.of(), Set.of(), Map.of(), model)
                        : toRead.isEmpty()
                                ? new ListPart(
                                        Map.of(), List.of(), Set.of(), Map.of(), List.of(),
                                        Set.of())
                                : listPart(
                                        issues,
                                        access,
                                        board,
                                        toRead,
                                        marks.lists(),
                                        movedLists,
                                        versionsKept,
                                        model);
        // A repository whose first item arrived is listed from now on.
        final List<String> arrived = new ArrayList<>();
        for (final TrackerIssue each : boardPart.changed()) {
            if (!covered.contains(each.scope()) && !arrived.contains(each.scope())) {
                arrived.add(each.scope());
            }
        }
        final ListPart arrivedPart =
                arrived.isEmpty()
                        ? new ListPart(Map.of(), List.of(), Set.of(), Map.of(), List.of(), Set.of())
                        : listPart(
                                issues, access, board, arrived, Map.of(), Set.of(), Map.of(),
                                model);
        final Map<String, Issue> changed = new LinkedHashMap<>();
        for (final TrackerIssue each : arrivedPart.changed()) {
            changed.putIfAbsent(each.reference(), model.of(each, false));
        }
        for (final TrackerIssue each : boardPart.changed()) {
            changed.put(each.reference(), model.of(each, true));
        }
        for (final TrackerIssue each : listPart.changed()) {
            changed.putIfAbsent(each.reference(), model.of(each, false));
        }
        final Map<String, Blocker> blockers = new LinkedHashMap<>(marks.blockers());
        blockers.putAll(blockerPart.versions());
        blockers.keySet().removeAll(blockerPart.onBoard());
        blockers.keySet().removeAll(blockerPart.vanished());
        for (final TrackerIssue each : blockerPart.changed()) {
            changed.putIfAbsent(each.reference(), model.of(each, false));
        }
        // Who waits on what: an item answered now waits on what it names now, one gone on none.
        final Map<String, Set<String>> waiting = new LinkedHashMap<>();
        if (!boardPart.whole()) {
            blockers.forEach(
                    (ref, blocker) -> waiting.put(ref, new LinkedHashSet<>(blocker.waiters())));
        }
        final Set<String> moved = new LinkedHashSet<>(boardPart.gone());
        for (final TrackerIssue each : boardPart.changed()) {
            moved.add(each.reference());
        }
        for (final Set<String> waiters : waiting.values()) {
            waiters.removeAll(moved);
        }
        final Set<String> items = new LinkedHashSet<>();
        for (final TrackerIssue each : boardPart.changed()) {
            items.add(each.reference());
        }
        // The issues the changed items wait on that no mark follows yet are read once by name.
        final Set<String> named = new LinkedHashSet<>();
        for (final TrackerIssue each : boardPart.changed()) {
            for (final String blocker : each.blockedBy()) {
                if (items.contains(blocker)) {
                    // An item is followed by the board's own look.
                    continue;
                }
                waiting.computeIfAbsent(blocker, ref -> new LinkedHashSet<>())
                        .add(each.reference());
                if (!blockers.containsKey(blocker)) {
                    named.add(blocker);
                }
            }
        }
        final Set<String> unseen = new LinkedHashSet<>(blockerPart.vanished());
        if (!named.isEmpty()) {
            final BlockerPart fresh = blockerPart(issues, access, board, named, Map.of());
            blockers.putAll(fresh.versions());
            unseen.addAll(fresh.vanished());
            for (final TrackerIssue each : fresh.changed()) {
                changed.putIfAbsent(each.reference(), model.of(each, false));
            }
        }
        final Map<String, Listed> marked = new LinkedHashMap<>(marks.lists());
        marked.putAll(kept);
        marked.putAll(arrivedPart.tokens());
        for (final Map.Entry<String, Listed> each : listPart.tokens().entrySet()) {
            // A list read now is marked with what the look saw before it was read.
            final @Nullable Listed now = seen == null ? null : seen.lists().get(each.getKey());
            final Listed read = each.getValue();
            marked.put(
                    each.getKey(),
                    now == null
                            ? read
                            : new Listed(read.mark(), read.numbers(), now.newest(), now.count()));
        }
        // Lists no look saw before they were read, as a whole read's are, are marked by a look
        // right after them: a newest settled at that look had not moved for a minute, so not since
        // they were read when that was less than half a minute before.
        final List<String> unlooked = new ArrayList<>();
        for (final String scope : listPart.tokens().keySet()) {
            if (!lists.contains(scope)) {
                unlooked.add(scope);
            }
        }
        unlooked.addAll(arrivedPart.tokens().keySet());
        if (looker != null && !unlooked.isEmpty()) {
            final Seen after = seen(looker, project, unlooked);
            if (System.nanoTime() - listsBegan < SETTLING.toNanos() / 2) {
                for (final String scope : unlooked) {
                    final @Nullable Listed now = after.lists().get(scope);
                    final @Nullable Listed read = marked.get(scope);
                    if (now != null && read != null) {
                        marked.put(
                                scope,
                                new Listed(read.mark(), read.numbers(), now.newest(), now.count()));
                    }
                }
            }
        }
        // The versions of what the lists answered now are kept under the marks they answered,
        // beside the generations other callers' and older tokens still hold.
        if (looker != null && !(listPart.tokens().isEmpty() && arrivedPart.tokens().isEmpty())) {
            final Map<String, Map<String, String>> generations =
                    new LinkedHashMap<>(toRead.isEmpty() ? looker.listedVersions() : versionsKept);
            for (final ListPart part : List.of(listPart, arrivedPart)) {
                part.tokens()
                        .forEach(
                                (scope, now) -> {
                                    final @Nullable Listed held = marks.lists().get(scope);
                                    final Map<String, String> versions = new LinkedHashMap<>();
                                    if (part.unchanged().contains(scope)) {
                                        if (held == null) {
                                            return;
                                        }
                                        final @Nullable Map<String, String> was =
                                                generations.get(generation(scope, held.mark()));
                                        if (was == null) {
                                            return;
                                        }
                                        versions.putAll(was);
                                    } else {
                                        for (final TrackerIssue each : part.read()) {
                                            if (each.scope().equals(scope)) {
                                                versions.put(
                                                        each.reference(),
                                                        shortVersion(each, model));
                                            }
                                        }
                                    }
                                    final String key = generation(scope, now.mark());
                                    generations.remove(key);
                                    generations.put(key, Map.copyOf(versions));
                                    pruned(generations, scope);
                                });
            }
            looker.keepListed(generations);
        }
        // A blocker no item waits on any more is no longer followed; it is answered gone unless a
        // list still holds it.
        final Set<String> gone = new LinkedHashSet<>(boardPart.gone());
        gone.addAll(listPart.gone());
        gone.addAll(unseen);
        final Map<String, Blocker> followed = new LinkedHashMap<>();
        for (final Map.Entry<String, Blocker> each : blockers.entrySet()) {
            final Set<String> waiters = waiting.getOrDefault(each.getKey(), Set.of());
            final Blocker blocker = each.getValue();
            if (!waiters.isEmpty()) {
                followed.put(
                        each.getKey(),
                        new Blocker(blocker.version(), blocker.scope(), blocker.open(), waiters));
            } else if (!listed(marked, blocker.scope(), each.getKey())) {
                // No longer followed: told gone, never as changed.
                gone.add(each.getKey());
                changed.remove(each.getKey());
            }
        }
        gone.removeAll(changed.keySet());
        gone.removeAll(followed.keySet());
        return new Changes(
                issued(
                        issues,
                        access,
                        board,
                        new Marks(
                                boardPart.token(),
                                project,
                                seen == null ? -1 : seen.boardAt(),
                                seen == null ? -1 : seen.items(),
                                marked,
                                followed)),
                List.copyOf(changed.values()),
                boardPart.whole() ? List.of() : gone.stream().map(IssueRef::new).toList(),
                boardPart.whole(),
                failed(listPart.failed(), arrivedPart.failed()));
    }

    private static BlockerPart joinedParts(final BlockerPart one, final BlockerPart other) {
        final Map<String, Blocker> versions = new LinkedHashMap<>(one.versions());
        versions.putAll(other.versions());
        final List<TrackerIssue> changed = new ArrayList<>(one.changed());
        changed.addAll(other.changed());
        final Set<String> onBoard = new LinkedHashSet<>(one.onBoard());
        onBoard.addAll(other.onBoard());
        final Set<String> vanished = new LinkedHashSet<>(one.vanished());
        vanished.addAll(other.vanished());
        return new BlockerPart(versions, changed, onBoard, vanished);
    }

    /** Whether a list marks an issue as one of the open issues it answered. */
    private static boolean listed(
            final Map<String, Listed> lists, final String scope, final String reference) {
        final @Nullable Listed list = lists.get(scope);
        if (list == null) {
            return false;
        }
        try {
            return list.numbers().contains(number(reference));
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /** What one look saw, its times kept only once settled. */
    private record Seen(long boardAt, int items, Map<String, Listed> lists) {}

    /** How long after a change its time marks it: a second change in the same second is unseen. */
    private static final Duration SETTLING = Duration.ofSeconds(60);

    /** Looks once for at most 50 repositories at a time, all of them side by side. */
    private static Seen seen(final Looker looker, final String project, final List<String> scopes) {
        final List<List<String>> chunks = new ArrayList<>();
        for (int from = 0; from < scopes.size() || from == 0; from += MOST_LOOKED) {
            chunks.add(scopes.subList(from, Math.min(scopes.size(), from + MOST_LOOKED)));
        }
        final List<GitHubGraphQl.Look> answers = new ArrayList<>();
        try (ExecutorService looks = Executors.newVirtualThreadPerTaskExecutor()) {
            final List<Future<GitHubGraphQl.Look>> asked = new ArrayList<>();
            for (final List<String> chunk : chunks) {
                final List<String> names = chunk.stream().map(ChangedSinceReads::name).toList();
                asked.add(looks.submit(() -> looker.look(project, names)));
            }
            for (final Future<GitHubGraphQl.Look> each : asked) {
                answers.add(joined(each));
            }
        }
        final java.time.Instant now = githubNow(answers);
        final GitHubGraphQl.Look first = answers.getFirst();
        final Map<String, Listed> lists = new LinkedHashMap<>();
        for (int at = 0; at < chunks.size(); at++) {
            for (final String scope : chunks.get(at)) {
                final GitHubGraphQl.@Nullable RepositoryMark mark =
                        answers.get(at).repositories().get(name(scope));
                if (mark == null) {
                    continue;
                }
                final java.time.@Nullable Instant newest = mark.newestUpdated();
                lists.put(
                        scope,
                        new Listed(
                                "",
                                Set.of(),
                                newest == null ? 0 : settled(newest, now),
                                mark.openCount()));
            }
        }
        return new Seen(settled(first.projectUpdatedAt(), now), first.itemCount(), lists);
    }

    /** GitHub's rate window, whose reset its answer names: it began at most this long before. */
    private static final Duration WINDOW = Duration.ofHours(1);

    /**
     * GitHub's own time when it answered the look, never the local clock's: the time its answer
     * names; where none does, the latest it is known to have passed, the start of its rate window,
     * at most an hour before the reset it names, or any time it answered that is later.
     */
    static java.time.Instant githubNow(final List<GitHubGraphQl.Look> answers) {
        java.time.@Nullable Instant said = null;
        for (final GitHubGraphQl.Look answer : answers) {
            final java.time.@Nullable Instant at = answeredAt(answer);
            if (at != null && (said == null || at.isAfter(said))) {
                said = at;
            }
        }
        if (said != null) {
            // GitHub said when it answered: its own clock, to the second.
            return said;
        }
        java.time.Instant passed = java.time.Instant.EPOCH;
        for (final GitHubGraphQl.Look answer : answers) {
            final List<java.time.@Nullable Instant> times = new ArrayList<>();
            times.add(answer.cost().resetAt().minus(WINDOW));
            times.add(answer.projectUpdatedAt());
            for (final GitHubGraphQl.RepositoryMark mark : answer.repositories().values()) {
                times.add(mark.newestUpdated());
            }
            for (final GitHubGraphQl.IssueMark mark : answer.issues().values()) {
                times.add(mark.updatedAt());
            }
            for (final java.time.@Nullable Instant time : times) {
                if (time != null && time.isAfter(passed)) {
                    passed = time;
                }
            }
        }
        return passed;
    }

    /**
     * GitHub's own time of its answer to a look, or null while the look does not carry it; the one
     * place that reads it.
     */
    private static java.time.@Nullable Instant answeredAt(final GitHubGraphQl.Look look) {
        return look.answeredAt();
    }

    /** A time in epoch milliseconds once settled, or -1 while a change in its second may follow. */
    private static long settled(final java.time.Instant at, final java.time.Instant now) {
        return at.plus(SETTLING).isAfter(now) ? -1 : at.toEpochMilli();
    }

    /** Whether a scope names a repository: an absolute address with an owner and a name. */
    private static boolean repository(final String scope) {
        try {
            final java.net.URI uri = java.net.URI.create(scope);
            final @Nullable String path = uri.getPath();
            return uri.isAbsolute()
                    && path != null
                    && path.replaceAll("^/+|/+$", "").split("/").length == 2;
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    /** A repository scope's {@code owner/name}. */
    private static String name(final String scope) {
        final String path = java.net.URI.create(scope).getPath();
        return path.substring(1).replaceAll("/+$", "");
    }

    private static Map<ScopeRef, Failure> failed(
            final Map<ScopeRef, Failure> one, final Map<ScopeRef, Failure> other) {
        final Map<ScopeRef, Failure> all = new LinkedHashMap<>(one);
        all.putAll(other);
        return all;
    }

    /** The board's look: unchanged, its delta, or the whole board when its token is of no use. */
    private static BoardPart boardPart(
            final IssuesReader issues,
            final ForgeAccess access,
            final String board,
            final String since,
            final java.util.function.IntConsumer progress,
            final Model model) {
        // An empty mark is no token: the board is read whole.
        final IssuePage first =
                issues.board(
                        access, board, BoardSide.BOARD, null, null, since.isEmpty() ? null : since);
        if (first.unchanged()) {
            return new BoardPart(since, false, List.of(), Set.of());
        }
        final @Nullable List<BoardField> fields = first.fields();
        if (fields != null) {
            model.fields(fields);
        }
        final List<TrackerIssue> listed = new ArrayList<>(first.issues());
        progress.accept(listed.size());
        final Set<String> cursors = new HashSet<>();
        IssuePage last = first;
        for (@Nullable String cursor = last.cursor(); cursor != null; cursor = last.cursor()) {
            if (!cursors.add(cursor) || cursors.size() > MOST_PAGES) {
                throw new TrackerException(
                        new Failure.Unreachable("The board's list does not end."));
            }
            last = issues.board(access, board, BoardSide.BOARD, null, cursor, null);
            listed.addAll(last.issues());
            progress.accept(listed.size());
        }
        final @Nullable String next = last.changes();
        if (next == null) {
            throw new TrackerException(new Failure.Unreachable("The board's token is missing."));
        }
        if (since.isEmpty()) {
            // A first read answers every item as its pages show it, as the board's own read does;
            // a whole answer to a token is read by name, as a delta is.
            final Map<String, TrackerIssue> items = new LinkedHashMap<>();
            for (final TrackerIssue each : listed) {
                items.putIfAbsent(each.reference(), each);
            }
            return new BoardPart(next, true, List.copyOf(items.values()), Set.of());
        }
        final Set<String> gone = new LinkedHashSet<>(first.gone());
        final List<TrackerIssue> changed = new ArrayList<>();
        final List<String> named = listed.stream().map(TrackerIssue::reference).distinct().toList();
        final Map<String, @Nullable TrackerIssue> byName = byName(issues, access, board, named);
        for (final String reference : named) {
            final @Nullable TrackerIssue now = byName.get(reference);
            if (now == null || now.archived() == null) {
                // GitHub shows no such issue by name, or shows it off the board, since the list.
                gone.add(reference);
            } else {
                changed.add(now);
                gone.remove(reference);
            }
        }
        return new BoardPart(next, !first.delta(), changed, gone);
    }

    /**
     * The lists' look: every scope's list against its mark, all of them at once. A list GitHub
     * answers whole tells what left it by the numbers its mark holds.
     */
    private static ListPart listPart(
            final IssuesReader issues,
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final Map<String, Listed> since,
            final Set<String> moved,
            final Map<String, Map<String, String>> kept,
            final Model model) {
        final Map<String, Listed> tokens = new LinkedHashMap<>();
        final List<TrackerIssue> changed = new ArrayList<>();
        final Set<String> gone = new LinkedHashSet<>();
        final Map<ScopeRef, Failure> failed = new LinkedHashMap<>();
        final List<TrackerIssue> all = new ArrayList<>();
        final Set<String> unchanged = new HashSet<>();
        for (int from = 0; from < scopes.size(); from += IssuesProtocol.MAX_UNLISTED_SCOPES) {
            final List<String> chunk =
                    scopes.subList(
                            from,
                            Math.min(scopes.size(), from + IssuesProtocol.MAX_UNLISTED_SCOPES));
            final Map<String, String> asked = new LinkedHashMap<>();
            for (final String scope : chunk) {
                final @Nullable Listed held = since.get(scope);
                if (held != null && !held.mark().isEmpty() && !moved.contains(scope)) {
                    asked.put(scope, held.mark());
                }
            }
            UnlistedPage page = issues.unlisted(access, board, chunk, asked, null);
            final List<TrackerIssue> read = new ArrayList<>(page.issues());
            final Set<String> cursors = new HashSet<>();
            for (@Nullable String cursor = page.cursor(); cursor != null; cursor = page.cursor()) {
                if (!cursors.add(cursor) || cursors.size() > MOST_PAGES) {
                    throw new TrackerException(new Failure.Unreachable("The lists do not end."));
                }
                page = issues.unlisted(access, board, chunk, asked, cursor);
                read.addAll(page.issues());
            }
            all.addAll(read);
            for (final TrackerIssue issue : read) {
                if (differs(issue, since.get(issue.scope()), kept, model)) {
                    changed.add(issue);
                }
            }
            for (final UnlistedList list : page.lists()) {
                final @Nullable Listed held = since.get(list.scope());
                final @Nullable String refused = list.refused();
                final @Nullable String mark = list.changes();
                if (refused != null || mark == null) {
                    // Its old mark stays in the token, so the next poll asks it again.
                    failed.put(
                            new ScopeRef(list.scope()),
                            Failures.reason(
                                    refused == null ? "UNREACHABLE" : refused, list.scope()));
                    continue;
                }
                if (list.unchanged() && held != null) {
                    unchanged.add(list.scope());
                    tokens.put(list.scope(), new Listed(mark, held.numbers()));
                    continue;
                }
                final Set<Long> now = new HashSet<>();
                for (final TrackerIssue issue : read) {
                    final @Nullable Long number = issue.number();
                    if (issue.scope().equals(list.scope()) && number != null) {
                        now.add(number);
                    }
                }
                gone.addAll(list.gone());
                if (held != null && !list.delta()) {
                    for (final Long number : held.numbers()) {
                        if (!now.contains(number)) {
                            gone.add(reference(list.scope(), number));
                        }
                    }
                }
                if (list.delta() && held != null) {
                    now.addAll(held.numbers());
                    for (final String ref : list.gone()) {
                        now.remove(number(ref));
                    }
                }
                tokens.put(list.scope(), new Listed(mark, now));
            }
        }
        return new ListPart(tokens, changed, gone, failed, all, unchanged);
    }

    /**
     * Whether an issue a list answered anew differs from what the caller's mark of the list held:
     * it was not among the mark's issues, or its version is not the one kept under that mark. A
     * list answer is the set of candidates; an issue with no version kept under the mark is told.
     */
    private static boolean differs(
            final TrackerIssue issue,
            final @Nullable Listed held,
            final Map<String, Map<String, String>> kept,
            final Model model) {
        final @Nullable Long number = issue.number();
        if (held == null || number == null || !held.numbers().contains(number)) {
            return true;
        }
        final @Nullable String was =
                kept.getOrDefault(generation(issue.scope(), held.mark()), Map.of())
                        .get(issue.reference());
        return was == null || !was.equals(shortVersion(issue, model));
    }

    /**
     * An issue's version as the interface answers it, cut short for keeping: the first 16 hex
     * digits of its SHA-256.
     */
    static String shortVersion(final TrackerIssue issue, final Model model) {
        final String version = model.of(issue, false).version().value();
        try {
            final byte[] digest =
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(version.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest, 0, 8);
        } catch (final java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The most generations of versions kept for one list. */
    static final int MOST_GENERATIONS = 4;

    /** The key of a list's generation of versions: its scope and the mark its answer came with. */
    private static String generation(final String scope, final String mark) {
        return scope + " " + mark;
    }

    /** Drops a list's oldest generations beyond {@link #MOST_GENERATIONS}. */
    private static void pruned(
            final Map<String, Map<String, String>> generations, final String scope) {
        final List<String> mine = new ArrayList<>();
        for (final String key : generations.keySet()) {
            if (key.startsWith(scope + " ")) {
                mine.add(key);
            }
        }
        for (int at = 0; at < mine.size() - MOST_GENERATIONS; at++) {
            generations.remove(mine.get(at));
        }
    }

    /** An issue's reference from its repository's scope and its number. */
    private static String reference(final String scope, final long number) {
        final String path = java.net.URI.create(scope).getPath();
        return path.substring(1).replaceAll("/+$", "") + "#" + number;
    }

    /** The number of an issue's reference, or -1 where it names none. */
    private static long number(final String reference) {
        try {
            return Long.parseLong(reference.substring(reference.lastIndexOf('#') + 1));
        } catch (final NumberFormatException e) {
            return -1;
        }
    }

    /**
     * The blockers' look: the issues off the board that items wait on, read by name; one whose
     * version moved is answered, one now on the board is left to the board's look.
     */
    private static BlockerPart blockerPart(
            final IssuesReader issues,
            final ForgeAccess access,
            final String board,
            final Set<String> references,
            final Map<String, Blocker> versions) {
        if (references.isEmpty()) {
            return new BlockerPart(Map.of(), List.of(), Set.of(), Set.of());
        }
        final Map<String, @Nullable TrackerIssue> read =
                byName(issues, access, board, List.copyOf(references));
        final Map<String, Blocker> now = new LinkedHashMap<>();
        final List<TrackerIssue> changed = new ArrayList<>();
        final Set<String> onBoard = new LinkedHashSet<>();
        final Set<String> vanished = new LinkedHashSet<>();
        for (final String reference : references) {
            final @Nullable TrackerIssue issue = read.get(reference);
            if (issue == null) {
                // GitHub shows no issue by that name any more: the caller is told it is gone.
                vanished.add(reference);
                continue;
            }
            if (issue.archived() != null) {
                onBoard.add(reference);
                continue;
            }
            final @Nullable Blocker held = versions.get(reference);
            now.put(
                    reference,
                    new Blocker(
                            issue.version(),
                            issue.scope(),
                            issue.closed() == null,
                            held == null ? Set.of() : held.waiters()));
            if (held == null || !issue.version().equals(held.version())) {
                changed.add(issue);
            }
        }
        return new BlockerPart(now, changed, onBoard, vanished);
    }

    private static <T> T joined(final Future<T> look) {
        try {
            return look.get();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TrackerException(new Failure.Unreachable("The look was stopped."));
        } catch (final ExecutionException e) {
            final Throwable cause = e.getCause();
            if (cause instanceof RuntimeException failure) {
                throw failure;
            }
            if (cause instanceof Error failure) {
                throw failure;
            }
            throw new IllegalStateException(cause);
        }
    }

    /** Reads issues by name as far as each answer reaches, asking again for what it left. */
    private static Map<String, @Nullable TrackerIssue> byName(
            final IssuesReader issues,
            final ForgeAccess access,
            final String scope,
            final List<String> references) {
        final Map<String, @Nullable TrackerIssue> read = new LinkedHashMap<>();
        int from = 0;
        while (from < references.size()) {
            final List<String> asked =
                    references.subList(
                            from,
                            Math.min(references.size(), from + IssuesProtocol.MAX_BOARD_ISSUES));
            final List<@Nullable TrackerIssue> answer = issues.boardIssues(access, scope, asked);
            if (answer.size() > asked.size()) {
                throw new TrackerException(
                        new Failure.Unreachable("A read by name answered more than it was asked."));
            }
            if (answer.isEmpty()) {
                // An answer holds at least one; an empty one is no answer, and no issue is dropped.
                throw new TrackerException(
                        new Failure.Unreachable("A read by name answered none."));
            }
            for (int i = 0; i < answer.size(); i++) {
                read.put(asked.get(i), answer.get(i));
            }
            from += answer.size();
        }
        return read;
    }

    private static Failure failure(final GitHubException failed, final String token) {
        final @Nullable String said =
                failed.forgeMessage() != null ? failed.forgeMessage() : failed.getMessage();
        final @Nullable String words =
                said == null || token.isEmpty() ? said : said.replace(token, "[token]");
        final String message =
                "GitHub's look at the board failed: "
                        + failed.kind()
                        + (words == null ? "." : ": " + words);
        return switch (failed.kind()) {
            case RATE_LIMITED -> {
                final @Nullable Duration wait = failed.delay();
                yield new Failure.RateLimited(
                        wait == null || !wait.isPositive() ? RATE_LIMIT_WAIT : wait, message);
            }
            case CREDENTIAL_REFUSED -> new Failure.CredentialRefused(message);
            case NOT_FOUND -> new Failure.NotFound("board", message);
            case REFUSED -> new Failure.Refused(null, message);
            default -> new Failure.Unreachable(message);
        };
    }

    private static Failure failure(final ForgeIssuesRefused refused, final String token) {
        final @Nullable Throwable cause = refused.getCause();
        final @Nullable String said =
                refused.detail() != null
                        ? refused.detail()
                        : cause == null ? null : cause.getMessage();
        final @Nullable String words =
                said == null || token.isEmpty() ? said : said.replace(token, "[token]");
        final String message =
                "GitHub's board read was refused: "
                        + refused.reason().wire()
                        + (words == null ? "." : ": " + words);
        return switch (refused.reason()) {
            case RATE_LIMITED ->
                    refused.retryAfterSeconds() > 0
                            ? new Failure.RateLimited(
                                    Duration.ofSeconds(refused.retryAfterSeconds()), message)
                            : new Failure.RateLimited(
                                    RATE_LIMIT_WAIT,
                                    message + " GitHub named no wait; this one is a default.");
            case CREDENTIAL_REFUSED, NO_ACCOUNT -> new Failure.CredentialRefused(message);
            case NO_SUCH_ISSUE, NO_SUCH_SCOPE ->
                    new Failure.NotFound(refused.reason().wire(), message);
            case UNREACHABLE, WRITE_OUTCOME_UNKNOWN -> new Failure.Unreachable(message);
            case REFUSED -> new Failure.Refused(null, message);
            case CONFLICT -> new Failure.Internal(message);
        };
    }
}
