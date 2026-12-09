package org.fuin.porelo.build.github.tracker;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.issues.GitHubIssues;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.IssuesProtocol;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.UnlistedList;
import org.fuin.porelo.issues.api.UnlistedPage;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.jspecify.annotations.Nullable;

/**
 * The open issues of the board's repositories that are no items of it, read through the
 * repositories' lists. One token holds every list's mark and the numbers of the issues it answered,
 * so a list GitHub answers whole tells what left it by those numbers, and a list that failed keeps
 * its old entry for the next question.
 */
final class UnlistedViews {

    /** The token's form; a token of another form is of no use and answers whole. */
    private static final String FORM = "u1:";

    private UnlistedViews() {}

    /** One list as a token holds it: its mark, and the numbers of its issues answered. */
    record Entry(String mark, List<Long> numbers) {

        /** Copies the numbers. */
        Entry {
            numbers = List.copyOf(numbers);
        }
    }

    /**
     * Reads the view.
     *
     * @param issues Reads the lists.
     * @param access The access of the call.
     * @param board The board's address.
     * @param scopes The board's repositories.
     * @param model The board's facts the issues are made by.
     * @param since The token of an earlier answer, or null.
     * @param progress Told after every page.
     * @return The answer.
     */
    /**
     * The lists as one read answers them.
     *
     * @param token Every list's mark and the numbers it answered, for the next question.
     * @param changed The issues that changed or came into the lists; every one when whole.
     * @param gone The issues that left the lists.
     * @param whole Whether no usable token was given, so changed is every such issue.
     * @param failed The scopes whose list was refused, with why.
     */
    record Lists(
            ChangeToken token,
            List<Issue> changed,
            List<IssueRef> gone,
            boolean whole,
            Map<ScopeRef, Failure> failed) {

        /** Copies the collections. */
        Lists {
            changed = List.copyOf(changed);
            gone = List.copyOf(gone);
            failed = Map.copyOf(failed);
        }

        /** {@return the lists as the interface's whole picture} */
        UnlistedContent content() {
            return new UnlistedContent(changed, failed);
        }
    }

    static Lists read(
            final GitHubIssues issues,
            final ForgeAccess access,
            final String board,
            final List<ScopeRef> scopes,
            final IssueModel.Board model,
            final @Nullable ChangeToken since,
            final Progress progress) {
        final @Nullable Map<String, Entry> before = since == null ? null : decode(since.value());
        final boolean whole = before == null;
        final Map<String, Entry> after = new TreeMap<>();
        final List<Issue> changed = new ArrayList<>();
        final List<IssueRef> gone = new ArrayList<>();
        final Map<ScopeRef, Failure> failed = new LinkedHashMap<>();
        final List<String> all = scopes.stream().map(ScopeRef::value).toList();
        for (int from = 0; from < all.size(); from += IssuesProtocol.MAX_UNLISTED_SCOPES) {
            final List<String> chunk =
                    all.subList(
                            from, Math.min(all.size(), from + IssuesProtocol.MAX_UNLISTED_SCOPES));
            final Map<String, String> marks = new LinkedHashMap<>();
            if (before != null) {
                for (final String scope : chunk) {
                    final @Nullable Entry entry = before.get(scope);
                    if (entry != null) {
                        marks.put(scope, entry.mark());
                    }
                }
            }
            final Map<String, List<TrackerIssue>> byScope = new LinkedHashMap<>();
            @Nullable String cursor = null;
            List<UnlistedList> lists;
            do {
                final UnlistedPage page = issues.unlisted(access, board, chunk, marks, cursor);
                for (final TrackerIssue issue : page.issues()) {
                    byScope.computeIfAbsent(issue.scope(), s -> new ArrayList<>()).add(issue);
                    changed.add(IssueModel.of(issue, false, model));
                }
                progress.read(changed.size());
                cursor = page.cursor();
                lists = page.lists();
            } while (cursor != null);
            for (final UnlistedList list : lists) {
                final @Nullable Entry held = before == null ? null : before.get(list.scope());
                final @Nullable String refused = list.refused();
                final @Nullable String mark = list.changes();
                if (refused != null || mark == null) {
                    failed.put(
                            new ScopeRef(list.scope()),
                            Failures.reason(
                                    refused == null ? "UNREACHABLE" : refused, list.scope()));
                    if (held != null) {
                        after.put(list.scope(), held);
                    }
                    continue;
                }
                if (list.unchanged() && held != null) {
                    after.put(list.scope(), new Entry(mark, held.numbers()));
                    continue;
                }
                final List<TrackerIssue> listed = byScope.getOrDefault(list.scope(), List.of());
                final TreeSet<Long> now = new TreeSet<>();
                for (final TrackerIssue issue : listed) {
                    final @Nullable Long number = issue.number();
                    if (number != null) {
                        now.add(number);
                    }
                }
                if (list.delta()) {
                    final TreeSet<Long> kept =
                            new TreeSet<>(held == null ? List.of() : held.numbers());
                    for (final String ref : list.gone()) {
                        gone.add(new IssueRef(ref));
                        kept.remove(number(ref));
                    }
                    kept.addAll(now);
                    after.put(list.scope(), new Entry(mark, List.copyOf(kept)));
                    continue;
                }
                if (held != null) {
                    for (final Long number : held.numbers()) {
                        if (!now.contains(number)) {
                            gone.add(new IssueRef(reference(list.scope(), number)));
                        }
                    }
                }
                after.put(list.scope(), new Entry(mark, List.copyOf(now)));
            }
        }
        return new Lists(token(after), changed, gone, whole, failed);
    }

    /** Writes the token; one with no list in it still names its form, so it is never blank. */
    static ChangeToken token(final Map<String, Entry> lists) {
        final StringBuilder text = new StringBuilder();
        lists.forEach(
                (scope, entry) -> {
                    text.append(scope).append('\t').append(entry.mark()).append('\t');
                    final List<String> numbers =
                            entry.numbers().stream().map(String::valueOf).toList();
                    text.append(String.join(",", numbers)).append('\n');
                });
        return new ChangeToken(
                FORM
                        + Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(text.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /** Reads a token; null for one damaged or of another form, which answers whole. */
    static @Nullable Map<String, Entry> decode(final String token) {
        if (!token.startsWith(FORM)) {
            return null;
        }
        final String text;
        try {
            text =
                    new String(
                            Base64.getUrlDecoder().decode(token.substring(FORM.length())),
                            StandardCharsets.UTF_8);
        } catch (final IllegalArgumentException e) {
            return null;
        }
        final Map<String, Entry> lists = new TreeMap<>();
        for (final String line : text.split("\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            final String[] parts = line.split("\t", -1);
            if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank()) {
                return null;
            }
            final List<Long> numbers = new ArrayList<>();
            try {
                for (final String number : parts[2].split(",", -1)) {
                    if (!number.isEmpty()) {
                        numbers.add(Long.parseLong(number));
                    }
                }
            } catch (final NumberFormatException e) {
                return null;
            }
            lists.put(parts[0], new Entry(parts[1], numbers));
        }
        return lists;
    }

    /** An issue's reference from its repository's address and number. */
    private static String reference(final String scope, final long number) {
        final String path = java.net.URI.create(scope).getPath();
        return path.substring(1).replaceAll("/+$", "") + "#" + number;
    }

    private static long number(final String reference) {
        try {
            return Long.parseLong(reference.substring(reference.lastIndexOf('#') + 1));
        } catch (final NumberFormatException e) {
            return -1;
        }
    }
}
