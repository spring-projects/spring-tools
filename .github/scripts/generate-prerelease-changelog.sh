#!/bin/bash
#
# Writes the "<version> PRE-RELEASE" section of the CHANGELOG.md of a VSCode extension, with the entries of the
# GitHub milestone of the upcoming release. The entries (which issues and pull requests count, their labels and
# prefixes) come from changelog.sh, the same functions that generate the changelog of a release
# (generate-wiki-changelog.sh).
#
# Usage: generate-prerelease-changelog.sh <extension-id> <milestone>
# Example: generate-prerelease-changelog.sh vscode-spring-boot 5.5.0.RELEASE
# Requires: gh (authenticated via GH_TOKEN), jq

set -e

# shellcheck source=changelog.sh
source "$(dirname "$0")/changelog.sh"

if [ -z "$1" ] || [ -z "$2" ]; then
    echo "Usage: $0 <extension-id> <milestone>"
    echo "Example: $0 vscode-spring-boot 5.5.0.RELEASE"
    exit 1
fi

EXTENSION_ID="$1"
MILESTONE="$2"

CHANGELOG_FILE="vscode-extensions/$EXTENSION_ID/CHANGELOG.md"
PACKAGE_JSON="vscode-extensions/$EXTENSION_ID/package.json"

if [ ! -f "$CHANGELOG_FILE" ]; then
    echo "Error: $CHANGELOG_FILE does not exist."
    exit 1
fi

# The list entries of this extension for the milestone
fetch_and_format_issues() {
    local entries
    entries=$(cl_entries "$MILESTONE") || return 1
    echo "$entries" | cl_format "$EXTENSION_ID"
}

# Function to update the changelog file
update_changelog() {
    local formatted_issues="$1"
    local version=$(jq -r '.version' "$PACKAGE_JSON")
    local new_header="## $version PRE-RELEASE"
    
    # Check if a release section for this version already exists
    if grep -q -E "^## .*\($version RELEASE|version $version\)" "$CHANGELOG_FILE"; then
        echo "Release section for version $version already exists. Skipping pre-release generation." >&2
        return 0
    fi
    
    local temp_file=$(mktemp)
    
    # Check if a header for this pre-release version already exists
    local existing_header=$(grep -E "^## $version PRE-RELEASE$" "$CHANGELOG_FILE" | head -n 1)
    
    if [ -n "$existing_header" ]; then
        echo "Pre-release section for $version already exists. Overwriting issues." >&2
        local header_line=$(grep -n -F "$existing_header" "$CHANGELOG_FILE" | cut -d: -f1)
        local next_header_offset=$(tail -n +$((header_line + 1)) "$CHANGELOG_FILE" | grep -n "^## " | head -n 1 | cut -d: -f1)
        
        local end_line
        if [ -n "$next_header_offset" ]; then
            end_line=$((header_line + next_header_offset - 1))
        else
            end_line=$(wc -l < "$CHANGELOG_FILE")
        fi
        
        # Copy everything before the header
        if [ "$header_line" -gt 1 ]; then
            head -n $((header_line - 1)) "$CHANGELOG_FILE" > "$temp_file"
        else
            > "$temp_file"
        fi
        
        # Insert the new header and issues
        echo "$new_header" >> "$temp_file"
        echo "" >> "$temp_file"
        echo "#### all fixes and improvements in detail" >> "$temp_file"
        echo "" >> "$temp_file"
        echo "$formatted_issues" >> "$temp_file"
        echo "" >> "$temp_file"
        
        # Copy everything after the old section
        if [ -n "$next_header_offset" ]; then
            tail -n +$((end_line + 1)) "$CHANGELOG_FILE" >> "$temp_file"
        fi
    else
        echo "Creating new pre-release section for $version PRE-RELEASE." >&2
        # Prepend the new header and the formatted list of issues to CHANGELOG.md
        echo "$new_header" > "$temp_file"
        echo "" >> "$temp_file"
        echo "#### all fixes and improvements in detail" >> "$temp_file"
        echo "" >> "$temp_file"
        echo "$formatted_issues" >> "$temp_file"
        echo "" >> "$temp_file"
        cat "$CHANGELOG_FILE" >> "$temp_file"
    fi
    
    mv "$temp_file" "$CHANGELOG_FILE"
    echo "Successfully updated $CHANGELOG_FILE with pre-release changelog." >&2
}

# --- Main Execution ---

FORMATTED_ISSUES=$(fetch_and_format_issues) || exit 1

if [ -z "$FORMATTED_ISSUES" ]; then
    echo "No relevant issues found."
    exit 0
fi

update_changelog "$FORMATTED_ISSUES"
