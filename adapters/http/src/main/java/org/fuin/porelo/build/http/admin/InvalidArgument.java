package org.fuin.porelo.build.http.admin;

/**
 * A parameter an administration call cannot take, refused before any request. Its message names the
 * parameter and never its value, which could be a key or a token.
 */
public final class InvalidArgument extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String parameter;

    /**
     * Constructor.
     *
     * @param parameter The contract's name of the parameter.
     */
    public InvalidArgument(String parameter) {
        super(parameter + ": not one this adapter takes");
        this.parameter = parameter;
    }

    /**
     * Returns the parameter.
     *
     * @return The contract's name of the parameter.
     */
    public String parameter() {
        return parameter;
    }
}
