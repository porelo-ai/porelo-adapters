package org.fuin.porelo.build.github.issues;

import java.io.Serial;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldOptionsInner;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.IssueFieldValueSingleSelectOption;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestAssigneesInner;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestAssigneesInnerOneOf;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestIssueFieldValuesInner;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestTypeOneOf;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Edits an issue at the version read and writes a board's changes. An edit checks every member
 * before it writes any, so a member GitHub cannot hold is refused with nothing written; every write
 * is sent once, and one sent without an answer is never sent again.
 */
public final class BoardWrites {

    /** The most changes one board write takes, as the issues contract bounds it. */
    static final int MOST_CHANGES = 100;

    /** GitHub's open state, as the issues service names it. */
    static final String OPEN = "open";

    /** GitHub's state closed as completed. */
    static final String COMPLETED = "completed";

    /** GitHub's state closed as not planned. */
    static final String NOT_PLANNED = "not planned";

    private static final Set<String> STATES = Set.of(OPEN, COMPLETED, NOT_PLANNED);

    private final Pace pace;

    private final ReadBack reads;

    BoardWrites(final Pace pace, final ReadBack reads) {
        this.pace = pace;
        this.reads = reads;
    }

    /**
     * Changes an issue at the version read.
     *
     * @param call The call.
     * @param issue The issue.
     * @param changes The members to set.
     * @param version The version the caller read.
     * @return The issue as read back.
     * @throws ForgeIssuesRefused Conflict when the issue changed since the version, Refused naming
     *     a member GitHub cannot hold (nothing written in either case), WriteOutcomeUnknown for a
     *     write sent without an answer, or the error a failure of GitHub's names.
     */
    TrackerIssue edit(
            final IssueCall call,
            final References.Issue issue,
            final IssueChanges changes,
            final String version) {
        final TrackerIssue now = reads.read(call, issue, null);
        if (!now.version().equals(version)) {
            throw ForgeIssuesRefused.conflict(now.version());
        }
        final Issue held = read(call, issue, null);
        final Edit edit = plan(call, issue, held, now, changes);
        send(call, issue, edit);
        return reads.read(call, issue, null);
    }

    /**
     * What an edit writes, every member checked and every other issue it names found.
     *
     * @param update The REST update of the issue's own members, or null for none.
     * @param updated The member a refusal of the update names.
     * @param state The state to move to, or null to stay.
     * @param oldParent The parent to take the issue from, or null.
     * @param newParent The parent to make it a sub-issue of, or null.
     * @param hadParent Whether it has a parent now, which the new one replaces.
     * @param childrenRemoved The sub-issues to take from it.
     * @param childrenAdded The sub-issues to add, in the order given.
     * @param childrenOrder The sub-issues in the order given; empty when they stay.
     * @param childrenNow The sub-issues as read, in GitHub's order.
     * @param childIds The REST ids of the sub-issues given, by reference.
     * @param blockersRemoved The issues it no longer waits for.
     * @param blockersAdded The issues it waits for from now.
     * @param id The issue's REST id.
     * @param nodeId The issue's node id.
     */
    private record Edit(
            @Nullable IssuesUpdateRequest update,
            String updated,
            @Nullable String state,
            References.@Nullable Issue oldParent,
            @Nullable Linked newParent,
            boolean hadParent,
            List<Linked> childrenRemoved,
            List<Linked> childrenAdded,
            List<String> childrenOrder,
            List<String> childrenNow,
            Map<String, Long> childIds,
            List<Linked> blockersRemoved,
            List<Linked> blockersAdded,
            long id,
            String nodeId) {}

    /**
     * Another issue an edit names, found at GitHub.
     *
     * @param reference Its reference as the caller or the read named it.
     * @param issue It.
     * @param id Its REST id, which the sub-issue and dependency calls take.
     */
    private record Linked(String reference, References.Issue issue, long id) {}

    private Edit plan(
            final IssueCall call,
            final References.Issue issue,
            final Issue held,
            final TrackerIssue now,
            final IssueChanges changes) {
        final @Nullable String givenTitle = changes.title();
        if (givenTitle != null && givenTitle.isBlank()) {
            throw ForgeIssuesRefused.refused("title", null);
        }
        links(issue, now, changes);
        final @Nullable String state = state(now, changes.state());
        final @Nullable String type = type(now, changes.type());
        final @Nullable Map<String, String> fields = changes.fields();
        final @Nullable List<IssuesUpdateRequestIssueFieldValuesInner> values =
                fields == null || fields.isEmpty()
                        ? null
                        : fieldValues(issueFields(call, issue.owner()), held, fields);
        final @Nullable String title = changed(changes.title(), now.title());
        final @Nullable String body = changed(changes.body(), now.body());
        final @Nullable List<String> labels = changed(changes.labels(), now.labels());
        final @Nullable List<String> logins = changed(changes.assignees(), now.assignees());
        final @Nullable List<IssuesUpdateRequestAssigneesInner> assignees =
                logins == null
                        ? null
                        : logins.stream()
                                .<IssuesUpdateRequestAssigneesInner>map(
                                        login ->
                                                new IssuesUpdateRequestAssigneesInnerOneOf(
                                                        login, null, null, null))
                                .toList();
        final boolean updates =
                title != null
                        || body != null
                        || type != null
                        || labels != null
                        || assignees != null
                        || values != null;
        final @Nullable IssuesUpdateRequest update =
                updates
                        ? new IssuesUpdateRequest(
                                title,
                                body,
                                null,
                                null,
                                null,
                                null,
                                labels,
                                assignees,
                                values,
                                type == null
                                        ? null
                                        : new IssuesUpdateRequestTypeOneOf(type, null, null, null))
                        : null;
        // GitHub's refusal of the update names no member, so it is laid on the likeliest one.
        final String updated =
                type != null
                        ? "type"
                        : assignees != null
                                ? "assignees"
                                : labels != null
                                        ? "labels"
                                        : values != null
                                                ? "fields"
                                                : title != null ? "title" : "body";

        References.@Nullable Issue oldParent = null;
        @Nullable Linked newParent = null;
        final @Nullable String parent = changes.parent();
        final @Nullable String parentNow = now.parent();
        if (parent != null && !parent.equals(parentNow)) {
            if (parentNow != null) {
                oldParent = reference("parent", parentNow);
            }
            if (!parent.isEmpty()) {
                newParent = linked(call, "parent", parent);
            }
        }

        final List<Linked> childrenRemoved = new ArrayList<>();
        final List<Linked> childrenAdded = new ArrayList<>();
        final Map<String, Long> childIds = new HashMap<>();
        List<String> childrenOrder = List.of();
        final @Nullable List<String> children = changes.children();
        if (children != null && !children.equals(now.children())) {
            for (final String child : children) {
                final Linked found = linked(call, "children", child);
                childIds.put(child, found.id());
                if (!now.children().contains(child)) {
                    childrenAdded.add(found);
                }
            }
            for (final String child : now.children()) {
                if (!children.contains(child)) {
                    childrenRemoved.add(linked(call, "children", child));
                }
            }
            childrenOrder = children;
        }

        final List<Linked> blockersRemoved = new ArrayList<>();
        final List<Linked> blockersAdded = new ArrayList<>();
        final @Nullable List<String> blockedBy = changes.blockedBy();
        if (blockedBy != null) {
            for (final String blocker : blockedBy) {
                if (!now.blockedBy().contains(blocker)) {
                    blockersAdded.add(linked(call, "blockedBy", blocker));
                }
            }
            for (final String blocker : now.blockedBy()) {
                if (!blockedBy.contains(blocker)) {
                    blockersRemoved.add(linked(call, "blockedBy", blocker));
                }
            }
        }
        return new Edit(
                update,
                updated,
                state,
                oldParent,
                newParent,
                parentNow != null,
                childrenRemoved,
                childrenAdded,
                childrenOrder,
                now.children(),
                childIds,
                blockersRemoved,
                blockersAdded,
                restId(held),
                nodeId(held));
    }

