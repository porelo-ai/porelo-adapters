# GitHub adapter

This module reads GitHub Actions through the contract `Build 4.0` and serves reviews through `Review 3.0`, depending on `porelo-build-api`, `porelo-wire`, `porelo-wire-adapter`, `porelo-contracts-base`, `porelo-contracts-adapter` and the `github` forge client from Porelo, and holds no state between calls.
The `native,dist` profiles build `target/porelo-adapter-github` and its Debian and RPM packages, installed at `/usr/libexec/porelo/adapters/github/adapter`; the forge token arrives over the owner-only socket and never reaches the log blob host.
Its review conversion takes every comment GitHub holds: a body of up to 65,536 characters (Unicode scalar values), any span, suggestion and path length, as [decided](../../doc/decisions.md#the-review-profile-takes-what-github-takes).
Its tests hold a GitHub stand-in, test support that ships in no package, for driving the built adapter end to end without a forge: Gorge's fake GitHub holding a generated board, served at `https://localhost:<port>/` as an Enterprise Server, with a certificate made at each start.
`./mvnw -B -s settings.xml -pl adapters/github -am -Pstandin process-test-classes -Dstandin.args="--issues 2000 --port 8443 --ca <config>/porelo/ca-certificates.pem"` starts it and prints `ready board=<address> ca=<file> issues=<n>`; an adapter started with `XDG_CONFIG_HOME=<config>` trusts it, and any token is taken.
See the [adapter documentation](../../doc/adapters.md) and the [contract suite](../../contract/README.md).
