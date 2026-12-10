package org.fuin.porelo.build.github.tracker;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.Version;
import org.jspecify.annotations.Nullable;

/**
 * An issue's {@link Version}: {@code g2:} and, in URL-safe Base64, one short hash per part of the
 * issue as read and each board field's by its name. It covers the issue's content alone, never its
 * update time: GitHub moves that time for a comment, which is no part of the issue and moves no
 * time of the board, so a version holding it would change unseen by a poll. It is computed from the
 * issue alone, so every view that read the same issue gives the same version, and a later check
 * tells which parts changed since without anything kept between calls. The rank is never a part of
 * it; lists whose order GitHub does not keep or the cache cannot know (assignees, labels, children,
 * blockers) are hashed in a sorted order.
 */
final class Fingerprints {

    /** The form; a version of an earlier form decodes as none made here, so every part changed. */
    private static final String FORM = "g2:";

    /** The bytes of one part's hash: a chance of one in 2^48 to miss a change. */
    private static final int HASH = 6;

    /** The bytes naming a board field, by a hash of its name. */
    private static final int NAME = 4;

    /** The issue's own parts in the order they are written; the rank is none of them. */
    private static final List<Part.Own> OWN =
            List.of(
                    Part.Own.TITLE,
                    Part.Own.BODY,
                    Part.Own.TYPE,
                    Part.Own.OPEN,
                    Part.Own.ASSIGNEES,
                    Part.Own.LABELS,
                    Part.Own.PARENT,
                    Part.Own.CHILDREN,
                    Part.Own.BLOCKED_BY,
                    Part.Own.ON_BOARD,
                    Part.Own.COLUMN);

    private Fingerprints() {}

    /**
     * Returns an issue's version.
     *
     * @param issue The issue as read, its version ignored.
     * @return The version.
     */
    static Version of(final Issue issue) {
        final Map<FieldName, FieldValue> fields =
                new TreeMap<>((a, b) -> a.value().compareTo(b.value()));
        fields.putAll(issue.fields());
        final ByteBuffer out =
                ByteBuffer.allocate(OWN.size() * HASH + fields.size() * (NAME + HASH));
        for (final Part.Own part : OWN) {
            out.put(hash(own(issue, part), HASH));
        }
        for (final Map.Entry<FieldName, FieldValue> field : fields.entrySet()) {
            out.put(hash(field.getKey().value(), NAME));
            out.put(hash(value(field.getValue()), HASH));
        }
        return new Version(
                FORM + Base64.getUrlEncoder().withoutPadding().encodeToString(out.array()));
    }

    /**
     * Returns the parts of an issue that differ from a version read before.
     *
     * @param seen The version the caller read.
     * @param now The issue as read now.
     * @param board The board's fields, so one emptied since is named too.
     * @return The parts changed, none when it stands as seen; null when the version is none made
     *     here, so no part can be told unchanged.
     */
    static @Nullable Set<Part> changed(
            final Version seen, final Issue now, final java.util.Collection<FieldName> board) {
        final @Nullable Decoded before = decode(seen.value());
        final @Nullable Decoded after = decode(of(now).value());
        if (before == null || after == null) {
            return null;
        }
        final Set<Part> changed = new LinkedHashSet<>();
        for (final Part.Own part : OWN) {
            if (!java.util.Objects.equals(before.own().get(part), after.own().get(part))) {
                changed.add(part);
            }
        }
        final Map<String, FieldName> names = new HashMap<>();
        for (final FieldName name : board) {
            names.put(key(hash(name.value(), NAME)), name);
        }
        for (final FieldName name : now.fields().keySet()) {
            names.put(key(hash(name.value(), NAME)), name);
        }
        final Set<String> all = new LinkedHashSet<>(before.fields().keySet());
        all.addAll(after.fields().keySet());
        for (final String name : all) {
            if (!java.util.Objects.equals(before.fields().get(name), after.fields().get(name))) {
                final @Nullable FieldName known = names.get(name);
                if (known == null) {
                    // A field emptied since, which the board no longer names either.
                    return null;
                }
                changed.add(new Part.BoardField(known));
            }
        }
        return changed;
    }

    /** What a version holds, by part; null for one not made here or damaged. */
    private record Decoded(Map<Part.Own, String> own, Map<String, String> fields) {}

    private static @Nullable Decoded decode(final String version) {
        if (!version.startsWith(FORM)) {
            return null;
        }
        final byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(version.substring(FORM.length()));
        } catch (final IllegalArgumentException e) {
            return null;
        }
        final int fieldBytes = bytes.length - OWN.size() * HASH;
        if (fieldBytes < 0 || fieldBytes % (NAME + HASH) != 0) {
            return null;
        }
        final ByteBuffer in = ByteBuffer.wrap(bytes);
        final Map<Part.Own, String> own = new EnumMap<>(Part.Own.class);
        for (final Part.Own part : OWN) {
            own.put(part, key(take(in, HASH)));
        }
        final Map<String, String> fields = new HashMap<>();
        for (int i = 0; i < fieldBytes / (NAME + HASH); i++) {
            fields.put(key(take(in, NAME)), key(take(in, HASH)));
        }
        return new Decoded(own, fields);
    }

    private static byte[] take(final ByteBuffer in, final int length) {
        final byte[] bytes = new byte[length];
        in.get(bytes);
        return bytes;
    }

    private static String key(final byte[] bytes) {
        return java.util.HexFormat.of().formatHex(bytes);
    }

    /** One part's content as text, each list's members apart by a separator no member holds. */
    private static String own(final Issue issue, final Part.Own part) {
        return switch (part) {
            case TITLE -> issue.title();
            case BODY -> issue.body();
            case TYPE -> String.valueOf(issue.type());
            case OPEN -> issue.open() + "/" + issue.closeReason();
            case ASSIGNEES -> sorted(issue.assignees());
            case LABELS -> sorted(issue.labels());
            case PARENT -> issue.parent() == null ? "" : issue.parent().value();
            case CHILDREN -> sorted(refs(issue.children()));
            case BLOCKED_BY -> sorted(refs(issue.blockedBy()));
            case ON_BOARD -> String.valueOf(issue.onBoard());
            case COLUMN -> String.valueOf(issue.column());
            case RANK -> throw new IllegalArgumentException("the rank is no part of a version");
        };
    }

    private static List<String> refs(final List<IssueRef> refs) {
        return refs.stream().map(IssueRef::value).toList();
    }

    private static String sorted(final List<String> members) {
        final List<String> all = new ArrayList<>(members);
        all.sort(null);
        return String.join("\n", all);
    }

    private static String value(final FieldValue value) {
        return switch (value) {
            case FieldValue.Text text -> "t" + text.value();
            case FieldValue.Number number ->
                    "n" + number.value().stripTrailingZeros().toPlainString();
            case FieldValue.Option option -> "o" + option.name();
            case FieldValue.Date date -> "d" + date.value();
            case FieldValue.Iteration iteration -> "i" + iteration.title();
        };
    }

    private static byte[] hash(final String text, final int length) {
        try {
            final byte[] all =
                    MessageDigest.getInstance("SHA-256")
                            .digest(text.getBytes(StandardCharsets.UTF_8));
            return java.util.Arrays.copyOf(all, length);
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing from the runtime", e);
        }
    }
}
