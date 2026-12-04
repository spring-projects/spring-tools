#!/bin/bash
#
# Generates the "all fixes and improvements in detail" list for the wiki Changelog
# from the closed issues of a GitHub milestone, one single list, e.g.:
#
#   * _(Spring Boot - VSCode)_ some issue title [#1234](https://github.com/.../issues/1234)
#
# Prefix rules (first match wins):
#   1. Concourse   : label "theme: concourse-support" or title starting with "[Concourse]"
#   2. CF Manifest : label "theme: manifest-yaml-support" or title starting with "[Manifest]"/"[CF Manifest]"
#   3. BOSH        : label "theme: bosh-support" or title starting with "[BOSH]"
#   4. Spring Boot - <client> : exactly one of the labels "for: eclipse", "for: vscode", "for: agent"
#   5. Spring Boot : everything else (no or multiple "for:" labels)
#
# The wiki block ends with a contributors section: authors of pull requests in the milestone who are
# neither org members/collaborators, committers (push access) nor bots.
#
# If an Eclipse simultaneous release is scheduled within 5 days of the release date, the wiki block also
# gets the "updates to the Spring Tools for Eclipse distribution" section.
#
# After the wiki list the draft also contains the entries for the CHANGELOG.md of the VSCode extensions
# (prefix is just the extension's component name, as in vscode-extensions/*/CHANGELOG.md):
#   vscode-spring-boot   : Spring Boot issues labelled "for: vscode"
#   vscode-concourse     : Concourse issues (not Eclipse-only)
#   vscode-manifest-yaml : CF Manifest issues (not Eclipse-only)
#   vscode-bosh          : BOSH issues (not Eclipse-only)
#
# Usage: generate-wiki-changelog.sh <milestone-title, e.g. 5.4.0.RELEASE> <language servers version, e.g. 2.4.0>
# Requires: gh (authenticated via GH_TOKEN), jq

set -e

if [ -z "$1" ] || [ -z "$2" ]; then
    echo "Usage: $0 <milestone-title> <language-servers-version>"
    exit 1
fi

MILESTONE="$1"
LS_VERSION="$2"
REPO="${REPO:-spring-projects/spring-tools}"

# release date: milestone due date, else its close date, else today
RELEASE_DATE=$(gh api "repos/$REPO/milestones?state=all&per_page=100" --paginate \
    -q ".[] | select(.title == \"$MILESTONE\") | (.due_on // .closed_at // empty)" | head -n 1 | cut -c1-10)
RELEASE_DATE="${RELEASE_DATE:-$(date +%Y-%m-%d)}"

MILESTONE_NUMBER=$(gh api "repos/$REPO/milestones?state=all&per_page=100" --paginate \
    -q ".[] | select(.title == \"$MILESTONE\") | .number" | head -n 1)

ISSUES=$(gh issue list --repo "$REPO" --milestone "$MILESTONE" --state closed --limit 1000 \
    --json number,title,url,labels,createdAt)

# view: "wiki" = everything with the full prefix, otherwise the component of a VSCode extension
render() {
    echo "$ISSUES" | jq -r --arg view "$1" '
    def excluded: ["dependencies", "type: endgame", "status: duplicate", "status: declined", "status: works-as-designed"];
    def component($names; $title):
        if ($names | index("theme: concourse-support")) or ($title | test("^\\s*\\[concourse\\]"; "i")) then "concourse"
        elif ($names | index("theme: manifest-yaml-support")) or ($title | test("^\\s*\\[(cf )?manifest\\]"; "i")) then "manifest"
        elif ($names | index("theme: bosh-support")) or ($title | test("^\\s*\\[bosh\\]"; "i")) then "bosh"
        else "boot" end;
    def clients($names): [ $names[] | select(. == "for: eclipse" or . == "for: vscode" or . == "for: agent") ];
    def wikiPrefix($comp; $clients):
        if $comp == "concourse" then "Concourse"
        elif $comp == "manifest" then "CF Manifest"
        elif $comp == "bosh" then "BOSH"
        elif ($clients | length) == 1 then
            "Spring Boot - " + ({"for: eclipse": "Eclipse", "for: vscode": "VSCode", "for: agent": "AI Agent Plugin"}[$clients[0]])
        else "Spring Boot" end;
    def extPrefix: {"boot": "Spring Boot", "concourse": "Concourse", "manifest": "CF-Manifest", "bosh": "BOSH"}[.];
    def inView($comp; $clients):
        if $view == "wiki" then true
        elif $view == "boot" then $comp == "boot" and ($clients | index("for: vscode"))
        else $comp == $view and (($clients | index("for: eclipse")) == null or ($clients | index("for: vscode")) != null) end;

    map(. + {names: [.labels[].name]})
    | map(select(.names | any(. as $l | excluded | index($l)) | not))
    | map(. + {comp: component(.names; .title)} | . + {clients: clients(.names)})
    | map(select(inView(.comp; .clients)))
    | sort_by(.createdAt) | reverse
    | .[]
    | "* _(\(if $view == "wiki" then wikiPrefix(.comp; .clients) else (.comp | extPrefix) end))_ \(.title) [#\(.number)](\(.url))"
    '
}

