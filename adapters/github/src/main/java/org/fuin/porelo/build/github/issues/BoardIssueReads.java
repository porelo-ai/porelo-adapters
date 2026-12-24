package org.fuin.porelo.build.github.issues;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuesProtocol;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Reads named issues with their values on a project's board, up to a hundred in one GraphQL query
 * by repository and number, a query GitHub finds too costly asked again smaller. The answer stops
 * before the issue that would take its titles and bodies past the contract's 1 MiB, and always
 * holds at least one.
 */
public final class BoardIssueReads {

    private static final ForgeIssuesRefused.Reason MISSING =
            ForgeIssuesRefused.Reason.NO_SUCH_SCOPE;

    private final Pace pace;

    /**
     * Reads through a pace.
     *
     * @param pace The pace every request goes through.
     */
    public BoardIssueReads(final Pace pace) {
        this.pace = pace;
    }

    /**
     * Reads the issues.
     *
     * @param call The call.
     * @param scope The project's address.
     * @param references The issues' references, distinct.
     * @return The leading issues in the order asked, null where GitHub shows none, the number is a
     *     pull request's, or the reference names no GitHub issue at all.
     * @throws ForgeIssuesRefused NoSuchScope for a scope GitHub does not show, or the error a
     *     failure of GitHub's names.
     */
    List<@Nullable TrackerIssue> read(
            final IssueCall call, final String scope, final List<String> references) {
        final References.Project project = References.project(scope);
        return read(call, ProjectFieldsRead.read(call, project, pace), references);
    }

    /**
     * Reads the issues as {@link #read(IssueCall, String, List)} does, with the board's fields the
     * caller read, so rounds of reads of one call ask for them once.
     *
     * @param call The call.
     * @param look The board's fields.
     * @param references The issues' references, distinct.
     * @return As {@link #read(IssueCall, String, List)} answers.
     */
    public List<@Nullable TrackerIssue> read(
            final IssueCall call, final ProjectFieldsRead look, final List<String> references) {
        // A reference of no GitHub issue holds its place as null, as one GitHub shows none for.
        final List<GitHubGraphQl.@Nullable IssueNumber> numbers = new ArrayList<>();
        for (final String reference : references) {
            numbers.add(numberOf(reference));
        }
        final IssueAnswers.Board fields = IssueAnswers.Board.of(look);
        final List<@Nullable TrackerIssue> answer = new ArrayList<>();
        long bytes = 0;
        int size = GitHubGraphQl.MAX_ISSUES;
        for (int from = 0; from < numbers.size(); ) {
            final List<GitHubGraphQl.@Nullable IssueNumber> chunk =
                    new ArrayList<>(numbers.subList(from, Math.min(numbers.size(), from + size)));
            final List<GitHubGraphQl.IssueNumber> asked = new ArrayList<>();
            for (final GitHubGraphQl.@Nullable IssueNumber each : chunk) {
                if (each != null) {
                    asked.add(each);
                }
            }
            final List<GitHubGraphQl.@Nullable IssueOnBoard> placed = new ArrayList<>();
            try {
                final List<GitHubGraphQl.@Nullable IssueOnBoard> read =
                        asked.isEmpty()
                                ? List.of()
                                : pace.read(
                                                call,
                                                () ->
                                                        call.projects()
                                                                .issueBoardByNumber(
                                                                        call.token(),
                                                                        List.copyOf(asked),
                                                                        fields.projectId()))
                                        .issues();
                if (read.size() != asked.size()) {
                    throw IssueCall.unreachable();
                }
                int at = 0;
                for (final GitHubGraphQl.@Nullable IssueNumber each : chunk) {
                    placed.add(each == null ? null : unarchived(read.get(at++)));
                }
            } catch (final GitHubException e) {
                if (chunk.size() > 1 && IssueFailures.tooCostly(e)) {
                    size = Math.max(1, chunk.size() / 2);
                    continue;
                }
                throw IssueFailures.of(e, MISSING, false);
            }
            // Cut by the measure the server holds the answer to: the titles and bodies of the
            // issues, the first place always kept.
            int kept = 0;
            for (final GitHubGraphQl.@Nullable IssueOnBoard on : placed) {
                if (on != null) {
                    final long add = text(on.issue().title()) + text(on.issue().body());
                    if (answer.size() + kept > 0 && bytes + add > IssuesProtocol.MAX_TEXT_BYTES) {
                        break;
                    }
                    bytes += add;
                }
                kept++;
            }
            answer.addAll(answered(call, placed.subList(0, kept), fields));
            if (kept < chunk.size()) {
                break;
            }
            from += chunk.size();
        }
        return answer;
    }

    /**
     * Returns the number GitHub reads a reference by, or null for a reference of no GitHub issue:
     * not of the form owner/repository#number, or a number past GitHub's int.
     */
    private static GitHubGraphQl.@Nullable IssueNumber numberOf(final String reference) {
        final References.Issue issue;
        try {
            issue = References.issue(reference);
        } catch (final ForgeIssuesRefused e) {
            return null;
        }
        if (issue.number() > Integer.MAX_VALUE) {
            return null;
        }
        return new GitHubGraphQl.IssueNumber(
                issue.owner(), issue.repository(), (int) issue.number());
    }

