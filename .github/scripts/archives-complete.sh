#!/usr/bin/env bash
# Refuses to publish anything but the adapters' archive of each system at the packages' version, and lays out what is
# uploaded: <to>/<version>/ with the archives and their SHA256SUMS, and <to>/pointers/<system>/latest.json.
# usage: archives-complete.sh <directory of the archives> <to> <version> <commit>
set -euo pipefail
shopt -s nullglob

fail() {
    echo "::error::$*; no archive is published" >&2
    exit 1
}

[ "$#" = 4 ] || fail "usage: archives-complete.sh <directory of the archives> <to> <version> <commit>"
from=$1 to=$2 version=$3 commit=$4
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(~snapshot\.[0-9]+)?$ ]] || fail "'$version' is no version of a package"
[[ $commit =~ ^[0-9a-f]{40}$ ]] || fail "'$commit' is no commit"
[ ! -e "$to" ] || fail "$to is there already"

declare -A archives=(
    [macos-arm64]=porelo-adapters-$version-macos-arm64.tar.gz
    [windows-x64]=porelo-adapters-$version-windows-x64.zip
)
found=("$from"/*)
[ "${#found[@]}" = "${#archives[@]}" ] || fail "${#archives[@]} archives were expected, not: ${found[*]##*/}"
# Every one is looked at before the first is laid out, so a refusal leaves nothing to upload.
for file in "${archives[@]}"; do
    [ -s "$from/$file" ] || fail "$file is missing or empty"
done
mkdir -p "$to/$version"
for system in macos-arm64 windows-x64; do
    file=${archives[$system]}
    cp -- "$from/$file" "$to/$version/$file"
    sha256=$(sha256sum "$to/$version/$file" | cut -d' ' -f1)
    printf '%s  %s\n' "$sha256" "$file" >> "$to/$version/SHA256SUMS"
    mkdir -p "$to/pointers/$system"
    printf '{"version":"%s","file":"%s","sha256":"%s","commit":"%s"}\n' "$version" "$file" "$sha256" "$commit" \
        > "$to/pointers/$system/latest.json"
    echo "  $file $sha256"
done
