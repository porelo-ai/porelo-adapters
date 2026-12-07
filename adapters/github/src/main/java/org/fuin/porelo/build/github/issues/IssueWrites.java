package org.fuin.porelo.build.github.issues;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldOptionsInner;
import org.fuin.porelo.forge.github.model.IssuesCreateLabelRequest;
import org.fuin.porelo.forge.github.model.IssuesCreateRequest;
import org.fuin.porelo.forge.github.model.IssuesCreateRequestIssueFieldValuesInner;
import org.fuin.porelo.forge.github.model.IssuesUpdateCommentRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdateLabelRequest;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueComment;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerComment;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Creates issues, posts and reads comments, lists, adds, updates and deletes labels. Every write is
 * sent once: one whose answer is lost is answered WriteOutcomeUnknown and never sent again, since
 * GitHub may have made it.
 */
final class IssueWrites {

    /** The create's step that places the issue on its board. */
    static final String BOARD = "board";

    /** The create's step that sets the board's fields. */
    static final String FIELDS = "fields";

    /** The create's last step, reading the issue made back. */
    static final String READ = "read";

    /** The create's step that makes the issue a sub-issue of its parent. */
    static final String PARENT = "parent";

    /** The create's step that marks the issues it waits for. */
    static final String BLOCKED_BY = "blockedBy";

    /** The create's own write, named when GitHub refuses it. */
    static final String CREATE = "create";

    /** A comment's write, named when GitHub refuses it. */
    static final String COMMENT = "comment";

    /** A label's write, named when GitHub refuses it. */
    static final String LABEL = "label";

    /** A label's new name, named when another label of the repository holds it. */
    static final String NAME = "name";

    /** A label's color, named when it is not one GitHub takes. */
    static final String COLOR = "color";

    /** A label's color as GitHub takes it: six hex digits, without a leading hash. */
    private static final Pattern HEX_COLOR = Pattern.compile("[0-9a-fA-F]{6}");

    /** How many comments or labels GitHub is asked for in one page, its most. */
    static final int PER_PAGE = 100;

    /** The most pages of labels read, far above any repository's labels. */
    static final int MOST_LABEL_PAGES = 100;

    /** The most bytes a page of comments holds, below 1 MiB so the answer's framing fits too. */
    static final int MOST_PAGE_BYTES = 1024 * 1024 - 4096;

    /** What one comment's names and punctuation take in an answer beside its texts. */
    private static final int COMMENT_FRAMING = 96;

    private final Pace pace;

    private final ReadBack reads;

    IssueWrites(final Pace pace, final ReadBack reads) {
        this.pace = pace;
        this.reads = reads;
    }

