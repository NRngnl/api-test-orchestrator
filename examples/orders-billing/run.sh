#!/usr/bin/env bash
set -euo pipefail

mode="${1:-single}"
example_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd "${example_dir}/../.." && pwd)"
export ATO_IMAGE="${ATO_IMAGE:-ato-runner:example}"
compose=(docker compose -f "${example_dir}/compose.yml")

build_image() {
  docker run --rm -u "$(id -u):$(id -g)" -e HOME=/tmp -e MAVEN_CONFIG=/tmp/.m2 \
    -v "${repo_root}":/work -v "${HOME}/.cache/ato-m2":/m2 -w /work \
    maven:3.9-eclipse-temurin-21 mvn -q -DskipTests -Dmaven.repo.local=/m2/repository package
  docker build -f "${repo_root}/docker/runner/Dockerfile" \
    --build-arg ORCHESTRATOR_VERSION=0.1.0-SNAPSHOT -t "${ATO_IMAGE}" "${repo_root}"
}

run_worker() {
  "${compose[@]}" run --rm --no-deps -T suite --config /example/api-test-orchestrator.yml --worker "$1" \
    2>&1 | sed -u "s/^/[worker $1] /"
}

run_workers() {
  local pids=() status=0 pid
  for worker in 1 2; do
    run_worker "${worker}" &
    pids+=("$!")
  done
  for pid in "${pids[@]}"; do
    wait "${pid}" || status=1
  done
  return "${status}"
}

case "${mode}" in
  build | single | workers) ;;
  *)
    echo "usage: run.sh [single|workers|build]" >&2
    exit 2
    ;;
esac

if [ "${mode}" = build ] || ! docker image inspect "${ATO_IMAGE}" >/dev/null 2>&1; then
  mkdir -p "${HOME}/.cache/ato-m2"
  build_image
fi
if [ "${mode}" = build ]; then
  exit 0
fi

trap '"${compose[@]}" --profile suite down -v --remove-orphans >/dev/null 2>&1' EXIT
"${compose[@]}" up -d --wait mysql

status=0
if [ "${mode}" = workers ]; then
  run_workers || status=$?
else
  "${compose[@]}" run --rm --no-deps -T suite || status=$?
fi
exit "${status}"
