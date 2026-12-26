#!/usr/bin/env bash
# Writes one line for each package still to be uploaded: the file, its repository folder and its properties, separated by
# tabs. A snapshot's are all of them. Of a release only those the channel does not hold, so an upload that broke off is
# finished; refused when a published one has other bytes or all are published. Needs JF_URL, and no token.
# usage: packages-left.sh <releases|snapshots> <list to write> <package>...
# RELEASE_TOOL is the file with the class path of porelo-release.
set -euo pipefail

fail() {
    echo "::error::$*; nothing is uploaded" >&2
    exit 1
}

[ "$#" -ge 3 ] || fail "usage: packages-left.sh <releases|snapshots> <list to write> <package>..."
channel=$1 list=$2
shift 2

lines=() asked=()
for file; do
    [ -f "$file" ] || fail "$file is no file"
    case $file in
        *.deb)
            name=$(dpkg-deb -f "$file" Package)
            arch=$(dpkg-deb -f "$file" Architecture)
            [ -n "$name" ] && [ -n "$arch" ] || fail "${file##*/} names no package or no architecture"
            folder="porelo-dist-deb/pool/main/p/$name/"
            properties="deb.distribution=$channel;deb.component=main;deb.architecture=$arch"
            ;;
        *.rpm)
            folder="porelo-dist-rpm/$channel/"
            properties=
            ;;
        # The archives and their SHA256SUMS lie in a folder named for their version.
        *.tar.gz | *.zip | */SHA256SUMS)
            version=$(basename "$(dirname "$file")")
            [[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(~snapshot\.[0-9]+)?$ ]] \
                || fail "$file lies in no folder of a version"
            folder="porelo-files/porelo-adapters/$version/"
            properties=
            ;;
        *) fail "$file is neither a .deb, an .rpm nor an archive" ;;
    esac
    lines+=("$file"$'\t'"$folder"$'\t'"$properties")
    asked+=("$file" "$folder")
done

case $channel in
    snapshots) printf '%s\n' "${lines[@]}" > "$list" ;;
    releases)
        left=$("$JAVA_HOME/bin/java" -cp "$(cat "${RELEASE_TOOL:-target/release-classpath}")" \
            org.fuin.porelo.release.Main artifactory left "${asked[@]}")
        : > "$list"
        while IFS= read -r file; do
            found=
            for line in "${lines[@]}"; do
                [ "${line%%$'\t'*}" != "$file" ] || found=$line
            done
            [ -n "$found" ] || fail "'$file' is said to be left, but was not asked about"
            printf '%s\n' "$found" >> "$list"
        done <<< "$left"
        ;;
    *) fail "the channel '$channel' is neither releases nor snapshots" ;;
esac
echo "  $(wc -l < "$list") of $# packages are to be uploaded"
