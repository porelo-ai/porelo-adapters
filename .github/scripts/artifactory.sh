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
