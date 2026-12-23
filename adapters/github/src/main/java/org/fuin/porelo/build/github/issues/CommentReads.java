package org.fuin.porelo.build.github.issues;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.TrackerComment;
import org.jspecify.annotations.Nullable;

/**
 * Reads an issue's comments and a repository's labels from GitHub at each call: no cache holds
 * them.
 */
public final class CommentReads {

    /** How many comments or labels GitHub is asked for in one page, its most. */
    static final int PER_PAGE = 100;

    /** The most pages of labels read, far above any repository's labels. */
    static final int MOST_LABEL_PAGES = 100;

    /** The most bytes a page of comments holds, below 1 MiB so the answer's framing fits too. */
    static final int MOST_PAGE_BYTES = 1024 * 1024 - 4096;

    /** What one comment's names and punctuation take in an answer beside its texts. */
    private static final int COMMENT_FRAMING = 128;

    private final Pace pace;

    /**
     * Makes the reads.
     *
     * @param pace The pace every request goes through.
     */
    public CommentReads(final Pace pace) {
        this.pace = pace;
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
    public CommentPage comments(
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
    public List<IssueLabel> labels(final IssueCall call, final References.Repository repository) {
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
        final URI url = comment.htmlUrl();
        return new TrackerComment(
                String.valueOf(comment.id()),
                body == null ? "" : body,
                user == null ? null : user.login(),
                IssueAnswers.standing(comment.authorAssociation()),
                time(comment.createdAt()),
                url == null ? null : url.toString());
    }

    private static String time(final OffsetDateTime time) {
        return DateTimeFormatter.ISO_INSTANT.format(
                time.toInstant().truncatedTo(ChronoUnit.SECONDS));
    }

    /** The bytes a comment takes in an answer, its texts escaped as JSON escapes them. */
    private static long bytes(final TrackerComment comment) {
        final String author = comment.author();
        final String url = comment.url();
        return COMMENT_FRAMING
                + escaped(comment.id())
                + escaped(comment.body())
                + (author == null ? 0 : escaped(author))
                + (url == null ? 0 : escaped(url))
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
