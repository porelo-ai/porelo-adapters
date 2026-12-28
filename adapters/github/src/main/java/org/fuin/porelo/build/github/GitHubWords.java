package org.fuin.porelo.build.github;

import org.fuin.porelo.forge.common.ForgeAnswer;
import org.fuin.porelo.forge.github.GitHubException;

/** Puts what GitHub answered to a failed call, as the client cleaned it, beside our own words. */
public final class GitHubWords {

    private GitHubWords() {}

    /**
     * Returns the adapter's words with GitHub's answer behind them.
     *
     * @param own What failed, in the adapter's words.
     * @param failure What the client threw.
     * @return Both, or the adapter's words alone when no answer came.
     */
    public static String beside(final String own, final GitHubException failure) {
        final ForgeAnswer answer = failure.answer();
        return answer == null ? own : own + ": " + answer.rendered();
    }
}
