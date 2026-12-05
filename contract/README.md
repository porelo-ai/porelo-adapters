# Build contract

This published test library provides `AdapterContract`, a JUnit 5 suite that starts an adapter's faked main through `JavaExecutable`, `InstalledBuildReader` and `InstalledReviewReader`, with questions and answer rules owned by the suite.
An adapter's test extends it with a faked main that builds the adapter's reader on a fake of its forge client's interface for the case `FakedCase` names, gives the answer it expects for each build case, and declares the describe its adapter must give.
The suite runs each published case of its forge, of the review, directory and administration services, whose function that declaration names and checks that no retired contract version is served; the adapter's test holds its describe to the declaration with the build API's `AdapterDescribeContract`.
See the [cases and how they run](../doc/contract.md); no forge's wire format takes part.
