#!/usr/bin/env bash
# ============================================================================
# SGU Tour Du Lịch — 1-Step Automated Database Import & Verification Script
# Supports: Linux / macOS (Bash 4+)
# Modes:
#   --mode docker   (default) Import into a running MySQL 8.4 Docker container
#   --mode local    Import directly via local `mysql` CLI client
# Sources:
#   --source combined (default) Import master file `sgu_tour_all.sql`
#   --source split    Import `consolidated/01_sgu_auth.sql`, `02_sgu_catalog.sql`, `03_sgu_order.sql`
# ============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

# Defaults
MODE="docker"
SOURCE_MODE="combined"
CONTAINER="sgu-tour-mysql-1"
HOST="127.0.0.1"
PORT="3306"
ROOT_USER="root"
ROOT_PASSWORD="${MYSQL_ROOT_PASSWORD:-}"
AUTH_PASSWORD="${MYSQL_AUTH_PASSWORD:-}"
CATALOG_PASSWORD="${MYSQL_CATALOG_PASSWORD:-}"
ORDER_PASSWORD="${MYSQL_ORDER_PASSWORD:-}"
RESET_DB="false"
SKIP_USERS="false"

usage() {
  cat <<EOF
Usage: ./import-db.sh [OPTIONS]

Options:
  --mode <docker|local>          Target mode (default: docker)
  --source <combined|split>      SQL source: combined (sgu_tour_all.sql) or split (01..03) (default: combined)
  --container <name>             Docker MySQL container name (default: sgu-tour-mysql-1)
  --host <host>                  Local MySQL host (default: 127.0.0.1)
  --port <port>                  Local MySQL port (default: 3306)
  --user <user>                  MySQL admin user (default: root)
  --password <pass>              MySQL admin password (or env MYSQL_ROOT_PASSWORD)
  --auth-password <pass>         Password for sgu_auth_user (or env MYSQL_AUTH_PASSWORD)
  --catalog-password <pass>      Password for sgu_catalog_user (or env MYSQL_CATALOG_PASSWORD)
  --order-password <pass>        Password for sgu_order_user (or env MYSQL_ORDER_PASSWORD)
  --reset                        Drop & recreate sgu_auth, sgu_catalog, sgu_order before import
  --skip-users                   Skip provisioning least-privilege MySQL users
  -h, --help                     Show this help message

Examples:
  # 1-step Docker import (reads passwords from Backend_TourDuLich/.env if present):
  ./data_seed/import-db.sh

  # Docker import with custom container and reset:
  ./data_seed/import-db.sh --mode docker --container my-mysql --password rootpass --reset

  # Local MySQL 8.4 import (XAMPP / native MySQL):
  ./data_seed/import-db.sh --mode local --host 127.0.0.1 --port 3306 --user root --password rootpass
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --mode)             MODE="$2"; shift 2 ;;
    --source)           SOURCE_MODE="$2"; shift 2 ;;
    --container)        CONTAINER="$2"; shift 2 ;;
    --host)             HOST="$2"; shift 2 ;;
    --port)             PORT="$2"; shift 2 ;;
    --user)             ROOT_USER="$2"; shift 2 ;;
    --password)         ROOT_PASSWORD="$2"; shift 2 ;;
    --auth-password)    AUTH_PASSWORD="$2"; shift 2 ;;
    --catalog-password) CATALOG_PASSWORD="$2"; shift 2 ;;
    --order-password)   ORDER_PASSWORD="$2"; shift 2 ;;
    --reset)            RESET_DB="true"; shift ;;
    --skip-users)       SKIP_USERS="true"; shift ;;
    -h|--help)          usage; exit 0 ;;
    *)                  echo "ERROR: Unknown option: $1" >&2; usage; exit 1 ;;
  esac
done

# Auto-load Backend_TourDuLich/.env for any unset password variables
ENV_FILE="${PROJECT_DIR}/.env"
if [[ -f "$ENV_FILE" ]]; then
  read_env_val() {
    local key="$1"
    grep -E "^${key}=" "$ENV_FILE" | tail -n 1 | cut -d'=' -f2- | tr -d '\r' | sed -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//"
  }
  [[ -z "$ROOT_PASSWORD" ]]    && ROOT_PASSWORD="$(read_env_val MYSQL_ROOT_PASSWORD || true)"
  [[ -z "$AUTH_PASSWORD" ]]    && AUTH_PASSWORD="$(read_env_val MYSQL_AUTH_PASSWORD || true)"
  [[ -z "$CATALOG_PASSWORD" ]] && CATALOG_PASSWORD="$(read_env_val MYSQL_CATALOG_PASSWORD || true)"
  [[ -z "$ORDER_PASSWORD" ]]   && ORDER_PASSWORD="$(read_env_val MYSQL_ORDER_PASSWORD || true)"
fi

