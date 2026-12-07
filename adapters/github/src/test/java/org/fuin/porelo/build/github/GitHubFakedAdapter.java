package org.fuin.porelo.build.github;

import java.time.Clock;
import java.util.List;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.issues.api.IssuesService;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The adapter as the contract suite starts it: the shipped reader, built on the fakes of the case
 * {@link FakedCase#name()} names. The fakes take a call only with the case's token and only for the
 * faked instance's addresses, so a token sent anywhere else fails the case.
 */
public final class GitHubFakedAdapter {

    private GitHubFakedAdapter() {}

    /**
     * Serves the reader on the case's fakes.
     *
     * @param arguments As every reader takes them.
     */
    public static void main(final String[] arguments) {
        // A review case lends its token through the environment; a build case names it in each call
        // alone, so its fakes hold every call to the token the first one carries.
        final String lent = System.getenv(FakedCase.TOKEN_VARIABLE);
        final GitHubScenes.Scene scene =
                GitHubScenes.scene(
                        FakedCase.name(),
                        lent == null || lent.isEmpty() ? null : FakedCase.token());
        final GitHubReader reader =
                new GitHubReader(
                        limits -> scene.clients(), Clock.systemUTC(), LimitFactors.DEFAULT);
        BuildMain.run(reader, arguments, List.of(new IssuesService(reader)));
    }
}
