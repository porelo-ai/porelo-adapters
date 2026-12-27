package org.fuin.porelo.build.github.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.build.github.Conversations;
import org.fuin.porelo.build.review.ProfileResult;
import org.junit.jupiter.api.Test;

class ConversationTest {

    static final String HOST = "github.com";

    @Test
    void anOutdatedThreadIsCarriedMarkedWithTheLinesAndCommitItWasWrittenOn() {
        // Harm: a reviewer's comment and its replies are lost once a later push changes its lines,
        // or are read as said of today's lines.
        final Conversations conversation = Conversations.sample();
        conversation.outdate("PRRT_1");
        // GitHub may name another place for a reply; the thread's is its root's.
        conversation.note(102).originalLine = 99;
        conversation.note(102).originalCommit = "2222222222222222222222222222222222222222";

        final Conversation.Read read = read(conversation);

        assertThat(read.complete()).as("nothing held").isTrue();
        assertThat(read.results()).hasSize(5);
        assertThat(read.results().subList(0, 2))
                .as("the root and its reply")
                .allSatisfy(
                        result -> {
                            assertThat(result.at("/properties/porelo~1outdated"))
                                    .isEqualTo(BooleanNode.TRUE);
                            assertThat(result.at("/properties/porelo~1originalRevisionId").asText())
                                    .isEqualTo(Conversations.WRITTEN_AT);
                            assertThat(result.at("/properties/porelo~1diffSide").asText())
                                    .isEqualTo("new");
                            assertThat(region(result)).isEqualTo("10-12");
                        });
        assertThat(read.results().subList(2, 5))
                .as("a thread GitHub still places")
                .allSatisfy(
                        result -> {
                            assertThat(result.get("properties").has("porelo/outdated")).isFalse();
                            assertThat(result.get("properties").has("porelo/originalRevisionId"))
                                    .isFalse();
                        });
    }

    @Test
    void aResolvedOutdatedThreadReadsAsResolvedAndOutdated() {
        // Harm: a settled point is raised again because its lines changed.
        final Conversations conversation = Conversations.sample();
        conversation.outdate("PRRT_2");

        final Conversation.Read read = read(conversation);

        assertThat(read.results().subList(2, 5))
                .allSatisfy(
                        result -> {
                            assertThat(result.at("/properties/porelo~1threadState").asText())
                                    .isEqualTo("resolved");
                            assertThat(result.at("/properties/porelo~1outdated").asBoolean())
                                    .isTrue();
                            assertThat(result.at("/properties/porelo~1diffSide").asText())
                                    .isEqualTo("old");
                            assertThat(region(result)).isEqualTo("4-4");
                        });
    }

    @Test
    void anOutdatedThreadThatStillNamesALineIsPlacedOnItsOriginalOnes() {
        // Harm: today's line beside the original commit points at code the comment never meant.
        final Conversations conversation = Conversations.sample();
        conversation.outdate("PRRT_1");
        conversation.note(101).startLine = 40;
        conversation.note(101).line = 42;

        assertThat(region(read(conversation).results().get(0))).isEqualTo("10-12");
    }

    @Test
    void anOutdatedThreadWithoutUsableOriginalLinesOrCommitIsHeld() {
        // Harm: a comment is lost behind a page that says complete, or shown without the commit
        // its lines are counted in.
        final Conversations noLine = Conversations.sample();
        noLine.outdate("PRRT_1");
        noLine.note(101).originalLine = null;
        final Conversations otherSide = Conversations.sample();
        otherSide.outdate("PRRT_1");
        otherSide.note(101).startSide = "LEFT";
        final Conversations shortCommit = Conversations.sample();
        shortCommit.outdate("PRRT_1");
        shortCommit.note(101).originalCommit = "1c5a9f0";

        assertThat(List.of(read(noLine), read(otherSide), read(shortCommit)))
                .allSatisfy(
                        read -> {
                            assertThat(read.held()).as("the root and its reply").isEqualTo(2);
                            assertThat(read.complete()).isFalse();
                        });
    }

