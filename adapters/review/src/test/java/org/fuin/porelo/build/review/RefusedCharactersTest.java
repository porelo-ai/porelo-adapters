package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.review.TestSupport.OVERRIDE;
import static org.fuin.porelo.build.review.TestSupport.character;

import org.junit.jupiter.api.Test;

class RefusedCharactersTest {

    @Test
    void aLineFeedAndATabAreAllowed() {
        assertThat(RefusedCharacters.find("a\n\tb")).as("whitespace of text").isNull();
    }

    @Test
    void aCarriageReturnIsRefused() {
        assertThat(RefusedCharacters.find("a\rb"))
                .as("a control other than the two")
                .isEqualTo("U+000D at 1");
    }

    @Test
    void aControlCharacterIsNamedWithItsPosition() {
        assertThat(RefusedCharacters.find("ab" + character(7)))
                .as("the bell at index 2")
                .isEqualTo("U+0007 at 2");
    }

    @Test
    void aFormatCharacterIsRefused() {
        assertThat(RefusedCharacters.find("x" + OVERRIDE + "y"))
                .as("right-to-left override")
                .isEqualTo("U+202E at 1");
    }

    @Test
    void aVariationSelectorIsRefused() {
        assertThat(RefusedCharacters.find(character(0xFE0F))).as("selector").isNotNull();
        assertThat(RefusedCharacters.find(character(0xE0100)))
                .as("supplementary selector")
                .isNotNull();
    }

    @Test
    void aNoncharacterIsRefused() {
        assertThat(RefusedCharacters.find(character(0xFDD0))).as("first of the block").isNotNull();
        assertThat(RefusedCharacters.find(character(0xFFFF))).as("last of the plane").isNotNull();
        assertThat(RefusedCharacters.find(character(0x1FFFE))).as("of another plane").isNotNull();
    }

    @Test
    void aSeparatorIsRefused() {
        assertThat(RefusedCharacters.find(character(0x2028))).as("line separator").isNotNull();
        assertThat(RefusedCharacters.find(character(0x2029))).as("paragraph separator").isNotNull();
    }

    @Test
    void anUnpairedSurrogateIsRefused() {
        assertThat(RefusedCharacters.find("a" + (char) 0xD800 + "b"))
                .as("a high surrogate with no low one")
                .isEqualTo("an unpaired surrogate at 1");
        assertThat(RefusedCharacters.find("a" + (char) 0xDC00))
                .as("a low surrogate alone")
                .isEqualTo("an unpaired surrogate at 1");
        assertThat(RefusedCharacters.find(String.valueOf((char) 0xD800)))
                .as("a high surrogate at the end")
                .isEqualTo("an unpaired surrogate at 0");
    }

    @Test
    void aPairedSurrogateIsAllowed() {
        assertThat(RefusedCharacters.find(character(0x1F600))).as("an emoji").isNull();
    }

    @Test
    void ordinaryTextIsAllowed() {
        assertThat(RefusedCharacters.find("Grüße, 日本")).as("letters of any script").isNull();
    }
}
