# GitHub adapter scale test

This unpublished module runs the [GitHub adapter](../github/README.md)'s board reads and writes with the real GitHub client against the fake GitHub of `porelo-forge-clients` on a board of real size, and writes each case's requests and the time GitHub would take to `target/performance/`.
Each step's figures count its quick checks, its `since=` repository lists, and its pages of items: those with values and those with times alone, each asked with a filter or of every item; the adapter keeps its cache file under the case's own folder, so a restart reads it.
The board holds 3500 items in 21 repositories, and no item changed on the day of its last change unless a case sets some, so a case asks the same requests at any hour.
A first opening reads 35 pages of every item's time and 35 to 40 pages of values in ranges; a poll after one move asks 3 requests, one more for each further hundred items changed on that day; a poll after a transfer at most 6; a removal, or a week since the last comparison, reads 35 pages of times; a field's options set anew read 35 pages of values.
It is built only with the `performance` profile (`-Pperformance`), so the default build never sees it.
It needs `porelo-forge-client-github-test` in the local Maven repository, and neither the network, a token nor a VM.
