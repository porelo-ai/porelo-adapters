package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Which addresses a body links: a file nobody linked is never fetched, a linked one always is. */
class BodyLinksTest {

    private static final String URL =
            "https://github.com/user-attachments/assets/0b5a7c1e-1111-4222-8333-944445555666";

    private static String body(final String pattern) {
        return pattern.replace("URL", URL).replace("|", "\n");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "see ![shot.png](URL)",
                "[shot.png](URL \"a title\")",
                "[shot.png](<URL>)",
                "<img width=\"9\" alt=\"shot.png\" src=\"URL\" />",
                "`code` ![shot.png](URL) `code`",
                "a ` alone||![shot.png](URL)||another ` alone",
                "\\` ![shot.png](URL) `",
                "```|x|```|![shot.png](URL)",
                "- ~~~|  x|  ~~~|- ![shot.png](URL)",
                "<!-- x --> ![shot.png](URL)",
                "```x``` ![shot.png](URL)",
                "a <!-- never closed||![shot.png](URL)",
                "> ```|> x||![shot.png](URL)",
                "- ```|  x||![shot.png](URL)",
                "a ` alone|  |![shot.png](URL)|another ` alone",
                "- a ` alone|- ![shot.png](URL)|- another ` alone"
            })
    void aLinkedAddressIsFoundWithItsText(final String pattern) {
        // Harm: an attachment the issue shows is refused.
        assertThat(BodyLinks.text(body(pattern), URL)).as(pattern).contains("shot.png");
    }

    @ParameterizedTest
    @ValueSource(strings = {"URL", "Look at URL.", "<URL>", "[](URL)", "[x]: URL", "(URL)"})
    void anAddressWithoutATextIsFoundToo(final String pattern) {
        // Harm: a video, which GitHub links by its bare address, is refused.
        assertThat(BodyLinks.text(body(pattern), URL)).as(pattern).contains("");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "`URL`",
                "``a ` URL``",
                "```|URL|```",
                "~~~~|URL|~~~|URL",
                "> ```|> URL|> ```",
                "1. ```|   URL|   ```",
                "```|URL",
                "<!-- URL -->",
                "<!-- |URL",
                "URL?x=1",
                "URL#x",
                "URLa",
                "URL/x",
                "URL.png",
                "URL(1).zip",
                "URL,a",
                "<code>URL</code>",
                "<PRE class=\"x\">|URL|</pre>",
                "https://evil.example/?u=URL"
            })
    void anAddressInCodeInACommentOrInAnotherAddressIsNone(final String pattern) {
        // Harm: a file the issue does not show is fetched with the person's right.
        assertThat(BodyLinks.text(body(pattern), URL)).as(pattern).isEmpty();
    }

    @Test
    void aNameWithBracketsIsReadWhole() {
        // Harm: a file is saved under a part of its name.
        assertThat(BodyLinks.text("![plan \\[1\\]\\_a.png](" + URL + ")", URL))
                .as("a name whose brackets are escaped in Markdown")
                .contains("plan [1]_a.png");
    }

    @Test
    void aNameIsSafeAsAFilesName() {
        // Harm: a text a stranger wrote leaves the folder, breaks a header or hides its ending.
        assertThat(BodyLinks.name("../../etc/pass\r\nwd\u202Egnp"))
                .as("path parts, line breaks and a direction mark")
                .isEqualTo("....etcpasswdgnp");
        assertThat(BodyLinks.name(" .. ")).as("the parent folder").isEmpty();
        assertThat(BodyLinks.name("\u00e4".repeat(300)).getBytes(StandardCharsets.UTF_8))
                .as("a long name, cut between characters")
                .hasSize(254);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "`",
                "` `` ``` ",
                "<!--",
                "[",
                "```\n",
                "> ",
                "\\`",
                "<",
                "- ",
                "<code ",
                "<code>",
                "a <!--"
            })
    void aBodyBuiltToBeSlowIsReadAtOnce(final String part) {
        // Harm: an issue a stranger wrote holds the adapter up for minutes.
        final String body = part.repeat(65_536 / part.length()) + URL;

        Assertions.assertTimeoutPreemptively(
                Duration.ofSeconds(5), () -> BodyLinks.text(body, URL), "a body of " + part);
    }

    @Test
    void manyLinksOfOneAddressAreReadAtOnce() {
        // Harm: as above, by the text looked for around each.
        final String body = (URL + " ").repeat(65_536 / URL.length());

        Assertions.assertTimeoutPreemptively(
                Duration.ofSeconds(5), () -> BodyLinks.text(body, URL), "a body of links");
    }
}
