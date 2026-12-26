# Adapters archive

This unpublished module packs the native [GitHub adapter](../github/README.md) and [Forgejo adapter](../forgejo/README.md) with their notices and licenses into one archive for macOS arm64 or Windows x64, which have no `.deb` and no `.rpm`; it holds no code.
It is built only with the `archive` profile, on the system the archive is for: `./mvnw -B -s settings.xml -Pnative,archive verify` writes `target/porelo-adapters-<version>-<system>.tar.gz` or `.zip`.
Below `adapters/` lie the programs alone, since whoever unpacks the archive starts every program there; the texts lie under `licenses/porelo-adapters/`.
