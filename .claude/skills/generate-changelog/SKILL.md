---
name: generate-changelog
description: Generates the release changelog for a Spring Tools release. Produces the entry for the wiki Changelog page and for the VSCode extensions as separate markdown blobs, fills the "important highlights" in the style of the existing changelogs, and prepends the entry for vscode-spring-boot to its CHANGELOG.md (replacing its PRE-RELEASE section). Use when asked to create, draft or generate the changelog or release notes for a Spring Tools release (e.g. 5.5.0.RELEASE).
argument-hint: <milestone, e.g. 5.5.0.RELEASE> <language servers version, e.g. 2.5.0>
---

# Generate the changelog for a release

`.github/scripts/generate-wiki-changelog.sh` builds the changelog from the closed issues of a GitHub
milestone (the "Changelog Draft" workflow, `.github/workflows/changelog-draft.yml`, runs the same
script). This skill runs the script locally, which writes one chunk per target, and adds what the script
can't: the `important highlights`. Results:

| Chunk | What happens with it |
|---|---|
| `wiki.md` | shown to the user as a blob, to paste at the top of the wiki page `Changelog` |
| `vscode-spring-boot.md` | **prepended to `vscode-extensions/vscode-spring-boot/CHANGELOG.md`** (the only file the skill edits) |
| `vscode-concourse.md`, `vscode-manifest-yaml.md`, `vscode-bosh.md` | shown to the user as blobs only, never written to files |

## Parameters

Same as the workflow. Ask the user for any that are missing, don't guess:

| Parameter | Example | Meaning |
|---|---|---|
| `release` | `5.5.0.RELEASE` | title of the GitHub milestone |
| `ls-version` | `2.5.0` | language servers version, shown as "incl. language servers version X" in the header |

For `ls-version` you can suggest the `version` in `vscode-extensions/vscode-spring-boot/package.json` as a
hint (on the development branch it is the upcoming release), but let the user confirm it.

## Steps

