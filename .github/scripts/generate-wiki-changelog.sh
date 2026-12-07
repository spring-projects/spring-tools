#!/bin/bash
#
# Generates the changelog of a release: the entry for the wiki Changelog page and the entries for the
# CHANGELOG.md of the VSCode extensions, from the closed issues of a GitHub milestone.
#
# What the entries are (issues, pull requests without issue, exclusions, labels inferred from changed files) and
# how they look (prefixes, which entries belong to which extension) is decided by changelog.sh. This script adds
# the release specific parts around them.
#
# The wiki block ends with a contributors section: authors of pull requests in the milestone who are
# neither org members/collaborators, committers (push access) nor bots, most pull requests first.
#
# If an Eclipse simultaneous release is scheduled within 5 days of the release date, the wiki block also
# gets the "updates to the Spring Tools for Eclipse distribution" section.
#
# The draft contains one block per target:
#   wiki                  the Changelog page of the wiki
#   vscode-spring-boot, vscode-concourse, vscode-manifest-yaml, vscode-bosh
#                         the CHANGELOG.md of the extension, an extension without entries gets "no major changes"
#
# Usage: generate-wiki-changelog.sh <milestone-title, e.g. 5.4.0.RELEASE> <language servers version, e.g. 2.4.0> [output-dir]
#
# Without output-dir everything is printed to stdout, the extension blocks introduced by
# "# ===== vscode-extensions/<name>/CHANGELOG.md =====" divider lines. With output-dir one file per block is
# written instead: wiki.md, vscode-spring-boot.md, vscode-concourse.md, vscode-manifest-yaml.md, vscode-bosh.md
# Requires: gh (authenticated via GH_TOKEN), jq

set -e

# shellcheck source=changelog.sh
source "$(dirname "$0")/changelog.sh"

if [ -z "$1" ] || [ -z "$2" ]; then
    echo "Usage: $0 <milestone-title> <language-servers-version> [output-dir]" >&2
    exit 1
fi

MILESTONE="$1"
LS_VERSION="$2"
OUT_DIR="$3"
REPO="${REPO:-spring-projects/spring-tools}"

EXTENSIONS=(vscode-spring-boot vscode-concourse vscode-manifest-yaml vscode-bosh)

MILESTONE_JSON=$(cl_milestone "$MILESTONE") || exit 1
MILESTONE_NUMBER=$(echo "$MILESTONE_JSON" | jq -r .number)
if [ "$(echo "$MILESTONE_JSON" | jq -r .state)" = "open" ]; then
    echo "NOTE: milestone '$MILESTONE' is still open, issues closed later are not included" >&2
fi

# release date: milestone due date, else its close date, else today
RELEASE_DATE=$(echo "$MILESTONE_JSON" | jq -r '(.due_on // .closed_at // empty)' | cut -c1-10)
RELEASE_DATE="${RELEASE_DATE:-$(date +%Y-%m-%d)}"

# all entries of the milestone, filtered and formatted per target below
ENTRIES=$(cl_entries "$MILESTONE") || exit 1

# $1: view, see changelog.sh
format() {
    echo "$ENTRIES" | cl_format "$1"
}

# Eclipse simultaneous releases (e.g. "2026-09") happen on the second Wednesday of March, June, September
# and December. Prints the release name if one falls within 5 days of the given date (YYYY-MM-DD).
eclipse_release() {
    jq -nr --arg date "$1" '
        def secondWednesday($y; $m):
            ("\($y)-\($m)-01T00:00:00Z" | fromdate) as $first
            | $first + ((((3 - ($first | strftime("%w") | tonumber)) + 7) % 7) + 7) * 86400;
        ($date + "T00:00:00Z" | fromdate) as $target
        | ($date[0:4] | tonumber) as $year
        | [ range($year - 1; $year + 2) as $y | ("03", "06", "09", "12") as $m
            | {name: "\($y)-\($m)", at: secondWednesday($y; $m)}
            | select((.at - $target) | fabs <= 5 * 86400) ]
        | first | .name // empty'
}

header() {
    echo "## $RELEASE_DATE (${MILESTONE/.RELEASE/ RELEASE}, incl. language servers version $LS_VERSION)"
    echo
}

wiki_block() {
    header
    echo "#### important highlights"
    echo
    echo "* TODO"
    echo
    local eclipse_release
    eclipse_release=$(eclipse_release "$RELEASE_DATE")
    if [ -n "$eclipse_release" ]; then
        echo "#### updates to the Spring Tools for Eclipse distribution"
        echo
        echo "* updated to the latest Eclipse $eclipse_release release ([new and noteworthy](https://eclipseide.org/release/noteworthy/))"
        echo
    fi
    echo "#### all fixes and improvements in detail"
    echo
    format wiki

    local contributors
    contributors=$(cl_contributors "$MILESTONE_NUMBER")
    if [ -n "$contributors" ]; then
        echo
        echo "#### contributors"
        echo
        echo "We'd like to thank all the contributors who worked on this release:"
        echo
        echo "$contributors"
    fi
}

# $1: extension id
extension_block() {
    header
    local entries
    entries=$(format "$1")
    if [ -n "$entries" ]; then
        echo "#### all fixes and improvements in detail"
        echo
        echo "$entries"
    else
        echo "* no major changes"
    fi
}

if [ -n "$OUT_DIR" ]; then
    mkdir -p "$OUT_DIR"
    wiki_block > "$OUT_DIR/wiki.md"
    for ext in "${EXTENSIONS[@]}"; do
        extension_block "$ext" > "$OUT_DIR/$ext.md"
    done
    echo "Changelog files written to $OUT_DIR" >&2
else
    wiki_block
    for ext in "${EXTENSIONS[@]}"; do
        echo
        echo "# ===== vscode-extensions/$ext/CHANGELOG.md ====="
        echo
        extension_block "$ext"
    done
fi
