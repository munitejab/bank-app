#!/usr/bin/env bash
# Starts the Imperial Bank API against the Neon Postgres used by the ECommerce project.
# Credentials are read from that project's .env at launch; nothing is copied or stored here.
set -euo pipefail

# Loads KEY=value / "export KEY=value" lines from a file into the environment WITHOUT executing it
# (files copied from web UIs often contain stray lines). Values are never printed.
load_env() {
  local f="$1" line key val
  [ -f "$f" ] || return 0
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'
'}"
    line="${line%"${line##*[![:space:]]}"}"   # trim trailing whitespace
    line="${line#export }"
    [[ "$line" == *=* ]] || continue
    key="${line%%=*}"; val="${line#*=}"
    [[ "$key" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]] || continue
    val="${val#\"}"; val="${val%\"}"
    export "$key=$val"
  done < "$f"
}
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
load_env "$HERE/.env.admin"     # ADMIN_EMAIL / ADMIN_PASSWORD (first administrator), git-ignored
load_env "$HERE/.env.grafana"   # Grafana Cloud OTLP settings, git-ignored

# Grafana's "OpenTelemetry" snippet uses OTEL_EXPORTER_OTLP_ENDPOINT / _HEADERS. Map them onto the app's settings.
# Telemetry is switched on only if both are present; otherwise the app runs exactly as before. Values are never printed.
if [ -n "${OTEL_EXPORTER_OTLP_ENDPOINT:-}" ] && [[ "${OTEL_EXPORTER_OTLP_HEADERS:-}" == Authorization=* ]]; then
  export OTLP_BASE="${OTEL_EXPORTER_OTLP_ENDPOINT%/}"
  export OTLP_AUTH="${OTEL_EXPORTER_OTLP_HEADERS#Authorization=}"
  export OTLP_ENABLED=true
  echo "Telemetry: ON -> ${OTLP_BASE} (environment: ${TELEMETRY_ENV:-dev})"
else
  echo "Telemetry: OFF (no Grafana credentials found in .env.grafana)"
fi

ENV_FILE="${ECOMMERCE_ENV:-/c/Muni/Git/ECommerce/.env}"
TOOLS="${TOOLS_DIR:-/c/Muni/tools}"

export JAVA_HOME="$(ls -d "$TOOLS"/jdk/jdk-21* | head -1)"
MVN="$(ls -d "$TOOLS"/maven/apache-maven-* | head -1)/bin/mvn"
export PATH="$JAVA_HOME/bin:$PATH"

url="$(grep -E '^DATABASE_URL=' "$ENV_FILE" | head -1 | cut -d= -f2-)"
# postgresql://user:pass@host/db?params  ->  parts
rest="${url#*://}"
creds="${rest%%@*}"
hostdb="${rest#*@}"
export DB_USER="${creds%%:*}"
export DB_PASSWORD="${creds#*:}"
hostdb="${hostdb%%\?*}"
hostdb="${hostdb%/*}/${DB_NAME:-imperial_bank}"   # own database, not the ECommerce one
export DB_SCHEMA="${DB_SCHEMA:-public}"
export DB_URL="jdbc:postgresql://${hostdb}?sslmode=require"

cd "$(dirname "$0")/backend"
exec "$MVN" -q spring-boot:run
