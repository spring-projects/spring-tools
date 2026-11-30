#!/bin/bash
set -e
VERSION=0.0.11
JAR="nohttp-cli-${VERSION}.jar"
if [ -n "${bamboo_JDK8_HOME:-}" ]; then
    # put java 8 on the path when running on bamboo
    echo "Running on bamboo. Put JDK on path: ${bamboo_JDK8_HOME}/bin"
    export PATH="${bamboo_JDK8_HOME}/bin/:${PATH}"
fi
if [ ! -f "$JAR" ]; then
    curl -fsSLO "https://repo.maven.apache.org/maven2/io/spring/nohttp/nohttp-cli/${VERSION}/${JAR}"
fi
java -jar "$JAR" -D=node_modules -w=nohttp-whitelist.txt -F nohttp-whitelist.txt \
    -F README-dev-env.md
