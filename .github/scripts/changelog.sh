#!/bin/bash
#
# Building blocks of the changelog scripts. Source it from a script and call the functions:
#
#     source "$(dirname "$0")/changelog.sh"
#     entries=$(cl_entries 5.5.0.RELEASE) || exit 1       # JSON array of entries
#     echo "$entries" | cl_format vscode-spring-boot       # markdown list entries
#
# or call it from the command line (handy to look at the intermediate JSON):
#
#     changelog.sh entries <milestone> | changelog.sh format <view>
#     changelog.sh milestone <milestone>
#
# Used by generate-wiki-changelog.sh (changelog of a release: wiki + VSCode extensions) and
# generate-prerelease-changelog.sh (pre-release section of the changelog of a VSCode extension).
#
# An ENTRY is a JSON object, the one thing every function agrees on:
#   {"kind": "issue" | "pr", "number", "title", "url", "createdAt", "labels": [<names>], "prefix": <optional>}
# "labels" are the labels of the issue/PR plus the ones inferred from changed files (see PATH_LABELS), "prefix" is
# only set for entries that bring their own changelog prefix (infrastructure pull requests).
#
# Functions (all prefixed cl_):
#   cl_milestone <title>               milestone as JSON (exit 1 if there is none)
#   cl_entries <milestone>             all entries of a milestone: cl_issue_entry for the closed issues plus
#                                      cl_pr_entry for the merged pull requests that no listed issue covers
#   cl_issue_entry                     issue JSON (gh issue list) on stdin -> entry, nothing if the issue is excluded
#   cl_pr_entry                        pull request JSON (gh pr list/view) on stdin -> entry (labels from the files)
#   cl_pr_excluded <covered issues>    pull request JSON on stdin, exit 0 if it does not belong into the changelog
#   cl_fetch_pr <number>               pull request JSON of the same shape as cl_pr_entry/cl_pr_excluded expect
#   cl_format <view>                   entries (JSON array) on stdin -> markdown list entries
#   cl_md_entry <view>                 one entry on stdin -> its markdown list entry, nothing if not part of the view
#
# Views: wiki | vscode-spring-boot | vscode-concourse | vscode-manifest-yaml | vscode-bosh
#   wiki                  all entries, with the full prefix:
#                           0. entry with its own "prefix" (e.g. Infrastructure)
#                           1. Concourse   : label "theme: concourse-support" or title starting with "[Concourse]"
#                           2. CF Manifest : label "theme: manifest-yaml-support" or title "[Manifest]"/"[CF Manifest]"
#                           3. BOSH        : label "theme: bosh-support" or title starting with "[BOSH]"
#                           4. Spring Boot - <client> : exactly one of the labels "for: eclipse", "for: vscode", "for: agent"
#                           5. Spring Boot : everything else (no or multiple "for:" labels)
#   vscode-spring-boot    Spring Boot entries labelled "for: vscode" or without any "for:" label (changes of the
#                         language server in general), not the Eclipse-only/agent-only ones; prefix "Spring Boot"
#   vscode-concourse      Concourse entries (not Eclipse-only); prefix "Concourse"
#   vscode-manifest-yaml  CF Manifest entries (not Eclipse-only); prefix "CF-Manifest"
#   vscode-bosh           BOSH entries (not Eclipse-only); prefix "BOSH"
#   Entries with their own prefix are only part of the wiki view.
#
# Requires: gh (authenticated via GH_TOKEN), jq. Works with the bash 3.2 of macOS. The functions return an error
# status instead of relying on "set -e", so check it: entries=$(cl_entries ...) || exit 1

CL_REPO="${REPO:-spring-projects/spring-tools}"

# ==== rules: edit here to change what is part of the changelog and how it is labelled =====================

# ---- issues ----
# issues closed as "not planned" or "duplicate" are never listed, nor are issues with one of these labels
ISSUE_EXCLUDE_LABELS='["dependencies", "type: endgame", "status: duplicate", "status: declined", "status: works-as-designed"]'