# Fallback dev defaults for least-privilege users if still unset
AUTH_PASSWORD="${AUTH_PASSWORD:-sgu_auth_dev_pass}"
CATALOG_PASSWORD="${CATALOG_PASSWORD:-sgu_catalog_dev_pass}"
ORDER_PASSWORD="${ORDER_PASSWORD:-sgu_order_dev_pass}"

if [[ "$MODE" != "docker" && "$MODE" != "local" ]]; then
  echo "ERROR: --mode must be 'docker' or 'local' (got '$MODE')" >&2
  exit 1
fi
if [[ "$SOURCE_MODE" != "combined" && "$SOURCE_MODE" != "split" ]]; then
  echo "ERROR: --source must be 'combined' or 'split' (got '$SOURCE_MODE')" >&2
  exit 1
fi

# Helpers to execute MySQL commands
run_mysql_admin() {
  if [[ "$MODE" == "docker" ]]; then
    if [[ -n "$ROOT_PASSWORD" ]]; then
      docker exec -i -e "MYSQL_PWD=${ROOT_PASSWORD}" "$CONTAINER" \
        mysql --default-character-set=utf8mb4 --protocol=tcp -h127.0.0.1 -u"$ROOT_USER" "$@"
    else
      docker exec -i "$CONTAINER" \
        mysql --default-character-set=utf8mb4 --protocol=tcp -h127.0.0.1 -u"$ROOT_USER" "$@"
    fi
  else
    if [[ -n "$ROOT_PASSWORD" ]]; then
      MYSQL_PWD="${ROOT_PASSWORD}" mysql --default-character-set=utf8mb4 --protocol=tcp -h"$HOST" -P"$PORT" -u"$ROOT_USER" "$@"
    else
      mysql --default-character-set=utf8mb4 --protocol=tcp -h"$HOST" -P"$PORT" -u"$ROOT_USER" "$@"
    fi
  fi
}

run_mysql_user() {
  local db_user="$1" db_pass="$2"
  shift 2
  if [[ "$MODE" == "docker" ]]; then
    docker exec -i -e "MYSQL_PWD=${db_pass}" "$CONTAINER" \
      mysql --default-character-set=utf8mb4 --protocol=tcp -h127.0.0.1 -u"$db_user" "$@"
  else
    MYSQL_PWD="${db_pass}" mysql --default-character-set=utf8mb4 --protocol=tcp -h"$HOST" -P"$PORT" -u"$db_user" "$@"
  fi
}

echo "========================================================================"
echo " SGU Tour Du Lịch — Database Import (Mode: ${MODE}, Source: ${SOURCE_MODE})"
echo "========================================================================"

if [[ "$MODE" == "docker" ]]; then
  if ! docker ps --format '{{.Names}}' | grep -Fxq "$CONTAINER"; then
    echo "ERROR: Docker container '${CONTAINER}' is not running." >&2
    exit 1
  fi
  echo "[1/4] Checking MySQL readiness in container '${CONTAINER}'..."
else
  if ! command -v mysql >/dev/null 2>&1; then
    echo "ERROR: 'mysql' client not found in PATH." >&2
    exit 1
  fi
  echo "[1/4] Checking MySQL readiness at ${HOST}:${PORT}..."
fi

ready="false"
for _ in $(seq 1 30); do
  if run_mysql_admin -Nse "SELECT 1" >/dev/null 2>&1; then
    ready="true"
    break
  fi
  sleep 2
done
if [[ "$ready" != "true" ]]; then
  echo "ERROR: MySQL did not respond to connection test." >&2
  exit 1
fi
echo "      MySQL connection OK."

if [[ "$RESET_DB" == "true" ]]; then
  echo "[*]   Resetting schemas (sgu_auth, sgu_catalog, sgu_order)..."
  run_mysql_admin -e "DROP DATABASE IF EXISTS sgu_auth; DROP DATABASE IF EXISTS sgu_catalog; DROP DATABASE IF EXISTS sgu_order;"
fi

echo "[2/4] Importing SQL schema & seed data..."
if [[ "$SOURCE_MODE" == "combined" ]]; then
  SQL_FILE="${SCRIPT_DIR}/sgu_tour_all.sql"
  if [[ ! -f "$SQL_FILE" ]]; then
    echo "ERROR: Master SQL file not found: ${SQL_FILE}" >&2
    exit 1
  fi
  echo "      -> ${SQL_FILE}"
  run_mysql_admin < "$SQL_FILE"
else
  for f in \
    "${SCRIPT_DIR}/consolidated/01_sgu_auth.sql" \
    "${SCRIPT_DIR}/consolidated/02_sgu_catalog.sql" \
    "${SCRIPT_DIR}/consolidated/03_sgu_order.sql"; do
    if [[ ! -f "$f" ]]; then
      echo "ERROR: Consolidated SQL file not found: $f" >&2
      exit 1
    fi
    echo "      -> $f"
    run_mysql_admin < "$f"
  done
