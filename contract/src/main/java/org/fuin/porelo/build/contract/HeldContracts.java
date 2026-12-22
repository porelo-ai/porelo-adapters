package org.fuin.porelo.build.contract;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.contracts.base.Contract;

/** The contracts the suite holds an adapter's services to: Porelo's own and the issues contract. */
final class HeldContracts {

    /** Porelo's known contracts, then {@link IssuesContract#CONTRACT}. */
    static final List<Contract> ALL = all();

    private HeldContracts() {}

    /**
     * Returns the contract of a service.
     *
     * @param service The name a describe lists it under.
     * @return The contract.
     * @throws IOException When the suite holds none of that name.
     */
    static Contract of(final String service) throws IOException {
        return ALL.stream()
                .filter(each -> each.service().equals(service))
                .findFirst()
                .orElseThrow(() -> new IOException("Unknown service " + service));
    }

    private static List<Contract> all() {
        final List<Contract> all = new ArrayList<>(ForgeContracts.KNOWN);
        all.add(IssuesContract.CONTRACT);
        return List.copyOf(all);
    }
}
