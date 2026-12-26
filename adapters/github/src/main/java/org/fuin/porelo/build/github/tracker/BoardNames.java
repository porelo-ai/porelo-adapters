package org.fuin.porelo.build.github.tracker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.build.github.issues.IssueNames;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.command.Position;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.jspecify.annotations.Nullable;

/**
 * The edge between a board's callers, who name an issue as {@link IssueNames} does, and the
 * adapter's inside, which knows GitHub's full names alone: every name of a call is turned here once
 * on its way in, and every name of an answer once on its way out.
 */
final class BoardNames {

    /**
     * What stands in an issue inside the adapter for the names given here: GitHub's full name is
     * not always one an issue takes, and a caller never sees this one.
     */
    static final String UNNAMED = "unnamed";

    private final IssueNames names;

    private final Cache cache;

    /**
     * Names the issues of a board.
     *
     * @param names The names people of the board use.
     * @param cache The board's cache, which knows how GitHub writes an issue's name and keeps the
     *     issues named.
     */
    BoardNames(final IssueNames names, final Cache cache) {
        this.names = names;
        this.cache = cache;
    }

    /** A name of a call that no issue of GitHub has. */
    private static final class NoSuchName extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String name;

        private NoSuchName(final IssueRef ref) {
            super(ref.value(), null, false, false);
            this.name = ref.value();
        }
    }

    // ---------------------------------------------------------------- on the way in

    /**
     * Returns GitHub's full name of an issue a call names.
     *
     * @param ref The name.
     * @return It, written as the cache holds it; null when no issue has that name.
     */
    @Nullable IssueRef full(final IssueRef ref) {
        final @Nullable String full = names.full(ref.value());
        return full == null ? null : new IssueRef(cache.asHeld(full));
    }

    /** A batch as GitHub's names say it, or why it is not written. */
    record Entered(@Nullable Batch batch, @Nullable BatchResult refused) {}

    /**
     * Turns the names of a batch into GitHub's full names.
     *
     * @param batch The batch.
     * @return It; refused when it names an issue by a name none has.
     */
    Entered entered(final Batch batch) {
        final List<Expectation> expectations = new ArrayList<>();
        try {
            for (final Expectation each : batch.expectations()) {
                expectations.add(new Expectation(in(each.issue()), each.seen(), each.parts()));
            }
        } catch (final NoSuchName e) {
            return new Entered(null, new BatchResult.NotWritten(batch.id(), null, missing(e.name)));
        }
        final List<Command> commands = new ArrayList<>();
        for (final Command each : batch.commands()) {
            try {
                commands.add(in(each));
            } catch (final NoSuchName e) {
                return new Entered(
                        null, new BatchResult.NotWritten(batch.id(), each.id(), missing(e.name)));
            }
        }
        return new Entered(new Batch(batch.id(), expectations, commands), null);
    }

    private static Failure missing(final String name) {
        return new Failure.NotFound(name, "GitHub shows no issue " + name + ".");
    }

    private IssueRef in(final IssueRef ref) {
        final @Nullable IssueRef full = full(ref);
        if (full == null) {
            throw new NoSuchName(ref);
        }
        return full;
    }

    private IssueId in(final IssueId id) {
        return switch (id) {
            case IssueRef ref -> in(ref);
            case LocalId local -> local;
        };
    }

    private Command in(final Command command) {
        return switch (command) {
            case Command.CreateIssue create -> create;
            case Command.SetTitle c -> new Command.SetTitle(c.id(), in(c.issue()), c.title());
            case Command.SetBody c -> new Command.SetBody(c.id(), in(c.issue()), c.body());
            case Command.SetType c -> new Command.SetType(c.id(), in(c.issue()), c.type());
            case Command.Close c -> new Command.Close(c.id(), in(c.issue()), c.reason());
            case Command.Reopen c -> new Command.Reopen(c.id(), in(c.issue()));
            case Command.SetAssignees c ->
                    new Command.SetAssignees(c.id(), in(c.issue()), c.assignees());
            case Command.SetLabels c -> new Command.SetLabels(c.id(), in(c.issue()), c.labels());
            case Command.SetParent c -> {
                final @Nullable IssueId parent = c.parent();
                yield new Command.SetParent(
                        c.id(), in(c.issue()), parent == null ? null : in(parent));
            }
            case Command.SetChildren c ->
                    new Command.SetChildren(c.id(), in(c.issue()), in(c.children()));
            case Command.SetBlockers c ->
                    new Command.SetBlockers(c.id(), in(c.issue()), in(c.blockedBy()));
            case Command.PutOnBoard c -> new Command.PutOnBoard(c.id(), in(c.issue()));
            case Command.MoveTo c -> new Command.MoveTo(c.id(), in(c.issue()), c.column());
            case Command.Rank c -> new Command.Rank(c.id(), in(c.issue()), in(c.position()));
            case Command.SetField c ->
                    new Command.SetField(c.id(), in(c.issue()), c.field(), c.value());
            case Command.AddComment c -> new Command.AddComment(c.id(), in(c.issue()), c.text());
            case Command.CreateLabel c -> c;
            case Command.UpdateLabel c -> c;
            case Command.DeleteLabel c -> c;
        };
    }

    private Members<IssueId> in(final Members<IssueId> members) {
        return switch (members) {
            case Members.Exactly<IssueId> exactly ->
                    new Members.Exactly<>(exactly.all().stream().map(each -> in(each)).toList());
            case Members.Changed<IssueId> changed ->
                    new Members.Changed<>(
                            changed.added().stream().map(each -> in(each)).toList(),
                            changed.removed().stream().map(each -> in(each)).toList());
        };
    }

    private Position in(final Position position) {
        return switch (position) {
            case Position.After after -> new Position.After(in(after.issue()));
            case Position.Before before -> new Position.Before(in(before.issue()));
            default -> position;
        };
    }

    // ---------------------------------------------------------------- on the way out

    BoardContent out(final BoardContent board) {
        return new BoardContent(issues(board.issues()), board.token());
    }

    UnlistedContent out(final UnlistedContent unlisted) {
        return new UnlistedContent(issues(unlisted.issues()), unlisted.failed());
    }

    Changes out(final Changes changes) {
        return new Changes(
                changes.token(),
                issues(changes.changed()),
                refs(changes.gone()),
                changes.whole(),
                changes.failed());
    }

    /**
     * Names the issues read by name.
     *
     * @param read What was read of the names that are one.
     * @param missing The names of the call that none has.
     * @return It.
     */
    IssueSet out(final IssueSet read, final List<IssueRef> missing) {
        final Map<IssueRef, Issue> issues = new LinkedHashMap<>();
        read.issues().forEach((ref, issue) -> issues.put(out(ref), out(issue)));
        final List<IssueRef> none = new ArrayList<>(refs(read.missing()));
        none.addAll(missing);
        return new IssueSet(issues, none);
    }

    BatchResult out(final BatchResult result) {
        return switch (result) {
            case BatchResult.Written written -> {
                final Map<LocalId, IssueRef> created = new LinkedHashMap<>();
                written.created().forEach((local, ref) -> created.put(local, out(ref)));
                yield new BatchResult.Written(
                        written.batch(),
                        written.commands().stream().map(this::out).toList(),
                        created,
                        written.comments(),
                        issues(written.issues()));
            }
            case BatchResult.Conflict conflict -> {
                final Map<IssueRef, Set<Part>> changed = new LinkedHashMap<>();
                conflict.changed().forEach((ref, parts) -> changed.put(out(ref), parts));
                yield new BatchResult.Conflict(
                        conflict.batch(), changed, issues(conflict.issues()));
            }
            case BatchResult.NotWritten none ->
                    new BatchResult.NotWritten(none.batch(), none.command(), out(none.why()));
        };
    }

    private CommandResult out(final CommandResult result) {
        return switch (result) {
            case CommandResult.Partly partly ->
                    new CommandResult.Partly(partly.command(), out(partly.why()));
            case CommandResult.Failed failed ->
                    new CommandResult.Failed(failed.command(), out(failed.why()));
            case CommandResult.Unknown unknown ->
                    new CommandResult.Unknown(
                            unknown.command(),
                            out(unknown.why()),
                            unknown.lookedUp(),
                            // An issue that may have been made, or a comment, which has no such
                            // name.
                            unknown.matches().stream()
                                    .map(each -> isIssue(each) ? names.reference(each) : each)
                                    .toList());
            case CommandResult.Done done -> done;
            case CommandResult.Unchanged unchanged -> unchanged;
            case CommandResult.NotSent notSent -> notSent;
        };
    }

    /** Names the issue GitHub does not show; every other failure names none. */
    private Failure out(final Failure failure) {
        if (failure instanceof Failure.NotFound none && isIssue(none.what())) {
            final String name = names.reference(none.what());
            return new Failure.NotFound(name, none.message().replace(none.what(), name));
        }
        return failure;
    }

    private static boolean isIssue(final String text) {
        try {
            References.issue(text);
            return true;
        } catch (final ForgeIssuesRefused e) {
            return false;
        }
    }

    private IssueRef out(final IssueRef full) {
        return new IssueRef(names.reference(full.value()));
    }

    private List<IssueRef> refs(final List<IssueRef> full) {
        return full.stream().map(this::out).toList();
    }

    private List<Issue> issues(final List<Issue> issues) {
        return issues.stream().map(this::out).toList();
    }

    private Issue out(final Issue issue) {
        return cache.named(issue, this::named);
    }

    private Issue named(final Issue i) {
        final String full = i.ref().value();
        final @Nullable IssueRef parent = i.parent();
        return new Issue(
                out(i.ref()),
                names.sortKey(full),
                names.shortName(full),
                names.mention(full),
                i.url(),
                i.scope(),
                i.version(),
                i.updated(),
                i.created(),
                i.author(),
                i.title(),
                i.body(),
                i.type(),
                i.open(),
                i.closed(),
                i.closeReason(),
                i.assignees(),
                i.labels(),
                parent == null ? null : out(parent),
                refs(i.children()),
                refs(i.blockedBy()),
                i.onBoard(),
                i.archived(),
                i.column(),
                i.movesTo(),
                i.fields(),
                i.fieldsSet());
    }
}
