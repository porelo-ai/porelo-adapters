#!/usr/bin/env bash
# Pinned packages of a distribution by the shared mirror lists, each call under pinned.sh's rule. Runs as root or with
# sudo, on a runner, in a VM and in a container; needs what pinned.sh needs and the distribution's apt-get or dnf.
# usage: porelo-packages.sh mirrors <distribution>
#        porelo-packages.sh download <distribution> <name>=<version>...
#        porelo-packages.sh install <distribution> <name>=<version>...
#        porelo-packages.sh key <distribution> <name>=<version>...   (what the cache of that list is called)
# <distribution> is ubuntu-22.04|24.04|26.04, debian-13 or fedora-<release>, and must be the machine's own.
# mirrors points the distribution's own sources at the list, for a caller whose set of packages is not pinned; other
# sources stay. download fills the cache with the pinned packages and what they need on this machine; install takes
# them from it, reaching no mirror, and fills it first where that does not do.
# PORELO_PACKAGES_CACHE names the cache, by default ~/.cache/porelo-pinned/packages.
# PORELO_PACKAGES_ROOT, empty by default, is a folder the files of /etc are written under instead, for a test.
set -euo pipefail
# apt-cache's words are read below, and the order of files is in the cache's name.
export LC_ALL=C
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=pinned.sh
. "$here/pinned.sh"

packages_fail() {
    echo "::error::porelo-packages: $*" >&2
    exit 1
}

# Before anything of Linux' tools is used; the caller's words, not a missing file's.
[ "$(uname -s)" = Linux ] || packages_fail "this installs a Linux distribution's packages, and this machine runs $(uname -s)"

packages_root() { # runs a command as root, through sudo where the caller is not root already
    if [ "$(id -u)" -eq 0 ]; then "$@"; else sudo "$@"; fi
}

packages_write() { # <file>: standard input into a file of root's, readable by every user as apt's own is
    local part
    part=$(mktemp) && cat >"$part"
    packages_root install -D -m 0644 "$part" "${PORELO_PACKAGES_ROOT:-}$1"
    rm -f "$part"
}

packages_distribution() { # <distribution>: sets family, release, codename and machine, or ends the run
    local os
    case $1 in
        ubuntu-22.04 | ubuntu-24.04 | ubuntu-26.04 | debian-13) family=${1%%-*} ;;
        fedora-[1-9][0-9]) family=fedora ;;
        *) packages_fail "'$1' is no distribution this knows" ;;
    esac
    release=${1#*-}
    # shellcheck source=/dev/null
    os=$(. "${PORELO_OS_RELEASE:-/etc/os-release}" && echo "$ID-$VERSION_ID ${VERSION_CODENAME:-}")
    [ "${os%% *}" = "$1" ] || packages_fail "this machine is ${os%% *}, not $1"
    codename=${os#* }
    machine=$(uname -m)
    case $machine in
        x86_64 | aarch64) ;;
        *) packages_fail "the mirror lists are for x86_64 and aarch64, not $machine" ;;
    esac
}

