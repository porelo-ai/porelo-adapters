package org.fuin.porelo.build.contract;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.issues.api.IssuesContract;
import org.fuin.porelo.wire.adapter.ServiceContract;

/** The contracts the suite holds an adapter's services to: Porelo's own and the issues contract. */
final class HeldContracts {

    /** Porelo's known contracts, then {@link IssuesContract#ISSUES}. */
    static final List<ServiceContract> ALL = all();

    private HeldContracts() {}

    private static List<ServiceContract> all() {
        final List<ServiceContract> all = new ArrayList<>(ForgeContracts.KNOWN);
        all.add(IssuesContract.ISSUES);
        return List.copyOf(all);
    }
}
