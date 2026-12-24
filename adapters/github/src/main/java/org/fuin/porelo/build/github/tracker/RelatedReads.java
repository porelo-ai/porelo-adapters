package org.fuin.porelo.build.github.tracker;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.fuin.porelo.build.github.issues.BoardIssueReads;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.Related;
import org.fuin.porelo.issues.api.view.View;
import org.jspecify.annotations.Nullable;

/**
 * Reads named issues and the issues around them in rounds: the named first, then their parents,
 * children and blockers together, then the parents' other children and the blockers' own blockers,
 * and blockers again until none is new. Each round asks for every issue it needs at once, a hundred
 * a request, so the read costs what the issues cost, never what the board holds.
 */
final class RelatedReads {

    private final BoardIssueReads issues;

    private final IssueCall call;

    private final ProjectFieldsRead look;

    private final IssueModel.Board board;

    private final Progress progress;

    private final UnaryOperator<TrackerIssue> links;

    private final Map<String, Issue> read = new LinkedHashMap<>();

    /** Asked and shown by GitHub as no issue, so no later round asks again. */
    private final Set<String> absent = new HashSet<>();

    private RelatedReads(
            final BoardIssueReads issues,
            final IssueCall call,
            final ProjectFieldsRead look,
            final IssueModel.Board board,
            final Progress progress,
            final UnaryOperator<TrackerIssue> links) {
        this.issues = issues;
        this.call = call;
        this.look = look;
        this.board = board;
        this.progress = progress;
        this.links = links;
    }

    /**
     * Reads a view of named issues.
     *
     * @param issues Reads issues by reference.
     * @param call The call every round belongs to.
     * @param look The board's fields, read once for every round.
     * @param view The issues and what is read around them.
     * @param progress Told after every round.
     * @param links Names in an issue read only the sub-issues and blockers an answer from the cache
     *     names, so the issue has the version its answer from the cache has.
     * @return The issues read, the named that GitHub does not show among the missing.
     */
    static IssueSet read(
            final BoardIssueReads issues,
            final IssueCall call,
            final ProjectFieldsRead look,
            final View.Issues view,
            final Progress progress,
            final UnaryOperator<TrackerIssue> links) {
        return new RelatedReads(issues, call, look, Schemas.board(look), progress, links)
                .read(view);
    }

    private IssueSet read(final View.Issues view) {
        final List<String> named = new ArrayList<>(new LinkedHashSet<>(refs(view.refs())));
        round(named);
        final Set<Related> with = view.with();
        final Set<String> parents = new LinkedHashSet<>();
        final Set<String> blockers = new LinkedHashSet<>();
        final Set<String> next = new LinkedHashSet<>();
        for (final String ref : named) {
            final @Nullable Issue issue = read.get(ref);
            if (issue == null) {
                continue;
            }
            final @Nullable IssueRef parent = issue.parent();
            if (parent != null
                    && (with.contains(Related.PARENT) || with.contains(Related.SIBLINGS))) {
                next.add(parent.value());
                parents.add(parent.value());
            }
            if (with.contains(Related.CHILDREN)) {
                next.addAll(refs(issue.children()));
            }
            if (with.contains(Related.BLOCKERS)) {
                for (final String blocker : refs(issue.blockedBy())) {
                    next.add(blocker);
                    blockers.add(blocker);
                }
            }
        }
        final Set<String> expanded = new HashSet<>();
        while (!next.isEmpty()) {
            round(new ArrayList<>(next));
            next.clear();
            if (with.contains(Related.SIBLINGS)) {
                for (final String parent : parents) {
                    final @Nullable Issue issue = read.get(parent);
                    if (issue != null && expanded.add("p " + parent)) {
                        next.addAll(refs(issue.children()));
                    }
                }
            }
            if (with.contains(Related.BLOCKERS)) {
                for (final String blocker : List.copyOf(blockers)) {
                    final @Nullable Issue issue = read.get(blocker);
                    if (issue != null && expanded.add("b " + blocker)) {
                        for (final String further : refs(issue.blockedBy())) {
                            next.add(further);
                            blockers.add(further);
                        }
                    }
                }
            }
            next.removeAll(read.keySet());
            next.removeAll(absent);
        }
        final Map<IssueRef, Issue> answer = new LinkedHashMap<>();
        read.forEach((ref, issue) -> answer.put(new IssueRef(ref), issue));
        final List<IssueRef> missing = new ArrayList<>();
        for (final String ref : named) {
            if (!read.containsKey(ref)) {
                missing.add(new IssueRef(ref));
            }
        }
        return new IssueSet(answer, missing);
    }

    /** Reads the issues not read yet, every one of them: a read cut short is asked on. */
    private void round(final List<String> refs) {
        final List<String> left = new ArrayList<>();
        for (final String ref : refs) {
            if (!read.containsKey(ref) && !absent.contains(ref)) {
                left.add(ref);
            }
        }
        while (!left.isEmpty()) {
            final List<@Nullable TrackerIssue> answered = issues.read(call, look, left);
            if (answered.isEmpty()) {
                // The read promises at least one issue; none would ask forever.
                throw new IllegalStateException("a read of issues by reference answered none");
            }
            for (int at = 0; at < answered.size(); at++) {
                final @Nullable TrackerIssue one = answered.get(at);
                if (one == null) {
                    absent.add(left.get(at));
                } else {
                    // A live item is told by the flag being false: null is no item, true an
                    // archived one, which counts as none.
                    read.put(
                            left.get(at),
                            IssueModel.of(
                                    links.apply(one), Boolean.FALSE.equals(one.archived()), board));
                }
            }
            left.subList(0, answered.size()).clear();
            progress.read(read.size());
        }
    }

    private static List<String> refs(final List<IssueRef> refs) {
        return refs.stream().map(IssueRef::value).toList();
    }
}
