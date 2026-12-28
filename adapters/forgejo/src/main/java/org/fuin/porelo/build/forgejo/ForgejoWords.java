package org.fuin.porelo.build.forgejo;

import org.fuin.porelo.forge.common.ForgeAnswer;
import org.fuin.porelo.forge.forgejo.ForgejoException;

/** Puts what Forgejo answered to a failed call, as the client cleaned it, beside our own words. */
public final class ForgejoWords {

    private ForgejoWords() {}

    /**
     * Returns the adapter's words with Forgejo's answer behind them.
     *
     * @param own What failed, in the adapter's words.
     * @param failure What the client threw.
     * @return Both, or the adapter's words alone when no answer came.
     */
    public static String beside(final String own, final ForgejoException failure) {
        final ForgeAnswer answer = failure.answer();
        return answer == null ? own : own + ": " + answer.rendered();
    }
}
