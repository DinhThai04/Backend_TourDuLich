# SGU Tour Opaque-Box E2E Test Suite

Zero-dependency **Node.js 22 (`node --test`)** opaque-box E2E test suite verifying the SGU Tour 5-Service architecture through `api-gateway` (`:8888`), `Frontend_TourDuLich` Nginx proxy (`:80`), and Socket.IO (`/socket.io/` -> `auth-service:8099`).

## Structure
- `run_e2e.sh` — Executable POSIX wrapper forwarding CLI flags (`--mode=live|mock`, `--tier=all|self|1|2|3|4`) and env vars to `run_e2e.mjs`.
- `run_e2e.mjs` — Unified CLI runner (`--mode=live|mock`, `--tier=all|self|1|2|3|4`, honoring `E2E_MODE` and `E2E_TIER`).
- `lib/config.mjs` — Environment & `.env.microservice` / `.env` loader (`mock_gateway.mjs` is dynamically imported ONLY when `E2E_MODE=mock`).
- `lib/http_client.mjs` — Native `fetch` + `FormData` client, `ApiResponse` (`code === 1000`) & non-envelope/multipart/binary helpers, domain helpers (Auth/RBAC, Files/Advice, Booking Changes/Pickup, Reconciliation/Invoices/Deliveries/Operations), `X-Request-ID` UUID verifier, HS256 JWT claim decoder, single-session Admin token cache.
- `lib/vnpay_signer.mjs` — Exact `TreeMap` UTF-8 URL-encoded `HmacSHA512` VNPay callback signer matching `VnPaySignature.java`.
- `lib/socketio_client.mjs` — Zero-dependency Engine.IO v4 / Socket.IO v4 client over Node 22 native `WebSocket`.
- `lib/fixtures.mjs` — Per-run unique DTO-compliant fixture generators (`RegisterRequest`, `vietnamAddress.json` addresses, underage guardian fields, minimal JPEG/PNG buffers, RBAC payloads).
- `lib/mock_gateway.mjs` — Isolated offline mock Gateway + Nginx + RFC 6455 Socket.IO server used exclusively in `E2E_MODE=mock`.
- `tests/_helpers.mjs` — Shared flow helpers (`eventually`, customer/guide/tour/booking setup, `findPastDueOpenDeparture`, `completePastDueDepartureEndToEnd`).
- `tests/self_test.harness.test.mjs` — 15 unit self-tests for signer, JWT decoder, Socket.IO codec, fixtures, env normalization, CLI runner, and live-mode isolation.
- `tests/tier1_feature_coverage.test.mjs` — 83 isolated happy-path tests across all 6 feature areas.
- `tests/tier2_boundary_corner.test.mjs` — 89 boundary, negative, security, and isolated rate-limit tests across all 6 feature areas.
- `tests/tier3_cross_feature.test.mjs` — 16 cross-feature pairwise integration flows.
- `tests/tier4_real_world.test.mjs` — 8 end-to-end real-world application scenarios through Gateway and Nginx `:80`.

## Environment Variables
Reads explicit environment variables first, falling back to `Backend_TourDuLich/.env.microservice` / `.env`:
- `E2E_MODE`: `live` (default) or `mock`
- `E2E_RATE_LIMIT_GATEWAY_URL`: dedicated direct Gateway address for the live rate-limit cases. Use a fresh fixture Gateway with the default limits (5 registrations and 6 chats per minute). Mock mode starts a new listener for each case.
- `E2E_TIER`: `all` (default), `self`, `1`, `2`, `3`, or `4` (CLI `--tier=` overrides)
- `GATEWAY_URL`: API Gateway base URL (takes precedence over `BASE_URL`; default `http://localhost:8888`)
- `BASE_URL`: Fallback API Gateway base URL (default `http://localhost:8888`)
- `FRONTEND_URL`: Frontend Nginx URL (default `http://localhost:80`)
- `SOCKET_URL`: Socket.IO endpoint URL (defaults to `FRONTEND_URL`)
- `FRONTEND_ENABLED`: `true` (default) or `false` (for Gateway-only runs without Frontend Nginx)
- `ADMIN_EMAIL` / `ADMIN_PASSWORD`: defaults `admin@example.com` / `admin123`
- `VNPAY_TMN_CODE`, `VNPAY_HASH_SECRET`, `MAIL_INTERNAL_API_KEY`
- Optional live provider flags: `AI_LIVE_ENABLED`, `GOOGLE_LIVE_ID_TOKEN`, `MOMO_LIVE_ENABLED`, `CLOUDINARY_LIVE_ENABLED`

## Running

### Offline Mock Self-Test Mode (no Docker required)
```bash
./run_e2e.sh --mode=mock --tier=self
./run_e2e.sh --mode=mock --tier=all
# or via Node directly:
node /home/agent/workspace/Project/Backend_TourDuLich/e2e_tests/run_e2e.mjs --mode=mock
```

### Live Docker Mode (5-Service Stack + Frontend Nginx `:80`)
```bash
GATEWAY_URL=http://localhost:8888 FRONTEND_URL=http://localhost:80 \
  E2E_RATE_LIMIT_GATEWAY_URL=http://localhost:18888 \
  /home/agent/workspace/Project/Backend_TourDuLich/e2e_tests/run_e2e.sh --mode=live --tier=all
```