    /**
     * Refuses, before anything is read or written, links GitHub cannot hold or would make twice: a
     * repeated child or blocker, a link to the issue itself, a parent or child of another owner,
     * and a parent among the children.
     */
    private static void links(
            final References.Issue issue, final TrackerIssue now, final IssueChanges changes) {
        final String self = key(issue);
        final @Nullable String parent = changes.parent();
        if (parent != null && !parent.isEmpty()) {
            final References.Issue named = reference("parent", parent);
            if (key(named).equals(self) || !sameOwner(named, issue)) {
                throw ForgeIssuesRefused.refused("parent", null);
            }
        }
        final @Nullable List<String> children = changes.children();
        if (children != null) {
            final Set<String> seen = new HashSet<>();
            for (final String child : children) {
                final References.Issue named = reference("children", child);
                if (!seen.add(key(named)) || key(named).equals(self) || !sameOwner(named, issue)) {
                    throw ForgeIssuesRefused.refused("children", null);
                }
            }
        }
        final @Nullable List<String> blockedBy = changes.blockedBy();
        if (blockedBy != null) {
            final Set<String> seen = new HashSet<>();
            for (final String blocker : blockedBy) {
                final References.Issue named = reference("blockedBy", blocker);
                if (!seen.add(key(named)) || key(named).equals(self)) {
                    throw ForgeIssuesRefused.refused("blockedBy", null);
                }
            }
        }
        if (parent == null && children == null) {
            return;
        }
        final @Nullable String parentAfter = parent == null ? now.parent() : parent;
        if (parentAfter == null || parentAfter.isEmpty()) {
            return;
        }
        final String parentKey = key(reference("parent", parentAfter));
        for (final String child : children == null ? now.children() : children) {
            if (key(reference("children", child)).equals(parentKey)) {
                throw ForgeIssuesRefused.refused(children == null ? "parent" : "children", null);
            }
        }
    }

    /** An issue's reference as GitHub compares it, owner and repository in any case. */
    private static String key(final References.Issue issue) {
        return issue.owner().toLowerCase(Locale.ROOT)
                + "/"
                + issue.repository().toLowerCase(Locale.ROOT)
                + "#"
                + issue.number();
    }

    private static boolean sameOwner(final References.Issue one, final References.Issue other) {
        return one.owner().equalsIgnoreCase(other.owner());
    }

    /** Answers the member given when it differs from the one read, null when it stays. */
    private static <T> @Nullable T changed(final @Nullable T given, final T now) {
        return given == null || given.equals(now) ? null : given;
    }

    /** Answers the state to move to, null when it stays, refusing one that is no transition. */
    private static @Nullable String state(final TrackerIssue now, final @Nullable String state) {
        if (state == null || state.equals(now.state())) {
            return null;
        }
        if (!STATES.contains(state) || !now.transitions().contains(state)) {
            throw ForgeIssuesRefused.refused("state", null);
        }
        return state;
    }

    /** Answers the type to set, null when it stays; the update request cannot clear a type. */
    private static @Nullable String type(final TrackerIssue now, final @Nullable String type) {
        if (type == null || type.equals(now.type())) {
            return null;
        }
        if (type.isBlank()) {
            throw ForgeIssuesRefused.refused("type", null);
        }
        return type;
    }

    /**
     * Answers the issue field values an update sends: GitHub replaces every value the issue holds,
     * so each value not given is sent back as it stands, and one that cannot be sent back as it
     * stands refuses the change rather than be cleared.
     *
     * @param org The issue fields of the issue's owner.
     * @param held The issue as GitHub holds it.
     * @param fields The fields to set by name, at least one; {@code ""} clears one.
     * @return The values to send.
     * @throws ForgeIssuesRefused Refused naming a field the owner lacks or whose value it cannot
     *     hold, or naming the first field given when a value held cannot be sent back.
     */
    public static List<IssuesUpdateRequestIssueFieldValuesInner> fieldValues(
            final List<IssueField> org, final Issue held, final Map<String, String> fields) {
        final Map<String, IssueField> named = new HashMap<>();
        for (final IssueField field : org) {
            named.put(field.name(), field);
        }
        // In the order of their names, so the field refused is always the same.
        final List<String> names = fields.keySet().stream().sorted().toList();
        final Map<Long, @Nullable Object> given = new LinkedHashMap<>();
        for (final String name : names) {
            final @Nullable IssueField field = named.get(name);
            final @Nullable Long id = field == null ? null : field.id();
            if (field == null || id == null) {
                throw ForgeIssuesRefused.refused(name, null);
            }
            final String text = Objects.requireNonNull(fields.get(name));
            given.put(id, text.isEmpty() ? null : value(name, field, text));
        }
        final Map<Long, Object> values = new LinkedHashMap<>();
        final List<IssueFieldValue> holds =
                Objects.requireNonNullElse(held.issueFieldValues(), List.of());
        for (final IssueFieldValue value : holds) {
            final @Nullable Long id = value.issueFieldId();
            if (id != null && given.containsKey(id)) {
                continue;
            }
            final @Nullable Object kept = writable(value);
            if (id == null || kept == null) {
                throw ForgeIssuesRefused.refused(names.getFirst(), null);
            }
            values.put(id, kept);
        }
        given.forEach(
                (id, value) -> {
                    if (value != null) {
                        values.put(id, value);
                    }
                });
        final List<IssuesUpdateRequestIssueFieldValuesInner> sent = new ArrayList<>();
        values.forEach(
                (id, value) ->
                        sent.add(
                                new IssuesUpdateRequestIssueFieldValuesInner(
                                        id, value, null, null, null)));
        return List.copyOf(sent);
    }

