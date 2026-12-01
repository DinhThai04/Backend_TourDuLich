import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
export const E2E_ROOT = path.resolve(__dirname, '..');
export const BACKEND_ROOT = path.resolve(E2E_ROOT, '..');

function parseDotEnvFile(filePath) {
  if (!fs.existsSync(filePath)) return {};
  const result = {};
  const lines = fs.readFileSync(filePath, 'utf8').split(/\r?\n/);
  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const eqIdx = line.indexOf('=');
    if (eqIdx <= 0) continue;
    const key = line.slice(0, eqIdx).trim();
    let value = line.slice(eqIdx + 1).trim();
    if (
      (value.startsWith('"') && value.endsWith('"')) ||
      (value.startsWith("'") && value.endsWith("'"))
    ) {
      value = value.slice(1, -1);
    }
    if (key) result[key] = value;
  }
  return result;
}

export function loadEnvFiles() {
  if (process.env.E2E_ENV_FILE) return parseDotEnvFile(process.env.E2E_ENV_FILE);
  const candidates = [
    path.join(BACKEND_ROOT, '.env.microservice'),
    path.join(BACKEND_ROOT, '.env'),
    path.join(E2E_ROOT, '.env'),
  ];
  const merged = {};
  for (const filePath of candidates) {
    Object.assign(merged, parseDotEnvFile(filePath));
  }
  return merged;
}

let cachedMockHandle = null;

export function loadConfig() {
  const fileEnv = loadEnvFiles();
  const get = (key, fallback = undefined) => {
    if (process.env[key] !== undefined && process.env[key] !== '') {
      return process.env[key];
    }
    if (fileEnv[key] !== undefined && fileEnv[key] !== '') {
      return fileEnv[key];
    }
    return fallback;
  };

  const mode = (get('E2E_MODE', 'live') || 'live').toLowerCase();
  if (mode !== 'live' && mode !== 'mock') {
    throw new Error(`Unsupported E2E_MODE="${mode}". Expected "live" or "mock".`);
  }

  const rawGatewayUrl = get('GATEWAY_URL') || get('BASE_URL') || 'http://localhost:8888';
  const baseUrl = rawGatewayUrl.replace(/\/+$/, '');
  const gatewayUrl = baseUrl;
  const frontendEnabled = get('FRONTEND_ENABLED', 'true').toLowerCase() !== 'false';
  const frontendUrl = get('FRONTEND_URL', 'http://localhost:80').replace(/\/+$/, '');
  const socketUrl = get('SOCKET_URL', frontendUrl).replace(/\/+$/, '');

  return {
    mode,
    isolatedFixture: process.env.E2E_ISOLATED_FIXTURE === "true",
    baseUrl,
    gatewayUrl,
    frontendUrl,
    socketUrl,
    frontendEnabled,
    rateLimitGatewayUrl: get('E2E_RATE_LIMIT_GATEWAY_URL', '').replace(/\/+$/, ''),
    adminEmail: get('ADMIN_EMAIL', 'admin@example.com'),
    adminPassword: get('ADMIN_PASSWORD', 'admin123'),
    vnpayTmnCode: get('VNPAY_TMN_CODE', mode === 'mock' ? 'MOCKTMN1' : ''),
    vnpayHashSecret: get('VNPAY_HASH_SECRET', mode === 'mock' ? 'mock_vnpay_hash_secret_key_for_e2e_tests_123456' : ''),
    mailInternalApiKey: get(
      'MAIL_INTERNAL_API_KEY',
      mode === 'mock' ? 'mock-mail-internal-api-key-32-chars-minimum' : '',
    ),
    aiLiveEnabled: get('AI_LIVE_ENABLED', 'false').toLowerCase() === 'true',
    googleLiveIdToken: get('GOOGLE_LIVE_ID_TOKEN', ''),
    momoLiveEnabled: get('MOMO_LIVE_ENABLED', 'false').toLowerCase() === 'true',
    cloudinaryLiveEnabled: get('CLOUDINARY_LIVE_ENABLED', 'false').toLowerCase() === 'true',
    jwtSignerKey: get('JWT_SIGNER_KEY', mode === 'mock' ? 'mock-jwt-signer-key-64-bytes-minimum-for-hs256-e2e-verification-123456' : ''),
    requestTimeoutMs: Number(get('E2E_TIMEOUT_MS', '30000')),
  };
}

/**
 * Resolves the active runtime configuration.
 * In `mock` mode, dynamically imports `./mock_gateway.mjs` (never imported in `live` mode)
 * and starts an isolated in-process HTTP + WebSocket server once per process.
 */
export async function resolveRuntimeConfig() {
  const cfg = loadConfig();
  if (cfg.mode !== 'mock') {
    return cfg;
  }
  if (!cachedMockHandle) {
    const { startMockGateway } = await import('./mock_gateway.mjs');
    cachedMockHandle = await startMockGateway({
      adminEmail: cfg.adminEmail,
      adminPassword: cfg.adminPassword,
      vnpayTmnCode: cfg.vnpayTmnCode,
      vnpayHashSecret: cfg.vnpayHashSecret,
      mailInternalApiKey: cfg.mailInternalApiKey,
      jwtSignerKey: cfg.jwtSignerKey,
    });
  }
  return {
    ...cfg,
    baseUrl: cachedMockHandle.baseUrl,
    gatewayUrl: cachedMockHandle.baseUrl,
    frontendUrl: cachedMockHandle.frontendUrl,
    socketUrl: cachedMockHandle.socketUrl,
    mockHandle: cachedMockHandle,
  };
}

export async function withIsolatedRateLimitGateway(config, run) {
  if (config.mode === 'live') {
    if (!config.rateLimitGatewayUrl || config.rateLimitGatewayUrl === config.gatewayUrl
        || config.rateLimitGatewayUrl === config.frontendUrl) {
      throw new Error('Live rate-limit tests need a dedicated direct Gateway (E2E_RATE_LIMIT_GATEWAY_URL).');
    }
    return run({ ...config, baseUrl: config.rateLimitGatewayUrl, gatewayUrl: config.rateLimitGatewayUrl });
  }
  const { startMockGateway } = await import('./mock_gateway.mjs');
  const gateway = await startMockGateway();
  try {
    return await run({ ...config, baseUrl: gateway.baseUrl, gatewayUrl: gateway.baseUrl });
  } finally {
    await gateway.close();
  }
}

export async function shutdownMockRuntime() {
  if (cachedMockHandle) {
    await cachedMockHandle.close();
    cachedMockHandle = null;
  }
}
