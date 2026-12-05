package org.fuin.porelo.build.github.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.build.github.Conversations;
import org.fuin.porelo.build.review.ProfileResult;
import org.junit.jupiter.api.Test;

class ConversationTest {

    static final String HOST = "github.com";

    @Test
    void anOutdatedThreadAndAFileCommentAreLeftOutWithoutMakingTheReadPartial() {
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
                                t -> {
                                    if (t.id.equals("PRRT_1")) {
                                        t.outdated = true;
                                    }
                                }));

        assertThat(read.results()).as("the profile has no anchor for either").isEmpty();
        assertThat(read.complete()).as("leaving them out holds nothing").isTrue();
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

    @Test
    void aCommentKeepsOneGuidShapedAsAUuid4() {
        final String guid = ProfileResult.guid(HOST, 101);

        assertThat(guid)
                .as("the profile's UUIDv4 pattern")
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
        assertThat(ProfileResult.guid(HOST, 101)).as("the same on every read").isEqualTo(guid);
        assertThat(ProfileResult.guid(HOST, 102)).isNotEqualTo(guid);
        assertThat(ProfileResult.guid("git.example.org", 101))
                .as("another forge's comment of the same ID")
                .isNotEqualTo(guid);
    }

    static Conversation.Native answers(
            final Consumer<Conversations.Note> comment,
            final Consumer<Conversations.Strand> thread) {
        final Conversations conversation = Conversations.sample();
        conversation.notes.forEach(comment);
        conversation.strands.forEach(thread);
        return new Conversation.Native(
                conversation.rest(),
                conversation.threads().stream()
                        .map(t -> new Conversation.Thread(t, t.comments().nodes()))
                        .toList(),
                true);
    }
}
