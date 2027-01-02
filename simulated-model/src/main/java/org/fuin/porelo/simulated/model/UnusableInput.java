package org.fuin.porelo.simulated.model;

/** An argument or a file the program cannot use. Its message never holds the content of a file. */
final class UnusableInput extends Exception {

    private static final long serialVersionUID = 1L;

    UnusableInput(final String message) {
        super(message);
    }
}
