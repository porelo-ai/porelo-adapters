package org.fuin.porelo.build.github.issues;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Reads a project's board, or a repository's open issues not on it, one page at a time. A read's
 * change token is taken before its first request and carried in its cursor to its last page; a
 * board unchanged since a token is answered from it without reading the board.
 */
final class BoardReads {

    /**
     * The page sizes a list of a repository's issues steps down through, each dividing the last.
     */
    private static final int[] LIST_SIZES = {100, 50, 25, 5, 1};

    /** A board read's cursor into the adapter's copy of the board. */
    static final String COPY = "c";

    private static final ForgeIssuesRefused.Reason MISSING =
            ForgeIssuesRefused.Reason.NO_SUCH_SCOPE;

    /** How long a repository's read takes a board's copy on before it asks GitHub instead. */
    static final Duration COPY_SLICE = Duration.ofSeconds(120);

    /** The time a call keeps after taking a copy on, for its own answer. */
    static final Duration MARGIN = Duration.ofSeconds(30);

    private final Pace pace;

    private final BoardChanges changes;

    private final BoardCopies copies;

    private final BoardDeltas deltas;

    /**
     * Why each call under way answered a board whole, by its meter, until its line tells it; a
     * call's meter is its own object, so a call ended without telling leaves nothing behind.
     */
    private static final Map<CallMeter, String> WHOLE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    BoardReads(final Pace pace, final BoardChanges changes, final BoardCopies copies) {
        this.pace = pace;
        this.changes = changes;
        this.copies = copies;
        this.deltas = new BoardDeltas(pace, changes, copies);
    }

    /**
     * Whether writes through the adapter were laid on the copy a token's read left: a write that
     * moved no time, as a sub-issue linked, leaves the board's time as the token knows it, and is
     * answered as a delta all the same.
     */
    private boolean laidOn(
            final IssueCall call,
            final BoardChanges.Key key,
            final References.Project project,
            final String since) {
        if (project.user()) {
            return false;
        }
        final BoardCopies.@Nullable Copy latest = copies.latest(call, key.holder(), project);
        if (!copies.anyLaid(call, key.holder(), project)
                && (latest == null || copies.laid(latest).isEmpty())) {
            // No write laid on the board's newest copy: nothing is asked of GitHub.
            return false;
        }
        final ProjectFieldsRead look = changes.fields(call, project);
        final BoardChanges.@Nullable Since token = changes.since(call, key, since, look);
        if (token == null) {
            return false;
        }
        final BoardCopies.@Nullable Copy base =
                copies.base(
                        call,
                        key.holder(),
                        project,
                        BoardChanges.structureDigest(look),
                        token.readAt());
        return base != null && !copies.laid(base).isEmpty();
    }

    /**
     * Reads one page.
     *
     * @param call The call.
     * @param scope The project's address for a board read, the repository's for an unlisted one.
     * @param which The board, or the repository's open issues not on it.
     * @param board The project an unlisted read's issues are not on; ignored for a board read.
     * @param cursor Where the page starts, or null for a read's first.
     * @param since The change token of an earlier read, asked on a first page.
     * @return The page.
     * @throws ForgeIssuesRefused NoSuchScope for a scope GitHub does not show, or the error a
     *     failure of GitHub's names.
     */
    IssuePage page(
            final IssueCall call,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        return which == BoardSide.BOARD
                ? board(call, scope, cursor, since)
                : unlisted(call, scope, board, cursor, since);
    }

