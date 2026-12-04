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
# Usage: generate-wiki-changelog.sh <milestone-title, e.g. 5.4.0.RELEASE>
# Requires: gh (authenticated via GH_TOKEN), jq

set -e

if [ -z "$1" ]; then
    echo "Usage: $0 <milestone-title>"
    exit 1
fi

MILESTONE="$1"
REPO="${REPO:-spring-projects/spring-tools}"

echo "## $(date +%Y-%m-%d) ($MILESTONE)"
echo
echo "#### important highlights"
echo
echo "* TODO"
echo
echo "#### all fixes and improvements in detail"
echo

gh issue list --repo "$REPO" --milestone "$MILESTONE" --state closed --limit 1000 \
    --json number,title,url,labels,createdAt \
| jq -r '
    def excluded: ["dependencies", "type: endgame", "status: duplicate", "status: declined", "status: works-as-designed"];
    def prefix($names; $title):
        if ($names | index("theme: concourse-support")) or ($title | test("^\\s*\\[concourse\\]"; "i")) then "Concourse"
        elif ($names | index("theme: manifest-yaml-support")) or ($title | test("^\\s*\\[(cf )?manifest\\]"; "i")) then "CF Manifest"
        elif ($names | index("theme: bosh-support")) or ($title | test("^\\s*\\[bosh\\]"; "i")) then "BOSH"
        else
            ([ $names[] | select(. == "for: eclipse" or . == "for: vscode" or . == "for: agent") ]) as $clients
            | if ($clients | length) == 1 then
                "Spring Boot - " + ({"for: eclipse": "Eclipse", "for: vscode": "VSCode", "for: agent": "AI Agent Plugin"}[$clients[0]])
              else "Spring Boot" end
        end;
    map(. + {names: [.labels[].name]})
    | map(select(.names | any(. as $l | excluded | index($l)) | not))
    | sort_by(.createdAt) | reverse
    | .[]
    | "* _(\(prefix(.names; .title)))_ \(.title) [#\(.number)](\(.url))"
'
