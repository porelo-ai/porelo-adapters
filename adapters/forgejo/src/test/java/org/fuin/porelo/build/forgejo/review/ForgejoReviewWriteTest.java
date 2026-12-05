package org.fuin.porelo.build.forgejo.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.forgejo.FakeForgejo;
import org.fuin.porelo.build.review.ReviewRefusal;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.CreatePullReviewComment;
import org.fuin.porelo.forge.forgejo.model.PullReview;
import org.fuin.porelo.forge.forgejo.model.PullReviewComment;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ForgejoReviewWriteTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String COMMIT = "bb33e12342d6f5235c9c5acddfdb1fc6f86dedfd";

    private static final String WEB = "https://forgejo.example.org/";

    @Test
    void aWriteAnsweredUnreadablyIsOfUnknownOutcomeAndAReadSoIsAFailure() {
        // A review already written but answered unreadably must not be posted again.
        final ForgejoException unreadable =
                ForgejoException.of(FailureKind.MALFORMED, "unreadable", null);
        assertThat(
                        ForgejoReviewReader.refused(
                                unreadable, true, ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(
                                                ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        assertThat(
                        ForgejoReviewReader.refused(
                                unreadable, false, ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aNewSideCommentUsesOnePositionOnThePinnedCommit() {
        final ForgejoReviewWrite.Call call = ForgejoReviewWrite.render(comment(), COMMIT);

        assertThat(call.review().body()).as("the review itself adds no general comment").isEmpty();
        assertThat(call.review().commitId())
                .as("the review is pinned to the released commit")
                .isEqualTo(COMMIT);
        assertThat(call.review().event())
                .as("the comment is submitted rather than pending")
                .isEqualTo("COMMENT");
        assertThat(call.review().comments())
                .as("one submission creates one line comment")
                .hasSize(1);
        final CreatePullReviewComment comment = call.review().comments().getFirst();
        assertThat(comment.newPosition()).as("the new side names its line").isEqualTo(10L);
        assertThat(comment.oldPosition()).as("the other side is unused").isZero();
        assertThat(comment.extraLinesCount()).as("Forgejo receives a single line anchor").isZero();
        assertThat(comment.path()).as("the repository URI is decoded once").isEqualTo("doc/a b.md");
        assertThat(comment.body())
                .as("the line comment carries the released text")
                .isEqualTo("Use the constant.");
        assertThat(call.body())
                .as("the caller can inspect the body that will be written")
                .isEqualTo(comment.body());
    }

    @Test
    void anOldSideCommentUsesOnlyTheOldPosition() {
        final ObjectNode result = comment();
        ((ObjectNode) result.path("properties")).put("porelo/diffSide", "old");

        final ForgejoReviewWrite.Call call = ForgejoReviewWrite.render(result, COMMIT);

        assertThat(call.review().comments())
                .as("an old-side submission also writes one comment")
                .hasSize(1);
        final CreatePullReviewComment comment = call.review().comments().getFirst();
        assertThat(comment.newPosition()).as("the new side is unused").isZero();
        assertThat(comment.oldPosition()).as("the old side names its line").isEqualTo(10L);
        assertThat(comment.extraLinesCount()).as("no additional lines are anchored").isZero();
        assertThat(call.review().commitId())
                .as("old-side comments still use the pinned commit")
                .isEqualTo(COMMIT);
        assertThat(call.review().event()).as("the review is released").isEqualTo("COMMENT");
    }

    @Test
    void aReplyIsNotSupportedBeforeAnyClientCall() {
        final ObjectNode result = comment();
        result.remove("locations");
        ((ObjectNode) result.path("properties")).put("porelo/replyTo", "101");
        final FakeForgejo client = new FakeForgejo(WEB);

        assertThatThrownBy(() -> send(client, ForgejoReviewWrite.render(result, COMMIT)))
                .as("Forgejo must not turn a reply into a new thread")
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        refusal ->
                                assertThat(refusal.function())
                                        .as("a reply is the function comment, not served")
                                        .isEqualTo("comment"));
        assertThat(client.calls()).as("refusal precedes every request").isEmpty();
    }

    @Test
    void aMultiLineRegionIsRefusedBeforeAnyClientCall() {
        final ObjectNode result = comment();
        ((ObjectNode) result.at("/locations/0/physicalLocation/region")).put("endLine", 12);
        final FakeForgejo client = new FakeForgejo(WEB);

        assertThatThrownBy(() -> send(client, ForgejoReviewWrite.render(result, COMMIT)))
                .as("a span must not silently become a single-line comment")
                .isInstanceOfSatisfying(
                        ReviewRefusal.class,
                        refusal -> {
                            assertThat(refusal.reason())
                                    .as("Forgejo cannot carry a span")
                                    .isEqualTo(ReviewRefusal.Reason.NOT_SUPPORTED);
                            assertThat(refusal.path())
                                    .as("the region needs correction")
                                    .isEqualTo("region");
                        });
        assertThat(client.calls()).as("an unsupported span is never written").isEmpty();
    }

    @Test
    void aFixIsRefusedBeforeAnyClientCall() {
        final ObjectNode result = comment();
        final ObjectNode change =
                result.putArray("fixes").addObject().putArray("artifactChanges").addObject();
        change.putObject("artifactLocation").put("uri", "doc/a%20b.md");
        final ObjectNode replacement = change.putArray("replacements").addObject();
        replacement.putObject("deletedRegion").put("startLine", 10).put("endLine", 10);
        replacement.putObject("insertedContent").put("text", "replacement\n");
        final FakeForgejo client = new FakeForgejo(WEB);

        assertThatThrownBy(() -> send(client, ForgejoReviewWrite.render(result, COMMIT)))
                .as("a fix must not appear as inert text instead of a suggested change")
                .isInstanceOfSatisfying(
                        ReviewRefusal.class,
                        refusal -> {
                            assertThat(refusal.reason())
                                    .as("Forgejo shows no suggested change")
                                    .isEqualTo(ReviewRefusal.Reason.NOT_SUPPORTED);
                            assertThat(refusal.path())
                                    .as("the fix cannot be carried")
                                    .isEqualTo("fixes");
                        });
        assertThat(client.calls()).as("a fix is never sent").isEmpty();
    }

    @Test
    void sharedTextRenderingUndoesEscapesAndPreventsMentionNotifications() {
        final ObjectNode result = comment();
        ((ObjectNode) result.path("message")).put("text", "See \\[x\\] {{value}} \\\\ @author.");

        final ForgejoReviewWrite.Call call = ForgejoReviewWrite.render(result, COMMIT);

        assertThat(call.body())
                .as("Forgejo receives plain source with mentions in code spans")
                .isEqualTo("See [x] {value} \\ `@author`.");
        assertThat(call.review().comments().getFirst().body())
                .as("the request uses the same rendered body")
                .isEqualTo(call.body());
    }

    @Test
    void oneCreateAndOneReadReturnTheCommentIdRatherThanTheReviewId() {
        final FakeForgejo client =
                new FakeForgejo(WEB)
                        .createdReview(review(900L))
                        .reviewComments(900, List.of(comment(101L)));

        final String thread = send(client, ForgejoReviewWrite.render(comment(), COMMIT));

        assertThat(thread)
                .as("a later read names the thread by its root comment, not the review")
                .isEqualTo("101");
        assertThat(client.asked())
                .as("one write followed by one read of the review just created")
                .containsExactly("createReview 17 on " + COMMIT, "reviewComments 17 review 900");
        assertThat(client.calls())
                .allSatisfy(
                        call -> {
                            assertThat(call.token()).isEqualTo("test-token");
                            assertThat(call.owner() + "/" + call.repo())
                                    .isEqualTo("example-org/example-repo");
                        });
    }

    @Test
    void aFailedCommentReadReportsTheCompletedWriteAndPreservesTheCause() {
        final FakeForgejo client =
                new FakeForgejo(WEB)
                        .createdReview(review(900L))
                        .reviewComments(900, new FakeForgejo.Failure(FailureKind.UNAVAILABLE));

        assertThatThrownBy(() -> send(client, ForgejoReviewWrite.render(comment(), COMMIT)))
                .as("the caller must know the write happened despite the failed read")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("comment was written but its id could not be read")
                .hasCauseInstanceOf(ForgejoException.class);
        assertThat(client.asked())
                .as("a failed id lookup never repeats the create")
                .containsExactly("createReview 17 on " + COMMIT, "reviewComments 17 review 900");
    }

    @Test
    void anUnreadableCommentIdDoesNotRepeatTheCreate() {
        for (final List<PullReviewComment> comments :
                List.of(
                        List.<PullReviewComment>of(),
                        List.of(comment(101L), comment(102L)),
                        List.of(comment(null)),
                        List.of(comment(0L)),
                        List.of(comment(-1L)))) {
            final FakeForgejo client =
                    new FakeForgejo(WEB).createdReview(review(900L)).reviewComments(900, comments);

            assertThatThrownBy(() -> send(client, ForgejoReviewWrite.render(comment(), COMMIT)))
                    .as("a missing or ambiguous comment id cannot identify the written thread")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("comment was written but its id could not be read");
            assertThat(client.asked())
                    .as("even an ambiguous read performs no further write")
                    .hasSize(2);
        }
    }

    @Test
    void aCreateFailurePropagatesWithoutReadingOrRepeatingTheWrite() {
        final FakeForgejo client =
                new FakeForgejo(WEB)
                        .createdReview(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));

        assertThatThrownBy(() -> send(client, ForgejoReviewWrite.render(comment(), COMMIT)))
                .as("a failed create keeps the client's kind")
                .isInstanceOfSatisfying(
                        ForgejoException.class,
                        ex -> assertThat(ex.kind()).isEqualTo(FailureKind.WRITE_OUTCOME_UNKNOWN));
        assertThat(client.asked())
                .as("no read or retry follows a failed create")
                .containsExactly("createReview 17 on " + COMMIT);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void aCreatedReviewWithoutAnIdReportsTheWriteWithoutRepeatingIt(final long id) {
        for (final PullReview review : List.of(review(null), review(id))) {
            final FakeForgejo client = new FakeForgejo(WEB).createdReview(review);

            assertThatThrownBy(() -> send(client, ForgejoReviewWrite.render(comment(), COMMIT)))
                    .as("a created review without an id cannot be addressed for the comment read")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("comment was written but its id could not be read");
            assertThat(client.asked())
                    .as("a missing review id never authorizes another write")
                    .hasSize(1);
        }
    }

    private static String send(FakeForgejo client, ForgejoReviewWrite.Call call) {
        return ForgejoReviewWrite.send(
                client, "test-token", "example-org", "example-repo", 17, call);
    }

    private static PullReview review(Long id) {
        return FakeForgejo.make(PullReview.class, "id", id);
    }

    private static PullReviewComment comment(Long id) {
        return FakeForgejo.make(PullReviewComment.class, "id", id);
    }

    private static ObjectNode comment() {
        final ObjectNode result = JSON.createObjectNode();
        result.put("kind", "review").put("level", "none");
        result.putObject("message").put("text", "Use the constant.");
        final ObjectNode physical =
                result.putArray("locations").addObject().putObject("physicalLocation");
        physical.putObject("artifactLocation").put("uri", "doc/a%20b.md");
        physical.putObject("region").put("startLine", 10).put("endLine", 10);
        result.putObject("properties")
                .put("porelo/anchorKind", "line")
                .put("porelo/diffSide", "new");
        return result;
    }
}
