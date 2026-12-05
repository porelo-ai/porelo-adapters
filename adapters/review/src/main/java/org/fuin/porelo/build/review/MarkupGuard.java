package org.fuin.porelo.build.review;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.LinkReferenceDefinition;
import org.commonmark.node.Node;
import org.commonmark.node.SourceSpan;
import org.commonmark.node.Text;
import org.jspecify.annotations.Nullable;

/**
 * What no message of a document may hold: markup a forge renders, character references it decodes,
 * and characters no string may carry.
 */
final class MarkupGuard {

    private static final Pattern CHARACTER_REFERENCE =
            Pattern.compile("&(?:#[0-9]{1,7}|#[xX][0-9A-Fa-f]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});");

    private MarkupGuard() {}

    /**
     * Refuses what GitHub would render as markup, and collects the text's ranges in order.
     *
     * @param root The parsed document, with its source spans.
     * @param body The text it was parsed from.
     * @param text Where the start and end of each text node's range are added.
     * @throws ReviewRefusal {@code ProfileViolation} for HTML, a suggestion fence, an autolink, an
     *     image, a character reference, or one in a link or fence info that decodes to a refused
     *     character.
     */
    static void refuseMarkup(Node root, String body, List<int[]> text) {
        final Deque<Node> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            final Node node = pending.pop();
            if (refuseMarkupOne(node, body, text)) {
                for (Node child = node.getLastChild(); child != null; child = child.getPrevious()) {
                    pending.push(child);
                }
            }
        }
    }

    /** Refuses one node's markup; whether its children are read. */
    private static boolean refuseMarkupOne(Node node, String body, List<int[]> text) {
        if (node instanceof HtmlBlock || node instanceof HtmlInline) {
            throw violation("HTML; code goes in a code span");
        }
        if (node instanceof FencedCodeBlock fence && MarkdownFences.isSuggestion(fence.getInfo())) {
            throw violation("a suggestion fence; a fix goes in fixes");
        }
        if (node instanceof Link && body.charAt(SourceSpans.start(node)) == '<') {
            throw violation("an autolink; code goes in a code span");
        }
        if (node instanceof Image) {
            throw violation("an image, which GitHub fetches from its address");
        }
        // GitHub decodes character references in these, which are no text nodes.
        if (node instanceof Link link) {
            refuseDecoded(link.getDestination(), link.getTitle());
        }
        if (node instanceof LinkReferenceDefinition definition) {
            refuseDecoded(definition.getDestination(), definition.getTitle());
        }
        if (node instanceof FencedCodeBlock fence) {
            refuseDecoded(fence.getInfo(), null);
        }
        if (node instanceof Code
                || node instanceof FencedCodeBlock
                || node instanceof IndentedCodeBlock) {
            return false;
        }
        if (node instanceof Text) {
            for (final SourceSpan span : SourceSpans.spans(node)) {
                if (CHARACTER_REFERENCE
                        .matcher(body)
                        .region(span.getInputIndex(), SourceSpans.end(span))
                        .find()) {
                    throw violation("a character reference; code goes in a code span");
                }
                text.add(new int[] {span.getInputIndex(), SourceSpans.end(span)});
            }
        }
        return true;
    }

    /** Refuses a link or fence info value that decodes to a refused character. */
    private static void refuseDecoded(@Nullable String first, @Nullable String second) {
        for (final String value : new String[] {first, second}) {
            final String refused = value == null ? null : RefusedCharacters.find(value);
            if (refused != null) {
                throw violation("a character reference to " + refused);
            }
        }
    }

    /** Returns the refusal of a message text that breaks the profile. */
    static ReviewRefusal violation(String detail) {
        return new ReviewRefusal(ReviewRefusal.Reason.PROFILE_VIOLATION, detail, "message.text");
    }
}
