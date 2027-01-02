# Porelo Adapters

<img src="doc/images/crazy-chicken.svg" width="350" alt="Crazy chicken - just hatched">

> **Crazy chicken - just hatched.** Interfaces, formats and even the purpose may change any day. Use it only to try
> ideas, never to build on.


Porelo Adapters tells a Porelo task how the build of its push went on GitHub or Forgejo.

- **Why a build failed**: when a task pushes `main` and its build fails, the task learns which job failed and reads
  the end of that job's log.
- **No token in the task**: the adapter runs on the host and receives the forge token from Porelo in each call.

Install the adapter for the forge from Porelo's package repositories, `sudo apt install porelo-adapter-github` or
`porelo-adapter-forgejo` (`dnf` on Fedora); the [documentation](doc/index.md) says how a project names it.

The [adapters](adapters/README.md) group holds the GitHub and Forgejo executables, which speak the contracts
`Build 4.0`, `Review 3.1`, `Directory 2.1` and `Admin 2.0` of `porelo-contracts` with Porelo over HTTP, build against `porelo-build-api`, `porelo-wire`, `porelo-wire-adapter` and `porelo-contracts`' libraries and receive the forge token in each call; the
[contract suite](contract/README.md) tests them, the [issues API](issues-api/README.md) holds the issues contract an
issue tracker adapter serves, the [agent wire](agent-wire/README.md) reads a model provider's reported usage for
Porelo's agent adapters, the [simulated model](simulated-model/README.md) answers a real agent program in a test,
[providers](providers/README.md) packages the model providers' definitions, and the
[acceptance](acceptance/README.md) module runs both adapters against a real pull request, and the
[architecture](architecture/README.md) tests hold each module to the Porelo packages its pom declares. See the [contributing guide](CONTRIBUTING.md) and the
[security policy](SECURITY.md).
