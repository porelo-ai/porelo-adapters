# shellcheck shell=bash
# The upload to Artifactory, sourced by the Build's publish step: curl alone, so no downloaded tool runs beside the
# token. Needs JF_URL, the platform's https address, and JF_ACCESS_TOKEN, which reaches curl as its config on standard
# input, so neither a file nor a command line holds it.

. "${BASH_SOURCE[0]%/*}/../actions/porelo-fetch/pinned.sh" || return 1

# One attempt; the header is printed anew each time, since a standard input is spent after the first.
artifactory_attempt() { # <curl argument>...
    printf 'header = "Authorization: Bearer %s"\n' "$JF_ACCESS_TOKEN" \
        | curl -fsS --proto =https --connect-timeout 30 --speed-limit 1024 --speed-time 60 -K - -o /dev/null \
            -w '%{http_code}\n' "$@"
}

# Both checksums go with the file and Artifactory checks the bytes against them; assigned first, so one that cannot be
# computed stops here instead of sending an empty header, which curl drops. Only a 2xx is an upload: curl's -f passes a
# redirect, which is not followed, so the token stays with this host.
artifactory_put() { # <file> <repository folder, ending in /> [<properties>]
    local sha1 sha256 name status
    sha1=$(sha1sum "$1" | cut -d' ' -f1) && [ -n "$sha1" ] || return 1
    sha256=$(sha256sum "$1" | cut -d' ' -f1) && [ -n "$sha256" ] || return 1
    name=$(basename "$1")
    echo "  put   $2$name"
    status=$(pinned_retry --attempt "${ARTIFACTORY_ATTEMPT:-120}" "the upload of $name" artifactory_attempt -T "$1" \
        -H "X-Checksum-Sha1: $sha1" -H "X-Checksum-Sha256: $sha256" \
        "${JF_URL%/}/artifactory/$2$name${3:+;$3}") || return 1
    # A failed attempt prints its code too; the last one counts.
    status=${status##*$'\n'}
    case $status in
        2??) ;;
        *)
            echo "::error::Artifactory answered $status to the upload of $name, not a 2xx"
            return 1
            ;;
    esac
}

# Every package of a list packages-left.sh wrote; an empty list is a fault, since that script refuses one.
artifactory_put_all() { # <list>
    local file folder properties
    [ -s "$1" ] || { echo "::error::$1 names no package to upload"; return 1; }
    while IFS=$'\t' read -r file folder properties; do
        artifactory_put "$file" "$folder" "$properties" || return 1
    done < "$1"
}

artifactory_read() { # <url> <file>: 0 when read, 0 with an empty file when nothing is there, else a failure
    local code
    code=$(curl -sS --proto =https --connect-timeout 30 -o "$2" -w '%{http_code}' "$1") || return 1
    case $code in
        200) ;;
        404) : > "$2" ;;
        *)
            echo "$1 answered $code" >&2
            return 1
            ;;
    esac
}

artifactory_stored() { # <url> <sha256>: succeeds when anybody may read the file and it is stored with that digest
    curl -fsSI --proto =https --connect-timeout 30 "$1" | tr -d '\r' \
        | grep -qixF "X-Checksum-Sha256: $2"
}

# Says how a system's published pointer stands to an archive's: older (or none), same, later, or other when it names the
# same version with other bytes.
artifactory_pointer() { # <latest.json> <channel> <system>
    local published version there
    version=$(jq -er .version "$1") && published=$(mktemp) || return 1
    pinned_retry --attempt 60 "the pointer of $3" artifactory_read \
        "${JF_URL%/}/artifactory/porelo-files/porelo-adapters/$2/$3/latest.json" "$published" >&2 || return 1
    if [ ! -s "$published" ]; then
        echo older
        return 0
    fi
    there=$(jq -er .version "$published") || {
        echo "::error::the published pointer of $3 names no version" >&2
        return 1
    }
    if [ "$there" = "$version" ]; then
        if [ "$(jq -r .sha256 "$published")" = "$(jq -er .sha256 "$1")" ]; then echo same; else echo other; fi
    elif [ "$(printf '%s\n%s\n' "$there" "$version" | sort -V | tail -1)" = "$there" ]; then
        echo "  the published pointer of $3 names the later $there" >&2
        echo later
    else
        echo older
    fi
}

# Moves a system's pointer to an archive, after it was read back without the token. A pointer that names a later version
# stays: a run that was overtaken, or one run again, would else move every installer back.
artifactory_point() { # <latest.json> <channel> <system>
    local folder=porelo-files/porelo-adapters base version file sha256 state
    base=${JF_URL%/}/artifactory/$folder
    version=$(jq -er .version "$1") && file=$(jq -er .file "$1") && sha256=$(jq -er .sha256 "$1") || return 1
    pinned_retry --attempt 60 "reading $file back" artifactory_stored "$base/$version/$file" "$sha256" || return 1
    state=$(artifactory_pointer "$@") || return 1
    if [ "$state" = later ]; then
        echo "  keep  $folder/$2/$3/latest.json stays"
        return 0
    fi
    artifactory_put "$1" "$folder/$2/$3/"
}