# external authors of pull requests in the milestone: no org member/owner/collaborator, no bot and
# nobody with push access to the repository (committers are not listed as contributors),
# sorted by number of pull requests in the milestone (most first), then alphabetically
contributors() {
    if [ -z "$MILESTONE_NUMBER" ]; then
        echo "contributors: milestone '$MILESTONE' not found" >&2
        return 0
    fi
    local committers
    if ! committers=$(gh api "repos/$REPO/collaborators?per_page=100" --paginate \
            -q '.[] | select(.permissions.push == true) | .login' | jq -R . | jq -s 'map(ascii_downcase)') \
            || [ "$committers" = "[]" ]; then
        echo "contributors: WARNING could not determine committers of $REPO, they are NOT excluded" >&2
        committers="[]"
    fi
    local prs
    prs=$(gh api "repos/$REPO/issues?milestone=$MILESTONE_NUMBER&state=all&per_page=100" --paginate \
        -q '.[] | select(.pull_request != null) | {login: .user.login, association: .author_association, type: .user.type}' \
        | jq -s '.')
    echo "contributors: $(echo "$prs" | jq length) pull requests, $(echo "$committers" | jq length) committers excluded" >&2
    echo "$prs" | jq -r --argjson committers "$committers" '
        map(select(.association | IN("OWNER", "MEMBER", "COLLABORATOR") | not)
            | select(.type != "Bot" and (.login | endswith("[bot]") | not))
            | select(.login | ascii_downcase | IN($committers[]) | not))
        | group_by(.login | ascii_downcase)
        | map({login: .[0].login, count: length})
        | sort_by([-.count, (.login | ascii_downcase)])
        | .[].login' \
    | sed 's|.*|- [@&](https://github.com/&)|'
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

header
echo "#### important highlights"
echo
echo "* TODO"
echo
ECLIPSE_RELEASE=$(eclipse_release "$RELEASE_DATE")
if [ -n "$ECLIPSE_RELEASE" ]; then
    echo "#### updates to the Spring Tools for Eclipse distribution"
    echo
    echo "* updated to the latest Eclipse $ECLIPSE_RELEASE release ([new and noteworthy](https://eclipseide.org/release/noteworthy/))"
    echo
fi
echo "#### all fixes and improvements in detail"
echo
render wiki

CONTRIBUTORS=$(contributors)
if [ -n "$CONTRIBUTORS" ]; then
    echo
    echo "#### contributors"
    echo
    echo "We'd like to thank all the contributors who worked on this release:"
    echo
    echo "$CONTRIBUTORS"
fi

for ext in "boot:vscode-spring-boot" "concourse:vscode-concourse" "manifest:vscode-manifest-yaml" "bosh:vscode-bosh"; do
    echo
    echo "# ===== vscode-extensions/${ext#*:}/CHANGELOG.md ====="
    echo
    header
    ENTRIES=$(render "${ext%%:*}")
    if [ -n "$ENTRIES" ]; then
        echo "#### all fixes and improvements in detail"
        echo
        echo "$ENTRIES"
    else
        echo "* no major changes"
    fi
done