# ---- pull requests (only those without a listed issue behind them are listed, see cl_pr_excluded) ----
# bots, housekeeping titles and labels that keep a pull request out (jq regular expressions / label names)
PR_EXCLUDE_AUTHORS='^app/|\[bot\]$|^dependabot'
PR_EXCLUDE_TITLES='^\s*(bump|build\(deps\))\b'
PR_EXCLUDE_LABELS='["dependencies"]'
# pull requests that change nothing but these files are "infrastructure": own prefix, wiki changelog only
# (CI configuration and the build poms of the Eclipse distribution / update site modules)
INFRA_PATHS='^(\.github/|eclipse-distribution/[^/]+/pom\.xml$|eclipse-language-servers/[^/]+\.repository/pom\.xml$)'
INFRA_PREFIX='Infrastructure'

# ---- labels inferred from changed files ----
# Pull requests usually carry no labels and issues often miss them, so labels are inferred from the changed files of
# the pull request (or of the one that fixed the issue) and treated like labels that were set by hand.
# Each rule is [<pattern for a changed file>, <label>, <optional "unless" pattern>]: the label is added if at least one
# changed file matches the pattern, unless (when given) another changed file matches the "unless" pattern. The
# "unless" pattern keeps a change that touches the shared language server code and an IDE client generic: that is a
# plain "Spring Boot" change, not an Eclipse or VSCode one.
PATH_LABELS='[
  ["^(agent-plugins|claude-plugins|\\.agents)/",       "for: agent"],
  ["^(eclipse-language-servers|eclipse-extensions)/",  "for: eclipse", "^headless-services/"],
  ["^vscode-extensions/",                              "for: vscode",  "^headless-services/"],
  ["^vscode-extensions/vscode-concourse/",             "theme: concourse-support"],
  ["^vscode-extensions/vscode-manifest-yaml/",         "theme: manifest-yaml-support"],
  ["^vscode-extensions/vscode-bosh/",                  "theme: bosh-support"]
]'
# an issue without any "for: ..." label takes over these labels of the pull request(s) that fixed it
INHERITED_LABELS='^for: |^theme: (concourse|manifest-yaml|bosh)-support$'

# ==== jq building blocks ===================================================================================