1. **Generate the chunks:**

   ```bash
   .github/scripts/generate-wiki-changelog.sh <release> <ls-version> <output-dir>
   ```

   It writes `wiki.md`, `vscode-spring-boot.md`, `vscode-concourse.md`, `vscode-manifest-yaml.md` and
   `vscode-bosh.md` into `<output-dir>` (use the scratchpad directory if you have one). Needs `gh`
   (authenticated; push access to the repo is needed to list the committers for the contributors
   section) and `jq`. If `gh` isn't authenticated, tell the user instead of working around it.

   Read what the script prints on stderr and pass it on:
   - `ERROR: milestone ... not found` (exit 1): wrong milestone title, ask the user.
   - `NOTE: milestone ... is still open`: the changelog only has the issues closed so far, tell the user
     it should be regenerated right before the release.
   - `WARNING ... could not determine committers`: committers are not excluded from the contributors.

   The script already leaves out issues closed as "not planned" or "duplicate" and issues labelled
   `dependencies`, `type: endgame`, `status: duplicate` etc.

   How the entries come about: `.github/scripts/changelog.sh` holds the logic as `cl_*` functions (rules to edit
   at the top of the file; `changelog.sh entries <milestone> | changelog.sh format <view>` shows the intermediate
   JSON and the markdown on the command line):
   - `cl_entries` returns the entries as JSON: the closed issues (not "not planned" / "duplicate", not labelled
     `dependencies`, `type: endgame` etc.) plus merged pull requests that have no listed issue behind them (bots,
     housekeeping and `GH-<n>` PRs of listed issues are left out; PRs that only change CI and build
     configuration get the prefix `Infrastructure` and are in the wiki list only). The stderr line `entries: N
     issues, M pull requests without issue` shows the numbers.
   - Pull requests, and issues without any `for:` label (through the PR that fixed them), get labels inferred from
     the changed files (`PATH_LABELS`): `agent-plugins/` / `.agents/` = `for: agent`, `eclipse-language-servers/`
     / `eclipse-extensions/` = `for: eclipse` and `vscode-extensions/` = `for: vscode` (the last two only if the
     change doesn't also touch `headless-services/`, then it is a plain Spring Boot change), the concourse,
     manifest-yaml and bosh extension folders = their `theme:` labels. stderr lists the issues whose labels were
     inferred.
   - `cl_format <view>` filters the entries for the wiki or one extension and derives the prefixes from the
     labels. The `vscode-spring-boot` list has the Spring Boot entries labelled `for: vscode` plus those without
     any `for:` label, but not the Eclipse-only or agent-only ones.
   The same functions produce the pre-release changelogs (`generate-prerelease-changelog.sh <extension>
   <milestone>`).

2. **Read `wiki.md` and `vscode-spring-boot.md`.** `wiki.md` has: header (date, release, language servers
   version), `#### important highlights` containing `* TODO`, optionally `#### updates to the Spring Tools
   for Eclipse distribution`, `#### all fixes and improvements in detail` with one list, and optionally
   `#### contributors`. `vscode-spring-boot.md` has only the header and the detailed list.

3. **Look at the existing changelogs for consistency.** The wiki (latest releases are enough) and the
   extension's own file:

   ```bash
   curl -sL https://raw.githubusercontent.com/wiki/spring-projects/spring-tools/Changelog.md | head -120
   sed -n 1,80p vscode-extensions/vscode-spring-boot/CHANGELOG.md
   ```

   Note how previous releases word their highlights: bold lead-in, prefix, tone, length, number of
   bullets, how patch releases (the `.1` backport releases) are handled.

4. **Verify before you write highlights.** Issue titles can be misleading, so for every issue a highlight
   is based on, check what actually happened:

   ```bash
   gh issue view <n> -R spring-projects/spring-tools --json title,state,stateReason,body,comments
   ```

   (`gh pr view <n> ...` for the entries that link to `/pull/<n>`.)

   Don't claim something the issue doesn't support. Typical traps: "bring back X" that was closed
   because X will not come back, an issue that only tracks a problem which was fixed upstream (e.g. in
   the Eclipse platform) rather than in this repo, an issue closed as a duplicate of another one that
   covers something smaller. When in doubt leave it out of the highlights.

5. **Write the highlights for the wiki:** replace the `* TODO` in `wiki.md`:
   - Base them only on the entries of the generated detailed list. Don't invent features, don't
     mention issues that aren't in the list, don't add issue links to highlights.
   - Group related issues into one highlight (e.g. several quick-fix issues become one "New Validations &
     Quick Fixes" bullet). Pick the most noteworthy themes: new features, validations and quick fixes,
     notable performance or stability work. Skip minor fixes, backport housekeeping and dependency bumps.
   - Format as in the wiki, e.g.
     `* _(Spring Boot)_ **New Validations & Quick Fixes:** Added validations and quick fixes to ...`.
     Use the prefix names the list uses (`Spring Boot`, `Spring Boot - Eclipse`, `Concourse`, ...).
   - Amount: follow recent releases, typically 1 to 5 bullets. A small patch release with few entries
     gets one bullet (the 2.4.1 patch release has a single highlight). If there is nothing worth
     highlighting, remove the whole `#### important highlights` section and tell the user.
   - Leave everything else in the chunk untouched.

6. **Update `vscode-extensions/vscode-spring-boot/CHANGELOG.md`:**
   - Build the new section from `vscode-spring-boot.md`: its header and detailed list, plus an
     `#### important highlights` section placed between them. Write these highlights from the
     extension's own entries only (step 5 rules), not by copying the wiki's: the wiki's cover Eclipse and
     the agent plugin too. Do not add the Eclipse distribution section.
   - Check the current top of the file first:
     - A section whose header contains `language servers version <ls-version>)` or `(<ls-version>
       RELEASE` already exists: the release is already in the file. Stop and ask the user, don't add a
       second one.
     - The file starts with `## <ls-version> PRE-RELEASE` (written by
       `.github/scripts/generate-prerelease-changelog.sh`): remove that whole pre-release section (up to
       the next `## ` header) and put the new section in its place. The release replaces it.
     - Otherwise (e.g. the top is a previous release): prepend the new section followed by a blank line.
   - Make the edit with the Edit tool, keep everything below untouched, then show `git diff --stat` for
     the file. Don't touch the other extensions' `CHANGELOG.md` files.

7. **Check the generated parts and flag anything odd** to the user rather than silently fixing it:
   - the Eclipse distribution section is only generated when an Eclipse release is within 5 days of the
     release date; the wiki entry should have it only if the release actually ships an updated Eclipse
   - entries with the generic `Spring Boot` prefix that obviously belong to Eclipse, VSCode, the agent
     plugin etc. (the prefix is derived from issue labels)
   - the date in the header comes from the milestone due date
   - contributors who have lots of PRs but are effectively regular committers

8. **Present the result.** For the wiki and for each of the three other extensions write a one-line
   heading saying where it goes, followed by the complete file content in its own fenced block, in this
   order:

   | File | Heading / destination |
   |---|---|
   | `wiki.md` | Wiki: top of the wiki page `Changelog` |
   | `vscode-concourse.md` | VSCode Concourse: `vscode-extensions/vscode-concourse/CHANGELOG.md` |
   | `vscode-manifest-yaml.md` | VSCode CF Manifest: `vscode-extensions/vscode-manifest-yaml/CHANGELOG.md` |
   | `vscode-bosh.md` | VSCode BOSH: `vscode-extensions/vscode-bosh/CHANGELOG.md` |

   Rules for the blobs:
   - Exactly one fenced block per file, containing only that file's content: no commentary, notes or
     placeholders inside, so copying the block gives exactly the text to paste.
   - Put all remarks (flagged oddities, a removed highlights section, warnings) after the blobs.
   - Show all of them, also the extension chunks that only say `* no major changes` (the intended
     content for an extension without issues in the release).
   - `vscode-spring-boot` gets no blob. Say that `CHANGELOG.md` was updated, show the `git diff --stat`
     and the highlights you wrote for it so the user can review them (the full text is in the diff).

## Don'ts

- Don't commit or push anything, and don't edit the wiki. Writing the `vscode-spring-boot`
  `CHANGELOG.md` is the only file change the skill makes.
- Don't change the generated entries (titles, links, prefixes, order) other than adding highlights.
- Don't state anything in a highlight that you haven't verified against the issue (step 4).
- Don't re-run the script when the output directory already holds a fresh run for the same parameters,
  reuse the files.
