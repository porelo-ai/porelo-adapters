package org.fuin.porelo.issues.api;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;

/** The issues service as data: which functions it knows, which are mandatory and their methods. */
public final class IssuesContract {

    /**
     * The issues service, version 1: an issue tracker's issues read, created, edited and commented
     * on, and a scope's board read and written.
     */
    public static final ServiceContract ISSUES =
            new ServiceContract(
                    "issues",
                    "Issues",
                    1,
                    List.of(
                            Function.mandatory("read", "Issue"),
                            Function.optional("create", "Create"),
                            Function.optional("edit", "Edit"),
                            Function.optional("comment", "Comment", "Comments"),
                            Function.optional(
                                    "board", "Board", "Unlisted", "BoardIssues", "BoardWrite"),
                            Function.optional("labels", "Labels", "AddLabel"),
                            Function.optional("label-edit", "DeleteLabel", "UpdateLabel"),
                            Function.optional("account", "Account"),
                            Function.optional("sign-in", "SignIn")));

    private IssuesContract() {
        throw new UnsupportedOperationException("Constants");
    }

    /**
     * Returns the issues interface's description, as this jar carries it.
     *
     * @return The IDL of {@link IssuesProtocol#INTERFACE}.
     * @throws IllegalStateException When the jar holds none.
     */
    public static String idl() {
        final String name = ISSUES.varlinkInterface() + ".varlink";
        try (InputStream in = IssuesContract.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("The jar has no " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read " + name, ex);
        }
    }
}