    /**
     * Creates an issue and finishes it: places it on its board with the board's fields, or sets
     * GitHub's own issue fields, then links its parent and the issues it waits for. Every name and
     * option is checked before the first write.
     *
     * @param call The call.
     * @param repository The repository to create it in.
     * @param issue What to create.
     * @return The issue as read back.
     * @throws ForgeIssuesRefused Refused naming a field, the parent or the create and no issue when
     *     nothing was made, Refused naming the step and the issue made when anything after the
     *     create fails, NoSuchIssue for a parent or blocker that is no issue, WriteOutcomeUnknown
     *     when the create's answer is lost, or the error a failure of GitHub's names.
     */
    TrackerIssue create(
            final IssueCall call, final References.Repository repository, final NewIssue issue) {
        final String boardScope = issue.board();
        final References.@Nullable Project board =
                boardScope == null ? null : References.project(boardScope);
        final String parentReference = issue.parent();
        final References.@Nullable Issue parent =
                parentReference == null ? null : References.issue(parentReference);
        final List<References.Issue> blockers =
                issue.blockedBy().stream().map(References::issue).toList();
        if (parent != null && !parent.owner().equalsIgnoreCase(repository.owner())) {
            // GitHub links a sub-issue to a parent of the same owner only.
            throw ForgeIssuesRefused.refused(PARENT, null);
        }

        final @Nullable ProjectFieldsRead projectFields =
                board == null ? null : ProjectFieldsRead.read(call, board, pace);
        // A field the board holds is set on its item; every other is the organization's own.
        final Map<String, String> boardFields = new TreeMap<>();
        final Map<String, String> ownFields = new TreeMap<>();
        for (final Map.Entry<String, String> field : issue.fields().entrySet()) {
            if (projectFields != null && projectFields.field(field.getKey()) != null) {
                boardFields.put(field.getKey(), field.getValue());
            } else {
                ownFields.put(field.getKey(), field.getValue());
            }
        }
        final List<BoardValue> boardValues =
                projectFields == null ? List.of() : boardValues(projectFields, boardFields);
        final List<IssuesCreateRequestIssueFieldValuesInner> ownValues =
                ownValues(call, repository, ownFields);
        // The parent and the blockers are read before the create, so one that is missing makes
        // nothing.
        if (parent != null) {
            read(call, parent);
        }
        // GitHub refuses a link it holds already, which would fail the create after it is made.
        final Set<Long> blockerIds = new LinkedHashSet<>();
        for (final References.Issue blocker : blockers) {
            blockerIds.add(read(call, blocker).id());
        }

        final Issue created = send(call, repository, issue, ownValues);
        final References.Issue made =
                new References.Issue(repository.owner(), repository.name(), created.number());
        if (projectFields != null) {
            place(call, made, created.nodeId(), projectFields.projectId(), boardValues);
        }
        if (parent != null) {
            step(
                    call,
                    PARENT,
                    made,
                    () ->
                            call.rest()
                                    .addSubIssue(
                                            call.token(),
                                            parent.owner(),
                                            parent.repository(),
                                            parent.number(),
                                            created.id(),
                                            false));
        }
        for (final long blockerId : blockerIds) {
            step(
                    call,
                    BLOCKED_BY,
                    made,
                    () ->
                            call.rest()
                                    .addBlockedBy(
                                            call.token(),
                                            made.owner(),
                                            made.repository(),
                                            made.number(),
                                            blockerId));
        }
        try {
            return reads.read(call, made, board);
        } catch (final RuntimeException e) {
            // The issue exists: the caller must learn its reference, or it would create a second.
            final ForgeIssuesRefused refused = ForgeIssuesRefused.refused(READ, made.reference());
            refused.initCause(e);
            throw refused;
        }
    }