packages_answers() { # <url>: succeeds when the mirror answers a request for it within 10 s
    local rest=${1#http://} host path
    host=${rest%%/*}
    path=/${rest#*/}
    # bash's own connection, since a machine may have no curl yet; a function, so that its bound ends a connection too.
    pinned_attempted 10 packages_asked "$host" "$path" 2>/dev/null
}

packages_asked() { # <host> <path>
    local line
    local port=80
    [[ $1 != *:* ]] || port=${1##*:}
    exec 8<>"/dev/tcp/${1%%:*}/$port" || return 1
    printf 'HEAD %s HTTP/1.1\r\nHost: %s\r\nConnection: close\r\n\r\n' "$2" "$1" >&8
    IFS= read -r line <&8
    [[ $line =~ ^HTTP/1\.[01]\ [23] ]]
}

packages_ordered() { # <list> <path>: the list's mirrors, the ones that do not answer for the path last
    # A mirror that accepts and never answers holds apt for minutes per file before it asks the next.
    local url later=()
    while read -r url _; do
        [ -n "$url" ] || continue
        if packages_answers "$url$2"; then
            echo "$url"
        else
            echo "::warning::$url does not answer; it is asked last" >&2
            later+=("$url")
        fi
    done <"$here/mirrors/$1.list"
    [ ${#later[@]} -eq 0 ] || printf '%s\n' "${later[@]}"
}

packages_numbered() { # standard input's mirrors with apt's priority by their place
    local url n=0
    while read -r url; do
        n=$((n + 1))
        printf '%s\tpriority:%s\n' "$url" "$n"
    done
}

packages_source() { # <name> <suites> <components> <keyring> <list>: one deb822 source by a mirror list
    printf 'Types: deb\nURIs: mirror+file:%s\nSuites: %s\nComponents: %s\nSigned-By: %s\n\n' \
        "/etc/apt/porelo-mirrors/$5.list" "$2" "$3" "$4"
}

packages_mirrors_apt() {
    local lists=("$family") list suite kept sources=/etc/apt/sources.list
    [ "$family" = ubuntu ] || lists+=(debian-security)
    # Ubuntu keeps arm64 in an archive of its own; Debian's holds both.
    [ "$family-$machine" != ubuntu-aarch64 ] || lists=(ubuntu-arm64)
    for list in "${lists[@]}"; do
        suite=$codename
        [ "$list" != debian-security ] || suite=$codename-security
        packages_ordered "$list" "dists/$suite/InRelease" | packages_numbered \
            | packages_write "/etc/apt/porelo-mirrors/$list.list"
    done
    # Retries inside apt go to the next mirror; the timeout is per file, so one that stalls is put last above.
    printf 'Acquire::Retries "2";\nAcquire::http::Timeout "30";\nAcquire::https::Timeout "30";\n' \
        | packages_write /etc/apt/apt.conf.d/80porelo-fetch
    case $family in
        ubuntu)
            packages_source ubuntu "$codename $codename-updates $codename-security" \
                'main restricted universe multiverse' /usr/share/keyrings/ubuntu-archive-keyring.gpg "${lists[0]}"
            ;;
        debian)
            packages_source debian "$codename $codename-updates" main \
                /usr/share/keyrings/debian-archive-keyring.gpg debian
            packages_source security "$codename-security" main \
                /usr/share/keyrings/debian-archive-keyring.gpg debian-security
            ;;
    esac | packages_write "/etc/apt/sources.list.d/$family.sources"
    # The distribution's own lines alone: another source a machine names stays.
    if [ -s "${PORELO_PACKAGES_ROOT:-}$sources" ]; then
        kept=$(sed -E '/^deb(-src)?[[:space:]].*(\.ubuntu\.com|apt-mirrors\.txt|deb\.debian\.org|security\.debian\.org)/d' \
            "${PORELO_PACKAGES_ROOT:-}$sources")
        packages_write "$sources" <<<"$kept"
    fi
}

packages_mirrors_dnf() {
    local list
    packages_ordered fedora "releases/$release/Everything/$machine/os/repodata/repomd.xml" >"$work/mirrors"
    for list in fedora updates; do
        while read -r base; do
            [ -n "$base" ] || continue
            case $list in
                fedora) echo "${base}releases/$release/Everything/$machine/os/" ;;
                updates) echo "${base}updates/$release/Everything/$machine/" ;;
            esac
        done <"$work/mirrors" | packages_write "/etc/dnf/porelo-mirrors/$list.list"
        printf '[%s]\nname=%s by the shared mirror list\nmirrorlist=file:///etc/dnf/porelo-mirrors/%s.list\nenabled=1\n' \
            "$list" "$list" "$list"
        printf 'gpgcheck=1\ngpgkey=file:///etc/pki/rpm-gpg/RPM-GPG-KEY-fedora-%s-%s\n' "$release" "$machine"
        printf 'timeout=30\nminrate=1024\nretries=2\n'
    done >"$work/repos"
    # One file holds both, and the distribution's own two are emptied: dnf takes an id named twice from either.
    for list in fedora fedora-updates; do
        packages_write "/etc/yum.repos.d/$list.repo" </dev/null
    done
    packages_write /etc/yum.repos.d/porelo-fetch.repo <"$work/repos"
}

packages_mirrors() {
    case $family in fedora) packages_mirrors_dnf ;; *) packages_mirrors_apt ;; esac
}