    /**
     * An issue as a write left it on a board: its node id, its item there or null when it is not on
     * the board, its answer with the board's values, and the latest time GitHub gave the issue or
     * one of its values there, and the node ids of the issues its parent, first sub-issues and
     * first blockers are, by reference, which a write of its links names them by.
     *
     * @param issueId Its node id.
     * @param itemId Its item on the board, or null.
     * @param issue Its answer.
     * @param newest The latest time GitHub gave it or one of its values.
     * @param links Node ids of its linked issues, by reference.
     */
    public record Placed(
            String issueId,
            @Nullable String itemId,
            TrackerIssue issue,
            Instant newest,
            Map<String, String> links) {}

    /**
     * Reads back issues a write touched, with their place and values on a board, 100 a request.
     *
     * @param call The call.
     * @param look The board's fields as read after the write.
     * @param references The issues' references.
     * @return One entry per reference in order: null where GitHub shows no such issue.
     * @throws ForgeIssuesRefused The error a failure of GitHub's names.
     */
    public List<@Nullable Placed> readBack(
            final IssueCall call, final ProjectFieldsRead look, final List<String> references) {
        final IssueAnswers.Board fields = IssueAnswers.Board.of(look);
        final List<@Nullable Placed> answer = new ArrayList<>();
        int size = GitHubGraphQl.MAX_ISSUES;
        for (int from = 0; from < references.size(); ) {
            final List<String> chunk =
                    references.subList(from, Math.min(references.size(), from + size));
            final List<GitHubGraphQl.IssueNumber> asked = new ArrayList<>();
            for (final String reference : chunk) {
                final GitHubGraphQl.@Nullable IssueNumber number = numberOf(reference);
                if (number != null) {
                    asked.add(number);
                }
            }
            final List<GitHubGraphQl.@Nullable IssueOnBoard> read;
            try {
                read =
                        asked.isEmpty()
                                ? List.of()
                                : pace.read(
                                                call,
                                                () ->
                                                        call.projects()
                                                                .issueBoardByNumber(
                                                                        call.token(),
                                                                        List.copyOf(asked),
                                                                        fields.projectId()))
                                        .issues();
            } catch (final GitHubException e) {
                if (chunk.size() > 1 && IssueFailures.tooCostly(e)) {
                    size = Math.max(1, chunk.size() / 2);
                    continue;
                }
                throw IssueFailures.of(e, MISSING, false);
            }
            if (read.size() != asked.size()) {
                throw IssueCall.unreachable();
            }
            final List<GitHubGraphQl.@Nullable IssueOnBoard> placed = new ArrayList<>();
            int at = 0;
            for (final String reference : chunk) {
                placed.add(numberOf(reference) == null ? null : unarchived(read.get(at++)));
            }
            final List<@Nullable TrackerIssue> answered = answered(call, placed, fields);
            for (int one = 0; one < placed.size(); one++) {
                final GitHubGraphQl.@Nullable IssueOnBoard on = placed.get(one);
                final @Nullable TrackerIssue issue = answered.get(one);
                answer.add(
                        on == null || issue == null
                                ? null
                                : new Placed(
                                        on.issue().id(),
                                        on.itemId(),
                                        issue,
                                        newest(on),
                                        links(on.issue())));
            }
            from += chunk.size();
        }
        return answer;
    }

    /**
     * Answers items a write read back with its mutation as issues placed on the board, without a
     * read of their own unless a list of one was cut.
     *
     * @param call The call.
     * @param look The board's fields.
     * @param items The items read back, each of an issue.
     * @return One entry per item, in order.
     * @throws ForgeIssuesRefused The error a failure of GitHub's names, for a cut list read again.
     */
    public List<Placed> placed(
            final IssueCall call,
            final ProjectFieldsRead look,
            final List<GitHubGraphQl.ProjectItem> items) {
        final IssueAnswers.Board fields = IssueAnswers.Board.of(look);
        final List<IssueLists.Read> reads = new ArrayList<>();
        for (final GitHubGraphQl.ProjectItem item : items) {
            reads.add(
                    new IssueLists.Read(
                            java.util.Objects.requireNonNull(item.issue()),
                            item.id(),
                            item.values(),
                            item.valuesPage(),
                            item.archived()));
        }
        final List<IssueLists.Read> refreshed =
                IssueLists.refresh(call, pace, reads, look.projectId(), MISSING);
        final List<IssueAnswers.Whole> wholes = IssueLists.whole(call, pace, refreshed, MISSING);
        final List<Placed> answer = new ArrayList<>();
        for (int at = 0; at < wholes.size(); at++) {
            final IssueLists.Read read = refreshed.get(at);
            Instant newest = read.issue().updatedAt();
            for (final GitHubGraphQl.ItemValue value : read.values()) {
                final @Nullable Instant set = value.updatedAt();
                if (set != null && set.isAfter(newest)) {
                    newest = set;
                }
            }
            answer.add(
                    new Placed(
                            read.issue().id(),
                            read.itemId(),
                            IssueAnswers.answer(call.web(), wholes.get(at), fields, null),
                            newest,
                            links(read.issue())));
        }
        return answer;
    }

