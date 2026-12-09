# GitHub adapter scale test

This unpublished module runs the [GitHub adapter](../github/README.md)'s board reads and writes with the real GitHub client against the fake GitHub of `porelo-forge-clients` on a board of real size, and writes each case's requests and the time GitHub would take to `target/performance/`.
It is built only with the `performance` profile (`-Pperformance`), so the default build never sees it.
It needs `porelo-forge-client-github-test` in the local Maven repository, and neither the network, a token nor a VM.
