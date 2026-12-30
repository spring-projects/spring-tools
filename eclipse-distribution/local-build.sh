#!/bin/bash
set -e

# Usage: ./local-build.sh [local-language-servers]
#
#   local-language-servers  use the p2 repository of the language servers built locally in
#                           ../eclipse-language-servers instead of the published one

cd "$(dirname "$0")"

maven_args=()
for arg in "$@"
do
  case "$arg" in
    local-language-servers|--local-language-servers)
      ls_repo="$(cd .. && pwd)/eclipse-language-servers/org.springframework.tooling.ls.integration.repository/target/repository"
      if [ ! -d "$ls_repo" ]
      then
        echo "Local language servers p2 repo not found: $ls_repo (build ../eclipse-language-servers first)" >&2
        exit 1
      fi
      maven_args+=("-Dsts4-language-servers-p2-repo=file://${ls_repo}")
      ;;
    *) echo "Unknown option: $arg (supported: local-language-servers)" >&2; exit 1 ;;
  esac
done

./mvnw clean package -Pe442 -Psnapshot -Dhttpclient.retry-max=20 -Dmaven.test.skip=true -Declipse.p2.mirrors=false -Dtycho.localArtifacts=ignore -Dorg.eclipse.equinox.p2.transport.ecf.retry=5 "${maven_args[@]}"
