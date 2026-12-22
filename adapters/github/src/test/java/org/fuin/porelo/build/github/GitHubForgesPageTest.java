package org.fuin.porelo.build.github;

import java.util.List;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.http.ForgesPage;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.junit.jupiter.api.Test;

/** The forges page's GitHub column says exactly what this adapter's describe serves. */
class GitHubForgesPageTest {

    @Test
    void theForgesPageSaysWhatTheGitHubAdapterServes() throws Exception {
        ForgesPage.check(
                ForgesPage.PAGE,
                "GitHub adapter",
                GitHubReader.DESCRIPTION,
                List.of(
                        ForgeContracts.REVIEW,
                        ForgeContracts.BUILD,
                        ForgeContracts.DIRECTORY,
                        ForgeContracts.ADMIN,
                        IssuesContract.CONTRACT));
    }
}
