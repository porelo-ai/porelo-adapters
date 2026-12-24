package org.fuin.porelo.build.github.tracker;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Finds an address an issue's body links: anywhere in its Markdown or HTML but in code and in
 * comments, which show nobody a link. Code marked by indentation alone is not told from a list's
 * text and counts as text. For an uploaded file GitHub's own rendering, which the download reads,
 * has the last word; a file attached on GitHub's page is only fetched where everybody may read it.
 */
final class BodyLinks {

    /** The most bytes of a name, as file systems have it. */
    private static final int LONGEST_NAME = 255;

    /** How far around an address its text is looked for. */
    private static final int AROUND = 2048;

    private static final Pattern FENCE =
            Pattern.compile(
                    "[ \\t>]*+(?:(?:[-*+]|\\d{1,9}[.)])[ \\t]++)*+(`{3,}+|~{3,}+)([^\\n]*+)");

    /** Where a paragraph ends: a blank line, or the next entry of a list. */
    private static final Pattern PARAGRAPH_END =
            Pattern.compile("\\n[ \\t>]*+(?:\\n|(?:[-*+]|\\d{1,9}[.)])[ \\t])");

    private static final Pattern CODE =
            Pattern.compile("<(code|pre)(?:\\s[^<>]*+)?>", Pattern.CASE_INSENSITIVE);

    private static final Pattern CODE_END =
            Pattern.compile("</(code|pre)\\s*+>", Pattern.CASE_INSENSITIVE);

    /** What ends an address when nothing of an address follows it. */
    private static final String MAY_END = ".,:;!?'*(";

    private static final Pattern ALT =
            Pattern.compile(
                    "\\salt\\s*+=\\s*+(?:\"([^\"]*+)\"|'([^']*+)')", Pattern.CASE_INSENSITIVE);

    private BodyLinks() {}

    /**
     * Finds an address.
     *
     * @param body The issue's body.
     * @param address The address, compared as written.
     * @return The text of its first link that has one, cleaned to be a file's name; empty text
     *     where none has; nothing where the body does not link the address.
     */
    static Optional<String> text(final String body, final String address) {
        final String shown = shown(body);
        boolean linked = false;
        for (int at = shown.indexOf(address);
                at >= 0;
                at = shown.indexOf(address, at + address.length())) {
            final int end = at + address.length();
            if (at > 0 && inAddress(shown.charAt(at - 1))
                    || end < shown.length() && goesOn(shown, end)) {
                continue;
            }
            linked = true;
            final String text = name(before(shown, at, end));
            if (!text.isEmpty()) {
                return Optional.of(text);
            }
        }
        return linked ? Optional.of("") : Optional.empty();
    }

    /**
     * Makes a text a person wrote safe as a file's name.
     *
     * @param text The text.
     * @return It without control and format characters and slashes, at most 255 bytes long; empty
     *     when nothing usable is left.
     */
    static String name(final String text) {
        final StringBuilder kept = new StringBuilder();
        int bytes = 0;
        for (final int each : text.strip().codePoints().toArray()) {
            final int type = Character.getType(each);
            if (type == Character.CONTROL
                    || type == Character.FORMAT
                    || type == Character.SURROGATE
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR
                    || each == '/'
                    || each == '\\') {
                continue;
            }
            bytes += Character.toString(each).getBytes(StandardCharsets.UTF_8).length;
            if (bytes > LONGEST_NAME) {
                break;
            }
            kept.appendCodePoint(each);
        }
        final String name = kept.toString().strip();
        return name.equals(".") || name.equals("..") ? "" : name;
    }

    /** Whether a character before an address makes it the later part of another one. */
    private static boolean inAddress(final char before) {
        return Character.isLetterOrDigit(before) || "/:.-_~%=&?#@+".indexOf(before) >= 0;
    }

    /** Whether the address goes on, so that another one is meant. */
    private static boolean goesOn(final String text, final int end) {
        int at = end;
        while (at < text.length()
                && at - end < LONGEST_NAME
                && MAY_END.indexOf(text.charAt(at)) >= 0) {
            at++;
        }
        return at < text.length()
                && (Character.isLetterOrDigit(text.charAt(at))
                        || "/-_~%=&?#@+".indexOf(text.charAt(at)) >= 0);
    }

    /** The link's text or the image's alternative text, as written; empty where it has none. */
    private static String before(final String text, final int at, final int end) {
        int open = at;
        if (open > 0 && text.charAt(open - 1) == '<') {
            open--;
        }
        if (open >= 2 && text.startsWith("](", open - 2)) {
            int from = text.lastIndexOf('[', open - 3);
            while (from > 0 && text.charAt(from - 1) == '\\' && open - from <= AROUND) {
                from = text.lastIndexOf('[', from - 1);
            }
            return from < 0 || open - from > AROUND ? "" : text.substring(from + 1, open - 2);
        }
        final int tag = text.lastIndexOf('<', at);
        final int close = text.indexOf('>', end);
        if (tag < 0 || close < 0 || at - tag > AROUND || close - end > AROUND) {
            return "";
        }
        final Matcher alt = ALT.matcher(text).region(tag, close);
        if (!alt.find()) {
            return "";
        }
        return alt.group(1) != null ? alt.group(1) : alt.group(2);
    }

