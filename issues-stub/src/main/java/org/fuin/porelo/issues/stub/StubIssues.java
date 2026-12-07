package org.fuin.porelo.issues.stub;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.IssueComment;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerComment;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.JsonException;
import org.jspecify.annotations.Nullable;

/**
 * What the stub answers to the issues contract, from its answers file, read again on every call,
 * with what it was asked to write since:
 *
 * <pre>
 * {"issues": {"T-1": {… a TrackerIssue as the contract spells it …}},
 *  "issueComments": {"T-1": [{"id": "c1", "body": "…", "author": "alice", "created": "2026-01-01T00:00:00Z"}]},
 *  "boards": {"https://forge.example/orgs/acme/projects/1": ["T-1"]},
 *  "unlisted": {"https://forge.example/acme/app": ["T-2"]},
 *  "boardFields": {"https://forge.example/orgs/acme/projects/1": [{"name": "Size", "kind": "select", "options": ["S", "M"]}]},
 *  "labels": {"https://forge.example/acme/app": [{"name": "bug", "color": "d73a4a", "description": "…"}]},
 *  "accounts": {"sha256:9b1c…": {"porelo/forgeAccountId": "78", "porelo/forgeAccountName": "author"},
 *              "sha256:4d7e…": {"noAccount": true}},
 *  "signIn": {"https://forge.example/": {"kind": "device", "authorizationUrl": "https://auth.example/device",
 *                                         "tokenUrl": "https://auth.example/token", "clientId": "stub-client",
 *                                         "scopes": "repo"}},
 *  "issuesRefuseMembers": ["type", "Priority"],
 *  "issuesRefuse": {"reason": "CONFLICT", "version": "v9"}}
 * </pre>
 *
 * A reference the issues and the issues created do not hold is {@code NoSuchIssue}. A scope is
 * known when {@code boards}, {@code unlisted}, {@code boardFields} or {@code labels} names it or an
 * issue lives in it; any other is {@code NoSuchScope}. {@code issuesRefuse} refuses every issues
 * call, a reason of {@link ForgeIssuesRefused.Reason} with its {@code retryAfter}, {@code version},
 * {@code field} and {@code reference}; a {@code token} in the answers is the only one accepted, any
 * other is {@code CredentialRefused}.
 *
 * <p>Every write is one line, never the token, in {@link #WRITES} beside the answers, and the reads
 * afterwards show it. Create makes the issue {@code STUB-<n>}, open, with the version {@code
 * stub-<n>}, and writes it; where {@code issuesRefuseMembers} names a step it uses ({@code board},
 * {@code fields}, {@code parent}, {@code blockedBy}), it answers {@code Refused} naming the step
 * and the reference made. Edit at a version other than the issue's answers {@code Conflict} with
 * the one it has, and a member or field {@code issuesRefuseMembers} names, or a state that is none
 * of the issue's transitions, {@code Refused} naming it; neither writes anything. Otherwise it
 * writes the issue as changed, with a new version; a state other than {@code open} sets its {@code
 * closed} time and {@code open} clears it, and the transitions swap the state moved to for the one
 * left. Every write holds an exclusive lock on {@link #WRITES} from the read of what was written to
 * the append of its line. A create writes the steps before the first one {@code
 * issuesRefuseMembers} names and none after it. Comment, a board write and a label added write a
 * line each; a label already there by its name is answered as not added and writes nothing. A label
 * deleted leaves every issue of its scope that carried it, and one updated stays on them under its
 * new name, each writing a line and giving the issues that carried it a new version; a label the
 * scope does not hold is answered not deleted or {@code null} and writes nothing, and a new name
 * the scope already holds is {@code Refused} naming {@code name}. Board pages hold 100 issues each,
 * the cursor the next page's offset; the unlisted side is the scope's open issues that are not on
 * the board named, with the writes applied, so {@code unlisted} in the answers only makes a scope
 * known. A read's last page answers the change token {@code stub-<n>-<hash>}, {@code n} the lines
 * written so far and {@code hash} a short SHA-256 of the answers file, and a first page asked with
 * that token since neither changed answers unchanged. A line of the answers or the writes that is
 * no JSON is {@code Unreachable}, the file named on standard error, never its text. A board change
 * for an issue the stub does not hold is {@code noSuchIssue}, one setting a field {@code
 * issuesRefuseMembers} names is {@code refused}; the fields a change done sets show on the issue
 * afterwards, with a new version, and a board write with no change done writes no line.
 */
