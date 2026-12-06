package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

/** How a submitted result is read for any forge, before a forge's own write is made of it. */
class SubmissionTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static Submission.Write read(ObjectNode result) {
        return Submission.read(result, true);
    }

    @Test
    void aReplyIsReadAsAReplyToTheNamedThread() {
        final ObjectNode reply = comment();
        reply.remove("locations");
        ((ObjectNode) reply.get("properties")).put("porelo/replyTo", "4431405345");

        assertThat(read(reply))
                .as("a reply is read as a reply, naming the thread it answers")
                .isInstanceOfSatisfying(
                        Submission.Reply.class,
                        r -> assertThat(r.thread()).as("the thread").isEqualTo(4431405345L));
    }

    @Test
    void aFixInAnotherFileIsRefused() {
        final ObjectNode result = comment();
        result.set("fixes", fix("doc/other.md", 10, 12, "x"));

        assertThatThrownBy(() -> read(result))
                .as("a fix belongs to the lines it is anchored on")
                .isInstanceOf(ReviewRefusal.class)
                .hasMessageContaining("another file");
    }

    @Test
    void aPathTheProfileRefusesIsRefused() {
        final ObjectNode result = comment();
        ((ObjectNode) result.at("/locations/0/physicalLocation/artifactLocation"))
                .put("uri", "doc/../secret");

        assertThatThrownBy(() -> read(result))
                .as("a dot component never names a file")
                .isInstanceOf(ReviewRefusal.class);
    }

    @Test
    void aFixOfOtherLinesIsRefused() {
        final ObjectNode result = comment();
        result.set("fixes", fix("doc/a%20b.md", 11, 12, "x"));

        assertThatThrownBy(() -> read(result))
                .as("refused when the submission is read, before any forge is asked")
                .isInstanceOf(ReviewRefusal.class)
                .extracting(e -> ((ReviewRefusal) e).reason())
                .isEqualTo(ReviewRefusal.Reason.FIX_OUTSIDE_ANCHOR);
    }

    @Test
    void aCommentWithoutLinesIsNotInTheProfile() {
        final ObjectNode general = comment();
        general.remove("locations");

        assertThatThrownBy(() -> read(general))
                .isInstanceOf(ReviewRefusal.class)
                .extracting(e -> ((ReviewRefusal) e).reason())
                .as("a general comment is not one profile 2 writes")
                .isEqualTo(ReviewRefusal.Reason.NOT_SUPPORTED);
    }

    @Test
    void aReplyToSomethingThatIsNoThreadIdIsRefused() {
        final ObjectNode reply = comment();
        ((ObjectNode) reply.get("properties")).put("porelo/replyTo", "PRRT_kwDO");

        assertThatThrownBy(() -> read(reply))
                .as("refused when the submission is read, before any forge is asked")
                .isInstanceOf(ReviewRefusal.class)
                .hasMessageContaining("porelo/replyTo");
    }

    @Test
    void aThreadIdPastTheLongRangeIsRefusedInWords() {
        final ObjectNode reply = comment();
        ((ObjectNode) reply.get("properties")).put("porelo/replyTo", "9999999999999999999");

        assertThatThrownBy(() -> read(reply))
                .as("refused when the submission is read, before any forge is asked")
                .isInstanceOf(ReviewRefusal.class)
                .hasMessageContaining("porelo/replyTo");
    }

    @Test
    void aTextLeavingAFenceOpenBeforeAFixIsRefused() {
        final ObjectNode result = comment();
        ((ObjectNode) result.get("message")).put("text", "See\n```java\nx");
        result.set("fixes", fix("doc/a%20b.md", 10, 12, "y"));

        assertThatThrownBy(() -> read(result))
                .as("refused when the submission is read, before any forge is asked")
                .isInstanceOf(ReviewRefusal.class)
                .hasMessageContaining("fence open");
    }

    @Test
    void aFixOnTheOldSideIsRefused() {
        final ObjectNode result = comment();
        ((ObjectNode) result.get("properties")).put("porelo/diffSide", "old");
        result.set("fixes", fix("doc/a%20b.md", 10, 12, "y"));

        assertThatThrownBy(() -> read(result))
                .as("refused when the submission is read, before any forge is asked")
                .isInstanceOf(ReviewRefusal.class)
                .extracting(e -> ((ReviewRefusal) e).reason())
                .isEqualTo(ReviewRefusal.Reason.OLD_SIDE_FIX);
    }

    @Test
    void aRegionEndingBeforeItStartsIsRefused() {
        final ObjectNode result = comment();
        ((ObjectNode) result.at("/locations/0/physicalLocation/region"))
                .put("startLine", 12)
                .put("endLine", 10);
        result.set("fixes", fix("doc/a%20b.md", 12, 10, "x"));

        assertThatThrownBy(() -> read(result))
                .as("it would become a comment and a suggestion on one line")
                .isInstanceOf(ReviewRefusal.class)
                .hasMessageContaining("ends before it starts");
    }

    @Test
    void aRegionOverOneHundredLinesIsRefused() {
        final ObjectNode result = comment();
        ((ObjectNode) result.at("/locations/0/physicalLocation/region"))
                .put("startLine", 1)
                .put("endLine", 101);

        assertThatThrownBy(() -> read(result))
                .as("profile 2 carries no span the read side would hold out")
                .isInstanceOf(ReviewRefusal.class)
                .hasMessageContaining("over 100 lines");
    }

    private static ObjectNode comment() {
        final ObjectNode result = JSON.createObjectNode();
        result.put("kind", "review").put("level", "none");
        result.putObject("message").put("text", "Use the constant.");
        final ObjectNode physical =
                result.putArray("locations").addObject().putObject("physicalLocation");
        physical.putObject("artifactLocation").put("uri", "doc/a%20b.md");
        physical.putObject("region").put("startLine", 10).put("endLine", 12);
        result.putObject("properties")
                .put("porelo/anchorKind", "line")
                .put("porelo/diffSide", "new");
        return result;
    }

    private static ArrayNode fix(String uri, int start, int end, String text) {
        final ArrayNode fixes = JSON.createArrayNode();
        final ObjectNode change = fixes.addObject().putArray("artifactChanges").addObject();
        change.putObject("artifactLocation").put("uri", uri);
        final ObjectNode replacement = change.putArray("replacements").addObject();
        replacement.putObject("deletedRegion").put("startLine", start).put("endLine", end);
        replacement.putObject("insertedContent").put("text", text);
        return fixes;
    }
}
