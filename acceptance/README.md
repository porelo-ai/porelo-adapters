# Adapters acceptance

This module holds the two scenarios that run the installed `github` and `forgejo` adapters against a real pull request, `@github` and `@forgejo`: a task's runs at a pull request, each answer released through the gate and read back from the forge, with the steps and the stub forge of `porelo-acceptance-kit`.
Neither runs by default: each needs a test identity on its forge and a machine with Porelo, so an ordinary `verify` runs no scenario and the failsafe plugin runs only when `-Dit.test` names a test, as `-Dit.test=AcceptanceIT` does.
Its unit tests, which need neither, run with `test`: a dry run that binds every step of both features to exactly one glue, the scratch repositories' request shapes the guards that keep a token out of every argument, file and text, and the Forgejo pod script with recorded command answers.
See [testing the pull request conversation](../doc/acceptance.md) for the variables and the commands. The scratch repositories are made, filled and deleted through each forge's REST API from the machine running Maven; the adapters under test reach the forge only through `porelo-forge-clients`.