    private IssuePage board(
            final IssueCall call,
            final String scope,
            final @Nullable String cursor,
            final @Nullable String since) {
        final References.Project project = References.project(scope);
        final BoardChanges.Key key = key(call, scope, BoardSide.BOARD, "");
        final Cursor at;
        if (cursor == null) {
            if (!project.user()) {
                copies.settle(call, key.holder(), project);
            }
            if (since != null && !project.user() && copies.checkDue(call, key.holder(), project)) {
                // A link made with no time moving shows only in a check of the board's stamps, so
                // a read with a token is told of the board whole once a check finds it otherwise.
                final ProjectFieldsRead look = changes.fields(call, project);
                final Instant lookAt = changes.readAt(call, project);
                // A restarted adapter checks the copy the token's read left, so it walks no board.
                final BoardChanges.@Nullable Since token = changes.since(call, key, since, look);
                final BoardCopies.@Nullable Copy left =
                        token == null
                                ? null
                                : copies.base(
                                        call,
                                        key.holder(),
                                        project,
                                        BoardChanges.structureDigest(look),
                                        token.readAt());
                final BoardCopies.Found found =
                        left != null
                                ? new BoardCopies.Found(left, "the copy of the token's read")
                                : find(call, key, project, look, lookAt);
                final BoardCopies.@Nullable Copy held = found.copy();
                final BoardCopies.@Nullable Copy checked = checked(call, key, project, held);
                if (checked != null && (checked != held || !copies.finished(checked))) {
                    final String why =
                            checked != held
                                    ? "a check of the board's stamps found it otherwise than "
                                            + found.how()
                                    : found.how();
                    ReadFault.Provided.whole("check due; " + why);
                    return whole(call, key, checked, why);
                }
            }
            if (since != null
                    && changes.unchanged(call, key, since)
                    && !laidOn(call, key, project, since)) {
                return new IssuePage(List.of(), null, true, since, null);
            }
            String why = since == null ? "no token" : "the token cannot be placed";
            if (!project.user()) {
                final ProjectFieldsRead look = changes.fields(call, project);
                final Instant lookAt = changes.readAt(call, project);
                if (since != null) {
                    final BoardDeltas.Result changed =
                            deltas.read(call, key, project, since, look, lookAt);
                    final BoardCopies.@Nullable Copy delta = changed.copy();
                    if (delta != null) {
                        return fromCopy(call, key, delta, 0, true);
                    }
                    why = changed.why();
                }
                final BoardCopies.Found found = find(call, key, project, look, lookAt);
                final BoardCopies.@Nullable Copy copy = checked(call, key, project, found.copy());
                if (copy != null) {
                    return whole(
                            call,
                            key,
                            copy,
                            why
                                    + "; "
                                    + (copy == found.copy()
                                            ? found.how()
                                            : "a check of the board's stamps renewed "
                                                    + found.how()));
                }
                why += "; " + found.how() + ", read page by page from GitHub";
            } else {
                why += "; a user's project is read page by page from GitHub";
            }
            WHOLE.put(call.meter(), why);
            at = new Cursor(Cursor.BOARD, IssuePage.MAX_ISSUES, 0, null, changes.mark(call, key));
        } else if (cursor.startsWith(COPY + "|")) {
            final String[] parts = cursor.split("\\|", 3);
            final int offset = parts.length == 3 ? offset(parts[2]) : -1;
            final BoardCopies.@Nullable Copy copy =
                    offset < 0 ? null : copies.named(call, key.holder(), project, parts[1]);
            if (copy == null) {
                // A copy dropped or made by another credential: the read begins anew.
                throw new IllegalArgumentException("cursor is no cursor of this read");
            }
            return fromCopy(call, key, copy, offset, false);
        } else {
            at = Cursor.parse(cursor, Cursor.BOARD);
        }
        final ProjectFieldsRead read = changes.fields(call, project);
        final IssueAnswers.Board fields = IssueAnswers.Board.of(read);
        final List<BoardField> definitions = cursor == null ? IssueAnswers.fields(read) : null;
        @Nullable String after = at.after();
        // The cursors read on from within this call, so a run of empty pages turning in a circle
        // ends at once, not at the call's deadline.
        final Set<String> skipped = new HashSet<>();
        int size = at.size();
        // Only a page GitHub found too costly is asked smaller on later pages; one cut for an
        // issue too large to share a page goes back to this size after it.
        int carried = size;
        while (true) {
            final int first = size;
            final @Nullable String from = after;
            final GitHubGraphQl.ProjectItems answer;
            try {
                answer =
                        pace.read(
                                call,
                                () ->
                                        call.projects()
                                                .projectItems(
                                                        call.token(),
                                                        project.owner(),
                                                        project.number(),
                                                        from,
                                                        first,
                                                        IssueLists.ITEM_LIMITS));
            } catch (final GitHubException e) {
                if (first > 1 && IssueLists.tooCostly(e)) {
                    // A smaller page of the same items costs GitHub less, read from the same
                    // cursor.
                    size = first / 2;
                    carried = size;
                    continue;
                }
                throw IssueFailures.of(e, MISSING, false);
            }
            if (answer.items().size() > first) {
                throw IssueCall.unreachable();
            }
            final List<TrackerIssue> issues = items(call, answer.items(), fields);
            final String next = next(answer.pageInfo(), from, answer.items().size());
            if (issues.isEmpty() && next != null) {
                // Drafts and pull requests alone: an empty page naming a next one would leave a
                // reader no place to go on from, so the read goes on here.
                if (!skipped.add(next)) {
                    throw IssueCall.unreachable();
                }
                after = next;
                continue;
            }
            final IssuePage page =
                    new IssuePage(
                            issues,
                            next == null
                                    ? null
                                    : new Cursor(Cursor.BOARD, carried, 0, next, at.mark()).text(),
                            false,
                            next == null ? at.mark() : null,
                            definitions);
            if (IssueAnswers.bytes(page) > IssueAnswers.MOST_PAGE_BYTES) {
                if (first == 1) {
                    throw tooLarge();
                }
                size = first / 2;
                continue;
            }
            return page;
        }
    }

