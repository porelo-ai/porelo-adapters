package org.fuin.porelo.build.forgejo;

import java.util.List;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.http.ForgesPage;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.junit.jupiter.api.Test;

/** The forges page's Forgejo column says exactly what this adapter's describe serves. */
class ForgejoForgesPageTest {

    @Test
    void theForgesPageSaysWhatTheForgejoAdapterServes() throws Exception {
        ForgesPage.check(
                ForgesPage.PAGE,
                "Forgejo adapter",
                ForgejoReader.DESCRIPTION,
                List.of(
                        ForgeContracts.REVIEW,
                        ForgeContracts.BUILD,
                        ForgeContracts.DIRECTORY,
                        ForgeContracts.ADMIN,
                        IssuesContract.CONTRACT));
    }
}
