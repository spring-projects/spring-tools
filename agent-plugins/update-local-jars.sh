#!/bin/bash
set -e

# Go to the directory of this script (agent-plugins)
cd "$(dirname "$0")"

echo "Building standalone language server..."
cd ../headless-services
./mvnw -f pom.xml -pl spring-boot-language-server-standalone -am -DskipTests clean package
cd ../agent-plugins

echo "Updating local JARs for agent plugins..."

# 1. Update spring-tools plugin
echo "Updating spring-tools plugin..."
SPRING_TOOLS_JAR_DIR="spring-tools/language-server"
mkdir -p "$SPRING_TOOLS_JAR_DIR"

# Find and copy the jar
shopt -s nullglob
jar_files=(../headless-services/spring-boot-language-server-standalone/target/*-standalone-exec.jar)

if (( ${#jar_files[@]} == 0 )); then
    echo "  Error: Could not find the standalone executable JAR." >&2
    exit 1
fi

if (( ${#jar_files[@]} > 1 )); then
    printf '  Error: Expected exactly one standalone executable JAR, found %d:\n' "${#jar_files[@]}" >&2
    printf '    %s\n' "${jar_files[@]}" >&2
    exit 1
fi

jar_file="${jar_files[0]}"
cp "$jar_file" "$SPRING_TOOLS_JAR_DIR/spring-boot-language-server-standalone-exec.jar"
echo "  Successfully copied to $SPRING_TOOLS_JAR_DIR/spring-boot-language-server-standalone-exec.jar"

echo "Done!"