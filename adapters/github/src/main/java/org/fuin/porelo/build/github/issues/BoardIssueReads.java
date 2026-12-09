package org.fuin.porelo.build.github.issues;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
final class BoardIssueReads {

    private static final ForgeIssuesRefused.Reason MISSING =
            ForgeIssuesRefused.Reason.NO_SUCH_SCOPE;

    private final Pace pace;

    BoardIssueReads(final Pace pace) {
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
        // A reference of no GitHub issue holds its place as null, as one GitHub shows none for.
        final List<GitHubGraphQl.@Nullable IssueNumber> numbers = new ArrayList<>();
        for (final String reference : references) {
            numbers.add(numberOf(reference));
        }
        final IssueAnswers.Board fields =
                IssueAnswers.Board.of(ProjectFieldsRead.read(call, project, pace));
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
                    placed.add(each == null ? null : read.get(at++));
                }
            } catch (final GitHubException e) {
                if (chunk.size() > 1 && IssueLists.tooCostly(e)) {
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
     * one of its values there.
     */
    record Placed(String issueId, @Nullable String itemId, TrackerIssue issue, Instant newest) {}

    /**
     * Reads back issues a write touched, with their place and values on a board, 100 a request.
     *
     * @param call The call.
     * @param look The board's fields as read after the write.
     * @param references The issues' references.
     * @return One entry per reference in order: null where GitHub shows no such issue.
     * @throws ForgeIssuesRefused The error a failure of GitHub's names.
     */
    List<@Nullable Placed> readBack(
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
                if (chunk.size() > 1 && IssueLists.tooCostly(e)) {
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
                placed.add(numberOf(reference) == null ? null : read.get(at++));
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
                                        on.archived() ? null : on.itemId(),
                                        issue,
                                        newest(on)));
            }
            from += chunk.size();
        }
        return answer;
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
                    IssueLists.Read.of(on, on.itemId() == null ? null : on.archived());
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
                reads.set(at, on == null ? null : IssueLists.Read.of(on, one.archived()));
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
