package org.fuin.porelo.build.review;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Node;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;

/** Finds the mentions in a text and turns them into code spans, so they notify no one. */
final class MentionEscaper {

    /**
     * GitHub's logins and Forgejo's, which may start with an underscore and hold, never end in,
     * dots.
     */
    private static final Pattern MENTION =
            Pattern.compile(
                    "(?<![A-Za-z0-9@])@[A-Za-z0-9_](?:[A-Za-z0-9_.-]{0,38}[A-Za-z0-9_-])?"
                            + "(?:/[A-Za-z0-9_](?:[A-Za-z0-9_.-]{0,98}[A-Za-z0-9_-])?)?");

    private MentionEscaper() {}

    /**
     * Whether text a forge renders still holds a mention, read across adjacent text nodes.
     *
     * @param root The parsed document.
     * @return {@code true} when a mention is left outside code.
     */
    static boolean leftMention(Node root) {
        final Deque<Node> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            final Node node = pending.pop();
            final StringBuilder run = new StringBuilder();
            for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
                if (child instanceof Text plain) {
                    run.append(plain.getLiteral());
                    continue;
                }
                // A forge strips emphasis before it looks for mentions, so its text joins the run.
                if (child instanceof Emphasis || child instanceof StrongEmphasis) {
                    emphasized(child, run);
                    continue;
                }
                if (MENTION.matcher(run).find()) {
                    return true;
                }
                run.setLength(0);
                if (!(child instanceof Code
                        || child instanceof FencedCodeBlock
                        || child instanceof IndentedCodeBlock)) {
                    pending.push(child);
                }
            }
            if (MENTION.matcher(run).find()) {
                return true;
            }
        }
        return false;
    }

    /** Appends emphasized text as a forge reads it, a code span as a break no mention spans. */
    private static void emphasized(Node node, StringBuilder run) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Text plain) {
                run.append(plain.getLiteral());
            } else if (child instanceof Emphasis || child instanceof StrongEmphasis) {
                emphasized(child, run);
            } else {
                run.append(' ');
            }
        }
    }

    /**
     * Wraps each mention in a range in a code span that touches no backslash or backtick.
     *
     * @param body The whole text.
     * @param from The range's start.
     * @param to The range's end.
     * @param marks The backtick run that opens and closes a span, longer than any run of the body.
     * @param edits Where the insertions are added.
     */
    static void escapeMentions(
            String body, int from, int to, String marks, List<SourceSpans.Edit> edits) {
        final Matcher mention = MENTION.matcher(body).region(from, to).useTransparentBounds(true);
        while (mention.find()) {
            final char before = mention.start() > 0 ? body.charAt(mention.start() - 1) : ' ';
            final String opening = (before == '\\' || before == '`' ? " " : "") + marks;
            final boolean backtickAfter =
                    mention.end() < body.length() && body.charAt(mention.end()) == '`';
            edits.add(new SourceSpans.Edit(mention.start(), mention.start(), opening));
            edits.add(
                    new SourceSpans.Edit(
                            mention.end(), mention.end(), marks + (backtickAfter ? " " : "")));
        }
    }
}
