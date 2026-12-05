package org.fuin.porelo.build.contract;

import java.util.Objects;

/**
 * What an adapter's faked executable learns of the contract case it answers: the case's name, the
 * token the case lends and the instance it names. The suite starts the executable with them; a test
 * main builds its reader on a fake of the forge client that answers that case.
 */
public final class FakedCase {

    /** The system property naming the case; a case name is no secret. */
    public static final String CASE_PROPERTY = "porelo.contract.case";

    /** The environment variable holding the token the case lends, never a command line. */
    public static final String TOKEN_VARIABLE = "PORELO_CONTRACT_TOKEN";

    /** The web address of the instance every case names. */
    public static final String WEB = "https://forge.example/";

    /** The API address a build call names for that instance. */
    public static final String API = "https://forge.example/api/";

    /** The prefix of the line a fake prints for each write its client receives. */
    public static final String WRITE_LINE = "contract-write: ";

    private FakedCase() {}

    /**
     * Tells the suite that the faked client received a write; a fake calls it for each write call,
     * and a case that lists its writes is held to them. Prints nothing outside a contract case.
     *
     * @param call The client call's name, such as {@code closePull}.
     */
    public static void wrote(final String call) {
        if (System.getProperty(CASE_PROPERTY) != null) {
            System.err.println(WRITE_LINE + call);
        }
    }

    /**
     * Returns the case the running executable answers.
     *
     * @return The case's name.
     * @throws IllegalStateException When the executable was started without a case.
     */
    public static String name() {
        return Objects.requireNonNull(
                System.getProperty(CASE_PROPERTY), "started without a contract case");
    }

    /**
     * Returns the token the case lends, which every call the fake answers must carry.
     *
     * @return The token.
     * @throws IllegalStateException When the executable was started without one.
     */
    public static String token() {
        final String token = System.getenv(TOKEN_VARIABLE);
        if (token == null || token.isEmpty()) {
            throw new IllegalStateException("started without the case's token");
        }
        return token;
    }
}