    /**
     * Answers an issue whose item on the board is archived as one with no item, without the item's
     * values, as the cache answers it: GitHub's items list leaves an archived item out, and a read
     * by number names it, so without this one issue would have two versions. That it is archived
     * stays told, since no version covers it.
     */
    private static GitHubGraphQl.@Nullable IssueOnBoard unarchived(
            final GitHubGraphQl.@Nullable IssueOnBoard on) {
        if (on == null || on.itemId() == null || !on.archived()) {
            return on;
        }
        return withoutItem(on);
    }

    /** {@return an issue as read, without its item on the board and the item's values} */
    private static GitHubGraphQl.IssueOnBoard withoutItem(final GitHubGraphQl.IssueOnBoard on) {
        return new GitHubGraphQl.IssueOnBoard(
                on.issue(),
                null,
                List.of(),
                new GitHubGraphQl.PageInfo(false, null),
                0,
                on.archived());
    }

    /**
     * Tells which issues GitHub holds an archived item of in a project, a hundred a request.
     *
     * @param call The call.
     * @param projectId The project's node id.
     * @param issueIds The issues' node ids, distinct.
     * @return The node ids of those whose item is archived.
     * @throws ForgeIssuesRefused The error a failure of GitHub's names.
     */
    public Set<String> archived(
            final IssueCall call, final String projectId, final List<String> issueIds) {
        final Set<String> archived = new HashSet<>();
        IssueLists.byId(call, pace, issueIds, projectId, MISSING)
                .forEach(
                        (id, on) -> {
                            if (on != null && on.itemId() != null && on.archived()) {
                                archived.add(id);
                            }
                        });
        return archived;
    }

    private static Map<String, String> links(final GitHubGraphQl.BoardIssue issue) {
        final Map<String, String> ids = new java.util.HashMap<>();
        final GitHubGraphQl.@Nullable IssueParent parent = issue.parent();
        if (parent != null) {
            ids.put(IssueAnswers.reference(parent.repository(), parent.number()), parent.id());
        }
        for (final GitHubGraphQl.IssueRef ref : issue.subIssues().nodes()) {
            ids.put(IssueAnswers.reference(ref.repository(), ref.number()), ref.id());
        }
        for (final GitHubGraphQl.IssueRef ref : issue.blockedBy().nodes()) {
            ids.put(IssueAnswers.reference(ref.repository(), ref.number()), ref.id());
        }
        return Map.copyOf(ids);
    }

    private static Instant newest(final GitHubGraphQl.IssueOnBoard on) {
        Instant newest = on.issue().updatedAt();
        for (final GitHubGraphQl.ItemValue value : on.values()) {
            final @Nullable Instant at = value.updatedAt();
            if (at != null && at.isAfter(newest)) {
                newest = at;
            }
        }
        return newest;
    }

    private List<@Nullable TrackerIssue> answered(
            final IssueCall call,
            final List<GitHubGraphQl.@Nullable IssueOnBoard> read,
            final IssueAnswers.Board fields) {
        final List<IssueLists.@Nullable Read> reads = new ArrayList<>();
        final List<String> incomplete = new ArrayList<>();
        for (final GitHubGraphQl.@Nullable IssueOnBoard on : read) {
            if (on == null) {
                reads.add(null);
                continue;
            }
            final IssueLists.Read one =
                    IssueLists.Read.of(
                            on, on.itemId() == null && !on.archived() ? null : on.archived());
            reads.add(one);
            if (one.incomplete() && !incomplete.contains(on.issue().id())) {
                incomplete.add(on.issue().id());
            }
        }
        final Map<String, GitHubGraphQl.@Nullable IssueOnBoard> again =
                IssueLists.byId(call, pace, incomplete, fields.projectId(), MISSING);
        final List<IssueLists.Read> whole = new ArrayList<>();
        for (int at = 0; at < reads.size(); at++) {
            final IssueLists.@Nullable Read one = reads.get(at);
            if (one != null && again.containsKey(one.issue().id())) {
                // The lists a read cut come whole from a read by id; one gone meanwhile is null.
                final GitHubGraphQl.@Nullable IssueOnBoard on = again.get(one.issue().id());
                // An issue answered with no item stays so, its archived item read by id too.
                reads.set(
                        at,
                        on == null
                                ? null
                                : IssueLists.Read.of(
                                        one.itemId() == null ? withoutItem(on) : on,
                                        one.archived()));
            }
        }
        for (final IssueLists.@Nullable Read one : reads) {
            if (one != null) {
                whole.add(one);
            }
        }
        final List<IssueAnswers.Whole> wholes = IssueLists.whole(call, pace, whole, MISSING);
        final List<@Nullable TrackerIssue> issues = new ArrayList<>();
        int next = 0;
        for (final IssueLists.@Nullable Read one : reads) {
            issues.add(
                    one == null
                            ? null
                            : IssueAnswers.answer(call.web(), wholes.get(next++), fields, null));
        }
        return issues;
    }

    private static long text(final @Nullable String text) {
        return text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
    }
}
