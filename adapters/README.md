# Porelo Adapters

This grouping module holds the [GitHub adapter](github/README.md), [Forgejo adapter](forgejo/README.md), their shared [HTTP transport](http/README.md) and [review conversion](review/README.md), and, with the `performance` profile alone, the GitHub adapter's [scale test](github-scale/README.md), and, with the `archive` profile alone, the [archive](archive/README.md) of both for macOS and Windows; it publishes no artifact to Central. Each executable implements the build API; this module contains no adapter code.