packages_pins() { # <name>=<version>...: refuses what is no pin
    local pin
    [ $# -gt 0 ] || packages_fail 'no package is named'
    for pin in "$@"; do
        # A name that starts with a dash or a version with a star would reach the package manager as something else.
        [[ $pin =~ ^[a-z0-9A-Z][a-zA-Z0-9+._-]*(:[a-z0-9]+)?=[0-9A-Za-z][A-Za-z0-9.+~:^_-]*$ ]] \
            || packages_fail "'$pin' is no <name>=<version>"
    done
}

packages_served() { # <name>: the version the index serves now
    case $family in
        fedora) packages_root dnf -q repoquery --latest-limit=1 --qf '%{evr}\n' "$1" | tail -n 1 ;;
        *) apt-cache policy "$1" | sed -n 's/^  Candidate: //p' ;;
    esac
}

packages_known() { # <pin>: succeeds when the index names that version
    local name=${1%%=*} version=${1#*=}
    case $family in
        fedora) [ -n "$(packages_root dnf -q repoquery "$name-$version")" ] ;;
        # No -q: grep ending early would end the pipeline with SIGPIPE, which pipefail reads as a miss.
        *) apt-cache madison "$name" | cut -d'|' -f2 | tr -d ' ' | grep -Fx -- "$version" >/dev/null ;;
    esac
}

packages_index() {
    case $family in
        fedora) pinned_retry "dnf's metadata" packages_root dnf -q makecache --refresh ;;
        # Without this option apt-get answers 0 for an index it could not fetch.
        *) pinned_retry "apt's lists" packages_root apt-get update -qq -o APT::Update::Error-Mode=any ;;
    esac
}

packages_named() { # <pin>...: ends the run naming each pin the index does not name
    local pin bad=0 served
    for pin in "$@"; do
        packages_known "$pin" && continue
        served=$(packages_served "${pin%%=*}") || served=
        echo "::error::the index no longer names $pin; it serves ${served:-no version of it}" >&2
        bad=1
    done
    [ "$bad" -eq 0 ] || packages_fail 'the pins are to be moved; nothing was installed'
}

packages_specs() { # <pin>...: the pins in the package manager's own form, one per line
    local pin
    for pin in "$@"; do
        case $family in fedora) echo "${pin%%=*}-${pin#*=}" ;; *) echo "$pin" ;; esac
    done
}

packages_fill() { # <pin>...: the cache holds the packages and what they need here, each checked by the distribution
    local specs fresh=$work/fresh
    packages_mirrors
    packages_index
    packages_named "$@"
    mapfile -t specs < <(packages_specs "$@")
    mkdir -p "$fresh"
    case $family in
        fedora)
            # Without keepcache dnf removes what it downloaded.
            pinned_retry 'the packages' packages_root dnf -q install -y --downloadonly --setopt=keepcache=1 \
                --setopt=install_weak_deps=False --setopt=system_cachedir="$work/dnf" "${specs[@]}"
            packages_root find "$work/dnf" -name '*.rpm' -exec cp -t "$fresh/" {} +
            ;;
        *)
            mkdir -p "$work/apt/partial"
            # apt drops to its own user for a download, which cannot reach a folder of the caller's.
            pinned_retry 'the packages' packages_root apt-get install -y -qq --no-install-recommends --download-only \
                -o APT::Sandbox::User=root -o Dir::Cache::archives="$work/apt/" "${specs[@]}"
            packages_root find "$work/apt" -maxdepth 1 -name '*.deb' -exec cp -t "$fresh/" {} +
            ;;
    esac
    packages_root chown -R "$(id -u):$(id -g)" "$fresh"
    (cd "$fresh" && find . -maxdepth 1 -type f -name '*.[dr][ep][bm]' -printf '%f\0' | sort -z \
        | xargs -0 -r sha256sum >"$work/SHA256SUMS")
    # What is installed already is no file here, so an empty list is a machine that has every pin.
    mv "$work/SHA256SUMS" "$fresh/SHA256SUMS"
    rm -rf "$cache"
    mkdir -p "$(dirname "$cache")"
    mv "$fresh" "$cache"
}

