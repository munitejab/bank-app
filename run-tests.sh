#!/usr/bin/env bash
# Runs the backend tests. They start their own throw-away PostgreSQL in-process (no Docker, no shared DB).
set -euo pipefail
TOOLS="${TOOLS_DIR:-/c/Muni/tools}"
export JAVA_HOME="$(ls -d "$TOOLS"/jdk/jdk-21* | head -1)"
MVN="$(ls -d "$TOOLS"/maven/apache-maven-* | head -1)/bin/mvn"
export PATH="$JAVA_HOME/bin:$PATH"
cd "$(dirname "$0")/backend"
exec "$MVN" -B test "$@"
