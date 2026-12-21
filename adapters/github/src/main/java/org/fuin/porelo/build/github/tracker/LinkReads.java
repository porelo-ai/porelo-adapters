package org.fuin.porelo.build.github.tracker;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.ParallelReads;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.jspecify.annotations.Nullable;

/**
 * The hard refresh's read of the blockers and sub-issues of every listed issue whose list counts
 * any: a hundred issues a request, each sent to a lane as soon as the lists have named a hundred,
 * the fewer left sent once the lanes' lists have ended, and those of the lists read after the lanes
 * by the caller.
 */
final class LinkReads {

    /** The most issues one request asks for. */
    private static final int PAGE = 100;

    private final IssueCall call;

    private final Pace pace;

    private final String projectId;

    private final List<String> waiting = new ArrayList<>();

    private final Map<String, Links> read = new ConcurrentHashMap<>();

    private ParallelReads.@Nullable Lanes lanes;

    /**
     * An issue's links as read.
     *
     * @param blockedBy Every blocker's node id.
     * @param children Every sub-issue's node id, in GitHub's order.
     */
    private record Links(List<String> blockedBy, List<String> children) {}

    LinkReads(final IssueCall call, final Pace pace, final String projectId) {
        this.call = call;
        this.pace = pace;
        this.projectId = projectId;
    }

    /** Sends each full hundred to the lanes given; with none, they wait for {@link #rest()}. */
    synchronized void into(final ParallelReads.@Nullable Lanes lanes) {
        this.lanes = lanes;
    }

    /** Takes an issue whose links are to be read. */
    synchronized void offer(final String issueId) {
        waiting.add(issueId);
        final ParallelReads.@Nullable Lanes to = lanes;
        if (waiting.size() >= PAGE && to != null) {
            final List<String> some = List.copyOf(waiting);
            waiting.clear();
            to.addGraphQl(() -> read(some, to::failed));
        }
    }

    /** Sends the issues still waiting to the lanes, fewer than a hundred among them. */
    synchronized void flush() {
        final ParallelReads.@Nullable Lanes to = lanes;
        if (!waiting.isEmpty() && to != null) {
            final List<String> some = List.copyOf(waiting);
            waiting.clear();
            to.addGraphQl(() -> read(some, to::failed));
        }
    }

    /** Reads the links of the issues still waiting, on the caller. */
    void rest() {
        final List<String> some;
        synchronized (this) {
            some = List.copyOf(waiting);
            waiting.clear();
        }
        read(some, null);
    }

    /**
     * Reads the links of some issues; once a read beside it failed, it sends no further request.
     *
     * @param stopped Whether a read beside this one failed; null for none.
     */
    private void read(final List<String> ids, final @Nullable BooleanSupplier stopped) {
        for (final GitHubGraphQl.IssueOnBoard one :
                HardRefresh.byId(call, pace, projectId, ids, stopped)) {
            read.put(
                    one.issue().id(),
                    new Links(
                            HardRefresh.blockedBy(
                                    call, pace, one.issue().id(), one.issue().blockedBy(), stopped),
                            HardRefresh.children(
                                    call,
                                    pace,
                                    one.issue().id(),
                                    one.issue().subIssues(),
                                    stopped)));
        }
    }

    /** Puts the links read into the issues the cache takes, each in its place. */
    void applyTo(final Map<String, Cached.Issue> issues) {
        for (final Map.Entry<String, Links> entry : read.entrySet()) {
            final Cached.@Nullable Issue held = issues.get(entry.getKey());
            if (held != null) {
                issues.put(
                        held.id(),
                        Cache.withChildren(
                                HardRefresh.withLinks(
                                        held, held.parent(), entry.getValue().blockedBy()),
                                entry.getValue().children()));
            }
        }
    }
}
