# Issues API

This published library holds `org.fuin.porelo.Issues1`, the issues contract between Porelo and an issue tracker adapter, and the kit both sides use: its interface description, `IssuesContract` with the service's functions, the records an issue, a board and a label travel as, `IssuesReader` that an adapter implements, and `IssuesMethods`, which serves a reader on the adapter's socket and refuses a call outside the contract's bounds before the reader is asked.
An issue tracker adapter, such as the GitHub adapter, and Porelo's side of the contract build against it; it depends only on `porelo-build-api` and `porelo-wire`.
`InstalledIssuesReader` is Porelo's side of the contract: it finds an installed adapter that offers the issues service, holds its describe to `IssuesContract`, and asks it, a call about a board only where the adapter's git addresses cover the instance.
Its test jar holds `FakeIssuesReader`, a stand-in tracker a caller's tests serve.
It is published with each release of this repository, as the contract suite is, and its native image metadata names the interface description it reads as a resource.
