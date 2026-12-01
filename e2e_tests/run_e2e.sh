#!/usr/bin/env sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

usage() {
  cat <<'EOF'
Usage: ./run_e2e.sh [--mode=live|mock] [--tier=all|self|1|2|3|4]

Environment variables (CLI flags override env vars):
  E2E_MODE          live (default) | mock
  E2E_TIER          all (default) | self | 1 | 2 | 3 | 4
  GATEWAY_URL       API Gateway base URL (takes precedence over BASE_URL; default http://localhost:8888)
  BASE_URL          Fallback Gateway base URL (default http://localhost:8888)
  FRONTEND_URL      Frontend Nginx URL (default http://localhost:80)
  SOCKET_URL        Socket.IO URL (defaults to FRONTEND_URL)
  FRONTEND_ENABLED  true (default) | false
EOF
}

if ! command -v node >/dev/null 2>&1; then
  echo "Error: node (>= 22) is required in PATH." >&2
  exit 127
fi

for arg in "$@"; do
  case "$arg" in
    -h|--help)
      usage
      exit 0
      ;;
  esac
done

exec node "$SCRIPT_DIR/run_e2e.mjs" "$@"
