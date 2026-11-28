#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
work=$(mktemp -d)
project="sgu-m5-${work##*.}"
project=${project,,}
fixture="$work/fixture.env"
rate_container="$project-rate-gateway"
logs=${M5_LOG_DIR:-"$work/results"}
mkdir -p "$logs"
logs=$(cd "$logs" && pwd)
umask 077

for key in MYSQL_ROOT_PASSWORD MYSQL_AUTH_PASSWORD MYSQL_CATALOG_PASSWORD MYSQL_ORDER_PASSWORD \
  RABBITMQ_PASSWORD REDIS_PASSWORD JWT_SIGNER_KEY AUTH_INTERNAL_KEY BOOKING_INTERNAL_KEY \
  PAYMENT_INTERNAL_KEY INVOICE_INTERNAL_KEY TOUR_INTERNAL_KEY PRICING_INTERNAL_KEY FILE_INTERNAL_KEY \
  NOTIFICATION_INTERNAL_KEY REPORTING_INTERNAL_KEY CATALOG_INTERNAL_KEY MAIL_INTERNAL_API_KEY VNPAY_HASH_SECRET; do
  printf '%s=%s\n' "$key" "$(openssl rand -hex 32)"
done > "$fixture"
printf '%s\n' VNPAY_TMN_CODE=M5DEMO01 >> "$fixture"

set -a
source "$fixture"
set +a
export CONSOLIDATED_GATEWAY_PORT=${M5_GATEWAY_PORT:-19888}
export CONSOLIDATED_FRONTEND_PORT=${M5_FRONTEND_PORT:-19080}
rate_port=${M5_RATE_GATEWAY_PORT:-19889}
export GATEWAY_URL="http://127.0.0.1:$CONSOLIDATED_GATEWAY_PORT"
export FRONTEND_URL="http://127.0.0.1:$CONSOLIDATED_FRONTEND_PORT"
export SOCKET_URL="$FRONTEND_URL"
export E2E_RATE_LIMIT_GATEWAY_URL="http://127.0.0.1:$rate_port"
export E2E_ENV_FILE="$fixture" E2E_ISOLATED_FIXTURE=true
export FRONTEND_ENABLED=true
export PUBLIC_BASE_URL="$FRONTEND_URL"
export SOCKET_ALLOWED_ORIGINS="$FRONTEND_URL"
export CORS_ALLOWED_ORIGINS="$FRONTEND_URL"
export ADMIN_EMAIL=admin@example.com ADMIN_PASSWORD=admin123
export AI_ENABLED=false MAIL_ENABLED=false
export GOOGLE_CLIENT_ID= GROQ_API_KEY= CLOUDINARY_CLOUD_NAME= CLOUDINARY_API_KEY= CLOUDINARY_API_SECRET=
export MAIL_SMTP_USERNAME= MAIL_SMTP_PASSWORD= MOMO_PARTNER_CODE= MOMO_ACCESS_KEY= MOMO_SECRET_KEY=
export AI_LIVE_ENABLED=false MOMO_LIVE_ENABLED=false CLOUDINARY_LIVE_ENABLED=false GOOGLE_LIVE_ID_TOKEN=

compose=(docker compose --env-file "$fixture" -f compose.consolidated.yml -p "$project")
cleanup() {
  docker rm -f "$rate_container" >/dev/null 2>&1 || true
  "${compose[@]}" down -v > "$logs/cleanup.log" 2>&1 || true
  rm -f "$fixture"
  printf 'M5 logs: %s\n' "$logs"
}
trap cleanup EXIT

"${compose[@]}" up --build -d --wait > "$logs/compose.log" 2>&1
"${compose[@]}" ps > "$logs/services.txt"
"${compose[@]}" run -d --no-deps --name "$rate_container" -p "127.0.0.1:$rate_port:8888" api_gateway >> "$logs/compose.log"

for attempt in {1..45}; do
  if curl -fsS "$E2E_RATE_LIMIT_GATEWAY_URL/api/v1/ai/policies" >/dev/null 2>&1; then
    break
  fi
  if [[ $attempt == 45 ]]; then
    docker logs "$rate_container" > "$logs/rate-gateway.log" 2>&1
    exit 1
  fi
  sleep 1
done

node e2e_tests/run_e2e.mjs --mode=live "$@" | tee "$logs/e2e-live.tap"