fi
echo "      SQL import completed."

if [[ "$SKIP_USERS" != "true" ]]; then
  echo "[3/4] Provisioning least-privilege users (sgu_auth_user, sgu_catalog_user, sgu_order_user)..."
  auth_esc="${AUTH_PASSWORD//\'/\'\'}"
  catalog_esc="${CATALOG_PASSWORD//\'/\'\'}"
  order_esc="${ORDER_PASSWORD//\'/\'\'}"

  run_mysql_admin <<SQL
SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES';

CREATE USER IF NOT EXISTS 'sgu_auth_user'@'%' IDENTIFIED BY '${auth_esc}';
CREATE USER IF NOT EXISTS 'sgu_auth_user'@'localhost' IDENTIFIED BY '${auth_esc}';
ALTER USER 'sgu_auth_user'@'%' IDENTIFIED BY '${auth_esc}';
ALTER USER 'sgu_auth_user'@'localhost' IDENTIFIED BY '${auth_esc}';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'sgu_auth_user'@'%', 'sgu_auth_user'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_auth.* TO 'sgu_auth_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_auth.* TO 'sgu_auth_user'@'localhost';

CREATE USER IF NOT EXISTS 'sgu_catalog_user'@'%' IDENTIFIED BY '${catalog_esc}';
CREATE USER IF NOT EXISTS 'sgu_catalog_user'@'localhost' IDENTIFIED BY '${catalog_esc}';
ALTER USER 'sgu_catalog_user'@'%' IDENTIFIED BY '${catalog_esc}';
ALTER USER 'sgu_catalog_user'@'localhost' IDENTIFIED BY '${catalog_esc}';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'sgu_catalog_user'@'%', 'sgu_catalog_user'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_catalog.* TO 'sgu_catalog_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_catalog.* TO 'sgu_catalog_user'@'localhost';

CREATE USER IF NOT EXISTS 'sgu_order_user'@'%' IDENTIFIED BY '${order_esc}';
CREATE USER IF NOT EXISTS 'sgu_order_user'@'localhost' IDENTIFIED BY '${order_esc}';
ALTER USER 'sgu_order_user'@'%' IDENTIFIED BY '${order_esc}';
ALTER USER 'sgu_order_user'@'localhost' IDENTIFIED BY '${order_esc}';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'sgu_order_user'@'%', 'sgu_order_user'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_order.* TO 'sgu_order_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_order.* TO 'sgu_order_user'@'localhost';

FLUSH PRIVILEGES;
SQL
  echo "      Least-privilege users provisioned."
else
  echo "[3/4] Skipping user provisioning (--skip-users)."
fi

echo "[4/4] Verifying schemas, seed records, and schema isolation..."
AUTH_TABLES="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='sgu_auth' AND table_type='BASE TABLE'")"
CATALOG_TABLES="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='sgu_catalog' AND table_type='BASE TABLE'")"
ORDER_TABLES="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='sgu_order' AND table_type='BASE TABLE'")"
TOTAL_TABLES=$((AUTH_TABLES + CATALOG_TABLES + ORDER_TABLES))

USERS_CNT="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM sgu_auth.users")"
GUIDES_CNT="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM sgu_auth.tour_guide_profile")"
TOURS_CNT="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM sgu_catalog.tour")"
DEPS_CNT="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM sgu_catalog.tour_departure")"
BOOKINGS_CNT="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM sgu_order.booking")"
INVOICES_CNT="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM sgu_order.invoice")"
USER1_INV_CNT="$(run_mysql_admin -Nse "SELECT COUNT(*) FROM sgu_order.invoice WHERE booking_id IN (7, 9, 11) AND status='PAID'")"

echo "------------------------------------------------------------------------"
echo " Verification Summary:"
echo "   Tables : sgu_auth=${AUTH_TABLES} | sgu_catalog=${CATALOG_TABLES} | sgu_order=${ORDER_TABLES} | TOTAL=${TOTAL_TABLES}"
echo "   Seeds  : users=${USERS_CNT}, guides=${GUIDES_CNT}, tours=${TOURS_CNT}, departures=${DEPS_CNT}"
echo "            bookings=${BOOKINGS_CNT}, invoices=${INVOICES_CNT}, user1_demo_invoices(#7,#9,#11)=${USER1_INV_CNT}/3"

if [[ "$SKIP_USERS" != "true" ]]; then
  if run_mysql_user "sgu_order_user" "$ORDER_PASSWORD" -Nse "SELECT COUNT(*) FROM sgu_auth.users" >/dev/null 2>&1; then
    echo "   Isolation: FAIL — sgu_order_user unexpectedly accessed sgu_auth.users!" >&2
    exit 1
  else
    echo "   Isolation: PASS — sgu_order_user denied on sgu_auth.users"
  fi
fi
echo "------------------------------------------------------------------------"
echo "DONE: SGU Tour database imported and verified successfully."
