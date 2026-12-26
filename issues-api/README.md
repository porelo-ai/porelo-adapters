# Issues API

This published library holds the kit both sides of `Issues`, the commands-and-views issues contract of `porelo-contracts` between Porelo and an issue tracker adapter, use: the views, commands and model an issue, a board and a label travel as, and `IssueTracker`, which a caller reads views from and executes batches of commands on.
An `Issue` has one name, its `ref`, the id people of the tracker see, and three texts beside it: `sortKey` to sort by, `shortName` to show and `mention` for a commit message. For issue 502 of `acme/app` the GitHub adapter gives `app#502`, `app#0000000502`, `#502` and `acme/app#502`; a caller compares a `ref` as a whole and never takes it apart.
`IssuesService` serves an adapter's `IssueTracker` on the adapter's socket, and `InstalledIssueTracker` is the caller's side: it asks an adapter over that socket, and answers a write whose result did not arrive as unknown, never as an error.
An issue tracker adapter, such as the GitHub adapter, and Porelo's side of the contract build against it; it depends only on `porelo-build-api`, `porelo-wire`, `porelo-wire-adapter` and `porelo-contracts`' `porelo-contracts-base`, `porelo-contracts-http` and `porelo-contracts-adapter`.
It is published with each release of this repository, as the contract suite is.
