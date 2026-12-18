package org.fuin.porelo.build.github.issues;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntFunction;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.PrivateUser;
import org.fuin.porelo.forge.github.model.PublicUser;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * Finds at GitHub what a create with an unclear answer may have made: an issue or a comment of the
 * same text and author, made since the create was sent, that no answer or lookup of this process
 * named already. A lookup that cannot read every page fails, so it never reads as having found
 * nothing.
 */
public final class WriteLookup {

    /** How far GitHub's clock may lie behind this machine's. */
    static final Duration CLOCKS_APART = Duration.ofMinutes(2);

    /** The most pages read of what changed since a create was sent. */
    static final int MOST_PAGES = 20;

    private static final int PER_PAGE = 100;

    /**
     * What a create may have made.
     *
     * @param items The issues or comments that match.
     * @param ours Whether the token's account is known to have made them; one of nobody known is
     *     never taken as made.
     * @param <T> Issue or comment.
     */
    public record Found<T>(List<T> items, boolean ours) {

        /** Copies the items. */
        public Found {
            items = List.copyOf(items);
        }
    }

    private final Pace pace;

    /**
     * Makes the lookup.
     *
     * @param pace The pace every request goes through, which knows what was named already.
     */
    public WriteLookup(final Pace pace) {
        this.pace = pace;
    }

    /**
     * Finds the issues a create may have made.
     *
     * @param call The call.
     * @param repository The repository.
     * @param title The title sent.
     * @param body The body sent.
     * @param sent When the create was sent.
     * @return The issues that match, pull requests left out.
     */
    public Found<Issue> issues(
            final IssueCall call,
            final References.Repository repository,
            final String title,
            final @Nullable String body,
            final Instant sent) {
        final Instant since = since(sent);
        final List<Issue> found =
                pages(
                        page ->
                                pace.read(
                                        call,
                                        () ->
                                                call.rest()
                                                        .issues(
                                                                call.token(),
                                                                repository.owner(),
                                                                repository.name(),
                                                                "all",
                                                                null,
                                                                since,
                                                                page,
                                                                PER_PAGE)),
                        issue ->
                                issue.pullRequest() == null
                                        && made(issue.createdAt(), since)
                                        && text(issue.title()).equals(text(title))
                                        && text(issue.body()).equals(text(body))
                                        && !pace.named(issue.nodeId()));
        return ours(call, found, Issue::user);
    }

    /**
     * Finds the comments a create may have made.
     *
     * @param call The call.
     * @param issue The issue commented.
     * @param body The text sent.
     * @param sent When the comment was sent.
     * @return The comments that match.
     */
    public Found<IssueComment> comments(
            final IssueCall call,
            final References.Issue issue,
            final String body,
            final Instant sent) {
        final Instant since = since(sent);
        final List<IssueComment> found =
                pages(
                        page ->
                                pace.read(
                                        call,
                                        () ->
                                                call.rest()
                                                        .issueComments(
                                                                call.token(),
                                                                issue.owner(),
                                                                issue.repository(),
                                                                issue.number(),
                                                                since,
                                                                page,
                                                                PER_PAGE)),
                        comment ->
                                made(comment.createdAt(), since)
                                        && text(comment.body()).equals(text(body))
                                        && !pace.named(comment.nodeId()));
        return ours(call, found, IssueComment::user);
    }

    private static <T> List<T> pages(
            final IntFunction<Page<T>> read, final java.util.function.Predicate<T> matches) {
        final List<T> found = new ArrayList<>();
        for (int page = 1; page <= MOST_PAGES; page++) {
            final Page<T> one = read.apply(page);
            one.items().stream().filter(matches).forEach(found::add);
            if (!one.more()) {
                return found;
            }
        }
        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    /** Leaves out what somebody else made, where GitHub tells whose token the call goes with. */
    private <T> Found<T> ours(
            final IssueCall call, final List<T> found, final Function<T, @Nullable SimpleUser> by) {
        if (found.isEmpty()) {
            return new Found<>(found, true);
        }
        final String login;
        try {
            login =
                    switch (pace.read(call, () -> call.rest().user(call.token()))) {
                        case PrivateUser user -> user.login();
                        case PublicUser user -> user.login();
                        default ->
                                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
                    };
        } catch (final GitHubException e) {
            if (e.kind() != FailureKind.REFUSED && e.kind() != FailureKind.NOT_FOUND) {
                throw e;
            }
            // An app's token is nobody's: a person has to tell whose these are.
            return new Found<>(found, false);
        }
        return new Found<>(
                found.stream()
                        .filter(
                                each -> {
                                    final @Nullable SimpleUser user = by.apply(each);
                                    return user != null && login.equalsIgnoreCase(user.login());
                                })
                        .toList(),
                true);
    }

    /** GitHub tells times in whole seconds, by a clock of its own. */
    private static Instant since(final Instant sent) {
        return sent.minus(CLOCKS_APART).truncatedTo(ChronoUnit.SECONDS);
    }

    private static boolean made(final OffsetDateTime at, final Instant since) {
        return !at.toInstant().isBefore(since);
    }

    /** A text as two that differ only in line ends or the space around them compare. */
    private static String text(final @Nullable String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n').strip();
    }
}
