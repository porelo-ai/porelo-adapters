# Issues API

This published library holds `org.fuin.porelo.Issues1`, the commands-and-views issues contract between Porelo and an issue tracker adapter, and the kit both sides use: its interface description, `IssuesContract` with the service's functions, the views, commands and model an issue, a board and a label travel as, and `IssueTracker`, which a caller reads views from and executes batches of commands on.
`IssuesService` serves an adapter's `IssueTracker` on the adapter's socket, and `InstalledIssueTracker` is the caller's side: it asks an adapter over that socket, and answers a write whose result did not arrive as unknown, never as an error.
`IssuesReader` and its records are the single-request reads and writes an adapter's tracker is built on.
An issue tracker adapter, such as the GitHub adapter, and Porelo's side of the contract build against it; it depends only on `porelo-build-api` and `porelo-wire`.
It is published with each release of this repository, as the contract suite is, and its native image metadata names the interface description it reads as a resource.