    /**
     * Posts a comment, once.
     *
     * @param call The call.
     * @param issue The issue.
     * @param text The comment's Markdown.
     * @return The comment's id and address.
     * @throws ForgeIssuesRefused NoSuchIssue, Refused naming the comment when GitHub refuses it,
     *     WriteOutcomeUnknown when its answer is lost, or the error a failure of GitHub's names.
     */
    IssueComment comment(final IssueCall call, final References.Issue issue, final String text) {
        final org.fuin.porelo.forge.github.model.IssueComment made;
        try {
            made =
                    pace.write(
                            call,
                            () ->
                                    call.rest()
                                            .createIssueComment(
                                                    call.token(),
                                                    issue.owner(),
                                                    issue.repository(),
                                                    issue.number(),
                                                    new IssuesUpdateCommentRequest(text)),
                            true);
        } catch (final GitHubException e) {
            throw failed(e, COMMENT, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        final URI url = made.htmlUrl();
        return new IssueComment(String.valueOf(made.id()), url == null ? null : url.toString());
    }

    /**
     * Reads one page of an issue's comments, oldest first. The cursor is the count of comments
     * answered before, so a page cut short by its bytes goes on where it stopped.
     *
     * @param call The call.
     * @param issue The issue.
     * @param cursor The cursor a page answered, or null for the first.
     * @return The page.
     * @throws ForgeIssuesRefused NoSuchIssue, Unreachable for a page or a comment no answer can
     *     hold, or the error a failure of GitHub's names.
     * @throws IllegalArgumentException For a cursor this adapter did not answer.
     */
    CommentPage comments(
            final IssueCall call, final References.Issue issue, final @Nullable String cursor) {
        final long offset = offset(cursor);
        final int page = Math.toIntExact(offset / PER_PAGE) + 1;
        final int skip = (int) (offset % PER_PAGE);
        final Page<org.fuin.porelo.forge.github.model.IssueComment> read;
        try {
            read =
                    pace.read(
                            call,
                            () ->
                                    call.rest()
                                            .issueComments(
                                                    call.token(),
                                                    issue.owner(),
                                                    issue.repository(),
                                                    issue.number(),
                                                    null,
                                                    page,
                                                    PER_PAGE));
        } catch (final GitHubException e) {
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false);
        }
        final List<org.fuin.porelo.forge.github.model.IssueComment> items = read.items();
        if (items.size() > PER_PAGE) {
            // More than were asked for is no page GitHub answers, and no page holds them.
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        }
        final List<TrackerComment> comments = new ArrayList<>();
        long bytes = 0;
        for (int index = skip; index < items.size(); index++) {
            final TrackerComment comment = comment(items.get(index));
            bytes += bytes(comment);
            if (bytes > MOST_PAGE_BYTES) {
                if (comments.isEmpty()) {
                    // A comment no page can hold alone would end every page before it.
                    throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
                }
                return new CommentPage(comments, String.valueOf(offset + comments.size()));
            }
            comments.add(comment);
        }
        return new CommentPage(
                comments, read.more() ? String.valueOf((long) page * PER_PAGE) : null);
    }

    /**
     * Reads every page of a repository's labels.
     *
     * @param call The call.
     * @param repository The repository.
     * @return Its labels, in GitHub's order.
     * @throws ForgeIssuesRefused NoSuchScope, Unreachable for more labels than are read, or the
     *     error a failure of GitHub's names.
     */
    List<IssueLabel> labels(final IssueCall call, final References.Repository repository) {
        final List<IssueLabel> labels = new ArrayList<>();
        for (int page = 1; page <= MOST_LABEL_PAGES; page++) {
            final int asked = page;
            final Page<Label> read;
            try {
                read =
                        pace.read(
                                call,
                                () ->
                                        call.rest()
                                                .labels(
                                                        call.token(),
                                                        repository.owner(),
                                                        repository.name(),
                                                        asked,
                                                        PER_PAGE));
            } catch (final GitHubException e) {
                throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
            }
            for (final Label label : read.items()) {
                labels.add(new IssueLabel(label.name(), label.color(), label.description()));
            }
            if (!read.more()) {
                return labels;
            }
        }
        // Answering a part would hide the rest as if they were not there.
        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    /**
     * Adds a label to a repository, once.
     *
     * @param call The call.
     * @param repository The repository.
     * @param label The label.
     * @return Whether it was made; false when the repository holds one of that name already.
     * @throws ForgeIssuesRefused NoSuchScope, Refused naming the color before anything is sent or
     *     the label when GitHub refuses it, WriteOutcomeUnknown when its answer is lost, or the
     *     error a failure of GitHub's names.
     */
    boolean addLabel(
            final IssueCall call, final References.Repository repository, final IssueLabel label) {
        final String color = label.color();
        if (color != null && !HEX_COLOR.matcher(color).matches()) {
            throw ForgeIssuesRefused.refused(COLOR, null);
        }
        try {
            pace.write(
                    call,
                    () ->
                            call.rest()
                                    .createLabel(
                                            call.token(),
                                            repository.owner(),
                                            repository.name(),
                                            new IssuesCreateLabelRequest(
                                                    label.name(),
                                                    label.color(),
                                                    label.description())),
                    false);
            return true;
        } catch (final GitHubException e) {
            // GitHub refuses a name it holds already, in any case, as a validation failure, and
            // the client keeps no code that tells it apart from a bad color.
            if (e.kind() == FailureKind.REFUSED && e.status() == 422) {
                final boolean holds;
                try {
                    holds = held(call, repository, label.name());
                } catch (final ForgeIssuesRefused unread) {
                    // GitHub's own refusal stays beside the failed read, so its words are kept.
                    unread.addSuppressed(e);
                    throw unread;
                }
                if (holds) {
                    return false;
                }
            }
            throw failed(e, LABEL, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
    }

    /**
     * Deletes a repository's label of that name, once; GitHub matches the name in any case.
     *
     * @param call The call.
     * @param repository The repository.
     * @param name The label's name.
     * @return Whether it was deleted; false when the repository holds no label of that name.
     * @throws ForgeIssuesRefused NoSuchScope, WriteOutcomeUnknown when its answer is lost, or the
     *     error a failure of GitHub's names.
     */
    boolean deleteLabel(
            final IssueCall call, final References.Repository repository, final String name) {
        try {
            pace.write(
                    call,
                    () -> {
                        call.rest()
                                .deleteLabel(
                                        call.token(), repository.owner(), repository.name(), name);
                        return Boolean.TRUE;
                    },
                    false);
            return true;
        } catch (final GitHubException e) {
            if (e.kind() == FailureKind.NOT_FOUND && !held(call, repository, name, e)) {
                // The repository answered: it holds no label of that name.
                return false;
            }
            throw failed(e, LABEL, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
    }

    /**
     * Updates a repository's label of that name, once, with each change given; GitHub matches the
     * name in any case, and a description of "" clears it.
     *
     * @param call The call.
     * @param repository The repository.
     * @param name The label's name.
     * @param changes The new name, color and description; each null is left as it is.
     * @return The label as GitHub holds it after the write, or null when the repository holds no
     *     label of that name.
     * @throws ForgeIssuesRefused NoSuchScope, Refused naming the color before anything is sent, the
     *     name when another label holds it or the label when GitHub refuses it for another reason,
     *     WriteOutcomeUnknown when its answer is lost, or the error a failure of GitHub's names.
     */
    @Nullable IssueLabel updateLabel(
            final IssueCall call,
            final References.Repository repository,
            final String name,
            final LabelChanges changes) {
        final String color = changes.color();
        if (color != null && !HEX_COLOR.matcher(color).matches()) {
            throw ForgeIssuesRefused.refused(COLOR, null);
        }
        final Label updated;
        try {
            updated =
                    pace.write(
                            call,
                            () ->
                                    call.rest()
                                            .updateLabel(
                                                    call.token(),
                                                    repository.owner(),
                                                    repository.name(),
                                                    name,
                                                    new IssuesUpdateLabelRequest(
                                                            changes.name(),
                                                            color,
                                                            changes.description(),
                                                            null)),
                            false);
        } catch (final GitHubException e) {
            if (e.kind() == FailureKind.NOT_FOUND && !held(call, repository, name, e)) {
                // The repository answered: it holds no label of that name.
                return null;
            }
            final String newName = changes.name();
            // GitHub refuses a new name another label holds as a validation failure, which the
            // client keeps no code to tell apart from another refusal.
            if (e.kind() == FailureKind.REFUSED
                    && e.status() == 422
                    && newName != null
                    && !newName.equalsIgnoreCase(name)
                    && held(call, repository, newName, e)) {
                final ForgeIssuesRefused refused = ForgeIssuesRefused.refused(NAME, null);
                refused.initCause(e);
                throw refused;
            }
            throw failed(e, LABEL, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        return new IssueLabel(updated.name(), updated.color(), updated.description());
    }

    /**
     * Whether the repository holds a label of that name, read after GitHub failed a label's write;
     * a failed read answers its own error, GitHub's failure kept beside it.
     */
    private boolean held(
            final IssueCall call,
            final References.Repository repository,
            final String name,
            final GitHubException failure) {
        try {
            return held(call, repository, name);
        } catch (final ForgeIssuesRefused unread) {
            unread.addSuppressed(failure);
            throw unread;
        }
    }

    private boolean held(
            final IssueCall call, final References.Repository repository, final String name) {
        final String wanted = name.toLowerCase(Locale.ROOT);
        return labels(call, repository).stream()
                .anyMatch(held -> held.name().toLowerCase(Locale.ROOT).equals(wanted));
    }

    /** One value a create sets on the board's item, its field and option checked beforehand. */
    private record BoardValue(
            String fieldId,
            @Nullable String optionId,
            @Nullable String text,
            @Nullable Double number) {

        GitHubGraphQl.FieldValue on(final String itemId) {
            if (optionId != null) {
                return GitHubGraphQl.FieldValue.option(itemId, fieldId, optionId);
            }
            if (number != null) {
                return GitHubGraphQl.FieldValue.number(itemId, fieldId, number);
            }
            return GitHubGraphQl.FieldValue.text(itemId, fieldId, text == null ? "" : text);
        }
    }

    private static List<BoardValue> boardValues(
            final ProjectFieldsRead project, final Map<String, String> fields) {
        final List<BoardValue> values = new ArrayList<>();
        for (final Map.Entry<String, String> given : new TreeMap<>(fields).entrySet()) {
            final String name = given.getKey();
            final String value = given.getValue();
            if (value.isEmpty()) {
                // A new item holds no value, so an empty one asks for nothing.
                continue;
            }
            final ProjectFieldsRead.Field field = project.field(name);
            if (field == null) {
                throw ForgeIssuesRefused.refused(name, null);
            }
            values.add(
                    switch (field.dataType()) {
                        case "SINGLE_SELECT" -> {
                            final String option = field.options().get(value);
                            if (option == null) {
                                throw ForgeIssuesRefused.refused(name, null);
                            }
                            yield new BoardValue(field.id(), option, null, null);
                        }
                        case "TEXT" -> new BoardValue(field.id(), null, value, null);
                        case "NUMBER" ->
                                new BoardValue(field.id(), null, null, number(name, value));
                        // A date, an iteration or GitHub's own columns take no value a write sets.
                        default -> throw ForgeIssuesRefused.refused(name, null);
                    });
        }
        return values;
    }

    private static double number(final String name, final String value) {
        try {
            final double number = Double.parseDouble(value);
            if (Double.isFinite(number)) {
                return number;
            }
        } catch (final NumberFormatException e) {
            // Refused below, naming the field; the text is the caller's own.
        }
        throw ForgeIssuesRefused.refused(name, null);
    }

    private List<IssuesCreateRequestIssueFieldValuesInner> ownValues(
            final IssueCall call,
            final References.Repository repository,
            final Map<String, String> fields) {
        final Map<String, String> given = new TreeMap<>(fields);
        given.values().removeIf(String::isEmpty);
        if (given.isEmpty()) {
            return List.of();
        }
        final List<IssueField> known = issueFields(call, repository);
        final List<IssuesCreateRequestIssueFieldValuesInner> values = new ArrayList<>();
        for (final Map.Entry<String, String> entry : given.entrySet()) {
            final String name = entry.getKey();
            final IssueField field =
                    known.stream()
                            .filter(candidate -> name.equals(candidate.name()))
                            .findFirst()
                            .orElseThrow(() -> ForgeIssuesRefused.refused(name, null));
            values.add(
                    new IssuesCreateRequestIssueFieldValuesInner(
                            field.id(), ownValue(field, name, entry.getValue())));
        }
        return values;
    }

    private static Object ownValue(final IssueField field, final String name, final String value) {
        final IssueField.DataTypeEnum type = field.dataType();
        if (type == IssueField.DataTypeEnum.SINGLE_SELECT) {
            final List<IssueFieldOptionsInner> options = field.options();
            if (options == null
                    || options.stream().noneMatch(option -> value.equals(option.name()))) {
                throw ForgeIssuesRefused.refused(name, null);
            }
            // GitHub takes a single select's option by its name.
            return value;
        }
        if (type == IssueField.DataTypeEnum.TEXT || type == IssueField.DataTypeEnum.DATE) {
            return value;
        }
        if (type == IssueField.DataTypeEnum.NUMBER) {
            try {
                return new BigDecimal(value);
            } catch (final NumberFormatException e) {
                throw ForgeIssuesRefused.refused(name, null);
            }
        }
        // A multiple select has no one text that names its options without doubt.
        throw ForgeIssuesRefused.refused(name, null);
    }

    private List<IssueField> issueFields(
            final IssueCall call, final References.Repository repository) {
        try {
            return pace.read(call, () -> call.rest().issueFields(call.token(), repository.owner()));
        } catch (final GitHubException e) {
            if (e.kind() == FailureKind.NOT_FOUND) {
                // A user's repository has no organization, so it keeps no issue fields.
                return List.of();
            }
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
        }
    }

    private Issue read(final IssueCall call, final References.Issue issue) {
        final Issue read;
        try {
            read =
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
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false);
        }
        if (read.pullRequest() != null) {
            // GitHub answers a pull request by its number too, yet links none as an issue.
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        return read;
    }

    private Issue send(
            final IssueCall call,
            final References.Repository repository,
            final NewIssue issue,
            final List<IssuesCreateRequestIssueFieldValuesInner> ownValues) {
        // An empty list is left out, so the request is the one without it.
        final IssuesCreateRequest request =
                new IssuesCreateRequest(
                        issue.title(),
                        issue.body(),
                        null,
                        issue.labels().isEmpty() ? null : issue.labels(),
                        issue.assignees().isEmpty() ? null : issue.assignees(),
                        ownValues.isEmpty() ? null : ownValues,
                        issue.type(),
                        null);
        try {
            return pace.write(
                    call,
                    () ->
                            call.rest()
                                    .createIssue(
                                            call.token(),
                                            repository.owner(),
                                            repository.name(),
                                            request),
                    true);
        } catch (final GitHubException e) {
            throw failed(e, CREATE, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
    }

    /**
     * Names a failed write: one GitHub refused names the write and no issue, since nothing was
     * made; every other failure as its kind names it.
     */
    private static ForgeIssuesRefused failed(
            final GitHubException failure,
            final String write,
            final ForgeIssuesRefused.Reason missing) {
        if (failure.kind() == FailureKind.REFUSED && !failure.singleSignOnRequired()) {
            final ForgeIssuesRefused refused = ForgeIssuesRefused.refused(write, null);
            refused.initCause(failure);
            return refused;
        }
        return IssueFailures.of(failure, missing, true);
    }

    private void place(
            final IssueCall call,
            final References.Issue made,
            final String nodeId,
            final String projectId,
            final List<BoardValue> values) {
        final Batch<String> added =
                step(
                        call,
                        BOARD,
                        made,
                        () ->
                                call.projects()
                                        .addProjectItems(call.token(), projectId, List.of(nodeId)));
        final String itemId = saved(BOARD, made, added, 1).get(0);
        for (int from = 0; from < values.size(); from += GitHubGraphQl.MAX_FIELD_WRITES) {
            final List<BoardValue> part =
                    values.subList(
                            from, Math.min(values.size(), from + GitHubGraphQl.MAX_FIELD_WRITES));
            saved(
                    FIELDS,
                    made,
                    step(
                            call,
                            FIELDS,
                            made,
                            () ->
                                    call.projects()
                                            .setFieldValues(
                                                    call.token(),
                                                    projectId,
                                                    part.stream()
                                                            .map(value -> value.on(itemId))
                                                            .toList())),
                    part.size());
        }
    }

    /**
     * Sends one write of a create's step once, after the issue exists: every failure names the step
     * and the issue made, so the caller finishes it rather than create a second.
     */
    private <T> T step(
            final IssueCall call,
            final String step,
            final References.Issue made,
            final Supplier<T> write) {
        try {
            return pace.write(call, write, false);
        } catch (final RuntimeException e) {
            final ForgeIssuesRefused refused = ForgeIssuesRefused.refused(step, made.reference());
            refused.initCause(e);
            throw refused;
        }
    }

    private static List<String> saved(
            final String step,
            final References.Issue made,
            final Batch<String> batch,
            final int sent) {
        final List<String> values = new ArrayList<>();
        for (final Batch.Outcome<String> outcome : batch.outcomes()) {
            final String value = outcome.value();
            if (value == null) {
                final ForgeIssuesRefused refused =
                        ForgeIssuesRefused.refused(step, made.reference());
                refused.initCause(
                        new IllegalStateException("GitHub refused the part: " + outcome.error()));
                throw refused;
            }
            values.add(value);
        }
        if (values.size() != sent) {
            // A part GitHub did not answer may or may not be saved.
            throw ForgeIssuesRefused.refused(step, made.reference());
        }
        return values;
    }

    private static long offset(final @Nullable String cursor) {
        if (cursor == null) {
            return 0;
        }
        if (!cursor.matches("[0-9]{1,12}")) {
            throw new IllegalArgumentException("cursor is not one this adapter answered");
        }
        final long offset = Long.parseLong(cursor);
        if (offset / PER_PAGE >= Integer.MAX_VALUE) {
            // Its page's number would pass what GitHub's page parameter holds.
            throw new IllegalArgumentException("cursor is not one this adapter answered");
        }
        return offset;
    }

    private static TrackerComment comment(
            final org.fuin.porelo.forge.github.model.IssueComment comment) {
        final SimpleUser user = comment.user();
        final String body = comment.body();
        return new TrackerComment(
                String.valueOf(comment.id()),
                body == null ? "" : body,
                user == null ? null : user.login(),
                time(comment.createdAt()));
    }

    private static String time(final OffsetDateTime time) {
        return DateTimeFormatter.ISO_INSTANT.format(
                time.toInstant().truncatedTo(ChronoUnit.SECONDS));
    }

    /** The bytes a comment takes in an answer, its texts escaped as JSON escapes them. */
    private static long bytes(final TrackerComment comment) {
        final String author = comment.author();
        return COMMENT_FRAMING
                + escaped(comment.id())
                + escaped(comment.body())
                + (author == null ? 0 : escaped(author))
                + escaped(comment.created());
    }

    private static long escaped(final String text) {
        long bytes = text.getBytes(StandardCharsets.UTF_8).length;
        for (int index = 0; index < text.length(); index++) {
            final char c = text.charAt(index);
            if (c == '"' || c == '\\') {
                bytes += 1;
            } else if (c < 0x20) {
                // Written as a six-character escape in place of its one byte.
                bytes += 5;
            }
        }
        return bytes;
    }
}