    /**
     * Answers one page of a board read from its copy, taking the copy on as far as the page needs
     * and the call's time allows.
     */
    private IssuePage fromCopy(
            final IssueCall call,
            final BoardChanges.Key key,
            final BoardCopies.Copy copy,
            final int offset,
            final boolean first) {
        copies.advance(call, copy, offset + IssuePage.MAX_ISSUES, call.deadline().minus(MARGIN));
        int count = IssuePage.MAX_ISSUES;
        while (true) {
            final BoardCopies.Part part = copies.part(copy, offset, count);
            if (part.issues().isEmpty() && part.more()) {
                // The walk did not reach this page in the call's time; the copy goes on from
                // where it stands at the next call.
                throw IssueCall.unreachable();
            }
            final int end = offset + part.issues().size();
            final boolean last = !part.more();
            final boolean delta = copy.delta();
            final IssuePage page =
                    new IssuePage(
                            part.issues(),
                            last ? null : COPY + "|" + copy.id() + "|" + end,
                            false,
                            delta,
                            delta && offset == 0 ? copies.gone(copy) : List.of(),
                            last
                                    ? changes.boardToken(
                                            call, key, copy.fields(), copy.readAt(), part.exact())
                                    : null,
                            first && !delta ? IssueAnswers.fields(copy.fields()) : null);
            if (IssueAnswers.bytes(page) <= IssueAnswers.MOST_PAGE_BYTES) {
                return page;
            }
            if (count == 1) {
                throw tooLarge();
            }
            count = Math.max(1, part.issues().size() / 2);
        }
    }

    private static int offset(final String text) {
        try {
            final int offset = Integer.parseInt(text);
            return offset < 0 ? -1 : offset;
        } catch (final NumberFormatException e) {
            return -1;
        }
    }

