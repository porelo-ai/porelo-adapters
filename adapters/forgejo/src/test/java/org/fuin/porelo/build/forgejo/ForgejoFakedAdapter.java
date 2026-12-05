package org.fuin.porelo.build.forgejo;

import java.time.Clock;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The adapter as it ships, its reader built on a fake Forgejo client that answers one published
 * contract case: the fake answers only the instance the case names, {@link FakedCase#WEB} and its
 * API {@link FakedCase#API}, and only calls that carry the token the case lends.
 */
public final class ForgejoFakedAdapter {

    private ForgejoFakedAdapter() {}

    /**
     * Serves the case {@link FakedCase#name()} names.
     *
     * @param arguments The build executable's command and socket path.
     */
    public static void main(final String[] arguments) {
        final FakeForgejo forge = ForgejoScenes.forge(FakedCase.name());
        // A review case lends its token through the environment; a build case lends it only in
        // its calls, so there every call must carry the one the first carried.
        if (System.getenv(FakedCase.TOKEN_VARIABLE) != null) {
            forge.token(FakedCase.token());
        } else {
            forge.tokenOfFirstCall();
        }
        BuildMain.run(
                new ForgejoReader(
                        limits -> forge.clients(FakedCase.API),
                        Clock.systemUTC(),
                        LimitFactors.DEFAULT),
                arguments);
    }
}