    private List<IssueField> issueFields(final IssueCall call, final String org) {
        try {
            return Objects.requireNonNullElse(
                    pace.read(call, () -> call.rest().issueFields(call.token(), org)), List.of());
        } catch (final GitHubException e) {
            if (e.kind() == FailureKind.NOT_FOUND) {
                // An owner that is no organization keeps no issue fields.
                return List.of();
            }
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false);
        }
    }

    private static Object value(final String name, final IssueField field, final String text) {
        final IssueField.@Nullable DataTypeEnum kind = field.dataType();
        if (kind == IssueField.DataTypeEnum.SINGLE_SELECT) {
            final List<IssueFieldOptionsInner> options =
                    Objects.requireNonNullElse(field.options(), List.of());
            if (options.stream().noneMatch(option -> text.equals(option.name()))) {
                throw ForgeIssuesRefused.refused(name, null);
            }
            return text;
        }
        if (kind == IssueField.DataTypeEnum.NUMBER) {
            return number(text, name);
        }
        if (kind == IssueField.DataTypeEnum.TEXT || kind == IssueField.DataTypeEnum.DATE) {
            return text;
        }
        throw ForgeIssuesRefused.refused(name, null);
    }

    /** Answers a held value as an update sends it back unchanged, or null when it cannot. */
    private static @Nullable Object writable(final IssueFieldValue value) {
        final IssueFieldValue.@Nullable DataTypeEnum kind = value.dataType();
        if (kind == null) {
            return null;
        }
        final @Nullable Object raw = value.value();
        return switch (kind) {
            case SINGLE_SELECT -> {
                final @Nullable IssueFieldValueSingleSelectOption option =
                        value.singleSelectOption();
                yield option == null ? null : option.name();
            }
            case TEXT, DATE -> raw instanceof String text ? text : null;
            case NUMBER ->
                    raw instanceof Number number && Double.isFinite(number.doubleValue())
                            ? number
                            : null;
            // A multi-select's options the update request has no form for.
            default -> null;
        };
    }

    private static double number(final String text, final String name) {
        try {
            final double number = Double.parseDouble(text);
            if (Double.isFinite(number)) {
                return number;
            }
        } catch (final NumberFormatException e) {
            // Refused below, as any number GitHub cannot hold.
        }
        throw ForgeIssuesRefused.refused(name, null);
    }

    private Linked linked(final IssueCall call, final String member, final String reference) {
        final References.Issue other = reference(member, reference);
        final Issue found = read(call, other, member);
        if (found.pullRequest() != null) {
            throw ForgeIssuesRefused.refused(member, null);
        }
        return new Linked(reference, other, restId(found));
    }

    private static References.Issue reference(final String member, final String reference) {
        try {
            return References.issue(reference);
        } catch (final ForgeIssuesRefused e) {
            throw ForgeIssuesRefused.refused(member, null);
        }
    }

    /**
     * Reads an issue by REST, for the ids its writes take.
     *
     * @param member The member that names it, which a missing issue refuses; null for the issue
     *     edited, which is then missing.
     */
    private Issue read(
            final IssueCall call, final References.Issue issue, final @Nullable String member) {
        try {
            return pace.read(
                    call,
                    () ->
                            call.rest()
                                    .issue(
                                            call.token(),
                                            issue.owner(),
                                            issue.repository(),
                                            issue.number()));
        } catch (final GitHubException e) {
            if (member != null
                    && (e.kind() == FailureKind.NOT_FOUND
                            || e.kind() == FailureKind.REFUSED && !e.singleSignOnRequired())) {
                final ForgeIssuesRefused refused = ForgeIssuesRefused.refused(member, null);
                refused.initCause(e);
                throw refused;
            }
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false);
        }
    }

    private static long restId(final Issue issue) {
        final @Nullable Long id = issue.id();
        if (id == null) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        return id;
    }

    private static String nodeId(final Issue issue) {
        final @Nullable String id = issue.nodeId();
        if (id == null || id.isEmpty()) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        return id;
    }

    private void send(final IssueCall call, final References.Issue issue, final Edit edit) {
        final @Nullable IssuesUpdateRequest update = edit.update();
        if (update != null) {
            write(
                    call,
                    edit.updated(),
                    () ->
                            call.rest()
                                    .updateIssue(
                                            call.token(),
                                            issue.owner(),
                                            issue.repository(),
                                            issue.number(),
                                            update));
        }
        final @Nullable String state = edit.state();
        if (state != null) {
            saved(call, write(call, "state", () -> move(call, edit.nodeId(), state)), "state");
        }
        sendParent(call, edit);
        sendChildren(call, issue, edit);
        for (final Linked blocker : edit.blockersRemoved()) {
            write(
                    call,
                    "blockedBy",
                    () ->
                            call.rest()
                                    .removeBlockedBy(
                                            call.token(),
                                            issue.owner(),
                                            issue.repository(),
                                            issue.number(),
                                            blocker.id()));
        }
        for (final Linked blocker : edit.blockersAdded()) {
            write(
                    call,
                    "blockedBy",
                    () ->
                            call.rest()
                                    .addBlockedBy(
                                            call.token(),
                                            issue.owner(),
                                            issue.repository(),
                                            issue.number(),
                                            blocker.id()));
        }
    }

    private static Batch<String> move(final IssueCall call, final String nodeId, final String to) {
        if (OPEN.equals(to)) {
            return call.projects().reopenIssues(call.token(), List.of(nodeId));
        }
        final GitHubGraphQl.StateReason reason =
                NOT_PLANNED.equals(to)
                        ? GitHubGraphQl.StateReason.NOT_PLANNED
                        : GitHubGraphQl.StateReason.COMPLETED;
        return call.projects()
                .closeIssues(call.token(), List.of(new GitHubGraphQl.IssueClose(nodeId, reason)));
    }

    private void sendParent(final IssueCall call, final Edit edit) {
        final @Nullable Linked parent = edit.newParent();
        final References.@Nullable Issue old = edit.oldParent();
        if (parent != null) {
            write(
                    call,
                    "parent",
                    () ->
                            call.rest()
                                    .addSubIssue(
                                            call.token(),
                                            parent.issue().owner(),
                                            parent.issue().repository(),
                                            parent.issue().number(),
                                            edit.id(),
                                            edit.hadParent()));
        } else if (old != null) {
            write(
                    call,
                    "parent",
                    () ->
                            call.rest()
                                    .removeSubIssue(
                                            call.token(),
                                            old.owner(),
                                            old.repository(),
                                            old.number(),
                                            edit.id()));
        }
    }

    private void sendChildren(final IssueCall call, final References.Issue issue, final Edit edit) {
        for (final Linked child : edit.childrenRemoved()) {
            write(
                    call,
                    "children",
                    () ->
                            call.rest()
                                    .removeSubIssue(
                                            call.token(),
                                            issue.owner(),
                                            issue.repository(),
                                            issue.number(),
                                            child.id()));
        }
        for (final Linked child : edit.childrenAdded()) {
            write(
                    call,
                    "children",
                    () ->
                            call.rest()
                                    .addSubIssue(
                                            call.token(),
                                            issue.owner(),
                                            issue.repository(),
                                            issue.number(),
                                            child.id(),
                                            true));
        }
        final List<String> wanted = edit.childrenOrder();
        if (wanted.isEmpty()) {
            return;
        }
        // GitHub appends a sub-issue it adds, so the order is that of the kept ones, then the new.
        final List<String> order = new ArrayList<>();
        for (final String child : edit.childrenNow()) {
            if (wanted.contains(child)) {
                order.add(child);
            }
        }
        edit.childrenAdded().forEach(child -> order.add(child.reference()));
        for (int index = 0; index < wanted.size(); index++) {
            final String child = wanted.get(index);
            if (order.get(index).equals(child)) {
                continue;
            }
            final long moved = Objects.requireNonNull(edit.childIds().get(child));
            final @Nullable Long after =
                    index == 0 ? null : edit.childIds().get(wanted.get(index - 1));
            final @Nullable Long before = index == 0 ? edit.childIds().get(order.getFirst()) : null;
            write(
                    call,
                    "children",
                    () ->
                            call.rest()
                                    .reprioritizeSubIssue(
                                            call.token(),
                                            issue.owner(),
                                            issue.repository(),
                                            issue.number(),
                                            moved,
                                            after,
                                            before));
            order.remove(child);
            order.add(index, child);
        }
    }

    /** Sends one write of an edit, once, naming the member GitHub refuses. */
    private <T> T write(final IssueCall call, final String member, final Supplier<T> write) {
        try {
            return pace.write(call, write, false);
        } catch (final GitHubException e) {
            if (e.kind() == FailureKind.REFUSED && !e.singleSignOnRequired()) {
                final ForgeIssuesRefused refused = ForgeIssuesRefused.refused(member, null);
                refused.initCause(e);
                throw refused;
            }
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, true);
        }
    }

    /**
     * Requires the one part of a batch saved: a part refused for the rate limit was not made, and
     * an answer of another count of parts says nothing of what was made.
     */
    private void saved(final IssueCall call, final Batch<?> batch, final String member) {
        if (batch.outcomes().size() != 1) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        }
        final Batch.Outcome<?> part = batch.outcomes().getFirst();
        if (part.saved()) {
            return;
        }
        if (part.rateLimited()) {
            throw rateLimited(call, batch, part);
        }
        final ForgeIssuesRefused refused = ForgeIssuesRefused.refused(member, null);
        refused.initCause(refusal(part));
        throw refused;
    }

    /** Answers RateLimited for a part refused for the rate, for as long as the pace holds. */
    private ForgeIssuesRefused rateLimited(
            final IssueCall call, final Batch<?> batch, final Batch.Outcome<?> part) {
        final @Nullable Duration held = pace.held(call);
        final @Nullable Duration delay = batch.delay();
        final ForgeIssuesRefused refused =
                Pace.rateLimited(
                        held != null ? held : Objects.requireNonNullElse(delay, Duration.ZERO));
        refused.initCause(refusal(part));
        return refused;
    }

    /** GitHub's words for a refused part, kept as a refusal's cause. */
    private static IllegalStateException refusal(final Batch.Outcome<?> part) {
        return new IllegalStateException("GitHub refused the part: " + part.error());
    }

    /**
     * What a board write left: each change's outcome, the issues known as the write left them, from
     * the read before it and the values GitHub saved, and those to read by name.
     *
     * @param outcomes One per change, in order.
     * @param laid The issues known as the write left them.
     * @param placed Each of them as the write left it, in the order of {@code laid}.
     * @param unsure The issues whose outcome is not known, or that a change wrote some other way.
     * @param look The board's fields as read after the mutations, whose time holds the write; null
     *     when none was read.
     * @param before The board as a look found it right before the mutations; null when none was
     *     sent or it failed.
     */
    record Written(
            List<BoardOutcome> outcomes,
            List<String> laid,
            List<BoardIssueReads.@Nullable Placed> placed,
            List<String> unsure,
            @Nullable ProjectFieldsRead look,
            @Nullable BoardBefore before) {}

    /** One change kept where it is that only sets values of the board's own fields. */
    private static final class Move {

        final int at;

        final List<Value> values;

        BoardIssueReads.@Nullable Placed before;

        final List<Value> sent = new ArrayList<>();

        final List<SideBySideChanges.Sent> outcomes = new ArrayList<>();

        Move(final int at, final List<Value> values) {
            this.at = at;
            this.values = values;
        }
    }

    /**
     * Writes a board's changes in few requests: the issues of those kept where they are and only
     * setting the board's own fields are read by name at once, compared, and their values sent as
     * mutations side by side; every other change goes as {@link #write} sends it.
     *
     * @param call The call.
     * @param project The board's project.
     * @param changes The changes, at most {@link #MOST_CHANGES}.
     * @param kept The board's fields as a copy kept them, or null to read them.
     * @return What the write left.
     * @throws ForgeIssuesRefused A failure of the whole call, nothing written: a board GitHub does
     *     not show, a rate limit, a refused token or GitHub's silence before the first write.
     */
    Written written(
            final IssueCall call,
            final References.Project project,
            final List<BoardChange> changes,
            final @Nullable ProjectFieldsRead kept) {
        final Written first = writtenOn(call, project, changes, kept);
        if (kept == null) {
            return first;
        }
        // A field or option the kept fields name may have changed on GitHub since: a refused
        // change is sent once more when a fresh read gives its fields other ids, never otherwise.
        final List<Integer> refused = new ArrayList<>();
        for (int at = 0; at < changes.size(); at++) {
            if (first.outcomes().get(at).outcome() == BoardOutcome.Outcome.REFUSED) {
                refused.add(at);
            }
        }
        if (refused.isEmpty()) {
            return first;
        }
        final ProjectFieldsRead fresh = ProjectFieldsRead.read(call, project, pace);
        final List<Integer> again = new ArrayList<>();
        for (final int at : refused) {
            for (final String name : changes.get(at).fields().keySet()) {
                if (!Objects.equals(kept.field(name), fresh.field(name))) {
                    again.add(at);
                    break;
                }
            }
        }
        if (again.isEmpty()) {
            return first;
        }
        final Written second =
                writtenOn(call, project, again.stream().map(changes::get).toList(), fresh);
        final List<BoardOutcome> outcomes = new ArrayList<>(first.outcomes());
        for (int index = 0; index < again.size(); index++) {
            outcomes.set(again.get(index), second.outcomes().get(index));
        }
        final List<String> laid = new ArrayList<>(first.laid());
        laid.addAll(second.laid());
        final List<BoardIssueReads.@Nullable Placed> placed = new ArrayList<>(first.placed());
        placed.addAll(second.placed());
        final List<String> unsure = new ArrayList<>(first.unsure());
        unsure.addAll(second.unsure());
        final @Nullable ProjectFieldsRead look =
                second.look() != null ? second.look() : first.look();
        // Two looks vouch for no single moment: the copy is laid unsure.
        return new Written(
                List.copyOf(outcomes),
                List.copyOf(laid),
                placed,
                unsure.stream().distinct().toList(),
                look == null
                        ? null
                        : new ProjectFieldsRead(look.projectId(), look.updatedAt(), fresh.fields()),
                null);
    }

    private Written writtenOn(
            final IssueCall call,
            final References.Project project,
            final List<BoardChange> changes,
            final @Nullable ProjectFieldsRead kept) {
        if (changes.size() > MOST_CHANGES) {
            throw new IllegalArgumentException("at most " + MOST_CHANGES + " board changes");
        }
        if (changes.isEmpty()) {
            return new Written(List.of(), List.of(), List.of(), List.of(), null, null);
        }
        final ProjectFieldsRead board =
                kept != null ? kept : ProjectFieldsRead.read(call, project, pace);
        final @Nullable BoardOutcome[] outcomes = new BoardOutcome[changes.size()];
        final List<Move> moves = new ArrayList<>();
        final List<Integer> others = new ArrayList<>();
        // An issue named more than once is written wholly one change after the other, in order.
        final Set<String> seen = new HashSet<>();
        final Set<String> twice = new HashSet<>();
        for (final BoardChange change : changes) {
            final String key = change.reference().toLowerCase(Locale.ROOT);
            if (!seen.add(key)) {
                twice.add(key);
            }
        }
        for (int at = 0; at < changes.size(); at++) {
            final BoardChange change = changes.get(at);
            try {
                References.issue(change.reference());
            } catch (final ForgeIssuesRefused e) {
                outcomes[at] =
                        new BoardOutcome(
                                change.reference(), BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
                continue;
            }
            final boolean own =
                    change.place() == BoardChange.Place.KEEP
                            && change.fields().keySet().stream()
                                    .allMatch(name -> board.field(name) != null);
            if (!own || twice.contains(change.reference().toLowerCase(Locale.ROOT))) {
                others.add(at);
                continue;
            }
            try {
                moves.add(new Move(at, values(board, change.fields())));
            } catch (final Outcome outcome) {
                outcomes[at] = new BoardOutcome(change.reference(), outcome.outcome, outcome.field);
            }
        }
        final List<String> laid = new ArrayList<>();
        final List<BoardIssueReads.@Nullable Placed> placed = new ArrayList<>();
        final List<String> unsure = new ArrayList<>();
        // Only a kept copy is laid on, and only it needs the board as it stood before the write.
        final @Nullable BoardBefore[] before = new @Nullable BoardBefore[1];
        final @Nullable Instant writtenAt =
                moves.isEmpty()
                        ? null
                        : move(
                                call,
                                board,
                                changes,
                                moves,
                                outcomes,
                                laid,
                                placed,
                                unsure,
                                kept == null ? null : before);
        // The board's time as the write's own answer gave it, so the copy laid and its file hold
        // the write without a read after it.
        final @Nullable ProjectFieldsRead look =
                writtenAt == null
                        ? null
                        : new ProjectFieldsRead(board.projectId(), writtenAt, board.fields());
        final Map<String, List<IssueField>> orgs = new HashMap<>();
        for (int index = 0; index < others.size(); index++) {
            final int at = others.get(index);
            final BoardChange change = changes.get(at);
            try {
                outcomes[at] = change(call, board, orgs, change);
            } catch (final RuntimeException e) {
                if (Arrays.stream(outcomes)
                        .noneMatch(
                                one -> one != null && one.outcome() == BoardOutcome.Outcome.DONE)) {
                    // Nothing stands yet: the whole call failed, as GitHub's failure says.
                    throw e;
                }
                // What stands is answered as it stands; this change and those after it may or
                // may not have been sent, and are read by name before the copy answers them.
                for (final int rest : others.subList(index, others.size())) {
                    outcomes[rest] =
                            new BoardOutcome(
                                    changes.get(rest).reference(),
                                    BoardOutcome.Outcome.UNKNOWN,
                                    null);
                    unsure.add(changes.get(rest).reference());
                }
                break;
            }
            unsure.add(change.reference());
        }
        final List<BoardOutcome> answer = new ArrayList<>();
        for (final @Nullable BoardOutcome outcome : outcomes) {
            answer.add(Objects.requireNonNull(outcome));
        }
        return new Written(
                List.copyOf(answer),
                List.copyOf(laid),
                new ArrayList<>(placed),
                unsure.stream().distinct().toList(),
                look,
                before[0]);
    }

    /**
     * Reads the moves' issues at once, then sends what differs side by side.
     *
     * @param lookBefore Where the board's look before the write is kept, sent beside the read by
     *     name; null to send none.
     * @return The board's time after the write as its answer gave it; null when nothing was saved
     *     or GitHub named no time.
     */
    private @Nullable Instant move(
            final IssueCall call,
            final ProjectFieldsRead board,
            final List<BoardChange> changes,
            final List<Move> moves,
            final @Nullable BoardOutcome[] outcomes,
            final List<String> laid,
            final List<BoardIssueReads.@Nullable Placed> placed,
            final List<String> unsure,
            final @Nullable BoardBefore @Nullable [] lookBefore) {
        final List<String> references =
                moves.stream().map(move -> changes.get(move.at).reference()).toList();
        final List<BoardIssueReads.@Nullable Placed> read;
        if (lookBefore == null) {
            read = new BoardIssueReads(pace).readBack(call, board, references);
        } else {
            // The board's look goes side by side with the read by name, so it costs no wait.
            final BoardBefore.Beside<List<BoardIssueReads.@Nullable Placed>> both =
                    BoardBefore.beside(
                            call,
                            pace,
                            board.projectId(),
                            () -> new BoardIssueReads(pace).readBack(call, board, references));
            read = both.read();
            lookBefore[0] = both.before();
        }
        final List<String> issues = new ArrayList<>();
        final List<GitHubGraphQl.ItemChange> sent = new ArrayList<>();
        final List<Move> sending = new ArrayList<>();
        for (int index = 0; index < moves.size(); index++) {
            final Move move = moves.get(index);
            final String reference = changes.get(move.at).reference();
            final BoardIssueReads.@Nullable Placed before = read.get(index);
            move.before = before;
            if (before == null) {
                outcomes[move.at] =
                        new BoardOutcome(reference, BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
                continue;
            }
            final @Nullable String itemId = before.itemId();
            if (itemId == null) {
                // Kept where it is names an issue on the board.
                outcomes[move.at] =
                        new BoardOutcome(reference, BoardOutcome.Outcome.REFUSED, "place");
                continue;
            }
            for (final Value value : move.values) {
                if (!holds(before.issue(), value)) {
                    move.sent.add(value);
                    issues.add(before.issueId());
                    sent.add(new GitHubGraphQl.ItemChange.Value(value.on(itemId)));
                }
            }
            if (move.sent.isEmpty()) {
                outcomes[move.at] = new BoardOutcome(reference, BoardOutcome.Outcome.DONE, null);
                laid.add(reference);
                placed.add(before);
            } else {
                sending.add(move);
            }
        }
        if (sent.isEmpty()) {
            return null;
        }
        // The one place the mutations are sent; each answers its items and the board's time.
        final SideBySideChanges.ReadBack written =
                SideBySideChanges.sendReadBack(call, pace, board.projectId(), issues, sent);
        final List<SideBySideChanges.Sent> answers = written.sent();
        int next = 0;
        boolean stands = false;
        @Nullable RuntimeException ended = null;
        for (final Move move : sending) {
            for (int one = 0; one < move.sent.size(); one++) {
                final SideBySideChanges.Sent answer = answers.get(next++);
                move.outcomes.add(answer);
                final Batch.@Nullable Outcome<String> outcome = answer.outcome();
                final @Nullable RuntimeException thrown = answer.thrown();
                if (outcome != null && (outcome.saved() || outcome.isUnknown())
                        || thrown != null && !ends(thrown)) {
                    stands = true;
                }
                if (ended == null && thrown != null && ends(thrown)) {
                    ended = thrown;
                }
                if (ended == null && outcome != null && outcome.rateLimited()) {
                    ended = rateLimited(call, Objects.requireNonNull(answer.batch()), outcome);
                }
            }
        }
        if (!stands && ended != null) {
            // Nothing of the write stands: the call fails as a whole and may be sent again.
            throw ended instanceof GitHubException github
                    ? IssueFailures.of(github, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, true)
                    : ended;
        }
        for (final Move move : sending) {
            final String reference = changes.get(move.at).reference();
            final BoardIssueReads.Placed before = Objects.requireNonNull(move.before);
            final BoardOutcome outcome = outcome(reference, move);
            outcomes[move.at] = outcome;
            if (outcome.outcome() == BoardOutcome.Outcome.DONE) {
                laid.add(reference);
                placed.add(
                        new BoardIssueReads.Placed(
                                before.issueId(),
                                before.itemId(),
                                withValues(before.issue(), move.sent),
                                newest(before.newest(), written.projectUpdatedAt()),
                                before.links()));
            } else if (move.outcomes.stream()
                    .anyMatch(
                            answer -> {
                                final Batch.@Nullable Outcome<String> one = answer.outcome();
                                return one == null || one.saved() || one.isUnknown();
                            })) {
                // Some of it may stand: the issue is read by name before the copy answers it.
                unsure.add(reference);
            }
        }
        return stands ? written.projectUpdatedAt() : null;
    }

    private static Instant newest(final Instant before, final @Nullable Instant written) {
        return written != null && written.isAfter(before) ? written : before;
    }

    /**
     * Whether a part's failure ends the call when nothing of the write stands: a rate limit, a
     * refused token or the pace refusing before sending; never an answer that may stand.
     */
    private static boolean ends(final RuntimeException thrown) {
        if (thrown instanceof ForgeIssuesRefused) {
            return true;
        }
        return thrown instanceof GitHubException github
                && (github.kind() == FailureKind.RATE_LIMITED
                        || github.kind() == FailureKind.CREDENTIAL_REFUSED);
    }

    /**
     * One move's outcome: done when every value it sent stands, unknown when one may stand or was
     * left unsent once something else of the write stood, refused naming the first value GitHub
     * refused.
     */
    private static BoardOutcome outcome(final String reference, final Move move) {
        for (int one = 0; one < move.sent.size(); one++) {
            final SideBySideChanges.Sent answer = move.outcomes.get(one);
            final Batch.@Nullable Outcome<String> outcome = answer.outcome();
            final @Nullable RuntimeException thrown = answer.thrown();
            if (outcome != null && outcome.saved()) {
                continue;
            }
            if (outcome != null && outcome.kind() == Batch.Kind.REFUSED
                    || thrown instanceof GitHubException github
                            && github.kind() == FailureKind.REFUSED) {
                return new BoardOutcome(
                        reference, BoardOutcome.Outcome.REFUSED, move.sent.get(one).name());
            }
            if (thrown instanceof GitHubException github
                    && github.kind() == FailureKind.NOT_FOUND) {
                return new BoardOutcome(reference, BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
            }
            // An answer that may stand, or a part left unsent once something else stood: the
            // caller reads the issue before it writes it again.
            return new BoardOutcome(reference, BoardOutcome.Outcome.UNKNOWN, null);
        }
        return new BoardOutcome(reference, BoardOutcome.Outcome.DONE, null);
    }

    /** Whether an issue as read already holds a value, so it need not be sent. */
    private static boolean holds(final TrackerIssue issue, final Value value) {
        final @Nullable String now = issue.fields().get(value.name());
        final @Nullable String wanted =
                value.optionId() != null || value.text() != null || value.number() != null
                        ? value.shown()
                        : null;
        return Objects.equals(now == null || now.isEmpty() ? null : now, wanted);
    }

    /** An issue as read, with the values a write saved; when each was set GitHub did not say. */
    private static TrackerIssue withValues(final TrackerIssue issue, final List<Value> values) {
        final Map<String, String> fields = new LinkedHashMap<>(issue.fields());
        final Map<String, String> set = new LinkedHashMap<>(issue.fieldsSet());
        for (final Value value : values) {
            final @Nullable String shown = value.shown();
            if (shown == null) {
                fields.remove(value.name());
            } else {
                fields.put(value.name(), shown);
            }
            set.remove(value.name());
        }
        return new TrackerIssue(
                issue.reference(),
                issue.url(),
                issue.title(),
                issue.body(),
                issue.state(),
                issue.transitions(),
                issue.type(),
                issue.labels(),
                issue.assignees(),
                fields,
                issue.parent(),
                issue.children(),
                issue.blockedBy(),
                issue.version(),
                issue.updated(),
                issue.author(),
                issue.authorStanding(),
                issue.archived(),
                issue.closed(),
                set,
                issue.scope(),
                issue.number());
    }

    /**
     * Writes a board's changes, each sent once and in order, each answered by its own outcome.
     *
     * @param call The call.
     * @param project The board's project.
     * @param changes At most {@value #MOST_CHANGES} changes.
     * @return One outcome per change, in their order.
     * @throws IllegalArgumentException For more changes than the contract allows; nothing is asked.
     * @throws ForgeIssuesRefused NoSuchScope for a project GitHub does not show, or the error a
     *     failure of GitHub's that concerns no single change names.
     */
    List<BoardOutcome> write(
            final IssueCall call,
            final References.Project project,
            final List<BoardChange> changes) {
        if (changes.size() > MOST_CHANGES) {
            throw new IllegalArgumentException("at most " + MOST_CHANGES + " board changes");
        }
        if (changes.isEmpty()) {
            return List.of();
        }
        final ProjectFieldsRead board = ProjectFieldsRead.read(call, project, pace);
        final Map<String, List<IssueField>> orgs = new HashMap<>();
        final List<BoardOutcome> outcomes = new ArrayList<>();
        for (final BoardChange change : changes) {
            outcomes.add(change(call, board, orgs, change));
        }
        return List.copyOf(outcomes);
    }

    /**
     * A field value a board change sets, checked against the project's fields; none of option, text
     * and number clears it.
     */
    private record Value(
            String name,
            String fieldId,
            @Nullable String optionId,
            @Nullable String text,
            @Nullable Double number,
            @Nullable String shown) {

        GitHubGraphQl.FieldValue on(final String itemId) {
            return new GitHubGraphQl.FieldValue(itemId, fieldId, optionId, text, number);
        }
    }

    /** Ends one board change with its outcome; never leaves this class. */
    private static final class Outcome extends RuntimeException {

        @Serial private static final long serialVersionUID = 1L;

        private final BoardOutcome.Outcome outcome;

        private final @Nullable String field;

        Outcome(final BoardOutcome.Outcome outcome, final @Nullable String field) {
            super(outcome.name(), null, false, false);
            this.outcome = outcome;
            this.field = field;
        }

        static Outcome refused(final String field) {
            return new Outcome(BoardOutcome.Outcome.REFUSED, field);
        }
    }

    /**
     * Makes one board change: the fields the project holds are set on its item, the others on the
     * issue fields of the issue's owner, as an edit sets them.
     */
    private BoardOutcome change(
            final IssueCall call,
            final ProjectFieldsRead board,
            final Map<String, List<IssueField>> orgs,
            final BoardChange change) {
        final String reference = change.reference();
        try {
            final References.Issue issue;
            try {
                issue = References.issue(reference);
            } catch (final ForgeIssuesRefused e) {
                throw new Outcome(BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
            }
            if (change.place() == BoardChange.Place.REMOVE) {
                remove(call, board, issue, change.fields());
                return new BoardOutcome(reference, BoardOutcome.Outcome.DONE, null);
            }
            final Map<String, String> onProject = new HashMap<>();
            final Map<String, String> onIssue = new HashMap<>();
            change.fields()
                    .forEach(
                            (name, text) ->
                                    (board.field(name) == null ? onIssue : onProject)
                                            .put(name, text));
            final List<Value> values = values(board, onProject);
            final @Nullable List<IssueField> org =
                    onIssue.isEmpty() ? null : orgFields(call, orgs, issue.owner(), onIssue);
            final Issue held = boardIssue(call, issue);
            final @Nullable List<IssuesUpdateRequestIssueFieldValuesInner> issueValues;
            try {
                issueValues = org == null ? null : fieldValues(org, held, onIssue);
            } catch (final ForgeIssuesRefused e) {
                throw Outcome.refused(Objects.requireNonNullElse(e.field(), "fields"));
            }
            final @Nullable String nodeId = held.nodeId();
            if (nodeId == null || nodeId.isEmpty()) {
                // GitHub answered an issue it gave no node id: what the board holds is unknown.
                throw new Outcome(BoardOutcome.Outcome.UNKNOWN, null);
            }
            final String itemId =
                    change.place() == BoardChange.Place.ADD
                            ? add(call, board, nodeId)
                            : item(call, board, nodeId);
            if (!values.isEmpty()) {
                setValues(call, board, itemId, values);
            }
            if (issueValues != null) {
                final IssuesUpdateRequest update =
                        new IssuesUpdateRequest(
                                null, null, null, null, null, null, null, null, issueValues, null);
                boardWrite(
                        call,
                        onIssue.keySet().stream().sorted().toList().getFirst(),
                        () ->
                                call.rest()
                                        .updateIssue(
                                                call.token(),
                                                issue.owner(),
                                                issue.repository(),
                                                issue.number(),
                                                update));
            }
            return new BoardOutcome(reference, BoardOutcome.Outcome.DONE, null);
        } catch (final Outcome outcome) {
            return new BoardOutcome(reference, outcome.outcome, outcome.field);
        }
    }

    /**
     * Answers the issue fields of an owner, read once per board write, ending the change with the
     * first field named when neither the project nor the owner holds every field given.
     */
    private List<IssueField> orgFields(
            final IssueCall call,
            final Map<String, List<IssueField>> orgs,
            final String owner,
            final Map<String, String> names) {
        final List<String> sorted = names.keySet().stream().sorted().toList();
        final String key = owner.toLowerCase(Locale.ROOT);
        List<IssueField> fields = orgs.get(key);
        if (fields == null) {
            try {
                fields =
                        Objects.requireNonNullElse(
                                pace.read(call, () -> call.rest().issueFields(call.token(), owner)),
                                List.of());
            } catch (final GitHubException e) {
                if (e.kind() == FailureKind.NOT_FOUND) {
                    // An owner that is no organization keeps no issue fields.
                    fields = List.of();
                } else if (e.kind() == FailureKind.REFUSED && !e.singleSignOnRequired()) {
                    throw Outcome.refused(sorted.getFirst());
                } else {
                    throw perIssue(e);
                }
            }
            orgs.put(key, fields);
        }
        final Set<String> held = new HashSet<>();
        fields.forEach(field -> held.add(field.name()));
        for (final String name : sorted) {
            if (!held.contains(name)) {
                throw Outcome.refused(name);
            }
        }
        return fields;
    }

    /**
     * Answers what a read's failure means for one change: an issue GitHub does not show ends the
     * change NoSuchIssue, an answer it cannot read ends it Unknown, and a rate limit, a refused
     * token or GitHub's silence ends the call.
     */
    private static RuntimeException perIssue(final GitHubException e) {
        return switch (e.kind()) {
            case NOT_FOUND -> new Outcome(BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
            case REFUSED ->
                    e.singleSignOnRequired()
                            ? IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false)
                            : new Outcome(BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
            case MALFORMED, WRITE_OUTCOME_UNKNOWN ->
                    new Outcome(BoardOutcome.Outcome.UNKNOWN, null);
            default -> IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false);
        };
    }

    private static List<Value> values(
            final ProjectFieldsRead board, final Map<String, String> fields) {
        final List<Value> values = new ArrayList<>();
        // In the order of their names, so the field refused is always the same.
        for (final String name : fields.keySet().stream().sorted().toList()) {
            final ProjectFieldsRead.Field field = Objects.requireNonNull(board.field(name));
            final String text = Objects.requireNonNull(fields.get(name));
            final String kind = field.dataType();
            final boolean writable =
                    switch (kind) {
                        case "SINGLE_SELECT", "TEXT", "NUMBER", "DATE", "ITERATION" -> true;
                        // GitHub's own fields (title, repository, assignees and the like).
                        default -> false;
                    };
            if (!writable) {
                throw Outcome.refused(name);
            }
            if (text.isEmpty()) {
                values.add(new Value(name, field.id(), null, null, null, null));
                continue;
            }
            switch (kind) {
                case "SINGLE_SELECT" -> {
                    final @Nullable String option = field.options().get(text);
                    if (option == null) {
                        throw Outcome.refused(name);
                    }
                    values.add(new Value(name, field.id(), option, null, null, text));
                }
                case "TEXT" -> values.add(new Value(name, field.id(), null, text, null, text));
                case "NUMBER" -> {
                    final double number;
                    try {
                        number = number(text, name);
                    } catch (final ForgeIssuesRefused e) {
                        throw Outcome.refused(name);
                    }
                    // Shown as a read of GitHub shows it, so the copy holds what a read would.
                    values.add(
                            new Value(
                                    name,
                                    field.id(),
                                    null,
                                    null,
                                    number,
                                    IssueAnswers.number(number)));
                }
                // The forge client sets no date or iteration value, though it clears one.
                default -> throw Outcome.refused(name);
            }
        }
        return values;
    }

    /** Reads the issue a change names, ending the change when GitHub shows no such issue. */
    private Issue boardIssue(final IssueCall call, final References.Issue issue) {
        final Issue held;
        try {
            held =
                    pace.read(
                            call,
                            () ->
                                    call.rest()
                                            .issue(
                                                    call.token(),
                                                    issue.owner(),
                                                    issue.repository(),
                                                    issue.number()));
        } catch (final GitHubException e) {
            throw perIssue(e);
        }
        if (held.pullRequest() != null) {
            // A pull request shares the issues' numbers, but no board change is meant for one.
            throw new Outcome(BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
        }
        return held;
    }

    private String add(final IssueCall call, final ProjectFieldsRead board, final String nodeId) {
        final Batch<String> added =
                boardWrite(
                        call,
                        "place",
                        () ->
                                call.projects()
                                        .addProjectItems(
                                                call.token(), board.projectId(), List.of(nodeId)));
        if (added.outcomes().size() != 1) {
            // An answer of another count of parts says nothing of what was made.
            throw new Outcome(BoardOutcome.Outcome.UNKNOWN, null);
        }
        final Batch.Outcome<String> outcome = added.outcomes().getFirst();
        final @Nullable String itemId = outcome.value();
        if (itemId == null) {
            if (outcome.rateLimited()) {
                throw rateLimited(call, added, outcome);
            }
            throw Outcome.refused("place");
        }
        return itemId;
    }

    /**
     * Takes an issue off the board; one not on it is off already and needs no write. A field given
     * beside it is refused, since the board keeps no value of an item it no longer holds.
     */
    private void remove(
            final IssueCall call,
            final ProjectFieldsRead board,
            final References.Issue issue,
            final Map<String, String> fields) {
        if (!fields.isEmpty()) {
            throw Outcome.refused(fields.keySet().stream().sorted().toList().getFirst());
        }
        final Issue held = boardIssue(call, issue);
        final @Nullable String nodeId = held.nodeId();
        if (nodeId == null || nodeId.isEmpty()) {
            throw new Outcome(BoardOutcome.Outcome.UNKNOWN, null);
        }
        final @Nullable String itemId = boardItem(call, board, nodeId);
        if (itemId == null) {
            return;
        }
        final Batch<String> deleted =
                boardWrite(
                        call,
                        "place",
                        () ->
                                call.projects()
                                        .deleteProjectItems(
                                                call.token(), board.projectId(), List.of(itemId)));
        if (deleted.outcomes().size() != 1) {
            // An answer of another count of parts says nothing of what was made.
            throw new Outcome(BoardOutcome.Outcome.UNKNOWN, null);
        }
        final Batch.Outcome<String> outcome = deleted.outcomes().getFirst();
        if (!outcome.saved()) {
            if (outcome.rateLimited()) {
                throw rateLimited(call, deleted, outcome);
            }
            throw Outcome.refused("place");
        }
    }

    /**
     * Answers the issue's item on the board; kept where it is names an issue on the board, so one
     * not on it ends the change refusing its place.
     */
    private String item(final IssueCall call, final ProjectFieldsRead board, final String nodeId) {
        final @Nullable String itemId = boardItem(call, board, nodeId);
        if (itemId == null) {
            throw Outcome.refused("place");
        }
        return itemId;
    }

    /**
     * Answers the issue's item on the board, or null when it is not on it, ending the change when
     * GitHub shows no such issue.
     */
    private @Nullable String boardItem(
            final IssueCall call, final ProjectFieldsRead board, final String nodeId) {
        final GitHubGraphQl.IssueBoard read;
        try {
            read =
                    pace.read(
                            call,
                            () ->
                                    call.projects()
                                            .issueBoard(
                                                    call.token(),
                                                    List.of(nodeId),
                                                    board.projectId()));
        } catch (final GitHubException e) {
            throw perIssue(e);
        }
        final GitHubGraphQl.@Nullable IssueOnBoard found =
                read.issues().isEmpty() ? null : read.issues().getFirst();
        if (found == null) {
            throw new Outcome(BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
        }
        return found.itemId();
    }

    private void setValues(
            final IssueCall call,
            final ProjectFieldsRead board,
            final String itemId,
            final List<Value> values) {
        for (int from = 0; from < values.size(); from += GitHubGraphQl.MAX_FIELD_WRITES) {
            final List<Value> part =
                    values.subList(
                            from, Math.min(values.size(), from + GitHubGraphQl.MAX_FIELD_WRITES));
            final List<GitHubGraphQl.FieldValue> sent =
                    part.stream().map(value -> value.on(itemId)).toList();
            final Batch<String> set =
                    boardWrite(
                            call,
                            part.getFirst().name(),
                            () ->
                                    call.projects()
                                            .setFieldValues(call.token(), board.projectId(), sent));
            if (set.outcomes().size() != part.size()) {
                // An answer of another count of parts says nothing of which were made.
                throw new Outcome(BoardOutcome.Outcome.UNKNOWN, null);
            }
            for (int index = 0; index < part.size(); index++) {
                final Batch.Outcome<String> outcome = set.outcomes().get(index);
                if (!outcome.saved()) {
                    if (set.rateLimited()) {
                        throw rateLimited(call, set, outcome);
                    }
                    throw Outcome.refused(part.get(index).name());
                }
            }
        }
    }

    /**
     * Sends one write of a board change, once: GitHub's silence leaves it unknown, a refusal names
     * the field, and a failure that concerns no single change ends the call.
     */
    private <T> T boardWrite(final IssueCall call, final String field, final Supplier<T> write) {
        try {
            return pace.write(call, write, false);
        } catch (final GitHubException e) {
            switch (e.kind()) {
                case WRITE_OUTCOME_UNKNOWN, UNAVAILABLE, MALFORMED ->
                        throw new Outcome(BoardOutcome.Outcome.UNKNOWN, null);
                case NOT_FOUND -> throw new Outcome(BoardOutcome.Outcome.NO_SUCH_ISSUE, null);
                case REFUSED -> {
                    if (!e.singleSignOnRequired()) {
                        throw Outcome.refused(field);
                    }
                }
                default -> {
                    // A rate limit or a refused token ends the call, named below.
                }
            }
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, true);
        }
    }
}