# pathLabels($paths; $rules): the labels of the rules that apply to a list of changed file paths
CL_PATH_LABELS_JQ='
    def pathLabels($paths; $rules):
        [ $rules[]
          | select((.[0] as $re | $paths | any(test($re)))
                   and ((.[2] // null) as $unless | $unless == null or ($paths | any(test($unless)) | not)))
          | .[1] ];
'

# the part of an entry that decides to which views it belongs and which prefix it gets
CL_FORMAT_JQ='
    def component:
        if .prefix then "custom"
        elif (.labels | index("theme: concourse-support")) or (.title | test("^\\s*\\[concourse\\]"; "i")) then "concourse"
        elif (.labels | index("theme: manifest-yaml-support")) or (.title | test("^\\s*\\[(cf )?manifest\\]"; "i")) then "manifest"
        elif (.labels | index("theme: bosh-support")) or (.title | test("^\\s*\\[bosh\\]"; "i")) then "bosh"
        else "boot" end;
    def clients: [ .labels[] | select(. == "for: eclipse" or . == "for: vscode" or . == "for: agent") ];
    def wikiPrefix:
        if .prefix then .prefix
        elif .comp == "concourse" then "Concourse"
        elif .comp == "manifest" then "CF Manifest"
        elif .comp == "bosh" then "BOSH"
        elif (.clients | length) == 1 then
            "Spring Boot - " + ({"for: eclipse": "Eclipse", "for: vscode": "VSCode", "for: agent": "AI Agent Plugin"}[.clients[0]])
        else "Spring Boot" end;
    def extensionPrefix: {"boot": "Spring Boot", "concourse": "Concourse", "manifest": "CF-Manifest", "bosh": "BOSH"}[.comp];
    def inView:
        if $view == "wiki" then true
        elif $view == "boot" then .comp == "boot" and ((.clients | index("for: vscode")) != null or (.clients | length) == 0)
        else .comp == $view and ((.clients | index("for: eclipse")) == null or (.clients | index("for: vscode")) != null) end;
'

# ==== functions ============================================================================================

# $1: milestone title -> the milestone as JSON, exit 1 if the repository has no such milestone
cl_milestone() {
    local milestone
    milestone=$(gh api "repos/$CL_REPO/milestones?state=all&per_page=100" --paginate -q '.[]' \
        | jq -c --arg title "$1" 'select(.title == $title)' | head -n 1) || return 1
    if [ -z "$milestone" ]; then
        echo "ERROR: milestone '$1' not found in $CL_REPO" >&2
        return 1
    fi
    echo "$milestone"
}

# $1: pull request number -> pull request JSON, same shape as the items of "gh pr list --json ..." below
cl_fetch_pr() {
    gh pr view "$1" --repo "$CL_REPO" --json number,title,url,labels,createdAt,author,closingIssuesReferences,files
}

# pull request JSON on stdin -> entry. The labels are the ones of the pull request plus the ones its changed files imply.
cl_pr_entry() {
    jq -c --argjson pathLabels "$PATH_LABELS" --arg infraPaths "$INFRA_PATHS" --arg infraPrefix "$INFRA_PREFIX" \
        "$CL_PATH_LABELS_JQ"'
        ([.files[].path]) as $paths
        | {kind: "pr", number, title: (.title | sub("^\\s*GH-[0-9]+:\\s*"; "")), url, createdAt,
           labels: ((.labels | map(.name)) + pathLabels($paths; $pathLabels) | unique)}
          + (if ($paths | length) > 0 and ($paths | all(test($infraPaths)))
             then {prefix: $infraPrefix} else {} end)'
}

# $1: JSON array with the numbers of the issues that are listed in the changelog
# pull request JSON on stdin -> exit 0 if the pull request does not belong into the changelog: bot, housekeeping,
# excluded label, or the pull request belongs to a listed issue (linked by GitHub as "closes #n" or titled "GH-<n>")
cl_pr_excluded() {
    jq -e --argjson covered "$1" --arg authors "$PR_EXCLUDE_AUTHORS" --arg titles "$PR_EXCLUDE_TITLES" \
        --argjson labels "$PR_EXCLUDE_LABELS" '
        ((.author.login // "") | test($authors))
        or (.title | test($titles; "i"))
        or ([.labels[].name] | any(. as $l | $labels | index($l)))
        or ([ (.closingIssuesReferences[].number),
              (.title | capture("^\\s*GH-(?<n>[0-9]+)") | .n | tonumber) ] | any(. as $n | $covered | index($n)))' >/dev/null
}

# issue JSON on stdin (gh issue list --json number,title,url,labels,createdAt,stateReason,closedByPullRequestsReferences)
# -> entry, nothing for an excluded issue. An issue without any "for: ..." label takes over the labels of the pull
# request(s) that fixed it: those of the entry cl_pr_entry creates for the pull request.
cl_issue_entry() {
    local issue labels extra pr pr_labels
    issue=$(cat)

    if echo "$issue" | jq -e --argjson exclude "$ISSUE_EXCLUDE_LABELS" '
            .stateReason == "NOT_PLANNED" or .stateReason == "DUPLICATE"
            or ([.labels[].name] | any(. as $l | $exclude | index($l)))' >/dev/null; then
        return 0
    fi

    labels=$(echo "$issue" | jq -c '[.labels[].name]')
    extra='[]'
    if echo "$labels" | jq -e 'all(.[]; startswith("for: ") | not)' >/dev/null; then
        for pr in $(echo "$issue" | jq -r '.closedByPullRequestsReferences[].number'); do
            pr_labels=$(cl_fetch_pr "$pr" | cl_pr_entry | jq -c --arg inherited "$INHERITED_LABELS" \
                '[.labels[] | select(test($inherited))]') || return 1
            extra=$(jq -nc --argjson a "$extra" --argjson b "$pr_labels" '$a + $b | unique')
        done
        if [ "$extra" != "[]" ]; then
            echo "labels of #$(echo "$issue" | jq -r .number) inferred from its pull request: $(echo "$extra" | jq -r 'join(", ")')" >&2
        fi
    fi

    echo "$issue" | jq -c --argjson extra "$extra" \
        '{kind: "issue", number, title, url, createdAt, labels: ([.labels[].name] + $extra | unique)}'
}

# $1: milestone title -> entries of the merged pull requests of the milestone that no listed issue covers
# $2: JSON array with the numbers of the listed issues
cl_pr_entries() {
    local prs pr
    # the milestone title ends up in a GitHub search query
    case "$1" in
        *\"*) echo "ERROR: invalid milestone title: $1" >&2; return 1 ;;
    esac
    prs=$(gh pr list --repo "$CL_REPO" --state merged --search "milestone:\"$1\"" --limit 1000 \
        --json number,title,url,labels,createdAt,author,closingIssuesReferences,files) || return 1
    echo "$prs" | jq -c '.[]' | while IFS= read -r pr; do
        echo "$pr" | cl_pr_excluded "$2" || echo "$pr" | cl_pr_entry
    done | jq -s -c '.'
}

# $1: milestone title -> JSON array of all entries of the milestone, newest first: the closed issues that are listed
# (cl_issue_entry) and the merged pull requests without a listed issue (cl_pr_entries, cl_pr_entry)
cl_entries() {
    local issues issue_entries covered pr_entries
    cl_milestone "$1" >/dev/null || return 1

    issues=$(gh issue list --repo "$CL_REPO" --milestone "$1" --state closed --limit 1000 \
        --json number,title,url,labels,createdAt,stateReason,closedByPullRequestsReferences) || return 1
    issue_entries=$(echo "$issues" | jq -c '.[]' | while IFS= read -r issue; do
        echo "$issue" | cl_issue_entry
    done | jq -s -c '.') || return 1

    covered=$(echo "$issue_entries" | jq -c 'map(.number)')
    if ! pr_entries=$(cl_pr_entries "$1" "$covered"); then
        echo "WARNING: could not determine pull requests without issues, they are NOT in the changelog" >&2
        pr_entries='[]'
    fi

    echo "entries: $(echo "$issue_entries" | jq length) issues, $(echo "$pr_entries" | jq length) pull requests without issue" >&2
    jq -n -c --argjson issues "$issue_entries" --argjson prs "$pr_entries" '$issues + $prs | sort_by(.createdAt) | reverse'
}

# $1: view (see top) -> the key the jq code uses for it
cl_view_key() {
    case "$1" in
        wiki) echo "wiki" ;;
        vscode-spring-boot) echo "boot" ;;
        vscode-concourse) echo "concourse" ;;
        vscode-manifest-yaml) echo "manifest" ;;
        vscode-bosh) echo "bosh" ;;
        *) echo "ERROR: unknown view '$1', one of: wiki vscode-spring-boot vscode-concourse vscode-manifest-yaml vscode-bosh" >&2
           return 1 ;;
    esac
}

