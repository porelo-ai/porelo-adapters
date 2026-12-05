package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;

/** What the tests of this package share. */
final class TestSupport {

    /** A right-to-left override, which no string of a document may hold. */
    static final String OVERRIDE = character(0x202E);

    private TestSupport() {}

    /** Returns the one code point as a string, so no invisible character stands in a source. */
    static String character(int codePoint) {
        return new String(Character.toChars(codePoint));
    }

    /** Asserts that a call is refused for this reason, at this path, in these words. */
    static void assertRefused(
            ThrowingCallable call, ReviewRefusal.Reason reason, String path, String detail) {
        assertThatThrownBy(call)
                .as("the refusal")
                .isInstanceOfSatisfying(
                        ReviewRefusal.class,
                        refusal -> {
                            assertThat(refusal.reason()).as("reason").isEqualTo(reason);
                            assertThat(refusal.path()).as("path").isEqualTo(path);
                            assertThat(refusal.getMessage()).as("detail").isEqualTo(detail);
                        });
    }

    /** Asserts a refusal as {@code ProfileViolation} at the message text. */
    static void assertViolation(ThrowingCallable call, String detail) {
        assertRefused(call, ReviewRefusal.Reason.PROFILE_VIOLATION, "message.text", detail);
    }
}
