#!/usr/bin/env bash
set -euo pipefail

truthy() {
  case "${1:-}" in
    1 | true | TRUE | yes | YES | on | ON)
      return 0
      ;;
    *)
      return 1
      ;;
  esac
}

effective_cpus() {
  local host_cpus quota period quota_cpus
  host_cpus="$(nproc 2>/dev/null || echo 2)"
  case "$host_cpus" in
    '' | *[!0-9]*) host_cpus=2 ;;
  esac
  if [ "$host_cpus" -lt 1 ]; then
    host_cpus=1
  fi

  quota_cpus="$host_cpus"
  if [ -r /sys/fs/cgroup/cpu.max ]; then
    read -r quota period < /sys/fs/cgroup/cpu.max || true
    case "${quota:-}:${period:-}" in
      *[!0-9:]* | :* | *: | *:0) ;;
      *) quota_cpus=$(( (quota + period - 1) / period )) ;;
    esac
  elif [ -r /sys/fs/cgroup/cpu/cpu.cfs_quota_us ] && [ -r /sys/fs/cgroup/cpu/cpu.cfs_period_us ]; then
    read -r quota < /sys/fs/cgroup/cpu/cpu.cfs_quota_us || true
    read -r period < /sys/fs/cgroup/cpu/cpu.cfs_period_us || true
    case "${quota:-}:${period:-}" in
      *[!0-9:]* | :* | *: | *:0) ;;
      *)
        if [ "$quota" -gt 0 ]; then
          quota_cpus=$(( (quota + period - 1) / period ))
        fi
        ;;
    esac
  fi

  if [ "$quota_cpus" -lt 1 ]; then
    quota_cpus=1
  fi
  if [ "$quota_cpus" -lt "$host_cpus" ]; then
    echo "$quota_cpus"
  else
    echo "$host_cpus"
  fi
}

cert_path="${ATO_MOCK_SSL_CERT_PATH:-}"
key_path="${ATO_MOCK_SSL_KEY_PATH:-}"

if truthy "${ATO_MOCK_SSL_GENERATE:-false}"; then
  if [ -z "$cert_path" ] || [ -z "$key_path" ]; then
    echo "ATO_MOCK_SSL_GENERATE requires ATO_MOCK_SSL_CERT_PATH and ATO_MOCK_SSL_KEY_PATH" >&2
    exit 1
  fi

  if [ ! -s "$cert_path" ] || [ ! -s "$key_path" ]; then
    mkdir -p "$(dirname "$cert_path")" "$(dirname "$key_path")"
    openssl req -x509 -nodes -days "${ATO_MOCK_SSL_DAYS:-365}" \
      -newkey rsa:2048 \
      -subj "${ATO_MOCK_SSL_SUBJECT:-/CN=localhost}" \
      -keyout "$key_path" \
      -out "$cert_path" \
      -addext "subjectAltName = ${ATO_MOCK_SSL_SAN:-DNS:localhost}" >/dev/null 2>&1
  fi
fi

if truthy "${ATO_TRUST_MOCK_SSL_CERT:-true}" && [ -n "$cert_path" ] && [ -s "$cert_path" ]; then
  anchor_path="/etc/pki/ca-trust/source/anchors/ato-mock.crt"
  cert_sha="$(sha256sum "$cert_path")"
  anchor_sha="$(sha256sum "$anchor_path" 2>/dev/null || true)"
  if [ "${cert_sha%% *}" != "${anchor_sha%% *}" ]; then
    cp "$cert_path" "$anchor_path"
    update-ca-trust extract
  fi
fi

java_opts=()
if [ -n "${JAVA_OPTS:-}" ]; then
  read -r -a java_opts <<< "${JAVA_OPTS}"
fi

has_compact_headers=false
has_gc=false
has_min_heap_free=false
has_max_heap_free=false
has_max_ram=false
has_max_new_size=false
has_metaspace_size=false
has_xss=false
has_tiered=false

for opt in "${java_opts[@]+"${java_opts[@]}"}"; do
  case "$opt" in
    -XX:+UseCompactObjectHeaders | -XX:-UseCompactObjectHeaders)
      has_compact_headers=true
      ;;
    -XX:+Use*GC | -XX:-UseSerialGC)
      has_gc=true
      ;;
    -XX:MinHeapFreeRatio=*)
      has_min_heap_free=true
      ;;
    -XX:MaxHeapFreeRatio=*)
      has_max_heap_free=true
      ;;
    -Xmx* | -XX:MaxHeapSize=* | -XX:MaxRAMPercentage=* | -XX:MaxRAM=*)
      has_max_ram=true
      ;;
    -XX:MaxNewSize=* | -XX:NewSize=* | -Xmn*)
      has_max_new_size=true
      ;;
    -XX:MetaspaceSize=*)
      has_metaspace_size=true
      ;;
    -Xss* | -XX:ThreadStackSize=*)
      has_xss=true
      ;;
    -XX:TieredStopAtLevel=* | -XX:-TieredCompilation | -XX:+TieredCompilation)
      has_tiered=true
      ;;
  esac
done

default_opts=()
if [ "$has_compact_headers" = false ]; then
  default_opts+=(-XX:+UseCompactObjectHeaders)
fi
if [ "$has_gc" = false ]; then
  default_opts+=(-XX:+UseSerialGC)
fi
if [ "$has_min_heap_free" = false ]; then
  default_opts+=(-XX:MinHeapFreeRatio=10)
fi
if [ "$has_max_heap_free" = false ]; then
  default_opts+=(-XX:MaxHeapFreeRatio=20)
fi
if [ "$has_max_ram" = false ]; then
  default_opts+=(-XX:MaxRAMPercentage=15)
fi
if [ "$has_gc" = false ] && [ "$has_max_new_size" = false ]; then
  default_opts+=(-XX:MaxNewSize=64m)
fi
if [ "$has_metaspace_size" = false ]; then
  default_opts+=(-XX:MetaspaceSize=48m)
fi
if [ "$has_xss" = false ]; then
  default_opts+=(-Xss384k)
fi
if [ "$has_tiered" = false ] && [ "$(effective_cpus)" -le 2 ]; then
  default_opts+=(-XX:TieredStopAtLevel=1)
fi

java_opts=("${default_opts[@]+"${default_opts[@]}"}" "${java_opts[@]+"${java_opts[@]}"}")

exec java "${java_opts[@]+"${java_opts[@]}"}" \
  -cp "${ATO_CLASSPATH:-/app/api-test-orchestrator.jar:/app/lib/*:/mocks:/shareutils:/app}" \
  io.vtz.apitest.interfaces.cli.ApiTestOrchestratorCli "$@"
