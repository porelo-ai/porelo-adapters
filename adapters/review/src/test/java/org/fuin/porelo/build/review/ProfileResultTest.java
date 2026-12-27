package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/** How any forge's comment becomes a result of the review profile. */
class ProfileResultTest {

    private static final String HOST = "forge.example";

    private static final ProfileResult.Anchor ANCHOR =
            new ProfileResult.Anchor("doc/a%20b.md", 10, 12, "new");

    private static ProfileResult.Comment comment(String body, String name) {
        return new ProfileResult.Comment(
                101, body, 7, name, Instant.parse("2026-12-06T10:00:00.750Z"));
    }

    @Test
    void aCommentKeepsOneGuidShapedAsAUuid4() {
        final String guid = ProfileResult.guid(HOST, 101);

        assertThat(guid)
                .as("the profile's UUIDv4 pattern")
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
        assertThat(ProfileResult.guid(HOST, 101)).as("the same on every read").isEqualTo(guid);
        assertThat(ProfileResult.guid(HOST, 102)).as("another comment").isNotEqualTo(guid);
        assertThat(ProfileResult.guid("git.example.org", 101))
                .as("another forge's comment of the same ID")
                .isNotEqualTo(guid);
    }

    @Test
    void aMessageEscapesWhatTheProfileReadsAsMarkup() {
        assertThat(ProfileResult.message("See [x] in {a} \\ b.\r\nNext"))
                .as("brackets and a backslash escaped, braces doubled, one line feed")
                .isEqualTo("See \\[x\\] in {{a}} \\\\ b.\nNext");
    }

    @Test
    void aMessageTheProfileCannotCarryIsNone() {
        assertThat(ProfileResult.message(null)).as("no text").isNull();
        assertThat(ProfileResult.message(" \n ")).as("a blank text").isNull();
        assertThat(ProfileResult.message("a" + TestSupport.OVERRIDE + "b"))
                .as("a refused character")
                .isNull();
        assertThat(ProfileResult.message("x".repeat(ProfileResult.TEXT_LIMIT + 1)))
                .as("over the profile's limit in bytes")
                .isNull();
        assertThat(ProfileResult.message("x".repeat(ProfileResult.TEXT_LIMIT)))
                .as("exactly the limit")
                .hasSize(ProfileResult.TEXT_LIMIT);
    }

    @Test
    void aLoginIsANameOnlyWhenItCanBeShown() {
        assertThat(ProfileResult.isName("fixture-reviewer")).as("a plain login").isTrue();
        assertThat(ProfileResult.isName(null)).as("none").isFalse();
        assertThat(ProfileResult.isName("")).as("empty").isFalse();
        assertThat(ProfileResult.isName("a" + TestSupport.OVERRIDE + "b"))
                .as("a refused character")
                .isFalse();
        assertThat(ProfileResult.isName("x".repeat(ReviewText.DISPLAY_NAME_LIMIT + 1)))
                .as("over the display limit")
                .isFalse();
    }

    @Test
    void aCommentBecomesAResultWithItsThreadAndAccount() {
        final var result =
                ProfileResult.of(
                        HOST,
                        comment("Use it.", "fixture-reviewer"),
                        ANCHOR,
                        null,
                        "77",
                        true,
                        true);

        assertThat(result).as("the profile carries it").isNotNull();
        assertThat(result.get("guid").asText())
                .as("its guid")
                .isEqualTo(ProfileResult.guid(HOST, 101));
        assertThat(result.at("/properties/porelo~1replyTo").asText())
                .as("a reply names its thread")
                .isEqualTo("77");
        assertThat(result.at("/properties/porelo~1threadState").asText())
                .as("resolved")
                .isEqualTo("resolved");
        assertThat(result.at("/properties/porelo~1createdAt").asText())
                .as("whole seconds in UTC")
                .isEqualTo("2026-12-06T10:00:00Z");
    }

    @Test
    void aCommentWhoseTextOrAuthorCannotBeShownIsNoResult() {
        assertThat(
                        ProfileResult.of(
                                HOST,
                                comment(" ", "fixture-reviewer"),
                                ANCHOR,
                                null,
                                "77",
                                false,
                                false))
                .as("a blank text")
                .isNull();
        assertThat(
                        ProfileResult.of(
                                HOST,
                                comment("Use it.", "a" + TestSupport.OVERRIDE + "b"),
                                ANCHOR,
                                null,
                                "77",
                                false,
                                false))
                .as("an author that cannot be shown")
                .isNull();
    }
}