    /** The body with a space in place of each part of it that shows no link. */
    private static String shown(final String given) {
        final String body = given.replace("\r\n", "\n").replace('\r', '\n');
        final Map<Integer, Deque<Integer>> ticks = ticks(body);
        final StringBuilder shown = new StringBuilder(body.length());
        final Matcher fence = FENCE.matcher(body);
        final Matcher paragraph = PARAGRAPH_END.matcher(body);
        final Matcher code = CODE.matcher(body);
        final Matcher codeEnd = CODE_END.matcher(body);
        int blank = -1;
        int comment = 0;
        int at = 0;
        while (at < body.length()) {
            if ((at == 0 || body.charAt(at - 1) == '\n')
                    && fence.region(at, body.length()).lookingAt()
                    && !(fence.group(1).startsWith("`") && fence.group(2).contains("`"))) {
                at =
                        fenceEnd(
                                body,
                                fence.end(),
                                fence.group(1),
                                body.substring(at, fence.start(1)));
                shown.append('\n');
                continue;
            }
            final char here = body.charAt(at);
            if (here == '\\' && at + 1 < body.length() && body.charAt(at + 1) != '\n') {
                shown.append(here).append(body.charAt(at + 1));
                at += 2;
            } else if (here == '<' && body.startsWith("<!--", at)) {
                final int end = comment < 0 ? -1 : body.indexOf("-->", at + 4);
                if (end < 0) {
                    comment = -1;
                    if (!beginsLine(body, at)) {
                        // Within a line GitHub shows a comment that never ends as text.
                        shown.append(here);
                        at++;
                        continue;
                    }
                }
                at = end < 0 ? body.length() : end + 3;
                shown.append(' ');
            } else if (here == '<' && code.region(at, body.length()).lookingAt()) {
                at = codeEnd.find(code.end()) ? codeEnd.end() : body.length();
                shown.append(' ');
            } else if (here == '`') {
                final int length = run(body, at, body.length());
                if (blank < at) {
                    blank = paragraph.find(at) ? paragraph.start() : body.length();
                }
                final int end = closing(ticks.get(length), at + length, blank);
                if (end < 0) {
                    shown.append(body, at, at + length);
                    at += length;
                } else {
                    shown.append(' ');
                    at = end + length;
                }
            } else {
                shown.append(here);
                at++;
            }
        }
        return shown.toString();
    }

    /** Where each run of backticks begins, by its length, first to last. */
    private static Map<Integer, Deque<Integer>> ticks(final String body) {
        final Map<Integer, Deque<Integer>> ticks = new HashMap<>();
        int at = body.indexOf('`');
        while (at >= 0) {
            final int length = run(body, at, body.length());
            ticks.computeIfAbsent(length, none -> new ArrayDeque<>()).add(at);
            at = body.indexOf('`', at + length);
        }
        return ticks;
    }

    /** The run that closes code in its paragraph; -1 for none. Runs passed by are dropped. */
    private static int closing(
            final @Nullable Deque<Integer> runs, final int from, final int until) {
        if (runs == null) {
            return -1;
        }
        while (!runs.isEmpty() && runs.getFirst() < from) {
            runs.removeFirst();
        }
        return runs.isEmpty() || runs.getFirst() >= until ? -1 : runs.getFirst();
    }

    /** Whether only spaces stand before a place in its line. */
    private static boolean beginsLine(final String body, final int at) {
        int before = at - 1;
        while (before >= 0 && at - before <= 3 && body.charAt(before) == ' ') {
            before--;
        }
        return before < 0 || body.charAt(before) == '\n';
    }

    /**
     * Finds where fenced code ends: at its closing fence, or where the quote or the list it began
     * in ends.
     */
    private static int fenceEnd(
            final String body, final int from, final String opened, final String before) {
        final boolean quoted = before.contains(">");
        final boolean listed = !quoted && !before.isBlank();
        int line = body.indexOf('\n', from);
        while (line >= 0) {
            final int start = line + 1;
            final int next = body.indexOf('\n', start);
            final int end = next < 0 ? body.length() : next;
            if (quoted && !body.substring(start, end).stripLeading().startsWith(">")
                    || listed && start < end && !Character.isWhitespace(body.charAt(start))) {
                return line;
            }
            int at = start;
            while (at < end && " \t>".indexOf(body.charAt(at)) >= 0) {
                at++;
            }
            if (at < end && body.charAt(at) == opened.charAt(0)) {
                final int length = run(body, at, end);
                if (length >= opened.length() && body.substring(at + length, end).isBlank()) {
                    return end;
                }
            }
            line = next;
        }
        return body.length();
    }

    private static int run(final String text, final int from, final int until) {
        int at = from;
        while (at < until && text.charAt(at) == text.charAt(from)) {
            at++;
        }
        return at - from;
    }
}
