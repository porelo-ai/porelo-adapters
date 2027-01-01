#!/usr/bin/env bash
# Names the version of Porelo's stub agent that goes with an installed Porelo: the newest one that is not newer, which for
# a snapshot is its own. A release has none of its own and only the newest snapshots' are kept, so when all of them are
# newer, it is the oldest.
# usage: stub-version.sh <porelo's version> < <Artifactory's listing of the stub's folder>
set -euo pipefail
version=$1
listing=$(cat)
older=
newer=
while IFS= read -r each; do
    if dpkg --compare-versions "$each" le "$version"; then
        if [ -z "$older" ] || dpkg --compare-versions "$each" gt "$older"; then older=$each; fi
    elif [ -z "$newer" ] || dpkg --compare-versions "$each" lt "$newer"; then
        newer=$each
    fi
done < <(sed -nE 's|.*"uri" *: *"/([0-9][0-9A-Za-z.~+-]*)".*|\1|p' <<<"$listing")
[ -n "$older$newer" ] || {
    echo "::error::no stub agent is kept for porelo $version: $listing" >&2
    exit 1
}
echo "${older:-$newer}"
