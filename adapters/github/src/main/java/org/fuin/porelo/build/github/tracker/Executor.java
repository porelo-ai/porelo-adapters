package org.fuin.porelo.build.github.tracker;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.build.github.issues.BoardIssueReads;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.IssueFieldUpdates;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.build.github.issues.SideBySideChanges;
import org.fuin.porelo.build.github.issues.WriteLookup;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.IssuesCreateLabelRequest;
import org.fuin.porelo.forge.github.model.IssuesCreateRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdate200Response;
import org.fuin.porelo.forge.github.model.IssuesUpdateCommentRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdateLabelRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestAssigneesInner;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestAssigneesInnerOneOf;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestIssueFieldValuesInner;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestTypeOneOf;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.command.Position;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.CommentRef;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.model.Version;
import org.jspecify.annotations.Nullable;

/**
 * Carries out the batches of one {@code execute} on a GitHub board, on the project's cache just
 * brought up to date: it takes every issue the batches expect or name from the cache, reading only
 * one the cache does not hold or whose links a command sets, checks each batch's expectations there
 * and writes nothing of a batch whose check fails, merges what survives of all batches into as few
 * requests as GitHub takes, writes them, lays what GitHub saved into the cache from the commands
 * and GitHub's answers, and answers each batch on its own.
 *
 * <p>The requests, in their order:
 *
 * <ol>
 *   <li>one read of the issues the cache cannot answer, 100 a request, none when it answers all;
 *   <li>one REST request per issue created;
 *   <li>one REST issue update per issue whose open state, assignees, labels, type or organization
 *       issue fields change, since REST takes those by name where GraphQL wants node ids;
 *   <li>the GraphQL item changes of all batches (texts, board values, column, rank, links,
 *       comments) through the client's {@code changeIssues}, one call per round: a second round
 *       only for values of an item added to the board in the first, or a change of a target one
 *       already in the round holds;
 *   <li>one REST request per comment on an issue nothing else read, and per label list change;
 *   <li>one read of the issues an unclear answer concerns, and the part found missing sent once
 *       more; and one read of an issue outside the cache's repositories that a batch wrote.
 * </ol>
 *
 * <p>It never throws for what GitHub answered: a failure before the first write answers every batch
 * {@code NotWritten}, a failure after it answers each command truthfully. A batch sends nothing
 * more once one of its parts did not stand.
 */
final class Executor {

    private Executor() {}

    /**
     * Carries out batches on a project's cache: the issues named are taken from it, checked there,
     * and what GitHub saved is laid into it from the commands and GitHub's answers, never read
     * back.
     *
     * @param call The call, with its clients and token.
     * @param pace The pace every request goes through.
     * @param cache The project's cache, just brought up to date.
     * @param owner The project's owner, whose issue field definitions the cache holds.
     * @param fields The board's fields the batches are sent on.
     * @param batches The batches, independent of each other.
     * @return One result per batch, in the order given.
     */
    static List<BatchResult> execute(
            final IssueCall call,
            final Pace pace,
            final Cache cache,
            final String owner,
            final ProjectFieldsRead fields,
            final List<Batch> batches) {
        final Run run = new Run(call, pace, fields, cache.modelBoard(fields), batches, cache);
        run.owner = owner;
        return run.run();
    }

    /**
     * Whether fields kept from an earlier read name every column, field and option the batches set,
     * so a run can go on them without reading the board's fields anew.
     *
     * @param fields The fields kept.
     * @param batches The batches.
     * @return Whether the fields name all the batches set.
     */
    static boolean holds(final ProjectFieldsRead fields, final List<Batch> batches) {
        return holds(fields, List.of(), batches);
    }

    /**
     * {@return whether the board's fields and the organization's issue field definitions name every
     * column, field and option the batches set}
     *
     * @param fields The board's fields.
     * @param definitions The organization's issue field definitions.
     * @param batches The batches.
     */
    static boolean holds(
            final ProjectFieldsRead fields,
            final List<Cached.Field> definitions,
            final List<Batch> batches) {
        final IssueModel.Board board = Schemas.board(fields);
        for (final Batch batch : batches) {
            for (final Command command : batch.commands()) {
                final boolean named =
                        switch (command) {
                            case Command.MoveTo move -> board.columns().contains(move.column());
                            case Command.SetField set -> {
                                final ProjectFieldsRead.@Nullable Field field =
                                        fields.field(set.field().value());
                                if (field == null) {
                                    // An organization's issue field, set by the issue's update,
                                    // whose options the write checks against the organization.
                                    yield IssueFieldValues.named(definitions, set.field().value())
                                            != null;
                                }
                                yield !(set.value() instanceof FieldValue.Option option)
                                        || field.options().containsKey(option.name());
                            }
                            default -> true;
                        };
                if (!named) {
                    return false;
                }
            }
        }
        return true;
    }

    /** What was found, but another write was told it in the same moment. */
    private static final Outcomes.Result TAKEN =
            Outcomes.Result.unknown("Another write was told what it may have made.");

