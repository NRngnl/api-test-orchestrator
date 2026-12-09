#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DOCKERFILE="$ROOT_DIR/docker/runner/Dockerfile"

maven_property() {
  local name="$1"
  mvn -q -f "$ROOT_DIR/pom.xml" help:evaluate -Dexpression="$name" -DforceStdout
}

mysql_connector_version="$(maven_property mysql.connector.version)"

if [[ ! "$mysql_connector_version" =~ ^[0-9A-Za-z][0-9A-Za-z._-]*$ ]]; then
  echo "Invalid mysql.connector.version: $mysql_connector_version" >&2
  exit 1
fi

mysql_connector_sha256="$(curl -fsSL "https://repo1.maven.org/maven2/com/mysql/mysql-connector-j/${mysql_connector_version}/mysql-connector-j-${mysql_connector_version}.jar.sha256")"

if [[ ! "$mysql_connector_sha256" =~ ^[0-9a-f]{64}$ ]]; then
  echo "Invalid mysql-connector-j sha256: $mysql_connector_sha256" >&2
  exit 1
fi

tmp_file="$(mktemp)"
sed -E \
  -e "s/^(ARG MYSQL_CONNECTOR_VERSION=).*/\1${mysql_connector_version}/" \
  -e "s/^(ARG MYSQL_CONNECTOR_SHA256=).*/\1${mysql_connector_sha256}/" \
  "$DOCKERFILE" > "$tmp_file"
mv "$tmp_file" "$DOCKERFILE"