    private List<TrackerIssue> items(
            final IssueCall call,
            final List<GitHubGraphQl.ProjectItem> items,
            final IssueAnswers.Board fields) {
        final Map<String, IssueLists.Read> reads = new LinkedHashMap<>();
        for (final GitHubGraphQl.ProjectItem item : items) {
            final GitHubGraphQl.BoardIssue issue = item.issue();
            if (issue != null) {
                // A draft or a pull request has no issue; an issue listed twice counts once.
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
        final List<IssueLists.Read> refreshed =
                IssueLists.refresh(
                        call, pace, List.copyOf(reads.values()), fields.projectId(), MISSING);
        final List<TrackerIssue> issues = new ArrayList<>();
        for (final IssueAnswers.Whole whole : IssueLists.whole(call, pace, refreshed, MISSING)) {
            issues.add(IssueAnswers.answer(call.web(), whole, fields, null));
        }
        return issues;
    }

    private IssuePage unlisted(
            final IssueCall call,
            final String scope,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        References.repository(scope);
        if (board == null) {
            throw new ForgeIssuesRefused(MISSING);
        }
        final References.Project project = References.project(board);
        final BoardChanges.Key key = key(call, scope, BoardSide.UNLISTED, board);
        // The board's issues, from its copy, taken at most once in the call and only when asked.
        final Supplier<@Nullable Set<String>> members =
                new Supplier<>() {
                    private boolean asked;

                    private @Nullable Set<String> answer;

                    @Override
                    public @Nullable Set<String> get() {
                        if (!asked) {
                            asked = true;
                            answer =
                                    members(
                                            call,
                                            key,
                                            project,
                                            changes.fields(call, project),
                                            List.of());
                        }
                        return answer;
                    }
                };
        return unlisted(call, scope, board, cursor, since, members);
    }

    /**
     * Reads one page of a repository's open issues not on a board, the board's issues taken from a
     * supplier several repositories' reads share.
     *
     * @param call The call.
     * @param scope The repository's scope.
     * @param board The board's scope.
     * @param cursor Where the page starts, or null for the first.
     * @param since The change token of an earlier read, asked on a first page.
     * @param members The node ids of the board's issues, or null when they are not at hand; it may
     *     be asked from several threads, so it answers one value to all.
     * @return The page.
     */
    IssuePage unlisted(
            final IssueCall call,
            final String scope,
            final String board,
            final @Nullable String cursor,
            final @Nullable String since,
            final Supplier<@Nullable Set<String>> members) {
        final References.Repository repository = References.repository(scope);
        final References.Project project = References.project(board);
        final BoardChanges.Key key = key(call, scope, BoardSide.UNLISTED, board);
        final Cursor at;
        if (cursor == null) {
            if (since != null && changes.unchanged(call, key, since, members)) {
                return new IssuePage(List.of(), null, true, since, null);
            }
            at =
                    new Cursor(
                            Cursor.UNLISTED,
                            LIST_SIZES[0],
                            1,
                            null,
                            changes.mark(call, key, members));
        } else {
            at = Cursor.parse(cursor, Cursor.UNLISTED);
        }
        final String projectId = changes.fields(call, project).projectId();
        final @Nullable Set<String> onBoard = members.get();
        final @Nullable List<Issue> walked = changes.walked(at.mark());
        int perPage = at.size();
        int number = at.page();
        while (true) {
            final int size = perPage;
            final int page = number;
            final Page<Issue> listed =
                    walked != null
                            ? walkedPage(walked, page, size)
                            : IssueLists.read(
                                    call,
                                    pace,
                                    () ->
                                            call.rest()
                                                    .issues(
                                                            call.token(),
                                                            repository.owner(),
                                                            repository.name(),
                                                            "open",
                                                            null,
                                                            null,
                                                            page,
                                                            size),
                                    MISSING);
            if (listed.items().isEmpty() && listed.more()) {
                // An empty page with more to follow would read on without end.
                throw IssueCall.unreachable();
            }
            if (listed.items().size() > size) {
                // More than asked is no page GitHub sends, and no answer could hold it.
                throw IssueCall.unreachable();
            }
            final List<TrackerIssue> issues = unlisted(call, listed.items(), projectId, onBoard);
            final String next = listed.more() ? following(size, page, at.mark()) : null;
            if (issues.isEmpty() && next != null) {
                // Every issue of the list's page is on the board or a pull request: an empty page
                // naming a next one would leave a reader no place to go on from.
                final Cursor following = Cursor.parse(next, Cursor.UNLISTED);
                perPage = following.size();
                number = following.page();
                continue;
            }
            final IssuePage answer =
                    new IssuePage(issues, next, false, next == null ? at.mark() : null, null);
            if (IssueAnswers.bytes(answer) > IssueAnswers.MOST_PAGE_BYTES) {
                final int smaller = smaller(size);
                if (smaller == size) {
                    throw tooLarge();
                }
                // The same issues from the same place in the list, in smaller pages.
                number = (page - 1) * (size / smaller) + 1;
                perPage = smaller;
                continue;
            }
            return answer;
        }
    }

    /**
     * Returns the issues on the board from its copy, taking the copy on for at most {@link
     * #COPY_SLICE} of the call's time.
     *
     * @return Their node ids, or null when no copy is at hand or its walk did not end in time, so
     *     each open issue's place is asked of GitHub instead.
     */
    /**
     * Checks a copy against the board's stamps when that is due.
     *
     * @return The copy to answer from: the one given, a newer one the check made, or, when the
     *     check failed and dropped it, a new one that walks the board anew; null for none.
     */
    private BoardCopies.@Nullable Copy checked(
            final IssueCall call,
            final BoardChanges.Key key,
            final References.Project project,
            final BoardCopies.@Nullable Copy copy) {
        if (copy == null) {
            return null;
        }
        final BoardCopies.@Nullable Copy checked =
                copies.reconcile(call, copy, call.deadline().minus(MARGIN));
        if (checked != null) {
            return checked;
        }
        return find(
                        call,
                        key,
                        project,
                        changes.fields(call, project),
                        changes.readAt(call, project))
                .copy();
    }

    /**
     * Finds the copy a whole answer comes from: one that holds the board, or the newest copy kept
     * or in its file brought up to date by a delta; a new walk only when neither is there.
     */
    private BoardCopies.Found find(
            final IssueCall call,
            final BoardChanges.Key key,
            final References.Project project,
            final ProjectFieldsRead look,
            final Instant lookAt) {
        return copies.find(
                call,
                key.holder(),
                project,
                look,
                lookAt,
                base -> deltas.update(call, project, base, look, lookAt));
    }

    /** Answers the first page of a whole board from a copy, its cause kept for the call's line. */
    private IssuePage whole(
            final IssueCall call,
            final BoardChanges.Key key,
            final BoardCopies.Copy copy,
            final String why) {
        WHOLE.put(call.meter(), why);
        return fromCopy(call, key, copy, 0, true);
    }

    /**
     * Returns why a call answered a board whole, once, and forgets it.
     *
     * @param call The call.
     * @return Why, in a few words that hold times and counts only; null when it answered no whole
     *     board.
     */
    static @Nullable String takeWhole(final IssueCall call) {
        return WHOLE.remove(call.meter());
    }

    /**
     * What the copy of a board holds now and the token of it, for a look that answers before GitHub
     * is asked; asks GitHub nothing, so the board may have moved since.
     *
     * @param issues The board's issues, in its order.
     * @param fields The board's fields as the copy holds them.
     * @param token The change token of the copy as it stands.
     */
    record CopyNow(List<TrackerIssue> issues, ProjectFieldsRead fields, String token) {}

    /**
     * Returns what the adapter's copy of a board holds now, kept in memory or in its file, and its
     * token; asks GitHub nothing.
     *
     * @param call The call.
     * @param scope The project's address.
     * @return The copy's issues and token, or null when there is no finished copy of the board.
     */
    @Nullable CopyNow copyNow(final IssueCall call, final String scope) {
        final References.Project project = References.project(scope);
        if (project.user()) {
            return null;
        }
        final BoardChanges.Key key = key(call, scope, BoardSide.BOARD, "");
        final BoardCopies.@Nullable Copy copy = copies.latest(call, key.holder(), project);
        if (copy == null) {
            return null;
        }
        final BoardCopies.Part all = copies.part(copy, 0, Integer.MAX_VALUE);
        return new CopyNow(
                all.issues(),
                copy.fields(),
                changes.boardToken(call, key, copy.fields(), copy.readAt(), all.exact()));
    }

    private @Nullable Set<String> members(
            final IssueCall call,
            final BoardChanges.Key key,
            final References.Project project,
            final ProjectFieldsRead look,
            final List<String> repositories) {
        if (project.user()) {
            return null;
        }
        copies.settle(call, key.holder(), project);
        final BoardCopies.@Nullable Copy found =
                find(call, key, project, look, changes.readAt(call, project)).copy();
        if (found != null) {
            copies.expect(found, repositories);
        }
        final BoardCopies.@Nullable Copy copy =
                found == null ? null : copies.reconcile(call, found, call.deadline().minus(MARGIN));
        if (copy == null) {
            return null;
        }
        final Instant slice = pace.clock().instant().plus(COPY_SLICE);
        final Instant margin = call.deadline().minus(MARGIN);
        try {
            copies.advance(call, copy, Integer.MAX_VALUE, slice.isBefore(margin) ? slice : margin);
        } catch (final ForgeIssuesRefused e) {
            if (e.reason() == ForgeIssuesRefused.Reason.RATE_LIMITED) {
                throw e;
            }
            // The copy goes on at the board's next read; each open issue's place is asked of
            // GitHub instead, which answers for whatever failed here.
            return null;
        }
        return copies.members(copy);
    }

    /**
     * Returns the issues on a board from its copy, for several repositories' reads to share; asks
     * GitHub for the board's fields and, when no copy is at hand, for nothing more.
     *
     * @param call The call.
     * @param board The board's scope.
     * @param scopes The repositories asked about, whose shares of the board are walked side by side
     *     when its copy is still to be made.
     * @return Their node ids, or null when they are not at hand.
     */
    @Nullable Set<String> boardMembers(
            final IssueCall call, final String board, final List<String> scopes) {
        final References.Project project = References.project(board);
        final List<String> repositories = new ArrayList<>();
        for (final String scope : scopes) {
            try {
                final References.Repository repository = References.repository(scope);
                repositories.add(repository.owner() + "/" + repository.name());
            } catch (final ForgeIssuesRefused e) {
                // A scope that names no repository is refused by its own list, not here.
            }
        }
        return members(
                call,
                key(call, "", BoardSide.UNLISTED, board),
                project,
                changes.fields(call, project),
                repositories);
    }

    /** One page of the open issues a read's first page walked, as GitHub would page them. */
    private static Page<Issue> walkedPage(
            final List<Issue> walked, final int page, final int size) {
        final long from = (long) (page - 1) * size;
        if (from >= walked.size()) {
            return new Page<>(List.of(), false);
        }
        final int end = (int) Math.min(walked.size(), from + size);
        return new Page<>(walked.subList((int) from, end), end < walked.size());
    }

    /**
     * The issues of a page of a repository's list that are not on the board.
     *
     * @param onBoard The open issues the read's mark found on the board, or null when unknown; one
     *     named there is on the board and not asked about, every other one is asked of GitHub.
     */
    private List<TrackerIssue> unlisted(
            final IssueCall call,
            final List<Issue> listed,
            final String projectId,
            final @Nullable Set<String> onBoard) {
        final Map<String, Issue> open = new LinkedHashMap<>();
        for (final Issue issue : listed) {
            if (issue.pullRequest() == null
                    && (onBoard == null || !onBoard.contains(issue.nodeId()))) {
                // GitHub lists pull requests among a repository's issues.
                open.putIfAbsent(issue.nodeId(), issue);
            }
        }
        final Map<String, GitHubGraphQl.@Nullable IssueOnBoard> read =
                IssueLists.byId(call, pace, List.copyOf(open.keySet()), projectId, MISSING);
        final List<IssueLists.Read> reads = new ArrayList<>();
        final List<Issue> rests = new ArrayList<>();
        for (final Map.Entry<String, Issue> entry : open.entrySet()) {
            final GitHubGraphQl.IssueOnBoard on = read.get(entry.getKey());
            if (on != null && on.itemId() == null) {
                reads.add(IssueLists.Read.of(on, null));
                rests.add(entry.getValue());
            }
        }
        final List<IssueAnswers.Whole> wholes = IssueLists.whole(call, pace, reads, MISSING);
        final List<TrackerIssue> issues = new ArrayList<>();
        for (int at = 0; at < wholes.size(); at++) {
            issues.add(
                    IssueAnswers.answer(
                            call.web(), wholes.get(at), null, IssueAnswers.Rest.of(rests.get(at))));
        }
        return issues;
    }

    /**
     * The cursor of the page after one of a repository's list, as wide as the issues read so far
     * allow, so a page cut for one large issue widens again.
     */
    private static String following(final int size, final int page, final String mark) {
        final int read = size * page;
        int widest = 1;
        for (final int candidate : LIST_SIZES) {
            if (read % candidate == 0) {
                widest = candidate;
                break;
            }
        }
        return new Cursor(Cursor.UNLISTED, widest, read / widest + 1, null, mark).text();
    }

    private static int smaller(final int size) {
        for (final int candidate : LIST_SIZES) {
            if (candidate < size && size % candidate == 0) {
                return candidate;
            }
        }
        return size;
    }

    private static @Nullable String next(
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

    private BoardChanges.Key key(
            final IssueCall call, final String scope, final BoardSide which, final String board) {
        return changes.key(call, scope, which.name().toLowerCase(Locale.ROOT), board);
    }

    private static IllegalStateException tooLarge() {
        return new IllegalStateException("one issue alone is more than a page may answer");
    }

    /**
     * Where a read goes on: its kind, its page size, a list's page number or GitHub's cursor, and
     * the change token its first page took.
     *
     * @param kind {@link #BOARD} or {@link #UNLISTED}.
     * @param size How many entries a page asks for.
     * @param page The page of a repository's list, from 1; 0 for a board.
     * @param after GitHub's cursor of a board's items; null for the first page and for a list.
     * @param mark The change token the read's first page took.
     */
    record Cursor(String kind, int size, int page, @Nullable String after, String mark) {

        /** A board read's cursor. */
        static final String BOARD = "b";

        /** An unlisted read's cursor. */
        static final String UNLISTED = "u";

        /** The longest cursor the contract lets a page answer. */
        static final int MOST_LENGTH = 256;

        /**
         * Writes the cursor.
         *
         * @return Its text, at most 256 characters.
         * @throws ForgeIssuesRefused Unreachable for a cursor of GitHub's that holds the separator
         *     or is too long to carry within 256 characters.
         */
        String text() {
            if (after != null && after.indexOf('|') >= 0) {
                // The cursor would be read back cut at it.
                throw IssueCall.unreachable();
            }
            final String text =
                    kind
                            + "|"
                            + size
                            + "|"
                            + (BOARD.equals(kind) ? after : Integer.toString(page))
                            + "|"
                            + mark;
            if (text.length() > MOST_LENGTH) {
                throw IssueCall.unreachable();
            }
            return text;
        }

        /**
         * Reads a cursor this adapter answered.
         *
         * @param text The cursor.
         * @param kind The kind of read it must continue.
         * @return It.
         * @throws IllegalArgumentException When it is no cursor of this kind of read.
         */
        static Cursor parse(final String text, final String kind) {
            final String[] parts = text.split("\\|", 4);
            if (parts.length != 4
                    || !kind.equals(parts[0])
                    || parts[2].isEmpty()
                    || parts[3].isEmpty()) {
                throw noCursor();
            }
            final int size;
            try {
                size = Integer.parseInt(parts[1]);
            } catch (final NumberFormatException e) {
                throw noCursor();
            }
            if (size < 1 || size > IssuePage.MAX_ISSUES) {
                throw noCursor();
            }
            if (BOARD.equals(kind)) {
                return new Cursor(kind, size, 0, parts[2], parts[3]);
            }
            final int page;
            try {
                page = Integer.parseInt(parts[2]);
            } catch (final NumberFormatException e) {
                throw noCursor();
            }
            if (page < 1) {
                throw noCursor();
            }
            return new Cursor(kind, size, page, null, parts[3]);
        }

        private static IllegalArgumentException noCursor() {
            return new IllegalArgumentException("cursor is no cursor of this read");
        }
    }
}