    /** GitHub's refusal of a link between the same two issues that stands. */
    private static final java.util.regex.Pattern ALREADY_LINKED =
            java.util.regex.Pattern.compile(
                    "target issue has already been taken|duplicate sub-issues",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    /** One command of one batch, and what became of its parts. */
    private static final class Job {

        final int batch;

        final Command command;

        final List<Outcomes.Result> parts = new ArrayList<>();

        boolean unchanged;

        @Nullable CommentRef comment;

        /** When its create was sent, after which what it made is looked for. */
        Instant sent = Instant.MAX;

        /** Whether an unclear create was looked up to the end. */
        boolean lookedUp;

        /** What an unclear create may have made, when several match. */
        List<String> matches = List.of();

        Job(final int batch, final Command command) {
            this.batch = batch;
            this.command = command;
        }

        @Nullable Part part() {
            return command instanceof Command.Edit edit ? edit.part() : null;
        }
    }

    /** What a piece of the GraphQL write is. */
    private enum Kind {
        /** An issue's title, merged with its body into one text change. */
        TITLE,
        /** An issue's body. */
        BODY,
        /** An issue put on the board; one for every command that needs it. */
        ADD,
        /** A change of the issue's item, sent once its item is known. */
        ITEM,
        /** Any other change. */
        OTHER
    }

    /**
     * One piece of one command's GraphQL write.
     *
     * @param job The command.
     * @param kind What it is.
     * @param issue The issue's key.
     * @param node The issue's node id.
     * @param key What GitHub takes one change of in a request.
     * @param text The title or body of a text piece.
     * @param make The change, given the issue's item where it needs one.
     */
    private record Piece(
            Job job,
            Kind kind,
            String issue,
            String node,
            String key,
            @Nullable String text,
            Function<@Nullable String, GitHubGraphQl.ItemChange> make) {}

    /** The pieces one change of a request carries: several for a text or an issue added. */
    private static final class Group {

        final String key;

        final List<Piece> pieces = new ArrayList<>();

        @Nullable String title;

        @Nullable String body;

        Group(final String key) {
            this.key = key;
        }

        boolean takes(final Piece piece) {
            final Kind kind = pieces.getFirst().kind();
            return switch (piece.kind()) {
                case ADD -> kind == Kind.ADD;
                case TITLE -> (kind == Kind.TITLE || kind == Kind.BODY) && title == null;
                case BODY -> (kind == Kind.TITLE || kind == Kind.BODY) && body == null;
                case ITEM, OTHER -> false;
            };
        }

        void add(final Piece piece) {
            pieces.add(piece);
            if (piece.kind() == Kind.TITLE) {
                title = piece.text();
            } else if (piece.kind() == Kind.BODY) {
                body = piece.text();
            }
        }
    }

    /**
     * What one REST issue update carries for one command; null where it sets nothing.
     *
     * @param job The command.
     * @param state The open state.
     * @param reason The reason of a close.
     * @param labels The labels, by name.
     * @param assignees The assignees, by login.
     * @param type The type, by name.
     */
    private record RestPart(
            Job job,
            IssuesUpdateRequest.@Nullable StateEnum state,
            IssuesUpdateRequest.@Nullable StateReasonEnum reason,
            @Nullable List<String> labels,
            @Nullable List<String> assignees,
            @Nullable String type) {}

    /** An issue a batch created. */
    private record Created(IssueRef ref, String node, Issue model) {}

    private static final class Run {

        private final IssueCall call;

        private final Pace pace;

        /** The board's fields the batches are sent on. */
        private final ProjectFieldsRead fields;

        private final IssueModel.Board board;

        private final List<Batch> batches;

        private final BoardIssueReads reads;

        private final WriteLookup lookup;

        private final @Nullable BatchResult[] results;

        private final boolean[] stopped;

        private final List<List<Job>> jobs = new ArrayList<>();

        /** The issues as read before any write, by key. */
        private final Map<String, Issue> now = new HashMap<>();

        /** Every node id known, by an issue's key. */
        private final Map<String, String> nodes = new HashMap<>();

        /** Every board item known, by its issue's key. */
        private final Map<String, String> items = new HashMap<>();

        /** The issues made, by batch and local id. */
        private final Map<String, Created> created = new HashMap<>();

        private final Map<String, List<RestPart>> updates = new LinkedHashMap<>();

        /** The issue each update is of, as the caller named it. */
        private final Map<String, IssueRef> updated = new HashMap<>();

        private final List<Piece> pieces = new ArrayList<>();

        private final List<Job> rest = new ArrayList<>();

        /**
         * The organization's issue fields each command sets that the board holds no field of, by
         * name; {@code ""} clears one.
         */
        private final Map<Job, Map<String, String>> ownFields = new HashMap<>();

        /** Each owner's issue fields, read at most once a run. */
        private final Map<String, List<org.fuin.porelo.forge.github.model.IssueField>> issueFields =
                new HashMap<>();

        /** Whether anything may have changed an issue. */
        private boolean wrote;

        /** The issues, by key, a change of which GitHub saved. */
        private final Set<String> changed = new HashSet<>();

        /** The issues, by key, a change of which may or may not stand. */
        private final Set<String> uncertain = new HashSet<>();

        /** The latest item each issue's changes read back, by the issue's key. */
        private final Map<String, GitHubGraphQl.ProjectItem> backItems = new HashMap<>();

        /** The issues, by key, the run itself put on the board. */
        private final Set<String> added = new HashSet<>();

        /** The project's cache the run reads from and lays into. */
        private final Cache cache;

        /** The project's owner, whose issue field definitions the cache holds. */
        private String owner = "";

        /** GitHub's answer to each issue made, by its node id. */
        private final Map<String, org.fuin.porelo.forge.github.model.Issue> madeAnswers =
                new HashMap<>();

        /** The REST updates GitHub saved, by the issue's key, merged as they were sent. */
        private final Map<String, RestPart> restSaved = new LinkedHashMap<>();

        /** Whether the organization's issue field definitions were read anew this run. */
        private boolean definitionsRead;

        /** The organization issue field values each issue holds after its update, by key. */
        private final Map<String, List<Cached.Own>> ownLaid = new HashMap<>();

        /** The node ids to read again, marked once every lay of the run is done. */
        private final Set<String> marks = new LinkedHashSet<>();

        /** The issues, by key, as read after an unclear answer and not written since. */
        private final Map<String, Issue> reread = new HashMap<>();

        /** The issues, by key, a write changed in a way neither it nor GitHub's answer tells. */
        private final Set<String> untold = new HashSet<>();

        /** Whether what unclear answers left is being settled. */
        private boolean settling;

        /** The issues, by key, whose own issue field values a write set. */
        private final Set<String> ownSet = new HashSet<>();

        Run(
                final IssueCall call,
                final Pace pace,
                final ProjectFieldsRead fields,
                final IssueModel.Board board,
                final List<Batch> batches,
                final Cache cache) {
            this.cache = cache;
            this.call = call;
            this.pace = pace;
            this.fields = fields;
            this.board = board;
            this.batches = List.copyOf(batches);
            this.reads = new BoardIssueReads(pace);
            this.lookup = new WriteLookup(pace);
            this.results = new BatchResult[batches.size()];
            this.stopped = new boolean[batches.size()];
            for (int b = 0; b < batches.size(); b++) {
                final List<Job> own = new ArrayList<>();
                for (final Command command : batches.get(b).commands()) {
                    own.add(new Job(b, command));
                }
                jobs.add(own);
            }
        }

        List<BatchResult> run() {
            final List<IssueRef> first = named();
            // The cache was just brought up to date: only an issue it does not hold is read, and an
            // issue whose links a command sets, since a link moves no time on GitHub.
            final @Nullable Failure failed = read(fromCache(cache, first, linked()));
            if (failed != null) {
                for (int b = 0; b < batches.size(); b++) {
                    results[b] = new BatchResult.NotWritten(batches.get(b).id(), null, failed);
                }
                return answer(Map.of());
            }
            for (int b = 0; b < batches.size(); b++) {
                results[b] = check(b, batches.get(b));
            }
            create();
            plan();
            sendUpdates();
            sendPieces();
            sendRest();
            final long settling = System.nanoTime();
            try {
                settle();
            } finally {
                call.meter().lookedUp(Duration.ofNanos(System.nanoTime() - settling));
            }
            return answer(laid(cache));
        }

        // ---------------------------------------------------------------- the read before

        /** Every issue an expectation or a command other than a comment names. */
        private List<IssueRef> named() {
            final Map<String, IssueRef> named = new LinkedHashMap<>();
            for (final Batch batch : batches) {
                for (final Expectation expectation : batch.expectations()) {
                    named.putIfAbsent(key(expectation.issue()), expectation.issue());
                }
                for (final Command command : batch.commands()) {
                    if (command instanceof Command.AddComment
                            || !(command instanceof Command.OnIssue)) {
                        continue;
                    }
                    for (final IssueId id : mentioned(command)) {
                        if (id instanceof IssueRef ref) {
                            named.putIfAbsent(key(ref), ref);
                        }
                    }
                }
            }
            return List.copyOf(named.values());
        }

        /** {@return the keys of the issues whose parent, children or blockers a command sets} */
        private Set<String> linked() {
            final Set<String> linked = new HashSet<>();
            for (final Batch batch : batches) {
                for (final Command command : batch.commands()) {
                    if (command instanceof Command.SetParent
                            || command instanceof Command.SetChildren
                            || command instanceof Command.SetBlockers) {
                        for (final IssueId id : mentioned(command)) {
                            if (id instanceof IssueRef ref) {
                                linked.add(key(ref));
                            }
                        }
                    }
                }
            }
            return linked;
        }

        /**
         * Takes from the cache what it holds of the issues named, but those whose links are set;
         * {@return those it does not take}
         */
        private List<IssueRef> fromCache(
                final Cache held, final List<IssueRef> refs, final Set<String> linked) {
            final List<IssueRef> missing = new ArrayList<>();
            for (final IssueRef ref : refs) {
                final Cache.@Nullable Known known =
                        linked.contains(key(ref)) ? null : held.knownFor(ref.value());
                if (known == null) {
                    missing.add(ref);
                    continue;
                }
                final String key = key(ref);
                now.put(key, known.model());
                nodes.put(key, known.node());
                final @Nullable String item = known.item();
                if (item != null) {
                    items.put(key, item);
                }
                known.links().forEach(nodes::putIfAbsent);
            }
            return missing;
        }

        /** Reads issues into what is known; answers the failure of a read that failed. */
        private @Nullable Failure read(final List<IssueRef> refs) {
            if (refs.isEmpty()) {
                return null;
            }
            try {
                final List<BoardIssueReads.@Nullable Placed> placed =
                        reads.readBack(call, fields, refs.stream().map(IssueRef::value).toList());
                for (int at = 0; at < placed.size(); at++) {
                    final BoardIssueReads.@Nullable Placed one = placed.get(at);
                    if (one == null) {
                        continue;
                    }
                    final String key = key(refs.get(at));
                    now.put(
                            key,
                            IssueModel.of(
                                    cache.linksAsHeld(one.issue()), one.itemId() != null, board));
                    nodes.put(key, one.issueId());
                    final @Nullable String item = one.itemId();
                    if (item != null) {
                        items.put(key, item);
                    }
                    one.links().forEach((ref, node) -> nodes.putIfAbsent(lower(ref), node));
                }
                return null;
            } catch (final RuntimeException e) {
                return Outcomes.ofRead(e, "board " + fields.projectId());
            }
        }

        // ---------------------------------------------------------------- the check

        /** Answers a batch that is not written, or null for one that passed its check. */
        private @Nullable BatchResult check(final int b, final Batch batch) {
            final Map<IssueRef, Set<Part>> changed = new LinkedHashMap<>();
            final List<Issue> standing = new ArrayList<>();
            for (final Expectation expectation : batch.expectations()) {
                final @Nullable Issue issue = now.get(key(expectation.issue()));
                if (issue == null) {
                    return new BatchResult.NotWritten(
                            batch.id(), null, missing(expectation.issue()));
                }
                final @Nullable Set<Part> differ = differ(expectation, issue);
                if (differ != null) {
                    changed.merge(
                            expectation.issue(),
                            differ,
                            (one, other) -> {
                                final Set<Part> both = new LinkedHashSet<>(one);
                                both.addAll(other);
                                return both;
                            });
                    if (!standing.contains(issue)) {
                        standing.add(issue);
                    }
                }
            }
            if (!changed.isEmpty()) {
                return new BatchResult.Conflict(batch.id(), changed, standing);
            }
            final Set<LocalId> made = new HashSet<>();
            for (final Command command : batch.commands()) {
                final @Nullable Failure invalid = invalid(command, made);
                if (invalid != null) {
                    return new BatchResult.NotWritten(batch.id(), command.id(), invalid);
                }
                if (command instanceof Command.CreateIssue create) {
                    made.add(create.as());
                }
            }
            return null;
        }

        /** The parts that no longer stand as expected, or null when the expectation holds. */
        private @Nullable Set<Part> differ(final Expectation expectation, final Issue issue) {
            final @Nullable Set<Part> changed =
                    Fingerprints.changed(expectation.seen(), issue, board.kinds().keySet());
            if (expectation.parts().isEmpty()) {
                if (expectation.seen().equals(issue.version())) {
                    return null;
                }
                // The whole issue also counts what no part holds, such as a comment.
                return changed == null ? own() : changed;
            }
            if (changed == null) {
                // A version not made here tells no part unchanged.
                return expectation.parts();
            }
            final Set<Part> differ = new LinkedHashSet<>(expectation.parts());
            differ.retainAll(changed);
            return differ.isEmpty() ? null : differ;
        }

        /** What makes a command impossible before anything is sent, or null. */
        private @Nullable Failure invalid(final Command command, final Set<LocalId> made) {
            if (command instanceof Command.OnIssue on
                    && !(command instanceof Command.AddComment)
                    && !(command instanceof Command.CreateIssue)
                    && on.issue() instanceof IssueRef ref
                    && !now.containsKey(key(ref))) {
                return missing(ref);
            }
            final List<IssueId> named = mentioned(command);
            final boolean onOne =
                    command instanceof Command.OnIssue && !(command instanceof Command.CreateIssue);
            for (final IssueId id : onOne ? named.subList(1, named.size()) : named) {
                if (id instanceof LocalId local && !made.contains(local)) {
                    return new Failure.Invalid(
                            part(command), "No issue made before it is named " + local + ".");
                }
                if (id instanceof IssueRef ref
                        && !now.containsKey(key(ref))
                        && !removed(command, ref)) {
                    return missing(ref);
                }
                if (command instanceof Command.OnIssue on && same(id, on.issue())) {
                    return new Failure.Invalid(part(command), "An issue cannot link itself.");
                }
            }
            return switch (command) {
                case Command.CreateIssue create ->
                        repository(create.scope()) == null
                                ? new Failure.Invalid(null, "No repository: " + create.scope())
                                : create.title().isBlank()
                                        ? new Failure.Invalid(Part.Own.TITLE, "A title is blank.")
                                        : null;
                case Command.SetTitle title ->
                        title.title().isBlank()
                                ? new Failure.Invalid(Part.Own.TITLE, "A title is blank.")
                                : null;
                case Command.MoveTo move -> column(move.column()) == null ? noColumn(move) : null;
                case Command.SetField field -> field(field);
                case Command.Rank rank -> rank(rank);
                case Command.CreateLabel label -> scoped(label.scope());
                case Command.UpdateLabel label -> scoped(label.scope());
                case Command.DeleteLabel label -> scoped(label.scope());
                default -> null;
            };
        }

        private boolean removed(final Command command, final IssueRef ref) {
            // Removing a link to an issue that is gone leaves nothing to remove.
            final @Nullable Members<IssueId> members =
                    switch (command) {
                        case Command.SetChildren children -> children.children();
                        case Command.SetBlockers blockers -> blockers.blockedBy();
                        default -> null;
                    };
            return members instanceof Members.Changed<IssueId> changed
                    && changed.removed().contains(ref)
                    && !changed.added().contains(ref);
        }

        private @Nullable Failure scoped(final ScopeRef scope) {
            return repository(scope) == null
                    ? new Failure.Invalid(null, "No repository: " + scope)
                    : null;
        }

        private Failure noColumn(final Command.MoveTo move) {
            return new Failure.Invalid(
                    Part.Own.COLUMN, "The board has no column named " + move.column() + ".");
        }

        private @Nullable Failure field(final Command.SetField set) {
            final Part part = set.part();
            final ProjectFieldsRead.@Nullable Field field = fields.field(set.field().value());
            if (field == null) {
                return ownField(set);
            }
            final @Nullable FieldValue value = set.value();
            if (value == null) {
                return null;
            }
            final boolean fits =
                    switch (value) {
                        case FieldValue.Text text -> "TEXT".equals(field.dataType());
                        case FieldValue.Number number -> "NUMBER".equals(field.dataType());
                        case FieldValue.Option option ->
                                "SINGLE_SELECT".equals(field.dataType())
                                        && field.options().containsKey(option.name());
                        // The forge client clears a date or iteration but sets neither.
                        case FieldValue.Date date -> false;
                        case FieldValue.Iteration iteration -> false;
                    };
            return fits
                    ? null
                    : new Failure.Invalid(
                            part, "The field " + set.field() + " cannot hold " + value + ".");
        }

        /**
         * Whether the organization's issue field of a name the board holds no field of can hold the
         * value; refused as no field of the board when the organization holds none either.
         */
        private @Nullable Failure ownField(final Command.SetField set) {
            final Part part = set.part();
            final Failure none =
                    new Failure.Invalid(part, "The board has no field " + set.field() + ".");
            final @Nullable Cache held = cache;
            if (held != null && projects(set.issue())) {
                return cachedField(held, set, none);
            }
            if (!(set.issue() instanceof IssueRef ref)) {
                // An issue the batch makes is checked by GitHub's answer to its update.
                return null;
            }
            final List<org.fuin.porelo.forge.github.model.IssueField> known;
            try {
                known = issueFields(References.issue(ref.value()).owner());
            } catch (final RuntimeException e) {
                final @Nullable Failure failed = Outcomes.thrown(e, part).failure();
                return failed != null
                        ? failed
                        : new Failure.Unreachable(
                                "GitHub's issue fields could not be read: " + Outcomes.words(e));
            }
            final org.fuin.porelo.forge.github.model.@Nullable IssueField field =
                    known.stream()
                            .filter(each -> set.field().value().equals(each.name()))
                            .findFirst()
                            .orElse(null);
            if (field == null) {
                return none;
            }
            final @Nullable FieldValue value = set.value();
            final org.fuin.porelo.forge.github.model.IssueField.@Nullable DataTypeEnum type =
                    field.dataType();
            final boolean fits =
                    switch (value) {
                        case null -> true;
                        case FieldValue.Text text ->
                                type
                                                == org.fuin.porelo.forge.github.model.IssueField
                                                        .DataTypeEnum.TEXT
                                        || type
                                                == org.fuin.porelo.forge.github.model.IssueField
                                                        .DataTypeEnum.DATE;
                        case FieldValue.Number number ->
                                type
                                        == org.fuin.porelo.forge.github.model.IssueField
                                                .DataTypeEnum.NUMBER;
                        case FieldValue.Option option ->
                                type
                                                == org.fuin.porelo.forge.github.model.IssueField
                                                        .DataTypeEnum.SINGLE_SELECT
                                        && Objects.requireNonNullElse(
                                                        field.options(),
                                                        List
                                                                .<org.fuin.porelo.forge.github.model
                                                                                .IssueFieldOptionsInner>
                                                                        of())
                                                .stream()
                                                .anyMatch(
                                                        each -> option.name().equals(each.name()));
                        case FieldValue.Date date -> false;
                        case FieldValue.Iteration iteration -> false;
                    };
            return fits
                    ? null
                    : new Failure.Invalid(
                            part, "The field " + set.field() + " cannot hold " + value + ".");
        }

        /**
         * Checks an organization issue field against the cache's definitions; a name or value they
         * do not hold reads the organization's definitions once more before it is refused.
         */
        private @Nullable Failure cachedField(
                final Cache held, final Command.SetField set, final Failure none) {
            final @Nullable String text = ownText(set.value());
            final Cached.@Nullable Field named =
                    IssueFieldValues.named(held.issueFields(), set.field().value());
            if (text == null || named != null && !IssueFieldValues.fits(named, set.value())) {
                return new Failure.Invalid(
                        set.part(),
                        "The field " + set.field() + " cannot hold " + set.value() + ".");
            }
            if (IssueFieldValues.field(held.issueFields(), set.field().value(), text) != null) {
                return null;
            }
            if (!definitionsRead) {
                definitionsRead = true;
                try {
                    held.issueFields(
                            CacheParts.issueFields(HardRefresh.issueFields(call, pace, owner)));
                } catch (final RuntimeException e) {
                    final @Nullable Failure failed = Outcomes.thrown(e, set.part()).failure();
                    return failed != null
                            ? failed
                            : new Failure.Unreachable(
                                    "GitHub's issue fields could not be read: "
                                            + Outcomes.words(e));
                }
                if (IssueFieldValues.field(held.issueFields(), set.field().value(), text) != null) {
                    return null;
                }
            }
            return IssueFieldValues.field(held.issueFields(), set.field().value(), "") == null
                    ? none
                    : new Failure.Invalid(
                            set.part(),
                            "The field " + set.field() + " cannot hold " + set.value() + ".");
        }

        private List<org.fuin.porelo.forge.github.model.IssueField> issueFields(
                final String owner) {
            final @Nullable List<org.fuin.porelo.forge.github.model.IssueField> held =
                    issueFields.get(owner);
            if (held != null) {
                return held;
            }
            List<org.fuin.porelo.forge.github.model.IssueField> read;
            try {
                read =
                        Objects.requireNonNullElse(
                                pace.read(call, () -> call.rest().issueFields(call.token(), owner)),
                                List.of());
            } catch (final org.fuin.porelo.forge.github.GitHubException e) {
                if (e.kind() != org.fuin.porelo.forge.github.FailureKind.NOT_FOUND) {
                    throw e;
                }
                // An owner that is no organization keeps no issue fields.
                read = List.of();
            }
            issueFields.put(owner, read);
            return read;
        }

        private @Nullable Failure rank(final Command.Rank rank) {
            return switch (rank.position()) {
                case Position.First first -> null;
                case Position.After after -> {
                    final @Nullable Issue other =
                            after.issue() instanceof IssueRef ref ? now.get(key(ref)) : null;
                    yield other != null && other.onBoard()
                            ? null
                            : new Failure.Invalid(
                                    Part.Own.RANK, "The issue to follow is not on the board.");
                }
                // GitHub places an item first or right after another, never before or last.
                case Position.Before before ->
                        new Failure.Invalid(Part.Own.RANK, "GitHub places no item before another.");
                case Position.Last last ->
                        new Failure.Invalid(Part.Own.RANK, "GitHub places no item last.");
            };
        }

        // ---------------------------------------------------------------- the writes

        private void create() {
            for (int b = 0; b < batches.size(); b++) {
                if (results[b] != null) {
                    continue;
                }
                for (final Job job : jobs.get(b)) {
                    if (stopped[b]) {
                        break;
                    }
                    if (job.command instanceof Command.CreateIssue create) {
                        made(job, create);
                    }
                }
            }
        }

        private void made(final Job job, final Command.CreateIssue create) {
            final References.Repository repository =
                    Objects.requireNonNull(repository(create.scope()));
            job.sent = pace.now();
            Outcomes.Result result = sendCreate(job, create, repository);
            if (result.kind() == Outcomes.Kind.UNKNOWN) {
                // Looked up before the rest is planned: what follows names the issue by its id.
                wrote = true;
                told(job, result);
                final long looking = System.nanoTime();
                try {
                    result =
                            lookedUp(
                                    job,
                                    result,
                                    equalUnclear(create) ? 0 : 1,
                                    () ->
                                            unheld(
                                                    lookup.issues(
                                                            call,
                                                            repository,
                                                            create.title(),
                                                            create.body(),
                                                            job.sent)),
                                    issue ->
                                            pace.name(Objects.requireNonNull(issue.nodeId()))
                                                    ? took(job, create, repository, issue)
                                                    : TAKEN,
                                    issue -> ref(repository, issue.number()).value(),
                                    () -> sendCreate(job, create, repository));
                } finally {
                    call.meter().lookedUp(Duration.ofNanos(System.nanoTime() - looking));
                }
            }
            record(job, result);
        }

        /** Leaves out the issues the board showed before, none of which the create made. */
        private WriteLookup.Found<org.fuin.porelo.forge.github.model.Issue> unheld(
                final WriteLookup.Found<org.fuin.porelo.forge.github.model.Issue> found) {
            return new WriteLookup.Found<>(
                    found.items().stream()
                            .filter(one -> cache.issue(one.nodeId()) == null)
                            .toList(),
                    found.ours());
        }

        /**
         * {@return whether an equal create before stayed unclear, which what is found may be of}
         */
        private boolean equalUnclear(final Command.CreateIssue create) {
            return jobs.stream()
                    .flatMap(List::stream)
                    .filter(Run::unclear)
                    .map(job -> job.command)
                    .anyMatch(
                            command ->
                                    command instanceof Command.CreateIssue other
                                            && other.scope().equals(create.scope())
                                            && other.title().equals(create.title())
                                            && Objects.equals(other.body(), create.body()));
        }

        private Outcomes.Result sendCreate(
                final Job job,
                final Command.CreateIssue create,
                final References.Repository repository) {
            try {
                final org.fuin.porelo.forge.github.model.Issue answer =
                        pace.write(
                                call,
                                () ->
                                        pace.writing(call, 1)
                                                .rest()
                                                .createIssue(
                                                        call.token(),
                                                        repository.owner(),
                                                        repository.name(),
                                                        new IssuesCreateRequest(
                                                                create.title(),
                                                                create.body(),
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                create.type(),
                                                                null)),
                                1);
                wrote = true;
                return took(job, create, repository, answer);
            } catch (final RuntimeException e) {
                return Outcomes.thrown(e, null);
            }
        }

        private static IssueRef ref(final References.Repository repository, final int number) {
            return new IssueRef(repository.owner() + "/" + repository.name() + "#" + number);
        }

        /** Takes an issue as the one a command made. */
        private Outcomes.Result took(
                final Job job,
                final Command.CreateIssue create,
                final References.Repository repository,
                final org.fuin.porelo.forge.github.model.Issue answer) {
            final @Nullable String node = answer.nodeId();
            final @Nullable Integer number = answer.number();
            if (node == null || number == null) {
                // Made, but not to be named: it must not be made again unseen.
                return Outcomes.Result.UNKNOWN;
            }
            pace.name(node);
            final IssueRef ref = ref(repository, number);
            created.put(
                    local(job.batch, create.as()),
                    new Created(
                            ref,
                            node,
                            blank(
                                    ref,
                                    number,
                                    answer.htmlUrl(),
                                    answer.createdAt().toInstant(),
                                    create)));
            nodes.put(key(ref), node);
            madeAnswers.put(node, answer);
            return Outcomes.Result.saved(ref.value());
        }

        /**
         * Finds out what became of a create with an unclear answer: looks, waits, looks again,
         * sends it once more, waits and looks a last time. One match of the token's own account
         * counts as made; several, and those nobody's account is known of, are left to a person.
         * Nothing is sent a third time, and whatever stops the lookup leaves the first send
         * unclear, never refused or unsent.
         *
         * @param job The command.
         * @param unclear What is known of its first send.
         * @param expected How many equal creates may each have made one of what is found.
         * @param look Finds what it may have made.
         * @param take Takes one of it as made.
         * @param name Names one of it.
         * @param send Sends it once more.
         * @return What became of it.
         */
        private <T> Outcomes.Result lookedUp(
                final Job job,
                final Outcomes.Result unclear,
                final int expected,
                final Supplier<WriteLookup.Found<T>> look,
                final Function<T, Outcomes.Result> take,
                final Function<T, String> name,
                final Supplier<Outcomes.Result> send) {
            try {
                WriteLookup.Found<T> found = look.get();
                if (found.items().isEmpty()) {
                    if (!pace.pause(call)) {
                        return unclear;
                    }
                    found = look.get();
                }
                if (found.items().isEmpty()) {
                    if (unclear == Outcomes.Result.UNKNOWN) {
                        // GitHub said it made one: only its lists lag.
                        return unclear;
                    }
                    final Outcomes.Result second = send.get();
                    if (second.kind() == Outcomes.Kind.SAVED) {
                        return second;
                    }
                    if (!pace.pause(call)) {
                        return unclear;
                    }
                    found = look.get();
                    if (found.items().isEmpty()) {
                        // A second send refused says nothing of the first.
                        job.lookedUp = second.kind() == Outcomes.Kind.UNKNOWN;
                        return unclear;
                    }
                }
                if (!found.ours() || found.items().size() > expected) {
                    job.lookedUp = true;
                    job.matches = found.items().stream().map(name).toList();
                    return unclear;
                }
                return take.apply(found.items().getFirst());
            } catch (final RuntimeException e) {
                pace.lines()
                        .line(
                                ("github write: "
                                                + batches.get(job.batch).id().value()
                                                + "/"
                                                + job.command.id().value()
                                                + " not looked up: "
                                                + Outcomes.words(e))
                                        .replace(call.token(), "<token>"),
                                "github write: a command not looked up: "
                                        + e.getClass().getSimpleName());
                return unclear;
            }
        }

        /**
         * A new issue as GitHub makes it: its texts and its creation time, open, off the board,
         * nothing else.
         */
        private Issue blank(
                final IssueRef ref,
                final int number,
                final @Nullable URI url,
                final Instant createdAt,
                final Command.CreateIssue create) {
            final References.Repository repository =
                    Objects.requireNonNull(repository(create.scope()));
            return new Issue(
                    ref,
                    // The tracker's edge names the issue for its board.
                    BoardNames.UNNAMED,
                    BoardNames.UNNAMED,
                    BoardNames.UNNAMED,
                    url != null
                            ? url
                            : URI.create(
                                    web()
                                            + repository.owner()
                                            + "/"
                                            + repository.name()
                                            + "/issues/"
                                            + number),
                    create.scope(),
                    new Version("created"),
                    Instant.EPOCH,
                    createdAt,
                    null,
                    create.title(),
                    create.body(),
                    create.type(),
                    true,
                    null,
                    null,
                    List.of(),
                    List.of(),
                    null,
                    List.of(),
                    List.of(),
                    false,
                    false,
                    null,
                    List.of(),
                    Map.of(),
                    Map.of());
        }

        /** Turns every command of the batches still to be written into its requests' parts. */
        private void plan() {
            for (int b = 0; b < batches.size(); b++) {
                if (results[b] != null || stopped[b]) {
                    continue;
                }
                for (final Job job : jobs.get(b)) {
                    if (!(job.command instanceof Command.CreateIssue)) {
                        plan(job);
                    }
                }
            }
        }

        private void plan(final Job job) {
            final Command command = job.command;
            if (command instanceof Command.CreateLabel
                    || command instanceof Command.UpdateLabel
                    || command instanceof Command.DeleteLabel) {
                rest.add(job);
                return;
            }
            final IssueId id = ((Command.OnIssue) command).issue();
            final @Nullable IssueRef ref = ref(job.batch, id);
            if (ref == null) {
                // Its creation failed, and the batch stopped with it.
                return;
            }
            final String self = key(ref);
            final @Nullable String node = nodes.get(self);
            if (command instanceof Command.AddComment comment) {
                if (node != null) {
                    piece(
                            job,
                            Kind.OTHER,
                            self,
                            node,
                            "comment:" + job.batch + ":" + command.id(),
                            null,
                            item -> new GitHubGraphQl.ItemChange.Comment(node, comment.text()));
                } else {
                    rest.add(job);
                }
                return;
            }
            final Issue issue = Objects.requireNonNull(model(job.batch, id));
            final String at = Objects.requireNonNull(node);
            switch (command) {
                case Command.SetTitle title -> {
                    if (title.title().equals(issue.title())) {
                        job.unchanged = true;
                    } else {
                        piece(
                                job,
                                Kind.TITLE,
                                self,
                                at,
                                "text:" + self,
                                title.title(),
                                item -> new GitHubGraphQl.ItemChange.Text(at, title.title(), null));
                    }
                }
                case Command.SetBody body -> {
                    if (body.body().equals(issue.body())) {
                        job.unchanged = true;
                    } else {
                        piece(
                                job,
                                Kind.BODY,
                                self,
                                at,
                                "text:" + self,
                                body.body(),
                                item -> new GitHubGraphQl.ItemChange.Text(at, null, body.body()));
                    }
                }
                case Command.SetType type -> {
                    if (type.type().equals(issue.type())) {
                        job.unchanged = true;
                    } else {
                        update(job, ref, new RestPart(job, null, null, null, null, type.type()));
                    }
                }
                case Command.Close close -> {
                    if (!issue.open() && close.reason() == issue.closeReason()) {
                        job.unchanged = true;
                    } else {
                        update(
                                job,
                                ref,
                                new RestPart(
                                        job,
                                        IssuesUpdateRequest.StateEnum.CLOSED,
                                        close.reason() == CloseReason.NOT_PLANNED
                                                ? IssuesUpdateRequest.StateReasonEnum.NOT_PLANNED
                                                : IssuesUpdateRequest.StateReasonEnum.COMPLETED,
                                        null,
                                        null,
                                        null));
                    }
                }
                case Command.Reopen reopen -> {
                    if (issue.open()) {
                        job.unchanged = true;
                    } else {
                        update(
                                job,
                                ref,
                                new RestPart(
                                        job,
                                        IssuesUpdateRequest.StateEnum.OPEN,
                                        null,
                                        null,
                                        null,
                                        null));
                    }
                }
                case Command.SetAssignees assignees -> {
                    final List<String> wanted =
                            wanted(issue.assignees(), assignees.assignees(), Executor::lower);
                    if (sameSet(wanted, issue.assignees(), Executor::lower)) {
                        job.unchanged = true;
                    } else {
                        update(job, ref, new RestPart(job, null, null, null, wanted, null));
                    }
                }
                case Command.SetLabels labels -> {
                    final List<String> wanted =
                            wanted(issue.labels(), labels.labels(), Executor::lower);
                    if (sameSet(wanted, issue.labels(), Executor::lower)) {
                        job.unchanged = true;
                    } else {
                        update(job, ref, new RestPart(job, null, null, wanted, null, null));
                    }
                }
                case Command.SetParent parent -> parent(job, issue, self, at, parent);
                case Command.SetChildren children -> children(job, issue, self, at, children);
                case Command.SetBlockers blockers -> blockers(job, issue, self, at, blockers);
                case Command.PutOnBoard put -> {
                    if (issue.onBoard()) {
                        job.unchanged = true;
                    } else {
                        add(job, self, at);
                    }
                }
                case Command.MoveTo move -> {
                    if (issue.onBoard() && move.column().equals(issue.column())) {
                        job.unchanged = true;
                    } else {
                        final ProjectFieldsRead.Field field =
                                Objects.requireNonNull(column(move.column()));
                        final String option =
                                Objects.requireNonNull(field.options().get(move.column()));
                        onItem(
                                job,
                                issue,
                                self,
                                at,
                                "value:" + self + "|" + field.id(),
                                item ->
                                        value(
                                                GitHubGraphQl.FieldValue.option(
                                                        item, field.id(), option)));
                    }
                }
                case Command.SetField set -> setField(job, ref, issue, self, at, set);
                case Command.Rank rank -> {
                    final @Nullable String after =
                            rank.position() instanceof Position.After follow
                                    ? items.get(key((IssueRef) follow.issue()))
                                    : null;
                    onItem(
                            job,
                            issue,
                            self,
                            at,
                            "rank:" + self,
                            item -> new GitHubGraphQl.ItemChange.Position(item, after));
                }
                default -> throw new IllegalStateException("No plan for " + command);
            }
        }

        private void setField(
                final Job job,
                final IssueRef ref,
                final Issue issue,
                final String self,
                final String at,
                final Command.SetField set) {
            final ProjectFieldsRead.@Nullable Field named = fields.field(set.field().value());
            final @Nullable FieldValue value = set.value();
            if (named == null) {
                // The organization's issue field of the name, set by the issue's REST update.
                if (same(value, issue.fields().get(set.field()))) {
                    job.unchanged = true;
                    return;
                }
                ownFields.put(
                        job,
                        Map.of(
                                set.field().value(),
                                Objects.requireNonNull(ownText(value), "checked before")));
                update(job, ref, new RestPart(job, null, null, null, null, null));
                return;
            }
            final ProjectFieldsRead.Field field = named;
            final @Nullable FieldValue held =
                    set.field().equals(board.column())
                            ? (issue.column() == null
                                    ? null
                                    : new FieldValue.Option(Objects.requireNonNull(issue.column())))
                            : issue.fields().get(set.field());
            if (issue.onBoard() && same(value, held)) {
                job.unchanged = true;
                return;
            }
            onItem(
                    job,
                    issue,
                    self,
                    at,
                    "value:" + self + "|" + field.id(),
                    item ->
                            value(
                                    switch (value) {
                                        case null ->
                                                GitHubGraphQl.FieldValue.clear(item, field.id());
                                        case FieldValue.Text text ->
                                                GitHubGraphQl.FieldValue.text(
                                                        item, field.id(), text.value());
                                        case FieldValue.Number number ->
                                                GitHubGraphQl.FieldValue.number(
                                                        item,
                                                        field.id(),
                                                        number.value().doubleValue());
                                        case FieldValue.Option option ->
                                                GitHubGraphQl.FieldValue.option(
                                                        item,
                                                        field.id(),
                                                        Objects.requireNonNull(
                                                                field.options()
                                                                        .get(option.name())));
                                        case FieldValue.Date date ->
                                                throw new IllegalStateException("checked before");
                                        case FieldValue.Iteration iteration ->
                                                throw new IllegalStateException("checked before");
                                    }));
        }

        private void parent(
                final Job job,
                final Issue issue,
                final String self,
                final String at,
                final Command.SetParent set) {
            final @Nullable IssueId wanted = set.parent();
            final @Nullable IssueRef now = issue.parent();
            final @Nullable IssueRef to = wanted == null ? null : ref(job.batch, wanted);
            if (Objects.equals(to == null ? null : key(to), now == null ? null : key(now))) {
                job.unchanged = true;
                return;
            }
            if (to != null) {
                final String parent = key(to);
                final String parentNode = Objects.requireNonNull(nodes.get(parent));
                piece(
                        job,
                        Kind.OTHER,
                        self,
                        at,
                        "sub:" + parent + "|" + self,
                        null,
                        item -> new GitHubGraphQl.ItemChange.AddSub(parentNode, at, now != null));
            } else {
                final String parent = key(Objects.requireNonNull(now));
                final @Nullable String parentNode = nodes.get(parent);
                if (parentNode == null) {
                    record(job, Outcomes.Result.failed(missing(now)));
                    return;
                }
                piece(
                        job,
                        Kind.OTHER,
                        self,
                        at,
                        "sub:" + parent + "|" + self,
                        null,
                        item -> new GitHubGraphQl.ItemChange.RemoveSub(parentNode, at));
            }
        }

        private void children(
                final Job job,
                final Issue issue,
                final String self,
                final String at,
                final Command.SetChildren set) {
            final List<IssueRef> wanted =
                    wanted(issue.children(), refs(job.batch, set.children()), Executor::key);
            final List<String> was = issue.children().stream().map(Executor::key).toList();
            final List<String> want = wanted.stream().map(Executor::key).toList();
            final boolean ordered = set.children() instanceof Members.Exactly<IssueId>;
            if (ordered ? was.equals(want) : new HashSet<>(was).equals(new HashSet<>(want))) {
                job.unchanged = true;
                return;
            }
            for (final String child : was) {
                if (!want.contains(child)) {
                    final @Nullable String node = nodes.get(child);
                    if (node == null) {
                        record(job, Outcomes.Result.failed(missing(new IssueRef(child))));
                        return;
                    }
                    piece(
                            job,
                            Kind.OTHER,
                            self,
                            at,
                            "sub:" + self + "|" + child,
                            null,
                            item -> new GitHubGraphQl.ItemChange.RemoveSub(at, node));
                }
            }
            final List<String> order = new ArrayList<>();
            for (final String child : was) {
                if (want.contains(child)) {
                    order.add(child);
                }
            }
            for (final IssueRef child : wanted) {
                final String key = key(child);
                if (was.contains(key)) {
                    continue;
                }
                final String node = Objects.requireNonNull(nodes.get(key));
                final @Nullable Issue held = now.get(key);
                final boolean elsewhere =
                        held != null
                                && held.parent() != null
                                && !key(Objects.requireNonNull(held.parent())).equals(self);
                piece(
                        job,
                        Kind.OTHER,
                        self,
                        at,
                        "sub:" + self + "|" + key,
                        null,
                        item -> new GitHubGraphQl.ItemChange.AddSub(at, node, elsewhere));
                order.add(key);
            }
            if (!ordered) {
                return;
            }
            // GitHub appends a sub-issue it adds, so each one out of place is put after the one
            // before it, the first before the one that leads now.
            for (int index = 0; index < want.size(); index++) {
                final String child = want.get(index);
                if (order.get(index).equals(child)) {
                    continue;
                }
                final String node = Objects.requireNonNull(nodes.get(child));
                final @Nullable String after = index == 0 ? null : nodes.get(want.get(index - 1));
                final @Nullable String before = index == 0 ? nodes.get(order.getFirst()) : null;
                piece(
                        job,
                        Kind.OTHER,
                        self,
                        at,
                        "sub:" + self + "|" + child,
                        null,
                        item -> new GitHubGraphQl.ItemChange.SubOrder(at, node, after, before));
                order.remove(child);
                order.add(index, child);
            }
        }

        private void blockers(
                final Job job,
                final Issue issue,
                final String self,
                final String at,
                final Command.SetBlockers set) {
            final List<IssueRef> wanted =
                    wanted(issue.blockedBy(), refs(job.batch, set.blockedBy()), Executor::key);
            final List<String> was = issue.blockedBy().stream().map(Executor::key).toList();
            final List<String> want = wanted.stream().map(Executor::key).toList();
            if (new HashSet<>(was).equals(new HashSet<>(want))) {
                job.unchanged = true;
                return;
            }
            for (final String blocker : was) {
                if (!want.contains(blocker)) {
                    final @Nullable String node = nodes.get(blocker);
                    if (node == null) {
                        record(job, Outcomes.Result.failed(missing(new IssueRef(blocker))));
                        return;
                    }
                    piece(
                            job,
                            Kind.OTHER,
                            self,
                            at,
                            "block:" + self + "|" + blocker,
                            null,
                            item -> new GitHubGraphQl.ItemChange.RemoveBlocker(at, node));
                }
            }
            for (final String blocker : want) {
                if (!was.contains(blocker)) {
                    final String node = Objects.requireNonNull(nodes.get(blocker));
                    piece(
                            job,
                            Kind.OTHER,
                            self,
                            at,
                            "block:" + self + "|" + blocker,
                            null,
                            item -> new GitHubGraphQl.ItemChange.AddBlocker(at, node));
                }
            }
        }

        /** A change of the issue's item, the issue put on the board first where it is not. */
        private void onItem(
                final Job job,
                final Issue issue,
                final String self,
                final String at,
                final String key,
                final Function<String, GitHubGraphQl.ItemChange> make) {
            if (!issue.onBoard() && !items.containsKey(self)) {
                add(job, self, at);
            }
            piece(
                    job,
                    Kind.ITEM,
                    self,
                    at,
                    key,
                    null,
                    item -> make.apply(Objects.requireNonNull(item)));
        }

        private void add(final Job job, final String self, final String at) {
            piece(
                    job,
                    Kind.ADD,
                    self,
                    at,
                    "add:" + self,
                    null,
                    item -> new GitHubGraphQl.ItemChange.AddToBoard(at));
        }

        private void piece(
                final Job job,
                final Kind kind,
                final String issue,
                final String node,
                final String key,
                final @Nullable String text,
                final Function<@Nullable String, GitHubGraphQl.ItemChange> make) {
            pieces.add(new Piece(job, kind, issue, node, key, text, make));
        }

        private void update(final Job job, final IssueRef ref, final RestPart part) {
            updated.putIfAbsent(key(ref), ref);
            updates.computeIfAbsent(key(ref), key -> new ArrayList<>()).add(part);
        }

        /** One REST update per issue, carrying what the batches still being written want. */
        private void sendUpdates() {
            for (final Map.Entry<String, List<RestPart>> entry : updates.entrySet()) {
                final List<RestPart> live =
                        entry.getValue().stream()
                                .filter(part -> !stopped[part.job().batch])
                                .toList();
                if (live.isEmpty()) {
                    continue;
                }
                IssuesUpdateRequest.@Nullable StateEnum state = null;
                IssuesUpdateRequest.@Nullable StateReasonEnum reason = null;
                @Nullable List<String> labels = null;
                @Nullable List<String> assignees = null;
                @Nullable String type = null;
                // The batches' wishes for one issue merge; a later one of the same part wins.
                for (final RestPart part : live) {
                    if (part.state() != null) {
                        state = part.state();
                        reason = part.reason();
                    }
                    labels = part.labels() != null ? part.labels() : labels;
                    assignees = part.assignees() != null ? part.assignees() : assignees;
                    type = part.type() != null ? part.type() : type;
                }
                final Map<String, String> own = new LinkedHashMap<>();
                for (final RestPart part : live) {
                    own.putAll(ownFields.getOrDefault(part.job(), Map.of()));
                }
                final References.Issue issue =
                        References.issue(
                                Objects.requireNonNull(updated.get(entry.getKey())).value());
                Outcomes.Result result;
                try {
                    // GitHub replaces every issue field value the issue holds: the values it
                    // holds go back with the ones set.
                    final @Nullable List<IssuesUpdateRequestIssueFieldValuesInner> values =
                            own.isEmpty() ? null : ownValues(entry.getKey(), issue, own);
                    final IssuesUpdateRequest request =
                            request(state, reason, labels, assignees, type, values);
                    final IssuesUpdate200Response answer =
                            pace.write(
                                    call,
                                    () ->
                                            pace.writing(call, 1)
                                                    .rest()
                                                    .updateIssue(
                                                            call.token(),
                                                            issue.owner(),
                                                            issue.repository(),
                                                            issue.number(),
                                                            request),
                                    0);
                    result = Outcomes.Result.saved(null);
                    restSaved.put(
                            entry.getKey(),
                            new RestPart(
                                    live.getFirst().job(), state, reason, labels, assignees, type));
                    if (!own.isEmpty() && !ownLaid.containsKey(entry.getKey())) {
                        final @Nullable List<Cached.Own> answered = answered(issue, answer);
                        if (answered == null) {
                            ownSet.add(entry.getKey());
                        } else {
                            ownLaid.put(entry.getKey(), answered);
                        }
                    }
                } catch (final RuntimeException e) {
                    result =
                            Outcomes.thrown(
                                    e, live.size() == 1 ? live.getFirst().job().part() : null);
                }
                wrote |=
                        result.kind() == Outcomes.Kind.SAVED
                                || result.kind() == Outcomes.Kind.UNKNOWN;
                for (final RestPart part : live) {
                    record(part.job(), result);
                }
            }
        }

        /** The GraphQL changes of all batches, round after round, each round one client call. */
        private void sendPieces() {
            final List<Piece> pending = new ArrayList<>(pieces);
            while (!pending.isEmpty()) {
                final Map<String, Group> groups = new LinkedHashMap<>();
                final List<Piece> sent = new ArrayList<>();
                for (final Piece piece : List.copyOf(pending)) {
                    if (stopped[piece.job().batch]) {
                        pending.remove(piece);
                        continue;
                    }
                    if (piece.kind() == Kind.ITEM && !items.containsKey(piece.issue())) {
                        if (!adding(pending, piece.issue())) {
                            // Its issue did not reach the board: nothing to set it on.
                            pending.remove(piece);
                        }
                        continue;
                    }
                    final @Nullable Group group = groups.get(piece.key());
                    if (group == null) {
                        final Group first = new Group(piece.key());
                        first.add(piece);
                        groups.put(piece.key(), first);
                    } else if (group.takes(piece)) {
                        group.add(piece);
                    } else {
                        // GitHub takes one change of a target in a request: this one waits.
                        continue;
                    }
                    sent.add(piece);
                }
                if (groups.isEmpty()) {
                    break;
                }
                pending.removeAll(sent);
                send(List.copyOf(groups.values()));
            }
        }

        /**
         * Keeps the item a change read back for its issue when it is the latest read back, by
         * GitHub's times rather than the order of the answers.
         */
        private void keep(final String issue, final GitHubGraphQl.@Nullable ProjectItem item) {
            final GitHubGraphQl.@Nullable BoardIssue of = item == null ? null : item.issue();
            if (item == null || of == null || !of.id().equals(nodes.get(issue))) {
                // Not the issue's own item: it is read back by name.
                return;
            }
            final GitHubGraphQl.@Nullable ProjectItem held = backItems.get(issue);
            if (held == null || !time(held).isAfter(time(item))) {
                backItems.put(issue, item);
            }
        }

        private static Instant time(final GitHubGraphQl.ProjectItem item) {
            Instant newest = Objects.requireNonNull(item.issue()).updatedAt();
            for (final GitHubGraphQl.ItemValue value : item.values()) {
                final @Nullable Instant at = value.updatedAt();
                if (at != null && at.isAfter(newest)) {
                    newest = at;
                }
            }
            return newest;
        }

        /**
         * The chain each group's change goes in: its issue's own, joined with those of the issues
         * its change names that change in the same round.
         */
        private List<String> chains(
                final List<Group> groups, final List<GitHubGraphQl.ItemChange> asked) {
            final Map<String, String> keyOf = new HashMap<>();
            nodes.forEach((key, node) -> keyOf.put(node, key));
            items.forEach((key, item) -> keyOf.put(item, key));
            final Map<String, String> joined = new HashMap<>();
            for (int at = 0; at < groups.size(); at++) {
                final String own = groups.get(at).pieces.getFirst().issue();
                for (final String id : namedBy(asked.get(at))) {
                    final @Nullable String other = keyOf.get(id);
                    if (other != null) {
                        final String one = root(joined, own);
                        final String two = root(joined, other);
                        if (!one.equals(two)) {
                            joined.put(two, one);
                        }
                    }
                }
            }
            final List<String> chains = new ArrayList<>();
            for (final Group group : groups) {
                chains.add(root(joined, group.pieces.getFirst().issue()));
            }
            return chains;
        }

        private static String root(final Map<String, String> joined, final String key) {
            String at = key;
            for (@Nullable String up = joined.get(at); up != null; up = joined.get(at)) {
                at = up;
            }
            return at;
        }

        /** One change's outcome as its part of the side-by-side mutations answered it. */
        private Outcomes.Result result(
                final SideBySideChanges.Sent answer, final @Nullable Part part) {
            final @Nullable RuntimeException thrown = answer.thrown();
            if (thrown != null) {
                return Outcomes.thrown(thrown, part);
            }
            final org.fuin.porelo.forge.github.Batch.@Nullable Outcome<String> outcome =
                    answer.outcome();
            final org.fuin.porelo.forge.github.@Nullable Batch<String> batch = answer.batch();
            if (outcome == null || batch == null) {
                // A part stopped before sending, or answered by another count of parts.
                return outcome != null && outcome.isNotSent()
                        ? Outcomes.Result.NOT_SENT
                        : Outcomes.Result.UNKNOWN;
            }
            // The batch names GitHub's wait or the client's own minute; the pace may hold longer.
            return Outcomes.of(outcome, pace.writesHeld(call), part);
        }

        private static boolean adding(final List<Piece> pending, final String issue) {
            return pending.stream()
                    .anyMatch(piece -> piece.kind() == Kind.ADD && piece.issue().equals(issue));
        }

        private void send(final List<Group> groups) {
            final List<GitHubGraphQl.ItemChange> changes = new ArrayList<>();
            boolean creates = false;
            for (final Group group : groups) {
                final Piece first = group.pieces.getFirst();
                final GitHubGraphQl.ItemChange change =
                        switch (first.kind()) {
                            case TITLE, BODY ->
                                    new GitHubGraphQl.ItemChange.Text(
                                            first.node(), group.title, group.body);
                            case ITEM -> first.make().apply(items.get(first.issue()));
                            case ADD, OTHER -> first.make().apply(null);
                        };
                creates |= change instanceof GitHubGraphQl.ItemChange.Comment;
                changes.add(change);
            }
            final List<GitHubGraphQl.ItemChange> asked = List.copyOf(changes);
            // A change that names another issue (a rank after it, a sub-issue, a blocker) depends
            // on that issue's changes: the two go as one chain, in their order; every other
            // issue's changes still go side by side.
            final List<String> issues = chains(groups, asked);
            // Each issue's changes stay together and in order; the issues go side by side. A round
            // without a comment reads its items back with its mutation, so nothing is read after.
            final Instant now = pace.now();
            for (final Group group : groups) {
                group.pieces.forEach(piece -> piece.job().sent = now);
            }
            final List<SideBySideChanges.Sent> answers =
                    new ArrayList<>(sent(issues, asked, creates));
            for (int at = 0; at < groups.size(); at++) {
                final SideBySideChanges.Sent answer = answers.get(at);
                keep(groups.get(at).pieces.getFirst().issue(), answer.item());
                for (final Piece piece : groups.get(at).pieces) {
                    final Outcomes.Result result =
                            settled(asked.get(at), result(answer, piece.job().part()));
                    wrote |=
                            result.kind() == Outcomes.Kind.SAVED
                                    || result.kind() == Outcomes.Kind.UNKNOWN;
                    if (result.kind() == Outcomes.Kind.UNKNOWN) {
                        // Its item read back before this change may miss it.
                        uncertain.add(piece.issue());
                    }
                    final @Nullable String value = result.value();
                    if (result.kind() == Outcomes.Kind.SAVED && value != null && !value.isBlank()) {
                        if (piece.kind() == Kind.ADD) {
                            items.put(piece.issue(), value);
                            added.add(piece.issue());
                        } else if (piece.job().command instanceof Command.AddComment) {
                            pace.name(value);
                            piece.job().comment = new CommentRef(value);
                        }
                    }
                    if (creates
                            && result.kind() == Outcomes.Kind.SAVED
                            && !(piece.job().command instanceof Command.AddComment)) {
                        // Read back by an earlier round, its item is older than this change.
                        backItems.remove(piece.issue());
                    }
                    record(piece.job(), result);
                }
            }
        }

        /**
         * {@return the outcome of a change sent once more: a link GitHub refuses as already there
         * is the one the first send made, which a read that lags did not show}
         */
        private Outcomes.Result settled(
                final GitHubGraphQl.ItemChange change, final Outcomes.Result result) {
            final boolean links =
                    change instanceof GitHubGraphQl.ItemChange.AddBlocker
                            || change instanceof GitHubGraphQl.ItemChange.AddSub;
            return settling
                            && links
                            && result.failure() instanceof Failure.Refused refused
                            && ALREADY_LINKED.matcher(refused.message()).find()
                    ? Outcomes.Result.saved(null)
                    : result;
        }

        /** Logs why a command's part failed or is not known, the token never. */
        private void told(final Job job, final Outcomes.Result result) {
            final @Nullable Failure failure = result.failure();
            final @Nullable String why =
                    result.kind() == Outcomes.Kind.UNKNOWN
                            ? Objects.requireNonNullElse(result.cause(), "no answer to name it")
                            : result.kind() == Outcomes.Kind.FAILED && failure != null
                                    ? failure.getClass().getSimpleName() + ": " + failure.message()
                                    : null;
            if (why != null) {
                final String kind = result.kind().name().toLowerCase(Locale.ROOT);
                pace.lines()
                        .line(
                                ("github write: "
                                                + batches.get(job.batch).id().value()
                                                + "/"
                                                + job.command.id().value()
                                                + " "
                                                + kind
                                                + ": "
                                                + why)
                                        .replace(call.token(), "<token>"),
                                "github write: a command "
                                        + kind
                                        + (failure == null
                                                ? ""
                                                : ": " + failure.getClass().getSimpleName()));
            }
        }

        /**
         * {@return the organization issue field values an issue's update sends: from the cache's
         * definitions and values when it holds the issue, else as GitHub answers them}
         */
        private List<IssuesUpdateRequestIssueFieldValuesInner> ownValues(
                final String key, final References.Issue issue, final Map<String, String> own) {
            final @Nullable Cache held = cache;
            final @Nullable String node = nodes.get(key);
            final Cached.@Nullable Issue cached =
                    held == null || node == null ? null : held.issue(node);
            if (held != null && cached != null && issue.owner().equals(owner)) {
                final IssueFieldValues.@Nullable Values values =
                        IssueFieldValues.values(held.issueFields(), cached.own(), own);
                if (values == null) {
                    throw org.fuin.porelo.issues.api.ForgeIssuesRefused.refused(
                            own.keySet().stream().sorted().findFirst().orElse(""), null);
                }
                ownLaid.put(key, values.holds());
                return values.sent();
            }
            return IssueFieldUpdates.fieldValues(
                    issueFields(issue.owner()),
                    pace.read(
                            call,
                            () ->
                                    call.rest()
                                            .issue(
                                                    call.token(),
                                                    issue.owner(),
                                                    issue.repository(),
                                                    issue.number())),
                    own);
        }

        /**
         * {@return the organization's field values an update's answer shows; null when it shows
         * none} An issue made in this run enters the cache with them: without them each right read
         * of the same second would count as one that lags behind the write.
         */
        private @Nullable List<Cached.Own> answered(
                final References.Issue issue, final IssuesUpdate200Response answer) {
            final @Nullable Cache held = cache;
            if (held == null || !issue.owner().equals(owner)) {
                return null;
            }
            final List<Cached.Own> own =
                    CacheParts.own(answer.issueFieldValues(), held.issueFields());
            return own.isEmpty() ? null : own;
        }

        /** {@return a value as an organization issue field's update takes it; null for none} */
        private static @Nullable String ownText(final @Nullable FieldValue value) {
            return switch (value) {
                case null -> "";
                case FieldValue.Text text -> text.value();
                case FieldValue.Number number -> number.value().toPlainString();
                case FieldValue.Option option -> option.name();
                case FieldValue.Date date -> null;
                case FieldValue.Iteration iteration -> null;
            };
        }

        /** Sends changes side by side, read back with their mutation unless one makes a comment. */
        private List<SideBySideChanges.Sent> sent(
                final List<String> issues,
                final List<GitHubGraphQl.ItemChange> asked,
                final boolean creates) {
            if (creates) {
                return SideBySideChanges.send(call, pace, fields.projectId(), issues, asked);
            }
            return SideBySideChanges.sendReadBack(call, pace, fields.projectId(), issues, asked)
                    .sent();
        }

        /** Comments on issues nothing else read, and the label list changes, one request each. */
        private void sendRest() {
            for (final Job job : rest) {
                if (stopped[job.batch]) {
                    continue;
                }
                Outcomes.Result result;
                try {
                    result = restWrite(job);
                } catch (final RuntimeException e) {
                    result = Outcomes.thrown(e, null);
                }
                record(job, result);
            }
        }

        private Outcomes.Result restWrite(final Job job) {
            switch (job.command) {
                case Command.AddComment comment -> {
                    job.sent = pace.now();
                    try {
                        return took(job, sendComment(job, comment));
                    } catch (final GitHubException e) {
                        if (e.kind() != FailureKind.NOT_FOUND) {
                            throw e;
                        }
                        // GitHub's words name nothing; the issue is gone, or in another repository.
                        return Outcomes.Result.failed(
                                missing(Objects.requireNonNull(ref(job.batch, comment.issue()))));
                    }
                }
                case Command.CreateLabel label -> {
                    final References.Repository at =
                            Objects.requireNonNull(repository(label.scope()));
                    pace.write(
                            call,
                            () ->
                                    pace.writing(call, 1)
                                            .rest()
                                            .createLabel(
                                                    call.token(),
                                                    at.owner(),
                                                    at.name(),
                                                    new IssuesCreateLabelRequest(
                                                            label.label().name(),
                                                            label.label().color(),
                                                            label.label().description())),
                            0);
                    return Outcomes.Result.saved(null);
                }
                case Command.UpdateLabel label -> {
                    final References.Repository at =
                            Objects.requireNonNull(repository(label.scope()));
                    pace.write(
                            call,
                            () ->
                                    pace.writing(call, 1)
                                            .rest()
                                            .updateLabel(
                                                    call.token(),
                                                    at.owner(),
                                                    at.name(),
                                                    label.name(),
                                                    new IssuesUpdateLabelRequest(
                                                            label.edit().name(),
                                                            label.edit().color(),
                                                            label.edit().description(),
                                                            null)),
                            0);
                    return Outcomes.Result.saved(null);
                }
                case Command.DeleteLabel label -> {
                    final References.Repository at =
                            Objects.requireNonNull(repository(label.scope()));
                    pace.write(
                            call,
                            () -> {
                                pace.writing(call, 1)
                                        .rest()
                                        .deleteLabel(
                                                call.token(), at.owner(), at.name(), label.name());
                                return Boolean.TRUE;
                            },
                            0);
                    return Outcomes.Result.saved(null);
                }
                default -> throw new IllegalStateException("No REST write for " + job.command);
            }
        }

        private IssueComment sendComment(final Job job, final Command.AddComment comment) {
            final References.Issue issue = commented(job, comment);
            return pace.write(
                    call,
                    () ->
                            pace.writing(call, 1)
                                    .rest()
                                    .createIssueComment(
                                            call.token(),
                                            issue.owner(),
                                            issue.repository(),
                                            issue.number(),
                                            new IssuesUpdateCommentRequest(comment.text())),
                    1);
        }

        private References.Issue commented(final Job job, final Command.AddComment comment) {
            return References.issue(
                    Objects.requireNonNull(ref(job.batch, comment.issue())).value());
        }

        /** Takes a comment as the one a command made. */
        private Outcomes.Result took(final Job job, final IssueComment made) {
            final String name = named(made);
            if (!name.isEmpty()) {
                pace.name(name);
                job.comment = new CommentRef(name);
            }
            return Outcomes.Result.saved(null);
        }

        private static String named(final IssueComment made) {
            final @Nullable String node = made.nodeId();
            final @Nullable Long id = made.id();
            return node != null && !node.isBlank() ? node : id != null ? String.valueOf(id) : "";
        }

        /** Keeps a part's outcome; a part that did not stand stops its batch. */
        private void record(final Job job, final Outcomes.Result result) {
            job.parts.add(result);
            told(job, result);
            if (result.kind() == Outcomes.Kind.SAVED || result.kind() == Outcomes.Kind.UNKNOWN) {
                // What the command names may have changed: a saved change is laid into the cache,
                // an unknown one read again; a refused or unsent one neither.
                final Set<String> into = result.kind() == Outcomes.Kind.SAVED ? changed : uncertain;
                if (job.command instanceof Command.CreateIssue create) {
                    final @Nullable Created made = created.get(local(job.batch, create.as()));
                    if (made != null) {
                        into.add(key(made.ref()));
                    }
                }
                for (final IssueId id : mentioned(job.command)) {
                    final @Nullable IssueRef ref = ref(job.batch, id);
                    if (ref != null) {
                        into.add(key(ref));
                    }
                }
            }
            if (result.kind() != Outcomes.Kind.SAVED) {
                stopped[job.batch] = true;
            }
        }

        // ---------------------------------------------------------------- the answer

        /**
         * Lays into the cache what GitHub saved, from the commands and GitHub's answers, and
         * answers the issues touched as the cache then holds them; an issue a write left unclear is
         * marked to be read again and answered as it stood before.
         */
        private Map<String, Issue> laid(final Cache held) {
            // An issue made is held before its item is laid, which the cache takes of none other.
            for (int b = 0; b < batches.size(); b++) {
                for (final Job job : jobs.get(b)) {
                    if (job.command instanceof Command.CreateIssue) {
                        lay(held, b, job);
                    }
                }
            }
            // An item a mutation answered with may predate a link the run set: items first.
            for (final boolean items : new boolean[] {true, false}) {
                for (int b = 0; b < batches.size(); b++) {
                    for (final Job job : jobs.get(b)) {
                        if (!(job.command instanceof Command.CreateIssue)
                                && onItem(job.command) == items) {
                            lay(held, b, job);
                        }
                    }
                }
            }
            restSaved.forEach(
                    (key, part) -> {
                        final @Nullable String node = nodes.get(key);
                        if (node == null) {
                            return;
                        }
                        final IssuesUpdateRequest.@Nullable StateEnum state = part.state();
                        final IssuesUpdateRequest.@Nullable StateReasonEnum reason = part.reason();
                        held.layRest(
                                node,
                                state == null ? null : state.getValue(),
                                reason == null ? null : reason.getValue(),
                                part.labels(),
                                part.assignees(),
                                part.type());
                        final @Nullable List<Cached.Own> ownNow = ownLaid.get(key);
                        if (ownNow != null) {
                            held.layOwn(node, ownNow);
                        }
                        if (ownSet.contains(key)) {
                            // Its organization field values are as GitHub replaced them: read
                            // again.
                            marks.add(node);
                            untold.add(key);
                        }
                    });
            for (final String key : uncertain) {
                final @Nullable String node = nodes.get(key);
                if (node != null) {
                    marks.add(node);
                }
            }
            // After every lay, since a lay of the issue takes an earlier mark away.
            marks.forEach(held::markReadAgain);
            final Map<String, Issue> back = new HashMap<>(reread);
            reread.forEach(
                    (key, issue) -> {
                        final @Nullable String node = nodes.get(key);
                        if (node != null) {
                            // Answered as read; the cache takes it whole at its next refresh.
                            held.markReadAgain(node);
                        }
                    });
            final List<IssueRef> unheld = new ArrayList<>();
            final Set<String> onlyLeft = onlyParentsLeft();
            for (int b = 0; b < batches.size(); b++) {
                for (final IssueRef ref : touched(b)) {
                    final String key = key(ref);
                    final @Nullable String node = nodes.get(key);
                    if (reread.containsKey(key)) {
                        continue;
                    }
                    final @Nullable Issue issue = node == null ? null : held.answer(node);
                    if (issue != null && untold.contains(key)) {
                        // The copy is from before the write: the caller reads the issue anew.
                        continue;
                    }
                    if (issue != null) {
                        back.put(key, issue);
                    } else if (!back.containsKey(key) && !onlyLeft.contains(key)) {
                        unheld.add(ref);
                    }
                }
            }
            if (!unheld.isEmpty() && wrote) {
                // An issue outside the cache's repositories: read by name, as nothing else holds
                // it.
                try {
                    final List<BoardIssueReads.@Nullable Placed> placed =
                            reads.readBack(
                                    call, fields, unheld.stream().map(IssueRef::value).toList());
                    for (int at = 0; at < placed.size(); at++) {
                        final BoardIssueReads.@Nullable Placed one = placed.get(at);
                        if (one != null) {
                            back.put(
                                    key(unheld.get(at)),
                                    IssueModel.of(
                                            cache.linksAsHeld(one.issue()),
                                            one.itemId() != null,
                                            board));
                        }
                    }
                } catch (final RuntimeException e) {
                    // Left out of the answer: the caller reads it by name.
                }
            } else {
                for (final IssueRef ref : unheld) {
                    final @Nullable Issue before = now.get(key(ref));
                    if (before != null) {
                        back.put(key(ref), before);
                    }
                }
            }
            return back;
        }

        /**
         * Looks up each comment with an unclear answer, then reads once, together, every issue a
         * command with an unclear answer names: a command whose change stands is saved, one whose
         * change is missing is sent once more, and the batch goes on with what it had not sent;
         * what stays unclear is answered unknown and read again.
         */
        private void settle() {
            settling = true;
            final boolean commented = settleComments();
            final List<Job> unclear = new ArrayList<>();
            final Map<String, IssueRef> refs = new LinkedHashMap<>();
            for (int b = 0; b < batches.size(); b++) {
                if (results[b] != null) {
                    continue;
                }
                for (final Job job : jobs.get(b)) {
                    final @Nullable IssueRef ref =
                            job.command instanceof Command.OnIssue on ? ref(b, on.issue()) : null;
                    if (ref != null
                            && checkable(job.command)
                            && job.parts.stream()
                                    .anyMatch(r -> r.kind() == Outcomes.Kind.UNKNOWN)) {
                        unclear.add(job);
                        refs.put(key(ref), ref);
                    }
                }
            }
            if (unclear.isEmpty() && !commented) {
                return;
            }
            final List<IssueRef> asked = List.copyOf(refs.values());
            final List<BoardIssueReads.@Nullable Placed> placed;
            try {
                placed =
                        asked.isEmpty()
                                ? List.of()
                                : reads.readBack(
                                        call, fields, asked.stream().map(IssueRef::value).toList());
            } catch (final RuntimeException e) {
                // Not read: the commands stay unknown and their issues are read again.
                return;
            }
            for (int at = 0; at < placed.size(); at++) {
                final BoardIssueReads.@Nullable Placed one = placed.get(at);
                if (one != null) {
                    final String key = key(asked.get(at));
                    final Issue read =
                            IssueModel.of(
                                    cache.linksAsHeld(one.issue()), one.itemId() != null, board);
                    // A link a command names counts though the board shows its other end no more.
                    now.put(
                            key,
                            IssueModel.of(
                                    cache.linksAsHeld(one.issue(), mentionedBy(unclear)),
                                    one.itemId() != null,
                                    board));
                    reread.put(key, read);
                    final @Nullable String item = one.itemId();
                    if (item != null) {
                        items.put(key, item);
                    }
                    one.links().forEach(nodes::putIfAbsent);
                }
            }
            final List<Job> again = new ArrayList<>();
            for (final Job job : unclear) {
                final Command.OnIssue on = (Command.OnIssue) job.command;
                final @Nullable IssueRef ref = ref(job.batch, on.issue());
                final @Nullable Issue issue = ref == null ? null : now.get(key(ref));
                if (issue != null && stands(job.batch, job.command, issue)) {
                    job.parts.replaceAll(
                            r ->
                                    r.kind() == Outcomes.Kind.UNKNOWN
                                            ? Outcomes.Result.saved(r.value())
                                            : r);
                } else if (issue != null) {
                    again.add(job);
                }
            }
            pieces.clear();
            updates.clear();
            rest.clear();
            for (int b = 0; b < batches.size(); b++) {
                if (results[b] != null || !stopped[b]) {
                    continue;
                }
                final boolean blocked =
                        jobs.get(b).stream()
                                .filter(job -> !again.contains(job))
                                .anyMatch(
                                        job ->
                                                job.parts.stream()
                                                        .anyMatch(
                                                                r ->
                                                                        r.kind()
                                                                                != Outcomes.Kind
                                                                                        .SAVED));
                if (blocked) {
                    // Something of it failed or stays unclear: what it had not sent waits.
                    continue;
                }
                stopped[b] = false;
                for (final Job job : jobs.get(b)) {
                    if (again.contains(job)) {
                        job.parts.clear();
                    }
                    if (job.parts.isEmpty() && job.command instanceof Command.OnIssue on) {
                        final @Nullable IssueRef ref = ref(b, on.issue());
                        if (ref != null) {
                            // Written once more: GitHub's answer to it is newer than the read.
                            reread.remove(key(ref));
                        }
                    }
                    if (job.parts.isEmpty() && !(job.command instanceof Command.CreateIssue)) {
                        plan(job);
                    }
                }
            }
            sendUpdates();
            sendPieces();
            sendRest();
            uncertain.clear();
            for (int b = 0; b < batches.size(); b++) {
                for (final Job job : jobs.get(b)) {
                    if (job.parts.stream().anyMatch(r -> r.kind() == Outcomes.Kind.UNKNOWN)) {
                        for (final IssueId id : mentioned(job.command)) {
                            final @Nullable IssueRef ref = ref(b, id);
                            if (ref != null) {
                                uncertain.add(key(ref));
                            }
                        }
                    }
                }
            }
        }

        /**
         * Looks up the comments whose answer is unclear, each made at most once more.
         *
         * @return Whether one of them is known to stand now, so its batch may go on.
         */
        private boolean settleComments() {
            final List<Job> lost = new ArrayList<>();
            for (int b = 0; b < batches.size(); b++) {
                if (results[b] == null) {
                    for (final Job job : jobs.get(b)) {
                        if (job.command instanceof Command.AddComment && unclear(job)) {
                            lost.add(job);
                        }
                    }
                }
            }
            boolean made = false;
            for (int at = 0; at < lost.size(); at++) {
                final Job job = lost.get(at);
                final Command.AddComment comment = (Command.AddComment) job.command;
                final References.Issue issue = commented(job, comment);
                // Equal comments still unclear may each have made one of those found.
                final int equal =
                        (int)
                                lost.subList(at, lost.size()).stream()
                                        .filter(other -> equalComments(job, other))
                                        .count();
                final Outcomes.Result result =
                        lookedUp(
                                job,
                                job.parts.getFirst(),
                                equal,
                                () -> lookup.comments(call, issue, comment.text(), job.sent),
                                found -> pace.name(named(found)) ? took(job, found) : TAKEN,
                                Run::named,
                                () -> {
                                    try {
                                        return took(job, sendComment(job, comment));
                                    } catch (final RuntimeException e) {
                                        return Outcomes.thrown(e, null);
                                    }
                                });
                job.parts.clear();
                job.parts.add(result);
                made |= result.kind() == Outcomes.Kind.SAVED;
            }
            return made;
        }

        private boolean equalComments(final Job one, final Job other) {
            final Command.AddComment first = (Command.AddComment) one.command;
            final Command.AddComment second = (Command.AddComment) other.command;
            return first.text().equals(second.text())
                    && Objects.equals(
                            ref(one.batch, first.issue()), ref(other.batch, second.issue()));
        }

        private static boolean unclear(final Job job) {
            return job.parts.stream().anyMatch(part -> part.kind() == Outcomes.Kind.UNKNOWN);
        }

        /** {@return the keys of every issue the commands name} */
        private Set<String> mentionedBy(final List<Job> commands) {
            final Set<String> keys = new HashSet<>();
            for (final Job job : commands) {
                for (final IssueId id : mentioned(job.command)) {
                    final @Nullable IssueRef ref = ref(job.batch, id);
                    if (ref != null) {
                        keys.add(key(ref));
                    }
                }
            }
            return keys;
        }

        /**
         * {@return whether a read of its issue tells whether a command's change stands, or sending
         * it again does no harm, as with a rank}
         */
        private static boolean checkable(final Command command) {
            return command instanceof Command.SetTitle
                    || command instanceof Command.SetBody
                    || command instanceof Command.SetType
                    || command instanceof Command.Close
                    || command instanceof Command.Reopen
                    || command instanceof Command.SetLabels
                    || command instanceof Command.SetAssignees
                    || command instanceof Command.MoveTo
                    || command instanceof Command.SetField
                    || command instanceof Command.SetParent
                    || command instanceof Command.SetChildren
                    || command instanceof Command.SetBlockers
                    || command instanceof Command.PutOnBoard
                    || command instanceof Command.Rank;
        }

        /** {@return whether an issue as read shows a command's change} */
        private boolean stands(final int b, final Command command, final Issue issue) {
            return switch (command) {
                case Command.SetTitle title -> title.title().equals(issue.title());
                case Command.SetBody body -> body.body().equals(issue.body());
                case Command.SetType type -> type.type().equals(issue.type());
                case Command.Close ignored -> !issue.open();
                case Command.Reopen ignored -> issue.open();
                case Command.SetLabels labels -> holds(labels.labels(), issue.labels());
                case Command.SetAssignees assignees ->
                        holds(assignees.assignees(), issue.assignees());
                case Command.MoveTo move -> move.column().equals(issue.column());
                case Command.SetField set -> stands(set, issue);
                case Command.PutOnBoard ignored -> issue.onBoard();
                case Command.SetParent set -> {
                    final @Nullable IssueId wanted = set.parent();
                    final @Nullable IssueRef to = wanted == null ? null : ref(b, wanted);
                    final @Nullable IssueRef held = issue.parent();
                    yield Objects.equals(
                            to == null ? null : key(to), held == null ? null : key(held));
                }
                case Command.SetChildren set -> {
                    final List<String> held = issue.children().stream().map(Executor::key).toList();
                    final Members<IssueRef> wanted = refs(b, set.children());
                    yield wanted instanceof Members.Exactly<IssueRef> exactly
                            ? exactly.all().stream().map(Executor::key).toList().equals(held)
                            : holds(keys(wanted), held);
                }
                case Command.SetBlockers set ->
                        holds(
                                keys(refs(b, set.blockedBy())),
                                issue.blockedBy().stream().map(Executor::key).toList());
                // An issue's read does not tell its rank.
                default -> false;
            };
        }

        private static Members<String> keys(final Members<IssueRef> members) {
            return switch (members) {
                case Members.Exactly<IssueRef> exactly ->
                        new Members.Exactly<>(exactly.all().stream().map(Executor::key).toList());
                case Members.Changed<IssueRef> changed ->
                        new Members.Changed<>(
                                changed.added().stream().map(Executor::key).toList(),
                                changed.removed().stream().map(Executor::key).toList());
            };
        }

        /** {@return whether an issue as read holds the value a field was set to} */
        private boolean stands(final Command.SetField set, final Issue issue) {
            final @Nullable FieldValue value = set.value();
            if (set.field().equals(board.column())) {
                // The board's column is the issue's column, never one of its fields.
                return value instanceof FieldValue.Option option
                        ? option.name().equals(issue.column())
                        : value == null && issue.column() == null;
            }
            final @Nullable FieldValue held = issue.fields().get(set.field());
            if (value instanceof FieldValue.Number number
                    && held instanceof FieldValue.Number read) {
                return number.value().compareTo(read.value()) == 0;
            }
            return Objects.equals(value, held);
        }

        /** {@return whether the members a command set are those an issue holds, case aside} */
        private static boolean holds(final Members<String> wanted, final List<String> held) {
            final Set<String> holding = lowered(held);
            return switch (wanted) {
                case Members.Exactly<String> exactly -> lowered(exactly.all()).equals(holding);
                case Members.Changed<String> changed ->
                        holding.containsAll(lowered(changed.added()))
                                && lowered(changed.removed()).stream().noneMatch(holding::contains);
            };
        }

        private static Set<String> lowered(final List<String> names) {
            final Set<String> lower = new HashSet<>();
            names.forEach(name -> lower.add(name.toLowerCase(Locale.ROOT)));
            return lower;
        }

        /** {@return whether a command changes the issue's item, whose answer is laid} */
        private static boolean onItem(final Command command) {
            return command instanceof Command.MoveTo
                    || command instanceof Command.SetField
                    || command instanceof Command.PutOnBoard
                    || command instanceof Command.Rank;
        }

        /**
         * Lays into the cache what one command saved, when all of it was saved; a command saved in
         * part marks the issues it names to be read again.
         */
        private void lay(final Cache held, final int b, final Job job) {
            if (job.parts.isEmpty()) {
                return;
            }
            if (!job.parts.stream().allMatch(r -> r.kind() == Outcomes.Kind.SAVED)) {
                if (job.parts.stream().anyMatch(r -> r.kind() == Outcomes.Kind.SAVED)) {
                    // Part of it stands, and a link moves no time GitHub shows: read it again.
                    marks.addAll(nodes(b, mentioned(job.command)));
                }
                return;
            }
            final Command command = job.command;
            if (command instanceof Command.CreateIssue create) {
                final @Nullable Created made = created.get(local(b, create.as()));
                final org.fuin.porelo.forge.github.model.@Nullable Issue answer =
                        made == null ? null : madeAnswers.get(made.node());
                if (made != null && answer != null) {
                    final References.Issue at = References.issue(made.ref().value());
                    held.put(
                            CacheParts.of(
                                    answer, at.owner() + "/" + at.repository(), held.issueFields()),
                            null);
                }
                return;
            }
            if (!(command instanceof Command.OnIssue on)) {
                return;
            }
            final @Nullable String self = node(b, on.issue());
            if (self == null) {
                return;
            }
            switch (command) {
                case Command.SetTitle title -> held.layText(self, title.title(), null);
                case Command.SetBody body -> held.layText(self, null, body.body());
                case Command.SetParent parent -> {
                    final @Nullable IssueId to = parent.parent();
                    held.layParent(self, to == null ? null : node(b, to));
                }
                case Command.SetChildren set -> {
                    switch (set.children()) {
                        case Members.Exactly<IssueId> exactly -> {
                            final List<String> wantedNodes = nodes(b, exactly.all());
                            for (final String child : held.childrenOf(self)) {
                                if (!wantedNodes.contains(child)) {
                                    held.layParent(child, null);
                                }
                            }
                            wantedNodes.forEach(child -> held.layParent(child, self));
                            held.layChildren(self, wantedNodes);
                        }
                        case Members.Changed<IssueId> changed -> {
                            nodes(b, changed.removed()).forEach(c -> held.layParent(c, null));
                            nodes(b, changed.added()).forEach(c -> held.layParent(c, self));
                        }
                    }
                }
                case Command.SetBlockers set -> {
                    final Cached.@Nullable Issue issue = held.issue(self);
                    final List<String> blockers =
                            new ArrayList<>(issue == null ? List.of() : issue.blockedBy());
                    switch (set.blockedBy()) {
                        case Members.Exactly<IssueId> exactly -> {
                            blockers.clear();
                            blockers.addAll(nodes(b, exactly.all()));
                        }
                        case Members.Changed<IssueId> changed -> {
                            blockers.removeAll(nodes(b, changed.removed()));
                            for (final String added : nodes(b, changed.added())) {
                                if (!blockers.contains(added)) {
                                    blockers.add(added);
                                }
                            }
                        }
                    }
                    held.layBlockers(self, blockers);
                }
                case Command.MoveTo ignored -> layItem(held, b, on.issue(), self, command);
                case Command.SetField ignored -> layItem(held, b, on.issue(), self, command);
                case Command.PutOnBoard ignored -> layItem(held, b, on.issue(), self, command);
                case Command.Rank ignored -> layItem(held, b, on.issue(), self, command);
                default -> {
                    // The REST parts are laid merged after every command; a comment moves no
                    // version.
                }
            }
        }

        /**
         * Lays the value a command set from the command itself; {@return whether the cache then
         * holds what it wrote}
         */
        private boolean layValue(final Cache held, final String self, final Command command) {
            final ProjectFieldsRead.@Nullable Field field;
            final @Nullable FieldValue value;
            switch (command) {
                case Command.MoveTo move -> {
                    field = column(move.column());
                    value = new FieldValue.Option(move.column());
                }
                case Command.SetField set -> {
                    field = fields.field(set.field().value());
                    value = set.value();
                    if (field == null) {
                        // An organization's field, laid with the issue's update.
                        return true;
                    }
                }
                default -> {
                    return false;
                }
            }
            if (field == null) {
                return false;
            }
            final String id = field.id();
            return switch (value) {
                case null -> held.layValue(self, id, null);
                case FieldValue.Text text ->
                        held.layValue(
                                self, id, new Cached.Value(id, null, text.value(), null, null));
                case FieldValue.Number number ->
                        held.layValue(
                                self,
                                id,
                                new Cached.Value(
                                        id, null, null, number.value().doubleValue(), null));
                case FieldValue.Option option ->
                        held.layValue(
                                self,
                                id,
                                new Cached.Value(
                                        id,
                                        field.options().get(option.name()),
                                        option.name(),
                                        null,
                                        null));
                case FieldValue.Date date -> false;
                case FieldValue.Iteration iteration -> false;
            };
        }

        /** Lays the item a change answered with; an issue with none is read again. */
        private void layItem(
                final Cache held,
                final int b,
                final IssueId id,
                final String self,
                final Command command) {
            final @Nullable IssueRef ref = ref(b, id);
            final GitHubGraphQl.@Nullable ProjectItem item =
                    ref == null ? null : backItems.get(key(ref));
            final boolean put = ref != null && added.contains(key(ref));
            final GitHubGraphQl.@Nullable BoardIssue issue = item == null ? null : item.issue();
            if (item == null || issue == null) {
                if (put) {
                    held.placedUnanswered(self);
                }
                marks.add(self);
                if (ref != null && (put || !layValue(held, self, command))) {
                    untold.add(key(ref));
                }
                return;
            }
            final List<GitHubGraphQl.ItemValue> values =
                    HardRefresh.values(
                            call, pace, item.id(), item.values(), item.valuesPage(), null);
            held.layWritten(issue, CacheParts.item(item, values), call.web(), put);
        }

        /**
         * {@return whether an issue is of the organization whose definitions the cache holds: one
         * the batch makes is, as its repository is one of the project's}
         */
        private boolean projects(final IssueId issue) {
            return !(issue instanceof IssueRef ref)
                    || References.issue(ref.value()).owner().equals(owner);
        }

        /** {@return the node id of an issue a batch names; null when none is known} */
        private @Nullable String node(final int b, final IssueId id) {
            final @Nullable IssueRef ref = ref(b, id);
            return ref == null ? null : nodes.get(key(ref));
        }

        /** {@return the node ids of issues a batch names, those known} */
        private List<String> nodes(final int b, final List<IssueId> ids) {
            final List<String> known = new ArrayList<>();
            for (final IssueId id : ids) {
                final @Nullable String node = node(b, id);
                if (node != null) {
                    known.add(node);
                }
            }
            return known;
        }

        /** The issues a batch's commands named, those it made among them. */
        private List<IssueRef> touched(final int b) {
            final Map<String, IssueRef> named = new LinkedHashMap<>();
            for (final Job job : jobs.get(b)) {
                if (job.command instanceof Command.CreateIssue create) {
                    final @Nullable Created made = created.get(local(b, create.as()));
                    if (made != null) {
                        named.putIfAbsent(key(made.ref()), made.ref());
                    }
                    continue;
                }
                for (final IssueRef ref : named(b, job.command)) {
                    named.putIfAbsent(key(ref), ref);
                }
                if (job.command instanceof Command.SetChildren set) {
                    for (final IssueRef ref : parentsLeft(b, set)) {
                        named.putIfAbsent(key(ref), ref);
                    }
                }
            }
            return List.copyOf(named.values());
        }

        /** The issues a command names, and those it took a link from. */
        private List<IssueRef> named(final int b, final Command command) {
            final List<IssueRef> named = new ArrayList<>();
            for (final IssueId id : mentioned(command)) {
                final @Nullable IssueRef ref = ref(b, id);
                if (ref != null) {
                    named.add(ref);
                }
            }
            named.addAll(left(b, command));
            return named;
        }

        /**
         * The issues a command took a link from, as read before the write: a list's children or
         * blockers it set anew, and the parent an issue left. Their versions move with the write.
         */
        private List<IssueRef> left(final int b, final Command command) {
            if (!(command instanceof Command.OnIssue on)
                    || command instanceof Command.CreateIssue) {
                return List.of();
            }
            final @Nullable IssueRef self = ref(b, on.issue());
            final @Nullable Issue held = self == null ? null : now.get(key(self));
            if (held == null) {
                return List.of();
            }
            return switch (command) {
                case Command.SetChildren set
                        when set.children() instanceof Members.Exactly<IssueId> ->
                        held.children();
                case Command.SetBlockers set
                        when set.blockedBy() instanceof Members.Exactly<IssueId> ->
                        held.blockedBy();
                case Command.SetParent ignored -> {
                    final @Nullable IssueRef parent = held.parent();
                    yield parent == null ? List.of() : List.of(parent);
                }
                default -> List.of();
            };
        }

        /**
         * The parent each child a list takes left, as read before the write for the whole call, so
         * a child two batches move names the parent it had before the first; the list itself is
         * none. Its version moves with the write, and it is answered from the cache alone: one the
         * cache does not hold is left out, never read.
         */
        private List<IssueRef> parentsLeft(final int b, final Command.SetChildren set) {
            final @Nullable IssueRef self = ref(b, set.issue());
            final List<IssueId> joining =
                    switch (set.children()) {
                        case Members.Exactly<IssueId> exactly -> exactly.all();
                        case Members.Changed<IssueId> changed -> changed.added();
                    };
            final List<IssueRef> left = new ArrayList<>();
            for (final IssueId id : joining) {
                final @Nullable IssueRef child = ref(b, id);
                final @Nullable Issue before = child == null ? null : now.get(key(child));
                final @Nullable IssueRef parent = before == null ? null : before.parent();
                if (parent != null && (self == null || !key(parent).equals(key(self)))) {
                    left.add(parent);
                }
            }
            return left;
        }

        /**
         * {@return the keys of the parents the batches' lists took children from that no command
         * names nor took a link from: those are answered from the cache alone}
         */
        private Set<String> onlyParentsLeft() {
            final Set<String> left = new HashSet<>();
            final Set<String> otherwise = new HashSet<>();
            for (int b = 0; b < batches.size(); b++) {
                for (final Job job : jobs.get(b)) {
                    if (job.command instanceof Command.SetChildren set) {
                        parentsLeft(b, set).forEach(ref -> left.add(key(ref)));
                    }
                    named(b, job.command).forEach(ref -> otherwise.add(key(ref)));
                }
            }
            left.removeAll(otherwise);
            return left;
        }

        private List<BatchResult> answer(final Map<String, Issue> back) {
            final List<BatchResult> answer = new ArrayList<>();
            for (int b = 0; b < batches.size(); b++) {
                final @Nullable BatchResult decided = results[b];
                answer.add(decided != null ? decided : written(b, back));
            }
            return answer;
        }

        private BatchResult written(final int b, final Map<String, Issue> back) {
            final Batch batch = batches.get(b);
            final List<CommandResult> commands = new ArrayList<>();
            final Map<LocalId, IssueRef> made = new LinkedHashMap<>();
            final Map<CommandId, CommentRef> comments = new LinkedHashMap<>();
            boolean anything = false;
            CommandResult.@Nullable Failed first = null;
            for (final Job job : jobs.get(b)) {
                CommandResult result =
                        job.unchanged
                                ? new CommandResult.Unchanged(job.command.id())
                                : Outcomes.command(job.command.id(), job.parts);
                if (result instanceof CommandResult.Unknown unknown) {
                    result =
                            new CommandResult.Unknown(
                                    unknown.command(), unknown.why(), job.lookedUp, job.matches);
                }
                commands.add(result);
                anything |=
                        result instanceof CommandResult.Done
                                || result instanceof CommandResult.Partly
                                || result instanceof CommandResult.Unknown;
                if (first == null && result instanceof CommandResult.Failed failed) {
                    first = failed;
                }
                if (job.command instanceof Command.CreateIssue create
                        && result instanceof CommandResult.Done) {
                    final @Nullable Created one = created.get(local(b, create.as()));
                    if (one != null) {
                        made.put(create.as(), one.ref());
                    }
                }
                final @Nullable CommentRef comment = job.comment;
                if (comment != null) {
                    comments.put(job.command.id(), comment);
                }
            }
            if (!anything && first != null && first.why() instanceof Failure.RateLimited) {
                // Nothing of it stands, and all of it may be sent again after the wait.
                return new BatchResult.NotWritten(batch.id(), first.command(), first.why());
            }
            final List<Issue> issues = new ArrayList<>();
            for (final IssueRef ref : touched(b)) {
                final @Nullable Issue issue = back.get(key(ref));
                if (issue != null) {
                    issues.add(issue);
                }
            }
            return new BatchResult.Written(batch.id(), commands, made, comments, issues);
        }

        // ---------------------------------------------------------------- naming

        private @Nullable IssueRef ref(final int b, final IssueId id) {
            return switch (id) {
                case IssueRef ref -> ref;
                case LocalId local -> {
                    final @Nullable Created made = created.get(local(b, local));
                    yield made == null ? null : made.ref();
                }
            };
        }

        private @Nullable Issue model(final int b, final IssueId id) {
            return switch (id) {
                case IssueRef ref -> now.get(key(ref));
                case LocalId local -> {
                    final @Nullable Created made = created.get(local(b, local));
                    yield made == null ? null : now.getOrDefault(key(made.ref()), made.model());
                }
            };
        }

        private Members<IssueRef> refs(final int b, final Members<IssueId> members) {
            final Function<IssueId, IssueRef> to = id -> Objects.requireNonNull(ref(b, id));
            return switch (members) {
                case Members.Exactly<IssueId> exactly ->
                        new Members.Exactly<>(exactly.all().stream().map(to).toList());
                case Members.Changed<IssueId> changed ->
                        new Members.Changed<>(
                                changed.added().stream().map(to).toList(),
                                changed.removed().stream()
                                        .filter(id -> ref(b, id) != null)
                                        .map(to)
                                        .toList());
            };
        }

        private ProjectFieldsRead.@Nullable Field column(final String column) {
            final @Nullable FieldName name = board.column();
            if (name == null) {
                return null;
            }
            final ProjectFieldsRead.@Nullable Field field = fields.field(name.value());
            return field != null && field.options().containsKey(column) ? field : null;
        }

        private References.@Nullable Repository repository(final ScopeRef scope) {
            try {
                return References.repository(scope.value());
            } catch (final RuntimeException e) {
                return null;
            }
        }

        private String web() {
            return call.web().endsWith("/") ? call.web() : call.web() + "/";
        }

        private static String local(final int b, final LocalId local) {
            return b + " " + local.value();
        }
    }

    // -------------------------------------------------------------------- shared helpers

    /** Every issue a command names: the one it is on and those it links or ranks it by. */
    /**
     * {@return the references of every issue the batches' commands name}
     *
     * @param batches The batches.
     */
    static List<IssueRef> named(final List<Batch> batches) {
        final List<IssueRef> named = new ArrayList<>();
        for (final Batch batch : batches) {
            for (final Command command : batch.commands()) {
                for (final IssueId id : mentioned(command)) {
                    if (id instanceof IssueRef ref) {
                        named.add(ref);
                    }
                }
            }
        }
        return named;
    }

    private static List<IssueId> mentioned(final Command command) {
        final List<IssueId> named = new ArrayList<>();
        if (command instanceof Command.OnIssue on && !(command instanceof Command.CreateIssue)) {
            named.add(on.issue());
        }
        switch (command) {
            case Command.SetParent parent -> {
                final @Nullable IssueId to = parent.parent();
                if (to != null) {
                    named.add(to);
                }
            }
            case Command.SetChildren children -> named.addAll(members(children.children()));
            case Command.SetBlockers blockers -> named.addAll(members(blockers.blockedBy()));
            case Command.Rank rank -> {
                if (rank.position() instanceof Position.After after) {
                    named.add(after.issue());
                } else if (rank.position() instanceof Position.Before before) {
                    named.add(before.issue());
                }
            }
            default -> {
                // Names no other issue.
            }
        }
        return named;
    }

    private static List<IssueId> members(final Members<IssueId> members) {
        return switch (members) {
            case Members.Exactly<IssueId> exactly -> exactly.all();
            case Members.Changed<IssueId> changed -> {
                final List<IssueId> all = new ArrayList<>(changed.added());
                all.addAll(changed.removed());
                yield all;
            }
        };
    }

    /** The list a command wants, from the list read and what it adds or removes. */
    private static <T> List<T> wanted(
            final List<T> current, final Members<T> members, final Function<T, String> key) {
        return switch (members) {
            case Members.Exactly<T> exactly -> exactly.all();
            case Members.Changed<T> changed -> {
                final Set<String> gone = new HashSet<>();
                changed.removed().forEach(member -> gone.add(key.apply(member)));
                final List<T> all = new ArrayList<>();
                final Set<String> kept = new HashSet<>();
                for (final T member : current) {
                    if (!gone.contains(key.apply(member)) && kept.add(key.apply(member))) {
                        all.add(member);
                    }
                }
                for (final T member : changed.added()) {
                    if (kept.add(key.apply(member))) {
                        all.add(member);
                    }
                }
                yield all;
            }
        };
    }

    private static <T> boolean sameSet(
            final List<T> one, final List<T> other, final Function<T, String> key) {
        return new HashSet<>(one.stream().map(key).toList())
                .equals(new HashSet<>(other.stream().map(key).toList()));
    }

    private static boolean same(final IssueId one, final IssueId other) {
        return one instanceof IssueRef a && other instanceof IssueRef b
                ? key(a).equals(key(b))
                : one.equals(other);
    }

    private static boolean same(final @Nullable FieldValue one, final @Nullable FieldValue other) {
        if (one instanceof FieldValue.Number a && other instanceof FieldValue.Number b) {
            return a.value().compareTo(b.value()) == 0;
        }
        return Objects.equals(one, other);
    }

    private static GitHubGraphQl.ItemChange value(final GitHubGraphQl.FieldValue value) {
        return new GitHubGraphQl.ItemChange.Value(value);
    }

    private static IssuesUpdateRequest request(
            final IssuesUpdateRequest.@Nullable StateEnum state,
            final IssuesUpdateRequest.@Nullable StateReasonEnum reason,
            final @Nullable List<String> labels,
            final @Nullable List<String> assignees,
            final @Nullable String type,
            final @Nullable List<IssuesUpdateRequestIssueFieldValuesInner> values) {
        final @Nullable List<IssuesUpdateRequestAssigneesInner> logins =
                assignees == null
                        ? null
                        : assignees.stream()
                                .<IssuesUpdateRequestAssigneesInner>map(
                                        login ->
                                                new IssuesUpdateRequestAssigneesInnerOneOf(
                                                        login, null, null, null))
                                .toList();
        return new IssuesUpdateRequest(
                null,
                null,
                state,
                reason,
                null,
                null,
                labels,
                logins,
                values,
                type == null ? null : new IssuesUpdateRequestTypeOneOf(type, null, null, null));
    }

    private static @Nullable Part part(final Command command) {
        return command instanceof Command.Edit edit ? edit.part() : null;
    }

    private static Failure missing(final IssueRef ref) {
        return new Failure.NotFound(ref.value(), "GitHub shows no issue " + ref + ".");
    }

    private static Set<Part> own() {
        final Set<Part> all = new LinkedHashSet<>();
        for (final Part.Own part : Part.Own.values()) {
            if (part != Part.Own.RANK) {
                all.add(part);
            }
        }
        return all;
    }

    /** An issue's key: GitHub names owners and repositories in any case. */
    /** The issues and items a change names besides the one it changes. */
    private static List<String> namedBy(final GitHubGraphQl.ItemChange change) {
        final List<@Nullable String> named =
                switch (change) {
                    case GitHubGraphQl.ItemChange.Position position ->
                            java.util.Arrays.asList(position.afterItemId());
                    case GitHubGraphQl.ItemChange.AddSub add -> List.of(add.issueId(), add.subId());
                    case GitHubGraphQl.ItemChange.RemoveSub remove ->
                            List.of(remove.issueId(), remove.subId());
                    case GitHubGraphQl.ItemChange.AddBlocker add ->
                            List.of(add.issueId(), add.blockerId());
                    case GitHubGraphQl.ItemChange.RemoveBlocker remove ->
                            List.of(remove.issueId(), remove.blockerId());
                    case GitHubGraphQl.ItemChange.SubOrder order ->
                            java.util.Arrays.asList(
                                    order.parentId(),
                                    order.subId(),
                                    order.afterId(),
                                    order.beforeId());
                    default -> List.of();
                };
        final List<String> ids = new ArrayList<>();
        for (final @Nullable String id : named) {
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    /** Whether a change names an issue or item besides its own, whose changes it follows. */
    private static boolean namesAnother(final GitHubGraphQl.ItemChange change) {
        return switch (change) {
            case GitHubGraphQl.ItemChange.Position position -> position.afterItemId() != null;
            case GitHubGraphQl.ItemChange.AddSub add -> true;
            case GitHubGraphQl.ItemChange.RemoveSub remove -> true;
            case GitHubGraphQl.ItemChange.AddBlocker add -> true;
            case GitHubGraphQl.ItemChange.RemoveBlocker remove -> true;
            case GitHubGraphQl.ItemChange.SubOrder order -> true;
            default -> false;
        };
    }

    private static String key(final IssueRef ref) {
        return lower(ref.value());
    }

    private static String lower(final String text) {
        return text.toLowerCase(Locale.ROOT);
    }
}