packages_cached() { # succeeds when the cache holds exactly what its list names, each file with its digest
    local name
    [ -d "$cache" ] && [ ! -L "$cache" ] && [ -f "$cache/SHA256SUMS" ] && [ ! -L "$cache/SHA256SUMS" ] || return 1
    while IFS= read -r -d '' name; do
        [ -f "$cache/$name" ] && [ ! -L "$cache/$name" ] || return 1
    done < <(find "$cache" -mindepth 1 -printf '%P\0')
    # Whole names, never a part of one: a file named like the start of a listed name is no listed file.
    [ "$(sed -E 's/^[0-9a-f]{64}  //' "$cache/SHA256SUMS" | sort)" \
        = "$(find "$cache" -mindepth 1 ! -name SHA256SUMS -printf '%P\n' | sort)" ] || return 1
    [ ! -s "$cache/SHA256SUMS" ] || (cd "$cache" && sha256sum --quiet --strict -c SHA256SUMS >&2)
}

packages_place() { # installs from the cache alone
    local files
    mapfile -t files < <(cd "$cache" && find "$PWD" -maxdepth 1 -type f ! -name SHA256SUMS | sort)
    [ ${#files[@]} -gt 0 ] || return 0
    case $family in
        # Each rpm's signature is checked again: the cache is no source dnf knows.
        fedora) packages_root dnf -q install -y --disablerepo='*' --setopt=localpkg_gpgcheck=1 \
            --setopt=install_weak_deps=False "${files[@]}" ;;
        # No source and no list, so a package the cache lacks fails here instead of reaching a mirror.
        *) mkdir -p "$work/lists/partial" && packages_root env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq \
            --no-install-recommends -o Dir::Etc::sourcelist=/dev/null -o Dir::Etc::sourceparts=/dev/null \
            -o Dir::State::lists="$work/lists/" "${files[@]}" ;;
    esac
}

packages_installed() { # <pin>...: succeeds when each pin is installed in that version
    local pin name version have
    for pin in "$@"; do
        name=${pin%%=*} version=${pin#*=}
        case $family in
            fedora) rpm -q "$name-$version" >/dev/null 2>&1 || return 1 ;;
            *)
                have=$(dpkg-query -W -f='${db:Status-Status} ${Version}\n' "$name" 2>/dev/null) || return 1
                [ "$have" = "installed $version" ] || return 1
                ;;
        esac
    done
}

packages_key() { # <distribution> <pin>...: what the cache of that list is called
    local list lists=() architecture=
    [ "$machine" = x86_64 ] || architecture=arm64-
    for list in "$here"/mirrors/*.list; do
        # A list x86-64 never reads is no part of its cache's name.
        [[ $list == *-arm64.list && $machine = x86_64 ]] || lists+=("$list")
    done
    printf '%s-%s' "$1" "$architecture"
    { printf '%s\n' "$@" | sort -u; cat "${lists[@]}"; } | sha256sum | cut -c1-32
}

verb=${1:-} distribution=${2:-}
case $verb in mirrors | download | install | key) ;; *) packages_fail 'usage: mirrors|download|install <distribution> ...' ;; esac
packages_distribution "$distribution"
shift 2
if [ "$verb" = mirrors ]; then
    [ $# -eq 0 ] || packages_fail 'mirrors takes no package'
else
    packages_pins "$@"
    key=$(packages_key "$distribution" "$@")
    if [ "$verb" = key ]; then
        echo "$key"
        exit 0
    fi
fi
# Made after every refusal, so that a refused call touches nothing and asks no one.
work=$(mktemp -d)
trap 'packages_root rm -rf -- "$work"' EXIT
if [ "$verb" = mirrors ]; then
    packages_mirrors
    exit 0
fi
cache=${PORELO_PACKAGES_CACHE:-$HOME/.cache/porelo-pinned/packages}/$key
if [ "$verb" = install ] && packages_installed "$@"; then
    echo "every pin is installed" >&2
    exit 0
fi
if packages_cached; then
    echo "the packages are taken from the cache, checked against its list" >&2
    [ "$verb" = install ] || exit 0
    # A cache made where more was installed lacks what is needed here, which is a miss.
    if packages_place && packages_installed "$@"; then
        exit 0
    fi
    echo "::warning::the cache does not do on this machine; fetching again" >&2
elif [ -e "$cache" ]; then
    echo "::warning::the cache is not what its list names; fetching again" >&2
fi
packages_fill "$@"
if [ "$verb" = install ]; then
    packages_place
    packages_installed "$@" || packages_fail 'a pin is not installed in its version'
fi