    @Test
    void aFileCommentIsLeftOutWithoutMakingTheReadPartial() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {
                                    if (c.id >= 201) {
                                        c.file = true;
                                        c.line = null;
                                    }
                                },
                                t -> {}));

        assertThat(read.results()).as("the thread on lines alone").hasSize(2);
        assertThat(read.complete()).as("leaving it out holds nothing").isTrue();
    }

    @Test
    void aCommentWithNoCurrentLineThatNoThreadNamesIsHeld() {
        // Harm: a page says complete while an outdated comment is missing.
        final Conversations conversation = Conversations.sample();
        conversation.outdate("PRRT_1");
        conversation.strand("PRRT_1").notes.remove(1);

        final Conversation.Read read = read(conversation);

        assertThat(read.held()).as("the reply GraphQL does not list").isEqualTo(1);
        assertThat(read.complete()).isFalse();
    }

    @Test
    void aCommentGitHubCallsPendingButRestListsIsHeldNotDropped() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {},
                                t -> {
                                    if ("PRRT_1".equals(t.id)) {
                                        t.notes.get(1).pending = true;
                                    }
                                }));

        assertThat(read.complete())
                .as("a comment others can read must never vanish behind a complete read")
                .isFalse();
        assertThat(read.held()).isEqualTo(1);
    }

    @Test
    void aHeldRootHoldsItsWholeThread() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {
                                    if (c.id == 201) {
                                        c.body = "x".repeat(ProfileResult.TEXT_LIMIT + 1);
                                    }
                                },
                                t -> {}));

        assertThat(read.held()).as("the root and its two replies").isEqualTo(3);
        assertThat(read.results()).hasSize(2);
    }

    @Test
    void aCommentsTimeIsItsCreationInWholeSecondsOfUtc() {
        final List<ObjectNode> results =
                Conversation.read(
                                HOST,
                                answers(
                                        c -> {
                                            if (c.id == 102) {
                                                c.createdAt = "2026-10-30T11:14:02.789+02:00";
                                            }
                                        },
                                        t -> {}))
                        .results();

        assertThat(results.get(1).at("/properties/porelo~1createdAt").asText())
                .as("converted to UTC, its fraction cut, never the edit time")
                .isEqualTo("2026-10-30T09:14:02Z");
    }

    @Test
    void aCommentOfADeletedAccountIsHeld() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {
                                    if (c.id == 102) {
                                        c.login = null;
                                    }
                                },
                                t -> {}));

        assertThat(read.held()).as("no account to name as producer").isEqualTo(1);
    }

    @Test
    void aLineCommentInNoThreadIsHeld() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {},
                                t -> {
                                    if (t.id.equals("PRRT_1")) {
                                        t.notes.remove(1);
                                    }
                                }));

        assertThat(read.held()).as("the reply GraphQL does not list").isEqualTo(1);
        assertThat(read.complete()).isFalse();
    }

    @Test
    void aRegionOverOneHundredLinesHoldsItsThread() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {
                                    if (c.id <= 102) {
                                        c.startLine = 1;
                                        c.line = 101;
                                    }
                                },
                                t -> {}));

        assertThat(read.held()).isEqualTo(2);
    }

    @Test
    void aLineOrParagraphSeparatorIsHeld() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {
                                    if (c.id == 203) {
                                        c.body = "a\u2028b";
                                    }
                                },
                                t -> {}));

        assertThat(read.held()).as("the profile refuses U+2028").isEqualTo(1);
    }

    @Test
    void aThreadWithoutALineThatIsNotOutdatedIsHeldNotLeftOut() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {
                                    if (c.id <= 102) {
                                        c.line = null;
                                    }
                                },
                                t -> {}));

        assertThat(read.held()).as("GitHub still places the thread, so it is lost").isEqualTo(2);
        assertThat(read.complete()).isFalse();
    }

    @Test
    void aSpanStartingOnTheOtherSideHoldsItsThread() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {
                                    if (c.id <= 102) {
                                        c.startSide = "LEFT";
                                    }
                                },
                                t -> {}));

        assertThat(read.held()).as("no one side to name").isEqualTo(2);
    }

    @Test
    void aCommentGitHubNamesTwiceIsKeptOnce() {
        final Conversation.Read read =
                Conversation.read(
                        HOST,
                        answers(
                                c -> {},
                                t -> {
                                    if (t.id.equals("PRRT_1")) {
                                        t.notes.add(t.notes.get(1));
                                    }
                                }));

        assertThat(read.results())
                .extracting(r -> r.get("guid").asText())
                .as("one result per comment")
                .doesNotHaveDuplicates();
        assertThat(read.complete()).as("a page that moved is not a whole read").isFalse();
    }

    /** {@return a result's lines, first and last} */
    private static String region(final ObjectNode result) {
        final JsonNode region = result.at("/locations/0/physicalLocation/region");
        return region.get("startLine").asInt() + "-" + region.get("endLine").asInt();
    }

    private static Conversation.Read read(final Conversations conversation) {
        return Conversation.read(HOST, answers(conversation));
    }

    static Conversation.Native answers(
            final Consumer<Conversations.Note> comment,
            final Consumer<Conversations.Strand> thread) {
        final Conversations conversation = Conversations.sample();
        conversation.notes.forEach(comment);
        conversation.strands.forEach(thread);
        return answers(conversation);
    }

    private static Conversation.Native answers(final Conversations conversation) {
        return new Conversation.Native(
                conversation.rest(),
                conversation.threads().stream()
                        .map(t -> new Conversation.Thread(t, t.comments().nodes()))
                        .toList(),
                true);
    }
}
