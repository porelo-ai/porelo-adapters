package org.fuin.porelo.build.contract;

import java.util.UUID;

/**
 * The instance and token one faked case names: every case's instance is {@link FakedCase#WEB}, and
 * its token is made fresh for the case, so an answer that carries it shows a leak.
 *
 * @param web The instance's web address.
 * @param token The token the case lends.
 */
record FakedInstance(String web, String token) {

    static FakedInstance fresh() {
        return new FakedInstance(FakedCase.WEB, "porelo-contract-" + UUID.randomUUID());
    }

    /** Fills a case's placeholders with this instance's address and token. */
    String substitute(final String text) {
        final String root = web.substring(0, web.length() - 1);
        return text.replace("{{web}}", root).replace("{{token}}", token);
    }
}