# $1: view. One entry (JSON object) on stdin -> its markdown list entry, nothing if the entry is not part of the view:
#   * _(Spring Boot - VSCode)_ some issue title [#1234](https://github.com/.../issues/1234)
cl_md_entry() {
    local view
    view=$(cl_view_key "$1") || return 1
    jq -r --arg view "$view" "$CL_FORMAT_JQ"'
        . + {comp: component, clients: clients}
        | select(inView)
        | "* _(\(if $view == "wiki" then wikiPrefix else extensionPrefix end))_ \(.title) [#\(.number)](\(.url))"'
}

# $1: view. Entries (JSON array, as cl_entries returns it) on stdin -> markdown list entries, in the order of the input
cl_format() {
    local entry
    cl_view_key "$1" >/dev/null || return 1
    jq -c '.[]' | while IFS= read -r entry; do
        echo "$entry" | cl_md_entry "$1"
    done
}

# external authors of pull requests in the milestone: no org member/owner/collaborator, no bot and
# nobody with push access to the repository (committers are not listed as contributors),
# sorted by number of pull requests in the milestone (most first), then alphabetically
# $1: milestone number (not title)
cl_contributors() {
    local committers
    if ! committers=$(gh api "repos/$CL_REPO/collaborators?per_page=100" --paginate \
            -q '.[] | select(.permissions.push == true) | .login' | jq -R . | jq -s 'map(ascii_downcase)') \
            || [ "$committers" = "[]" ]; then
        echo "contributors: WARNING could not determine committers of $REPO, they are NOT excluded" >&2
        committers="[]"
    fi
    local prs
    prs=$(gh api "repos/$CL_REPO/issues?milestone=$1&state=all&per_page=100" --paginate \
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

# ==== command line =========================================================================================

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
    cmd="$1"
    shift
    case "$cmd" in
        entries)   cl_entries "$@" ;;
        format)    cl_format "$@" ;;
        milestone) cl_milestone "$@" ;;
        contributors) cl_contributors "$@" ;;
        *) echo "Usage: $0 entries <milestone> | format <view> | milestone <milestone> | contributors <milestone-number>" >&2; exit 1 ;;
    esac
fi
