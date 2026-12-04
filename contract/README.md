# Build contract

This published test library provides `AdapterContract`, a JUnit 5 suite that starts an adapter's main through `JavaExecutable` and `InstalledBuildReader`, with questions and answer rules owned by the suite.
An adapter's test extends it and supplies its main class, forge name, recordings directory, and authorization scheme, and declares the describe its adapter must give; case subdirectories contain ordered `NN.json` exchanges or repeated exchange groups and an evidence-checked `expect.json`.
The suite runs each published review case recorded on its forge whose function that declaration names and checks that no retired contract version is served; the adapter's test holds its describe to the declaration with the build API's `AdapterDescribeContract`.
See the [recording format and cases](../doc/contract.md) for host names, generated bodies, and connection failures.
Run expectations include `event` and `id`; jobs include their `run`, optional `failedTests`, and forge page `url`, each checked against recorded evidence.
