package org.fuin.porelo.issues.api;

import java.util.Objects;
import org.fuin.porelo.build.api.ExtraService;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The issues service as an adapter built on porelo-build-api serves it beside Porelo's own: given
 * to {@code BuildMain.run} or {@code BuildServer}, it holds the describe to {@link
 * IssuesContract#ISSUES}, serves {@code org.fuin.porelo.Issues1} when the describe names the
 * service, and answers its methods from the reader.
 */
public final class IssuesService implements ExtraService {

    private final IssuesReader reader;

    /**
     * Serves the given reader.
     *
     * @param reader The adapter's issues reader.
     */
    public IssuesService(final IssuesReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    /**
     * Returns the issues contract.
     *
     * @return {@link IssuesContract#ISSUES}.
     */
    @Override
    public ServiceContract contract() {
        return IssuesContract.ISSUES;
    }

    /**
     * Returns the IDL of {@code org.fuin.porelo.Issues1}, as this jar carries it.
     *
     * @return The IDL text.
     */
    @Override
    public String idl() {
        return IssuesContract.idl();
    }

    /**
     * Registers the methods of {@code org.fuin.porelo.Issues1}, each answering {@code NotSupported}
     * for a function the describe leaves out.
     *
     * @param server The adapter's server.
     * @param description The adapter's checked describe.
     */
    @Override
    public void register(final VarlinkServer server, final AdapterDescription description) {
        IssuesMethods.register(server, reader, description);
    }
}
