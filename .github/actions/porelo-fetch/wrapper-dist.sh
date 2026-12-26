#!/usr/bin/env bash
# shellcheck shell=bash
# Places the distribution a project's Maven or Gradle wrapper asks for, fetched by pinned_fetch with its pinned digest,
# so the wrapper finds it and fetches nothing itself: a wrapper's own download has no retry, no mirror and no stall
# limit.
#   wrapper-dist.sh maven|gradle [<project directory>]
# Maven's only-script wrapper looks for the unpacked Maven in <MAVEN_USER_HOME or ~/.m2>/wrapper/dists/<name>/<hash>/,
# Gradle's for <GRADLE_USER_HOME or ~/.gradle>/wrapper/dists/<name>/<hash>/ with the unpacked folder and the .zip.ok
# marker.
# A distribution already there is kept and nothing is fetched. One is built whole in a folder beside its place and
# renamed into it in one step, so a failure leaves no half of one.

set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=pinned.sh
. "$here/pinned.sh"

wrapper_fail() { # <words>: says why and ends
    echo "::error::wrapper-dist.sh: $*" >&2
    exit 1
}

wrapper_property() { # <file> <key>: the key's value, unescaped, or a failure naming file and key
    local file=$1 key=$2 line name value found='' result=''
    while IFS= read -r line || [ -n "$line" ]; do
        line=${line%$'\r'}
        line=${line#"${line%%[![:space:]]*}"}
        case $line in '' | '#'* | '!'*) continue ;; esac
        name=${line%%[=:]*}
        [ "$name" != "$line" ] || continue
        value=${line#*[=:]}
        name=${name%"${name##*[![:space:]]}"}
        [ "$name" = "$key" ] || continue
        [ -z "$found" ] || wrapper_fail "$file: $key is given twice"
        found=1
        value=${value#"${value%%[![:space:]]*}"}
        value=${value%"${value##*[![:space:]]}"}
        # A backslash makes the next character itself (https\:// is https://).
        result=$(printf '%s' "$value" | sed -e 's/\\\(.\)/\1/g')
    done <"$file"
    [ -n "$found" ] && [ -n "$result" ] || wrapper_fail "$file: $key is missing"
    printf '%s\n' "$result"
}

wrapper_optional() { # <file> <key>: the key's value, empty when the file does not name it
    local file=$1 key=$2
    if grep -Eq "^[[:space:]]*${key}[[:space:]]*[=:]" "$file"; then
        wrapper_property "$file" "$key"
    fi
}

wrapper_pin() { # <file>: sets url and sha256 from the properties file, each checked
    local file=$1
    [ -f "$file" ] || wrapper_fail "$file: no such file"
    url=$(wrapper_property "$file" distributionUrl)
    sha256=$(wrapper_property "$file" distributionSha256Sum)
    [[ $url =~ ^https://[^[:space:]]+$ ]] || wrapper_fail "$file: distributionUrl is not an https address"
    [[ $sha256 =~ ^[0-9A-Fa-f]{64}$ ]] || wrapper_fail "$file: distributionSha256Sum is not 64 hex digits"
    sha256=$(printf '%s' "$sha256" | tr 'A-F' 'a-f')
    name=${url%%[?#]*}
    name=${name##*/}
    [[ $name =~ ^[A-Za-z0-9][A-Za-z0-9._+-]*\.(zip|tar\.gz)$ ]] ||
        wrapper_fail "$file: distributionUrl names no .zip or .tar.gz file"
}

wrapper_hash_maven() { # <url>: the folder name mvnw computes, a Java String.hashCode in hex
    local str=${1:-} h=0 char
    while [ -n "$str" ]; do
        char="${str%"${str#?}"}"
        h=$(((h * 31 + $(LC_CTYPE=C printf %d "'$char")) % 4294967296))
        str="${str#?}"
    done
    printf %x\\n $h
}

wrapper_md5() { # <text>: its MD5 in hex, by the system's tool
    if command -v md5sum >/dev/null; then
        printf %s "$1" | md5sum | cut -d' ' -f1
    else
        printf %s "$1" | md5 -q
    fi
}

wrapper_hash_gradle() { # <url>: the base 36 of the url's MD5, as Gradle names its folder
    local hex digits=() quotient d cur rem q nonzero out='' alphabet=0123456789abcdefghijklmnopqrstuvwxyz i
    hex=$(wrapper_md5 "$1")
    [[ $hex =~ ^[0-9a-f]{32}$ ]] || wrapper_fail "no MD5 of $1"
    for ((i = 0; i < ${#hex}; i++)); do
        digits+=("$((16#${hex:i:1}))")
    done
    while :; do
        rem=0 nonzero=0 quotient=()
        for d in "${digits[@]}"; do
            cur=$((rem * 16 + d))
            q=$((cur / 36))
            rem=$((cur % 36))
            quotient+=("$q")
            [ "$q" -eq 0 ] || nonzero=1
        done
        out=${alphabet:rem:1}$out
        digits=("${quotient[@]}")
        [ "$nonzero" -eq 1 ] || break
    done
    printf '%s\n' "$out"
}

wrapper_zip() { # names|kinds|unpack <archive> [<folder>]: a zip's entries, each entry's kind first on its line, or unpacked
    local what=$1 archive=$2 tar
    if command -v unzip >/dev/null; then
        case $what in
        names) unzip -Z1 "$archive" ;;
        kinds) unzip -Z "$archive" ;;
        unpack) unzip -q "$archive" -d "$3" ;;
        esac
        return
    fi
    # Git's bash on Windows has no unzip; the system's own tar reads a zip, the one bash finds first does not.
    command -v cygpath >/dev/null && tar=$(cygpath -S)/tar.exe && [ -f "$tar" ] || wrapper_fail "unzip is not installed"
    case $what in
    names) "$tar" -tf "$(cygpath -w "$archive")" | tr -d '\r' ;;
    kinds) "$tar" -tvf "$(cygpath -w "$archive")" | tr -d '\r' ;;
    unpack) "$tar" -xf "$(cygpath -w "$archive")" -C "$(cygpath -w "$3")" ;;
    esac
}

wrapper_unpack() { # <archive> <folder>: unpacks it, refusing an entry that leaves the folder or links elsewhere
    local archive=$1 folder=$2 entry entries
    mkdir -p "$folder"
    case $archive in
    *.zip)
        # Captured, so a listing that fails ends the run, and grep -q ending early breaks no pipe.
        entries=$(wrapper_zip names "$archive")
        while IFS= read -r entry; do
            wrapper_entry_ok "$entry" || wrapper_fail "$archive: entry '$entry' leaves the folder"
        done <<<"$entries"
        entry=$(wrapper_zip kinds "$archive")
        ! grep -q '^[lh]' <<<"$entry" || wrapper_fail "$archive: holds a link"
        wrapper_zip unpack "$archive" "$folder"
        ;;
    *.tar.gz)
        while IFS= read -r entry; do
            wrapper_entry_ok "$entry" || wrapper_fail "$archive: entry '$entry' leaves the folder"
        done < <(tar -tzf "$archive")
        entry=$(tar -tvzf "$archive")
        ! grep -q '^[lh]' <<<"$entry" || wrapper_fail "$archive: holds a link"
        tar -xzf "$archive" -C "$folder"
        ;;
    esac
}

wrapper_entry_ok() { # <entry>: succeeds when it stays inside the folder it is unpacked into
    local entry=$1
    case $entry in /* | *\\*) return 1 ;; esac
    case /$entry/ in */../*) return 1 ;; esac
}

wrapper_rename() { # <folder> <place>: the plain rename in one step, never into a folder that stands at the place
    if mv --version >/dev/null 2>&1; then
        mv -T -- "$1" "$2"
    else
        # The Mac's mv has no -T, and without it would move into the folder.
        /usr/bin/perl -e 'rename($ARGV[0], $ARGV[1]) or die "$ARGV[1]: $!\n"' -- "$1" "$2"
    fi
}

wrapper_place() { # <parent> <hash> <fetched name> <then> <marker>: builds the distribution beside its place
    local parent=$1 hash=$2 file=$3 build=$4 marker=$5 work
    mkdir -p "$parent"
    work=$(mktemp -d "$parent/.$hash.XXXXXX")
    # shellcheck disable=SC2064 # $work is local, so its value goes in, quoted for the shell that reads it.
    trap "rm -rf -- $(printf '%q' "$work")" EXIT
    pinned_fetch "$url" "$sha256" "$work/$file"
    "$build" "$work" "$file"
    # Another run may have placed it meanwhile; a folder without the marker is a half that the wrapper would not take.
    wrapper_rename "$work/dist" "$parent/$hash" || [ -e "$parent/$hash/$marker" ] \
        || wrapper_fail "$parent/$hash is there without $marker; remove it"
}

wrapper_build_maven() { # <work> <archive name>: the unpacked Maven as mvnw leaves it, in <work>/dist
    local work=$1 file=$2 main dir found=
    wrapper_unpack "$work/$file" "$work/unpacked"
    main=${file%.zip}
    main=${main%.tar.gz}
    main=${main%-bin}
    if [ -f "$work/unpacked/$main/bin/mvn" ]; then
        found=$main
    else
        for dir in "$work"/unpacked/*/; do
            if [ -f "${dir}bin/mvn" ]; then
                found=$(basename "$dir")
                break
            fi
        done
    fi
    [ -n "$found" ] || wrapper_fail "$file: holds no folder with bin/mvn"
    # mvnw writes the address it fetched from beside the Maven.
    printf %s\\n "$url" >"$work/unpacked/$found/mvnw.url"
    mv -- "$work/unpacked/$found" "$work/dist"
}

wrapper_build_gradle() { # <work> <archive name>: what Gradle leaves of an installed distribution, in <work>/dist
    local work=$1 file=$2
    mkdir -p "$work/dist"
    wrapper_unpack "$work/$file" "$work/dist"
    [ "$(find "$work/dist" -mindepth 1 -maxdepth 1 -type d | wc -l)" -eq 1 ] ||
        wrapper_fail "$file: does not hold one folder"
    # Gradle deletes the archive once it is unpacked and marks the folder as complete.
    : >"$work/dist/$file.ok"
}

wrapper_main() { # maven|gradle [<project directory>]
    local tool=${1:-} project=${2:-.} main home parent hash mirrored properties key value
    case $tool in
    maven)
        properties=$project/.mvn/wrapper/maven-wrapper.properties
        wrapper_pin "$properties"
        # mvnw names its folder after the address with MVNW_REPOURL put in, so the folder is looked for there.
        mirrored=$url
        if [ -n "${MVNW_REPOURL-}" ]; then
            mirrored="$MVNW_REPOURL/org/apache/maven/${url#*/org/apache/maven/}"
        fi
        main=${mirrored##*/}
        main=${main%.*}
        case $mirrored in *.tar.gz) main=${main%.tar} ;; esac
        main=${main%-bin}
        home=${MAVEN_USER_HOME:-$HOME/.m2}
        parent=$home/wrapper/dists/$main
        hash=$(wrapper_hash_maven "$mirrored")
        if [ -e "$parent/$hash/bin/mvn" ]; then
            echo "the wrapper's Maven is in place, $parent/$hash" >&2
            return 0
        fi
        wrapper_place "$parent" "$hash" "$name" wrapper_build_maven bin/mvn
        ;;
    gradle)
        properties=$project/gradle/wrapper/gradle-wrapper.properties
        wrapper_pin "$properties"
        [[ $name == *.zip ]] || wrapper_fail "$properties: distributionUrl names no .zip file"
        # Only the default place is computed here; another would be looked for elsewhere by Gradle.
        for key in distributionBase zipStoreBase; do
            value=$(wrapper_optional "$properties" "$key")
            [ -z "$value" ] || [ "$value" = GRADLE_USER_HOME ] ||
                wrapper_fail "$properties: $key is not GRADLE_USER_HOME"
        done
        for key in distributionPath zipStorePath; do
            value=$(wrapper_optional "$properties" "$key")
            [ -z "$value" ] || [ "$value" = wrapper/dists ] || wrapper_fail "$properties: $key is not wrapper/dists"
        done
        home=${GRADLE_USER_HOME:-$HOME/.gradle}
        parent=$home/wrapper/dists/${name%.zip}
        hash=$(wrapper_hash_gradle "$url")
        if [ -f "$parent/$hash/$name.ok" ]; then
            echo "the wrapper's Gradle is in place, $parent/$hash" >&2
            return 0
        fi
        wrapper_place "$parent" "$hash" "$name" wrapper_build_gradle "$name.ok"
        ;;
    *)
        echo "usage: wrapper-dist.sh maven|gradle [<project directory>]" >&2
        return 2
        ;;
    esac
    echo "the wrapper's distribution is in place, $parent/$hash" >&2
}

# Sourced by a test that holds the hash functions to known pairs, run otherwise.
if [ "${BASH_SOURCE[0]}" = "$0" ]; then
    wrapper_main "$@"
fi
