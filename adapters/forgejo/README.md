# Forgejo adapter

This module reads Forgejo Actions through the build service, serves reviews through the review service, which also opens the pull request from a task's branch with the review token, and produces the native `porelo-adapter-forgejo` executable and its packages. It requires an explicit API address and receives credentials in each call; see the [adapter documentation](../../doc/adapters.md).
