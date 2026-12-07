package org.fuin.porelo.build.github.issues;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.CursorPage;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.ProjectItemSummary;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * The board's change tokens in the adapter process, kept between calls: a token marks a read of a
 * board or of a repository's issues not on it, and one unchanged since that read is answered from
 * GitHub's conditional reads, a 304 costing no rate.
 *
 * <p>A mark asks each page of the board's REST item list, and for a read of the issues not on it
 * each page of the repository's open issues too, with the tags the key's last mark kept, and keeps
 * the tags GitHub answers under a fresh random token. A board's item pages name its fields, so a
 * changed value changes a tag, and its fields are read whole and digested, so a changed field or
 * option shows too. As the tags are taken before the read's own pages, a change made while they are
 * read changes a tag and shows at the next look. What one token marks is kept apart from what
 * another does, by a salted digest of the token and never the token itself. The lock covers only
 * what is kept, never a request to GitHub; at most {@link #MOST_TOKENS} tokens and {@link
 * #MOST_KEYS} keys are kept, the least recently used dropped first.
 */
public class BoardChanges {

    /** The most tokens kept; an older one is changed at its next look. */
    static final int MOST_TOKENS = 512;

    /** The most boards whose last tags are kept for the next mark. */
    static final int MOST_KEYS = 256;

    /** The most pages a look asks of one list; a longer one is never unchanged. */
    static final int MOST_PAGES = 50;

    /** The items or issues one page asks for, as many as GitHub gives. */
    static final int PAGE_SIZE = 100;

    /** The longest token Porelo gives back. */
    static final int MOST_TOKEN_LENGTH = 256;

    /** The random bytes of a token. */
    private static final int TOKEN_BYTES = 16;

    /**
     * What a change token is kept for.
     *
     * @param web The instance's web root.
     * @param holder The salted digest of the token lent for the call, so another token, which may
     *     see other issues, never shares what this one saw.
     * @param scope The scope as Board names it.
     * @param which board or unlisted.
     * @param board The project of an unlisted read, "" for a board read.
     */
    public record Key(String web, String holder, String scope, String which, String board) {}

    /**
     * One page as GitHub last answered it.
     *
     * @param at Where it starts: its cursor or page number, null for the first.
     * @param etag Its tag, or null when GitHub gave none.
     * @param next Where the page after it starts, or null after the last.
     * @param full Whether it held a whole page, so a page after it may come without its tag
     *     changing.
     */
    private record PageTag(
            @Nullable String at, @Nullable String etag, @Nullable String next, boolean full) {}

    /** One answer to a conditional page read. */
    private record Answer(
            boolean changed, @Nullable String etag, @Nullable String next, boolean full) {}

    /** One list a key is looked at by: a project's items or a repository's open issues. */
    private record Source(String name, Asker asker) {}

    /** Asks one page of a list. */
    @FunctionalInterface
    private interface Asker {
        Answer ask(IssueCall call, @Nullable String at, @Nullable String etag);
    }

    /** The pages of each list of a key, by the list's name. */
    private record Tags(Map<String, List<PageTag>> lists) {

        static final Tags NONE = new Tags(Map.of());

        List<PageTag> of(final String name) {
            return lists.getOrDefault(name, List.of());
        }
    }

    /** What a token marks. */
    private record Marked(Key key, Tags tags) {}

    /** One list as asked now: its pages, whether any changed, and whether it was asked whole. */
    private record Walked(List<PageTag> pages, boolean changed, boolean whole) {}

    private final Pace pace;

    private final SecureRandom random = new SecureRandom();

    /** The salt a lent token is digested with, new with the process, so no digest outlives it. */
    private final byte[] salt = new byte[32];

    private final Map<String, Marked> tokens = recent(MOST_TOKENS);

    private final Map<Key, Tags> latest = recent(MOST_KEYS);

    /** The last failure of GitHub's a look fell back from, kept so its words are not lost. */
    private volatile @Nullable RuntimeException fellBack;

    /**
     * Constructor.
     *
     * @param pace The pace every request goes through.
     */
    public BoardChanges(final Pace pace) {
        this.pace = pace;
        random.nextBytes(salt);
    }

    /**
     * Names what a call reads, the call's token only by its salted digest.
     *
     * @param call The call.
     * @param scope The scope as Board names it.
     * @param which board or unlisted.
     * @param board The project of an unlisted read, "" for a board read.
     * @return The key.
     */
    public Key key(
            final IssueCall call, final String scope, final String which, final String board) {
        return new Key(call.web(), holder(call.token()), scope, which, board);
    }

    /**
     * Takes the board's change token as a read of it starts, so a change made while its pages are
     * read shows at the next look.
     *
     * <p>A key GitHub's conditional reads cannot cover (a user's project, a scope that names
     * nothing, a list longer than {@link #MOST_PAGES} pages) or a failure of GitHub's gets a token
     * kept nowhere, which is changed at every look.
     *
     * @param call The call.
     * @param key What is read.
     * @return The token, at most 256 characters, opaque to the caller.
     * @throws ForgeIssuesRefused RateLimited while GitHub's limit is spent.
     */
    public String mark(final IssueCall call, final Key key) {
        final String token = fresh();
        final List<Source> sources = sources(key);
        if (sources.isEmpty()) {
            return token;
        }
        final Tags known;
        synchronized (this) {
            known = latest.getOrDefault(key, Tags.NONE);
        }
        final Map<String, List<PageTag>> lists = new LinkedHashMap<>();
        try {
            for (final Source source : sources) {
                final Walked walked = walk(call, source, known.of(source.name()), false);
                if (!walked.whole()) {
                    return token;
                }
                lists.put(source.name(), walked.pages());
            }
        } catch (final GitHubException | ForgeIssuesRefused e) {
            // The read that follows answers for GitHub; this token is changed at its next look.
            fallBack(e);
            return token;
        }
        final Tags tags = new Tags(Map.copyOf(lists));
        synchronized (this) {
            latest.put(key, tags);
            tokens.put(token, new Marked(key, tags));
        }
        return token;
    }

    /**
     * Answers whether nothing changed since the token, asking GitHub only conditionally where it
     * can; a token this process does not know is changed.
     *
     * <p>Unchanged only when GitHub answers 304 for every page the token knows and the lists hold
     * as many pages; a full last page is asked whole, since a page after it never changes its tag.
     * A failure of GitHub's other than its rate limit answers changed.
     *
     * @param call The call.
     * @param key What is read.
     * @param since The token a read's last page answered.
     * @return Whether the board is unchanged since then.
     * @throws ForgeIssuesRefused RateLimited while GitHub's limit is spent or when GitHub refused a
     *     page for its rate.
     */
    public boolean unchanged(final IssueCall call, final Key key, final String since) {
        if (since.length() > MOST_TOKEN_LENGTH) {
            return false;
        }
        final Marked marked;
        synchronized (this) {
            marked = tokens.get(since);
        }
        if (marked == null || !marked.key().equals(key)) {
            return false;
        }
        final List<Source> sources = sources(key);
        if (sources.isEmpty()) {
            return false;
        }
        try {
            for (final Source source : sources) {
                final Walked walked = walk(call, source, marked.tags().of(source.name()), true);
                if (walked.changed()) {
                    return false;
                }
            }
        } catch (final GitHubException | ForgeIssuesRefused e) {
            fallBack(e);
            return false;
        }
        return true;
    }

    /**
     * Returns the last failure of GitHub's a mark or a look fell back from to a full read, GitHub's
     * own words in it or in its cause.
     *
     * @return The failure, or null while none came.
     */
    @Nullable RuntimeException lastFailure() {
        return fellBack;
    }

    /** Keeps a failure fallen back from; a spent rate limit is the caller's to answer instead. */
    private void fallBack(final RuntimeException failure) {
        if (failure instanceof ForgeIssuesRefused refused
                && refused.reason() == ForgeIssuesRefused.Reason.RATE_LIMITED) {
            throw refused;
        }
        fellBack = failure;
    }

    /** The lists a key is looked at by; none when GitHub's conditional reads cannot cover it. */
    private List<Source> sources(final Key key) {
        try {
            final List<Source> sources = new ArrayList<>();
            if (BoardSide.BOARD.name().equalsIgnoreCase(key.which())) {
                final References.Project project = References.project(key.scope());
                if (project.user()) {
                    return List.of();
                }
                // The fields come first: the item pages name them, so a changed value shows.
                final List<Long> named = new ArrayList<>();
                sources.add(fields(project, named));
                sources.add(items(project, named));
            } else if (BoardSide.UNLISTED.name().equalsIgnoreCase(key.which())) {
                final References.Repository repository = References.repository(key.scope());
                sources.add(issues(repository));
                // An issue put on the board or taken from it leaves its own time as it was; the
                // board's values are no part of an issue not on it.
                if (!key.board().isEmpty()) {
                    final References.Project project = References.project(key.board());
                    if (project.user()) {
                        return List.of();
                    }
                    sources.add(items(project, List.of()));
                }
            }
            return sources;
        } catch (final ForgeIssuesRefused e) {
            // A scope that names nothing is the read's to refuse; its token is never unchanged.
            return List.of();
        }
    }

    /**
     * A project's fields, read whole as one page whose tag is the digest of their definitions; the
     * ids of the fields a board answers are put in {@code named} for the item pages after it.
     */
    private Source fields(final References.Project project, final List<Long> named) {
        return new Source(
                "fields",
                (call, at, etag) -> {
                    final ProjectFieldsRead read = ProjectFieldsRead.read(call, project, pace);
                    named.clear();
                    for (final ProjectFieldsRead.Field field : read.fields().values()) {
                        if (named.size() < GitHubClient.MAX_FIELDS
                                && IssueAnswers.kind(field.dataType()) != null) {
                            named.add(field.databaseId());
                        }
                    }
                    final String digest = digest(read);
                    return new Answer(!digest.equals(etag), digest, null, false);
                });
    }

    /**
     * A project's item list, its pages naming the fields given so a change of their values changes
     * a page's tag; none named for a list whose values do not matter.
     */
    private Source items(final References.Project project, final List<Long> named) {
        return new Source(
                "items",
                (call, at, etag) -> {
                    final List<Long> fieldIds = List.copyOf(named);
                    final Conditional<CursorPage<ProjectItemSummary>> answer =
                            pace.read(
                                    call,
                                    () ->
                                            fieldIds.isEmpty()
                                                    ? call.rest()
                                                            .projectItemsIfChanged(
                                                                    call.token(),
                                                                    project.owner(),
                                                                    project.number(),
                                                                    at,
                                                                    PAGE_SIZE,
                                                                    etag)
                                                    : call.rest()
                                                            .projectItemsIfChanged(
                                                                    call.token(),
                                                                    project.owner(),
                                                                    project.number(),
                                                                    at,
                                                                    PAGE_SIZE,
                                                                    fieldIds,
                                                                    etag));
                    final CursorPage<ProjectItemSummary> page = answer.value();
                    return new Answer(
                            answer.changed(),
                            answer.etag(),
                            page == null ? null : page.after(),
                            page != null && page.items().size() >= PAGE_SIZE);
                });
    }

    /** A repository's open issues, paged by number. */
    private Source issues(final References.Repository repository) {
        return new Source(
                "issues",
                (call, at, etag) -> {
                    final int number = at == null ? 1 : Integer.parseInt(at);
                    final Conditional<Page<Issue>> answer =
                            pace.read(
                                    call,
                                    () ->
                                            call.rest()
                                                    .issuesIfChanged(
                                                            call.token(),
                                                            repository.owner(),
                                                            repository.name(),
                                                            "open",
                                                            null,
                                                            null,
                                                            number,
                                                            PAGE_SIZE,
                                                            etag));
                    final Page<Issue> page = answer.value();
                    return new Answer(
                            answer.changed(),
                            answer.etag(),
                            page != null && page.more() ? String.valueOf(number + 1) : null,
                            page != null && page.items().size() >= PAGE_SIZE);
                });
    }

    /**
     * Asks each page of a list in turn, each with the tag its place had.
     *
     * @param stop Whether to stop at the first change, as a look does that only answers whether.
     */
    private Walked walk(
            final IssueCall call,
            final Source source,
            final List<PageTag> before,
            final boolean stop) {
        final List<PageTag> pages = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        boolean changed = false;
        @Nullable String at = null;
        for (int index = 0; index < MOST_PAGES; index++) {
            final @Nullable PageTag known =
                    index < before.size() && Objects.equals(before.get(index).at(), at)
                            ? before.get(index)
                            : null;
            final @Nullable String knownTag = known == null ? null : known.etag();
            // A full last page may have a page after it that its own tag never shows, so it is
            // asked whole: the same tag and no next page is no change.
            final boolean whole = known != null && known.next() == null && known.full();
            final @Nullable String sent = whole ? null : knownTag;
            final Answer answer = source.asker().ask(call, at, sent);
            final @Nullable String tag = answer.etag();
            final PageTag now;
            if (!answer.changed()) {
                if (known == null) {
                    // A 304 to a page never answered says nothing of where the next one starts.
                    pages.add(new PageTag(at, null, null, false));
                    return new Walked(pages, true, false);
                }
                // A 304 that names no tag keeps the one sent.
                now = new PageTag(at, tag == null ? knownTag : tag, known.next(), known.full());
            } else {
                now = new PageTag(at, tag, answer.next(), answer.full());
                final boolean same =
                        whole && answer.next() == null && tag != null && tag.equals(knownTag);
                changed |= !same;
            }
            pages.add(now);
            if (changed && stop) {
                return new Walked(pages, true, false);
            }
            final String next = now.next();
            if (next == null) {
                return new Walked(pages, changed || pages.size() != before.size(), true);
            }
            if (next.equals(at) || !seen.add(next)) {
                // A page leading back to one already asked would be asked forever.
                return new Walked(pages, true, false);
            }
            at = next;
        }
        return new Walked(pages, true, false);
    }

    /** Digests a project's fields: every name, kind, id and option, in GitHub's order. */
    private static String digest(final ProjectFieldsRead read) {
        final MessageDigest digest = sha256();
        read.fields()
                .forEach(
                        (name, field) -> {
                            add(digest, name);
                            add(digest, field.id());
                            add(digest, Long.toString(field.databaseId()));
                            add(digest, field.dataType());
                            add(digest, Integer.toString(field.options().size()));
                            field.options()
                                    .forEach(
                                            (option, id) -> {
                                                add(digest, option);
                                                add(digest, id);
                                            });
                        });
        return HexFormat.of().formatHex(digest.digest());
    }

    /** The salted digest of a token, which names whose reads a key keeps and never the token. */
    private String holder(final String token) {
        final MessageDigest digest = sha256();
        digest.update(salt);
        digest.update(token.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing from the runtime", e);
        }
    }

    private static void add(final MessageDigest digest, final String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        // The length first, so no two lists of texts digest alike.
        digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) ':');
        digest.update(bytes);
    }

    private String fresh() {
        final byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** A map that drops its least recently used entry beyond its size; used under the lock. */
    private static <K, V> Map<K, V> recent(final int most) {
        return new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(final Map.Entry<K, V> eldest) {
                return size() > most;
            }
        };
    }
}
