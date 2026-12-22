package org.fuin.porelo.build.review;

/** Breaks the package rule on purpose; only its test imports it. */
public final class PlantedReach {
    private PlantedReach() {}

    /** Reaches a package no module lists. */
    static Object reach() {
        return new org.fuin.porelo.planted.Unlisted();
    }

    /** Reaches porelo-contracts-base, which the review module does not declare. */
    static String undeclared(final org.fuin.porelo.contracts.base.JsonException failure) {
        return failure.getMessage();
    }
}