final class StubIssues {

    /** The file beside the answers each issues write is recorded in. */
    static final String WRITES = "issue-writes.jsonl";

    /** The issues functions the stub serves unless its answers leave some out. */
    static final List<String> FUNCTIONS =
            List.of(
                    "read",
                    "create",
                    "edit",
                    "comment",
                    "board",
                    "labels",
                    "label-edit",
                    "account",
                    "sign-in");

    /** The account name an issue made or a comment written carries. */
    static final String ACCOUNT_NAME = "porelo-stub";

    /** The time of the stub's first write; each write after it is one second later. */
    static final Instant FIRST_CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final int PAGE = IssuePage.MAX_ISSUES;

    private final Path answers;

    StubIssues(final Path answers) {
        this.answers = answers;
    }

    TrackerIssue issue(final ForgeAccess access, final String reference) {
        return found(issues(all(access)), reference);
    }

    private static final ReentrantLock WITHIN_JVM = new ReentrantLock();

    /**
     * Runs a write holding the lock on the writes file, so that what it reads of the writes is what
     * its own line is appended to; the connections of the server run one thread each.
     */
    private <T> T exclusively(final Supplier<T> write) {
        WITHIN_JVM.lock();
        try (FileChannel channel =
                        FileChannel.open(
                                answers.resolveSibling(WRITES),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.APPEND);
                FileLock ignored = channel.lock()) {
            return write.get();
        } catch (IOException ex) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        } finally {
            WITHIN_JVM.unlock();
        }
    }

    TrackerIssue create(final ForgeAccess access, final String scope, final NewIssue issue) {
        return exclusively(() -> created(access, scope, issue));
    }

    private TrackerIssue created(
            final ForgeAccess access, final String scope, final NewIssue issue) {
        final Map<?, ?> all = all(access);
        final Map<String, TrackerIssue> issues = issues(all);
        known(all, issues, scope);
        final List<Map<?, ?>> writes = writes();
        final long number =
                1001 + writes.stream().filter(w -> "create".equals(w.get("op"))).count();
        final String reference = "STUB-" + number;
        final String now = time(writes.size());
        final List<String> steps = List.of("board", "fields", "parent", "blockedBy");
        final Set<String> refused = refusedMembers(all);
        int stop = steps.size();
        for (int at = steps.size() - 1; at >= 0; at--) {
            final boolean used =
                    switch (steps.get(at)) {
                        case "board" -> issue.board() != null;
                        case "fields" -> !issue.fields().isEmpty();
                        case "parent" -> issue.parent() != null;
                        default -> !issue.blockedBy().isEmpty();
                    };
            if (used && refused.contains(steps.get(at))) {
                stop = at;
            }
        }
        final boolean onBoard = issue.board() != null && stop > 0;
        final Map<String, String> fields = stop > 1 ? issue.fields() : Map.of();
        final Map<String, String> set = new LinkedHashMap<>();
        fields.keySet().forEach(name -> set.put(name, now));
        final TrackerIssue made =
                new TrackerIssue(
                        reference,
                        "https://issues.stub.example/" + reference,
                        issue.title(),
                        issue.body(),
                        "open",
                        List.of("closed"),
                        issue.type(),
                        issue.labels(),
                        issue.assignees(),
                        fields,
                        stop > 2 ? issue.parent() : null,
                        List.of(),
                        stop > 3 ? issue.blockedBy() : List.of(),
                        "stub-" + (writes.size() + 1),
                        now,
                        ACCOUNT_NAME,
                        TrackerIssue.Standing.OWNER,
                        onBoard ? Boolean.FALSE : null,
                        null,
                        set,
                        scope,
                        Long.valueOf(number));
        final Map<String, Object> line = line("create", scope);
        line.put("reference", reference);
        line.put("issue", made.asMap());
        if (onBoard) {
            line.put("board", issue.board());
        }
        write(line);
        if (stop < steps.size()) {
            throw ForgeIssuesRefused.refused(steps.get(stop), reference);
        }
        return made;
    }

    TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        return exclusively(() -> edited(access, reference, changes, version));
    }

    private TrackerIssue edited(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        final Map<?, ?> all = all(access);
        final TrackerIssue was = found(issues(all), reference);
        if (!was.version().equals(version)) {
            throw ForgeIssuesRefused.conflict(was.version());
        }
        final Set<String> refused = refusedMembers(all);
        for (final String member : given(changes)) {
            if (refused.contains(member)) {
                throw ForgeIssuesRefused.refused(member, null);
            }
        }
        if (changes.fields() != null) {
            for (final String field : changes.fields().keySet()) {
                if (refused.contains(field)) {
                    throw ForgeIssuesRefused.refused(field, null);
                }
            }
        }
        if (changes.state() != null && !was.transitions().contains(changes.state())) {
            throw ForgeIssuesRefused.refused("state", null);
        }
        final int written = writes().size();
        final String now = time(written);
        final Map<String, String> fields = new LinkedHashMap<>(was.fields());
        final Map<String, String> set = new LinkedHashMap<>(was.fieldsSet());
        if (changes.fields() != null) {
            changes.fields()
                    .forEach(
                            (name, value) -> {
                                if (value.isEmpty()) {
                                    fields.remove(name);
                                    set.remove(name);
                                } else {
                                    fields.put(name, value);
                                    set.put(name, now);
                                }
                            });
        }
        final String parent =
                changes.parent() == null
                        ? was.parent()
                        : changes.parent().isEmpty() ? null : changes.parent();
        final boolean moved = changes.state() != null;
        final String state = or(changes.state(), was.state());
        final TrackerIssue edited =
                new TrackerIssue(
                        was.reference(),
                        was.url(),
                        or(changes.title(), was.title()),
                        or(changes.body(), was.body()),
                        state,
                        moved ? swapped(was.transitions(), state, was.state()) : was.transitions(),
                        changes.type() == null ? was.type() : changes.type(),
                        or(changes.labels(), was.labels()),
                        or(changes.assignees(), was.assignees()),
                        fields,
                        parent,
                        or(changes.children(), was.children()),
                        or(changes.blockedBy(), was.blockedBy()),
                        "stub-" + (written + 1),
                        now,
                        was.author(),
                        was.authorStanding(),
                        was.archived(),
                        !moved ? was.closed() : "open".equals(state) ? null : now,
                        set,
                        was.scope(),
                        was.number());
        final Map<String, Object> line = line("edit", was.scope());
        line.put("reference", reference);
        line.put("changes", given(changes));
        line.put("issue", edited.asMap());
        write(line);
        return edited;
    }

    /** The transitions after a move: those left, less the state moved to, and the state left. */
    private static List<String> swapped(
            final List<String> transitions, final String moved, final String left) {
        final List<String> swapped = new ArrayList<>(transitions);
        swapped.remove(moved);
        if (!swapped.contains(left)) {
            swapped.add(left);
        }
        return List.copyOf(swapped);
    }

    IssueComment comment(final ForgeAccess access, final String reference, final String text) {
        return exclusively(() -> commented(access, reference, text));
    }

    private IssueComment commented(
            final ForgeAccess access, final String reference, final String text) {
        final TrackerIssue issue = found(issues(all(access)), reference);
        final String id = "stub-comment-" + (writes().size() + 1);
        final Map<String, Object> line = line("comment", issue.scope());
        line.put("reference", reference);
        line.put("id", id);
        line.put("text", text);
        write(line);
        return new IssueComment(id, issue.url() + "#" + id);
    }

    CommentPage comments(
            final ForgeAccess access, final String reference, final @Nullable String cursor) {
        final Map<?, ?> all = all(access);
        found(issues(all), reference);
        final List<TrackerComment> comments = new ArrayList<>();
        if (map(all.get("issueComments")).get(reference) instanceof List<?> listed) {
            for (final Object each : listed) {
                final Map<?, ?> comment = map(each);
                comments.add(
                        new TrackerComment(
                                text(comment.get("id")),
                                text(comment.get("body")),
                                nullable(comment.get("author")),
                                text(comment.get("created"))));
            }
        }
        final List<Map<?, ?>> writes = writes();
        for (int at = 0; at < writes.size(); at++) {
            final Map<?, ?> write = writes.get(at);
            if ("comment".equals(write.get("op")) && reference.equals(write.get("reference"))) {
                comments.add(
                        new TrackerComment(
                                text(write.get("id")),
                                text(write.get("text")),
                                ACCOUNT_NAME,
                                time(at)));
            }
        }
        final int from = offset(cursor);
        final int to = Math.min(comments.size(), from + CommentPage.MAX_COMMENTS);
        return new CommentPage(
                comments.subList(Math.min(from, to), to),
                to < comments.size() ? String.valueOf(to) : null);
    }

    IssuePage board(
            final ForgeAccess access,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        final byte[] bytes = answersBytes();
        final Map<?, ?> all = all(access, bytes);
        final Map<String, TrackerIssue> issues = issues(all);
        final List<Map<?, ?>> writes = writes();
        final String changes = "stub-" + writes.size() + "-" + digest(bytes).substring(0, 12);
        final List<String> ordered;
        if (which == BoardSide.BOARD) {
            if (!(map(all.get("boards")).get(scope) instanceof List<?> listed)) {
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
            }
            ordered = new ArrayList<>(onBoard(listed, scope, writes));
        } else {
            if (board == null) {
                throw ForgeIssuesRefused.refused("board", null);
            }
            if (!(map(all.get("boards")).get(board) instanceof List<?> listed)) {
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
            }
            known(all, issues, scope);
            final Set<String> on = onBoard(listed, board, writes);
            ordered = new ArrayList<>();
            for (final TrackerIssue each : issues.values()) {
                if (each.scope().equals(scope)
                        && "open".equals(each.state())
                        && !on.contains(each.reference())) {
                    ordered.add(each.reference());
                }
            }
        }
        if (cursor == null && changes.equals(since)) {
            return new IssuePage(List.of(), null, true, changes, null);
        }
        final List<TrackerIssue> page = new ArrayList<>();
        final int from = offset(cursor);
        final int to = Math.min(ordered.size(), from + PAGE);
        for (final String reference : ordered.subList(Math.min(from, to), to)) {
            final TrackerIssue issue = issues.get(reference);
            if (issue != null) {
                page.add(issue);
            }
        }
        final boolean last = to >= ordered.size();
        return new IssuePage(
                page,
                last ? null : String.valueOf(to),
                false,
                last ? changes : null,
                cursor == null && which == BoardSide.BOARD ? fields(all, scope) : null);
    }

    /** The references on a board as the answers list them, with the writes since. */
    private static Set<String> onBoard(
            final List<?> listed, final String scope, final List<Map<?, ?>> writes) {
        final Set<String> references = new LinkedHashSet<>();
        listed.forEach(each -> references.add(text(each)));
        for (final Map<?, ?> write : writes) {
            if ("create".equals(write.get("op")) && scope.equals(write.get("board"))) {
                references.add(text(write.get("reference")));
            }
            if ("board".equals(write.get("op")) && scope.equals(write.get("scope"))) {
                for (final Object each : list(write.get("done"))) {
                    final Map<?, ?> done = map(each);
                    if ("remove".equals(done.get("place"))) {
                        references.remove(text(done.get("reference")));
                    } else {
                        references.add(text(done.get("reference")));
                    }
                }
            }
        }
        return references;
    }

    List<@Nullable TrackerIssue> boardIssues(
            final ForgeAccess access, final String scope, final List<String> references) {
        final Map<?, ?> all = all(access);
        final Map<String, TrackerIssue> issues = issues(all);
        if (!(map(all.get("boards")).get(scope) instanceof List<?> listed)) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        final Set<String> onBoard = onBoard(listed, scope, writes());
        final List<@Nullable TrackerIssue> answer = new ArrayList<>();
        for (final String reference : references) {
            answer.add(onBoard.contains(reference) ? issues.get(reference) : null);
        }
        return answer;
    }

    ReviewAccount account(final ForgeAccess access) {
        final Object named = map(all(access).get("accounts")).get(tokenKey(access.token()));
        if (!(named instanceof Map<?, ?> account)) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        if (Boolean.TRUE.equals(account.get("noAccount"))) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_ACCOUNT);
        }
        return new ReviewAccount(
                text(account.get("porelo/forgeAccountId")),
                text(account.get("porelo/forgeAccountName")));
    }

    SignInGrant signIn(final String api, final @Nullable String clientId) {
        final Map<?, ?> all = answersOf(answersBytes());
        refuseIfAsked(all);
        if (!(all.get("signIn") instanceof Map<?, ?> grants)
                || !(grants.get(api) instanceof Map<?, ?> grant)) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        return new SignInGrant(
                "browser".equals(text(grant.get("kind")))
                        ? SignInGrant.Kind.BROWSER
                        : SignInGrant.Kind.DEVICE,
                text(grant.get("authorizationUrl")),
                text(grant.get("tokenUrl")),
                grant.get("clientId") == null ? clientId : text(grant.get("clientId")),
                text(grant.get("scopes")));
    }

    /**
     * Returns what the answers name a token by: its SHA-256, never the token.
     *
     * @param token The token.
     * @return {@code sha256:} and the digest in lowercase hex.
     */
    static String tokenKey(final String token) {
        return "sha256:" + digest(token.getBytes(StandardCharsets.UTF_8));
    }

    private static String digest(final byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java platform has SHA-256", ex);
        }
    }

    List<BoardOutcome> boardWrite(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        return exclusively(() -> boardWritten(access, scope, changes));
    }

    private List<BoardOutcome> boardWritten(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        final Map<?, ?> all = all(access);
        final Map<String, TrackerIssue> issues = issues(all);
        if (!(map(all.get("boards")).get(scope) instanceof List<?>)) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        final Set<String> refused = refusedMembers(all);
        final List<BoardOutcome> outcomes = new ArrayList<>();
        final List<Object> done = new ArrayList<>();
        for (final BoardChange change : changes) {
            final String field =
                    change.fields().keySet().stream()
                            .filter(refused::contains)
                            .findFirst()
                            .orElse(null);
            if (!issues.containsKey(change.reference())) {
                outcomes.add(
                        new BoardOutcome(
                                change.reference(), BoardOutcome.Outcome.NO_SUCH_ISSUE, null));
            } else if (field != null) {
                outcomes.add(
                        new BoardOutcome(change.reference(), BoardOutcome.Outcome.REFUSED, field));
            } else {
                outcomes.add(new BoardOutcome(change.reference(), BoardOutcome.Outcome.DONE, null));
                final Map<String, Object> each = new LinkedHashMap<>();
                each.put("reference", change.reference());
                each.put("place", change.place().name().toLowerCase(Locale.ROOT));
                each.put("fields", change.fields());
                done.add(each);
            }
        }
        if (!done.isEmpty()) {
            final Map<String, Object> line = line("board", scope);
            line.put("done", done);
            write(line);
        }
        return outcomes;
    }

    List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        final Map<?, ?> all = all(access);
        known(all, issues(all), scope);
        final Map<String, IssueLabel> labels = new LinkedHashMap<>();
        if (map(all.get("labels")).get(scope) instanceof List<?> listed) {
            for (final Object each : listed) {
                final IssueLabel label = label(map(each));
                labels.put(label.name(), label);
            }
        }
        for (final Map<?, ?> write : writes()) {
            if (!scope.equals(write.get("scope"))) {
                continue;
            }
            final Object op = write.get("op");
            if ("label".equals(op)) {
                final IssueLabel label = label(map(write.get("label")));
                labels.putIfAbsent(label.name(), label);
            } else if ("labelDelete".equals(op)) {
                labels.remove(text(write.get("name")));
            } else if ("labelUpdate".equals(op)) {
                final String name = text(write.get("name"));
                final IssueLabel label = label(map(write.get("label")));
                final Map<String, IssueLabel> kept = new LinkedHashMap<>();
                labels.forEach(
                        (each, was) -> {
                            if (each.equals(name)) {
                                kept.put(label.name(), label);
                            } else {
                                kept.put(each, was);
                            }
                        });
                labels.clear();
                labels.putAll(kept);
            }
        }
        return List.copyOf(labels.values());
    }

    boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        return exclusively(() -> labelAdded(access, scope, label));
    }

    private boolean labelAdded(
            final ForgeAccess access, final String scope, final IssueLabel label) {
        for (final IssueLabel each : labels(access, scope)) {
            if (each.name().equals(label.name())) {
                return false;
            }
        }
        final Map<String, Object> line = line("label", scope);
        line.put("label", written(label));
        write(line);
        return true;
    }

    boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        return exclusively(() -> labelDeleted(access, scope, name));
    }

    private boolean labelDeleted(final ForgeAccess access, final String scope, final String name) {
        if (labels(access, scope).stream().noneMatch(each -> each.name().equals(name))) {
            return false;
        }
        final Map<String, Object> line = line("labelDelete", scope);
        line.put("name", name);
        write(line);
        return true;
    }

    @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        return exclusively(() -> labelUpdated(access, scope, name, changes));
    }

    private @Nullable IssueLabel labelUpdated(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        final List<IssueLabel> labels = labels(access, scope);
        final IssueLabel was =
                labels.stream().filter(each -> each.name().equals(name)).findFirst().orElse(null);
        if (was == null) {
            return null;
        }
        final String asked = changes.name();
        final String renamed = asked == null ? name : asked;
        if (!renamed.equals(name) && labels.stream().anyMatch(l -> l.name().equals(renamed))) {
            throw ForgeIssuesRefused.refused("name", null);
        }
        final String color = changes.color();
        final String description = changes.description();
        final IssueLabel updated =
                new IssueLabel(
                        renamed,
                        color == null ? was.color() : color,
                        description == null
                                ? was.description()
                                : description.isEmpty() ? null : description);
        final Map<String, Object> line = line("labelUpdate", scope);
        line.put("name", name);
        line.put("label", written(updated));
        write(line);
        return updated;
    }

    private static Map<String, Object> written(final IssueLabel label) {
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("name", label.name());
        if (label.color() != null) {
            written.put("color", label.color());
        }
        if (label.description() != null) {
            written.put("description", label.description());
        }
        return written;
    }

    /** The answers' issues, each one created or edited since as it was last written. */
    private Map<String, TrackerIssue> issues(final Map<?, ?> all) {
        final Map<String, TrackerIssue> issues = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> entry : map(all.get("issues")).entrySet()) {
            issues.put(text(entry.getKey()), parsed(entry.getValue()));
        }
        final List<Map<?, ?>> writes = writes();
        for (int at = 0; at < writes.size(); at++) {
            final Map<?, ?> write = writes.get(at);
            if (write.get("issue") != null) {
                issues.put(text(write.get("reference")), parsed(write.get("issue")));
            }
            if ("labelDelete".equals(write.get("op")) || "labelUpdate".equals(write.get("op"))) {
                final String scope = text(write.get("scope"));
                final String name = text(write.get("name"));
                final @Nullable String renamed =
                        write.get("label") == null
                                ? null
                                : text(map(write.get("label")).get("name"));
                if (renamed == null || !renamed.equals(name)) {
                    for (final TrackerIssue was : List.copyOf(issues.values())) {
                        if (was.scope().equals(scope) && was.labels().contains(name)) {
                            issues.put(was.reference(), withLabels(was, name, renamed, at));
                        }
                    }
                }
            }
            if ("board".equals(write.get("op"))) {
                for (final Object each : list(write.get("done"))) {
                    final Map<?, ?> done = map(each);
                    final TrackerIssue was = issues.get(text(done.get("reference")));
                    final Map<?, ?> fields = map(done.get("fields"));
                    if (was != null && !fields.isEmpty()) {
                        issues.put(was.reference(), withFields(was, fields, at));
                    }
                }
            }
        }
        return issues;
    }

    /**
     * An issue with its label of that name renamed, keeping its place, or dropped where renamed is
     * {@code null}, with the version and time of the write at that line.
     */
    private static TrackerIssue withLabels(
            final TrackerIssue was,
            final String name,
            final @Nullable String renamed,
            final int at) {
        final Set<String> labels = new LinkedHashSet<>();
        for (final String each : was.labels()) {
            if (!each.equals(name)) {
                labels.add(each);
            } else if (renamed != null) {
                labels.add(renamed);
            }
        }
        return new TrackerIssue(
                was.reference(),
                was.url(),
                was.title(),
                was.body(),
                was.state(),
                was.transitions(),
                was.type(),
                List.copyOf(labels),
                was.assignees(),
                was.fields(),
                was.parent(),
                was.children(),
                was.blockedBy(),
                "stub-" + (at + 1),
                time(at),
                was.author(),
                was.authorStanding(),
                was.archived(),
                was.closed(),
                was.fieldsSet(),
                was.scope(),
                was.number());
    }

    /** An issue with a board write's fields set or cleared, as the write at that line left it. */
    private static TrackerIssue withFields(
            final TrackerIssue was, final Map<?, ?> changes, final int at) {
        final String now = time(at);
        final Map<String, String> fields = new LinkedHashMap<>(was.fields());
        final Map<String, String> set = new LinkedHashMap<>(was.fieldsSet());
        changes.forEach(
                (name, value) -> {
                    final String field = text(name);
                    if (text(value).isEmpty()) {
                        fields.remove(field);
                        set.remove(field);
                    } else {
                        fields.put(field, text(value));
                        set.put(field, now);
                    }
                });
        return new TrackerIssue(
                was.reference(),
                was.url(),
                was.title(),
                was.body(),
                was.state(),
                was.transitions(),
                was.type(),
                was.labels(),
                was.assignees(),
                fields,
                was.parent(),
                was.children(),
                was.blockedBy(),
                "stub-" + (at + 1),
                now,
                was.author(),
                was.authorStanding(),
                was.archived(),
                was.closed(),
                set,
                was.scope(),
                was.number());
    }

    @SuppressWarnings("unchecked")
    private static TrackerIssue parsed(final @Nullable Object value) {
        try {
            return TrackerIssue.of((Map<String, Object>) map(value));
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                    "the stub's answers hold an issue that is none: " + ex.getMessage(), ex);
        }
    }

    private static TrackerIssue found(
            final Map<String, TrackerIssue> issues, final String reference) {
        final TrackerIssue issue = issues.get(reference);
        if (issue == null) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        return issue;
    }

    private static void known(
            final Map<?, ?> all, final Map<String, TrackerIssue> issues, final String scope) {
        for (final String listing : List.of("boards", "unlisted", "boardFields", "labels")) {
            if (map(all.get(listing)).containsKey(scope)) {
                return;
            }
        }
        if (issues.values().stream().noneMatch(issue -> issue.scope().equals(scope))) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
    }

    private static @Nullable List<BoardField> fields(final Map<?, ?> all, final String scope) {
        if (!(map(all.get("boardFields")).get(scope) instanceof List<?> listed)) {
            return null;
        }
        final List<BoardField> fields = new ArrayList<>();
        for (final Object each : listed) {
            final Map<?, ?> field = map(each);
            fields.add(
                    new BoardField(
                            text(field.get("name")),
                            BoardField.Kind.valueOf(
                                    text(field.get("kind")).toUpperCase(Locale.ROOT)),
                            list(field.get("options")).stream().map(StubIssues::text).toList()));
        }
        return fields;
    }

    private static IssueLabel label(final Map<?, ?> label) {
        return new IssueLabel(
                text(label.get("name")),
                nullable(label.get("color")),
                nullable(label.get("description")));
    }

    /** The members an edit sets, in the contract's order. */
    private static List<String> given(final IssueChanges changes) {
        final List<String> given = new ArrayList<>();
        final Object[] values = {
            changes.title(),
            changes.body(),
            changes.state(),
            changes.type(),
            changes.labels(),
            changes.assignees(),
            changes.fields(),
            changes.parent(),
            changes.children(),
            changes.blockedBy()
        };
        final String[] names = {
            "title",
            "body",
            "state",
            "type",
            "labels",
            "assignees",
            "fields",
            "parent",
            "children",
            "blockedBy"
        };
        for (int at = 0; at < names.length; at++) {
            if (values[at] != null) {
                given.add(names[at]);
            }
        }
        return given;
    }

    private static Set<String> refusedMembers(final Map<?, ?> all) {
        final Set<String> refused = new LinkedHashSet<>();
        list(all.get("issuesRefuseMembers")).forEach(each -> refused.add(text(each)));
        return refused;
    }

    /** The answers, after the issues refusal and the token. */
    private Map<?, ?> all(final ForgeAccess access) {
        return all(access, answersBytes());
    }

    private Map<?, ?> all(final ForgeAccess access, final byte[] bytes) {
        final Map<?, ?> all = answersOf(bytes);
        refuseIfAsked(all);
        if (all.get("token") != null && !text(all.get("token")).equals(access.token())) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.CREDENTIAL_REFUSED);
        }
        return all;
    }

    private byte[] answersBytes() {
        try {
            return Files.readAllBytes(answers);
        } catch (IOException ex) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
    }

    private Map<?, ?> answersOf(final byte[] bytes) {
        if (!(parse(new String(bytes, StandardCharsets.UTF_8), answers) instanceof Map<?, ?> all)) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        return all;
    }

    /** Parses what a file holds; text that is no JSON is {@code Unreachable}, naming the file. */
    private static @Nullable Object parse(final String text, final Path file) {
        try {
            return Json.parseExact(text);
        } catch (JsonException ex) {
            System.err.println(
                    "issues stub: " + file.getFileName() + " holds text that is no JSON");
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
    }

    private static void refuseIfAsked(final Map<?, ?> all) {
        if (all.get("issuesRefuse") instanceof Map<?, ?> refuse) {
            final ForgeIssuesRefused.Reason reason =
                    ForgeIssuesRefused.Reason.valueOf(text(refuse.get("reason")));
            throw switch (reason) {
                case RATE_LIMITED ->
                        ForgeIssuesRefused.rateLimited(
                                refuse.get("retryAfter") instanceof Number number
                                        ? number.longValue()
                                        : 0);
                case CONFLICT -> ForgeIssuesRefused.conflict(text(refuse.get("version")));
                case REFUSED ->
                        ForgeIssuesRefused.refused(
                                text(refuse.get("field")), nullable(refuse.get("reference")));
                default -> new ForgeIssuesRefused(reason);
            };
        }
    }

    private static Map<String, Object> line(final String op, final String scope) {
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("op", op);
        line.put("scope", scope);
        return line;
    }

    private void write(final Map<String, Object> line) {
        try {
            Files.writeString(
                    answers.resolveSibling(WRITES),
                    Json.write(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        }
    }

    private List<Map<?, ?>> writes() {
        final Path file = answers.resolveSibling(WRITES);
        if (!Files.exists(file)) {
            return List.of();
        }
        final List<Map<?, ?>> lines = new ArrayList<>();
        try {
            for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.isBlank() && parse(line, file) instanceof Map<?, ?> write) {
                    lines.add(write);
                }
            }
        } catch (IOException ex) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        return lines;
    }

    /** The stub's time after so many writes: one second each from its first. */
    private static String time(final int written) {
        return FIRST_CREATED_AT.plusSeconds(written).toString();
    }

    private static int offset(final @Nullable String cursor) {
        if (cursor == null) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(cursor));
        } catch (NumberFormatException ex) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
    }

    private static <T> T or(final @Nullable T given, final T was) {
        return given == null ? was : given;
    }

    private static Map<?, ?> map(final @Nullable Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static List<?> list(final @Nullable Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static String text(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static @Nullable String nullable(final @Nullable Object value) {
        return value instanceof String text ? text : null;
    }
}
