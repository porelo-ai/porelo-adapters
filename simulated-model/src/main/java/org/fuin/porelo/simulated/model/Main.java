package org.fuin.porelo.simulated.model;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Starts the simulated model as a program of its own; it runs until it is stopped. */
public final class Main {

    private static final String ANSWERS = "--answers";

    private static final Set<String> SINGLE =
            Set.of("--certificate", "--key", "--results", "--port");

    private Main() {}

    /**
     * Starts the program.
     *
     * @param args the files of answers, the certificate and its key, the results folder and the
     *     port
     */
    public static void main(final String[] args) {
        try {
            final SimulatedModel model = start(args);
            System.out.println("The simulated model answers at " + model.address());
        } catch (final UnusableInput refused) {
            System.err.println("simulated-model: " + refused.getMessage());
            System.exit(2);
        }
    }

    private static SimulatedModel start(final String[] args) throws UnusableInput {
        final List<Path> answers = new ArrayList<>();
        final Map<String, String> single = new HashMap<>();
        for (int i = 0; i < args.length; i += 2) {
            final String name = args[i];
            if (!name.equals(ANSWERS) && !SINGLE.contains(name)) {
                throw new UnusableInput("unknown argument " + name);
            }
            if (i + 1 == args.length) {
                throw new UnusableInput(name + " needs a value");
            }
            if (name.equals(ANSWERS)) {
                answers.add(path(name, args[i + 1]));
            } else if (single.put(name, args[i + 1]) != null) {
                throw new UnusableInput(name + " is given twice");
            }
        }
        if (answers.isEmpty()) {
            throw new UnusableInput(ANSWERS + " is missing");
        }
        return SimulatedModel.start(
                answers,
                path("--certificate", value(single, "--certificate")),
                path("--key", value(single, "--key")),
                path("--results", value(single, "--results")),
                port(value(single, "--port")));
    }

    private static String value(final Map<String, String> given, final String name)
            throws UnusableInput {
        final String value = given.get(name);
        if (value == null) {
            throw new UnusableInput(name + " is missing");
        }
        return value;
    }

    private static Path path(final String name, final String value) throws UnusableInput {
        try {
            return Path.of(value);
        } catch (final InvalidPathException refused) {
            throw new UnusableInput(name + " is no path");
        }
    }

    private static int port(final String value) throws UnusableInput {
        try {
            final int port = Integer.parseInt(value);
            if (port >= 0 && port <= 65535) {
                return port;
            }
        } catch (final NumberFormatException refused) {
            // Told below, as a number out of range is.
        }
        throw new UnusableInput("--port needs a number from 0 to 65535");
    }
}
