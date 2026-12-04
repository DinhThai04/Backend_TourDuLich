import http from 'http';
import { execSync } from 'child_process';

const HOST = process.env.PERF_HOST || '127.0.0.1';
const PORT = Number(process.env.PERF_PORT || 80);
const DURATION_SEC = Number(process.env.PERF_STAGE_SEC || 10);
const STAGES = (process.env.PERF_STAGES || '20,50,100,200,400,600,800,1200')
  .split(',')
  .map((s) => Number(s.trim()))
  .filter((n) => Number.isFinite(n) && n > 0);

const SEARCH_KEYWORDS = ['', 'Ha Noi', 'Da Nang', 'Phu Quoc', 'Sapa', 'Nha Trang', 'Da Lat'];

function percentile(sorted, p) {
  if (!sorted.length) return 0;
  const idx = Math.min(sorted.length - 1, Math.floor((p / 100) * sorted.length));
  return sorted[idx];
}

function summarizeLatencies(arr) {
  if (!arr.length) return { count: 0, avgMs: 0, p50Ms: 0, p95Ms: 0, p99Ms: 0 };
  const s = [...arr].sort((a, b) => a - b);
  const avg = s.reduce((a, b) => a + b, 0) / s.length;
  return {
    count: s.length,
    avgMs: Number(avg.toFixed(1)),
    p50Ms: Number(percentile(s, 50).toFixed(1)),
    p95Ms: Number(percentile(s, 95).toFixed(1)),
    p99Ms: Number(percentile(s, 99).toFixed(1)),
  };
}

function sendRequest(agent, reqPath, headers = {}) {
  return new Promise((resolve) => {
    const start = process.hrtime.bigint();
    const req = http.request(
      { host: HOST, port: PORT, path: reqPath, method: 'GET', headers, agent, timeout: 10000 },
      (res) => {
        res.on('data', () => {});
        res.on('end', () => {
          const ms = Number(process.hrtime.bigint() - start) / 1e6;
          resolve({ status: res.statusCode || 0, ms });
        });
      }
    );
    req.on('timeout', () => {
      req.destroy();
      resolve({ status: 408, ms: Number(process.hrtime.bigint() - start) / 1e6 });
    });
    req.on('error', () => {
      resolve({ status: 0, ms: Number(process.hrtime.bigint() - start) / 1e6 });
    });
    req.end();
  });
}

function captureDockerStats() {
  try {
    const out = execSync(
      'docker stats --no-stream --format "{{.Name}}|{{.CPUPerc}}|{{.MemUsage}}"',
      { encoding: 'utf8', timeout: 8000 }
    );
    const interesting = out
      .trim()
      .split('\n')
      .map((line) => {
        const [name, cpu, mem] = line.split('|');
        return { name, cpu, mem: mem?.split('/')[0]?.trim() };
      })
      .filter((x) => /frontend|api_gateway|catalog|auth|order|mysql|redis/.test(x.name));
    return interesting;
  } catch {
    return [];
  }
}

async function fetchAuthToken() {
  const email = process.env.PERF_USER_EMAIL || 'user1@gmail.com';
  const password = process.env.PERF_USER_PASSWORD || 'user12345';
  const res = await fetch(`http://${HOST}:${PORT}/api/v1/auth/users/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email, password }),
  });
  const json = await res.json();
  if (!res.ok || json.code !== 1000 || !json.result?.token) {
    throw new Error(`Login failed (${res.status}): ${JSON.stringify(json)}`);
  }
  return json.result.token;
}

function pickWorkload(idx, token) {
  const r = idx % 100;
  if (r < 50) {
    const kw = encodeURIComponent(SEARCH_KEYWORDS[idx % SEARCH_KEYWORDS.length]);
    return { bucket: 'search', path: `/api/v1/search/tours/search?q=${kw}&page=0&size=10`, headers: {} };
  }
  if (r < 85) {
    const tid = (idx % 15) + 1;
    return { bucket: 'detail', path: `/api/v1/tour/tours/${tid}`, headers: {} };
  }
  if (r < 95) {
    return { bucket: 'auth', path: '/api/v1/auth/users/3', headers: { Authorization: `Bearer ${token}` } };
  }
  return { bucket: 'order', path: '/api/v1/booking/book/history', headers: { Authorization: `Bearer ${token}` } };
}

async function runStage(concurrency, durationSec, token) {
  const agent = new http.Agent({ keepAlive: true, maxSockets: Math.min(concurrency, 400) });
  const allLatencies = [];
  const buckets = { search: [], detail: [], auth: [], order: [] };
  const codes = {};
  let dockerStats = [];

  const endAt = Date.now() + durationSec * 1000;
  const midAt = Date.now() + Math.floor(durationSec * 650);
  const t0 = Date.now();

  let statsCaptured = false;
  const statsTimer = setTimeout(() => {
    if (concurrency >= 100) {
      dockerStats = captureDockerStats();
    }
    statsCaptured = true;
  }, Math.max(1000, midAt - Date.now()));

  await Promise.all(
    Array.from({ length: concurrency }, async (_, workerId) => {
      let step = workerId;
      while (Date.now() < endAt) {
        const w = pickWorkload(step++, token);
        const res = await sendRequest(agent, w.path, w.headers);
        allLatencies.push(res.ms);
        buckets[w.bucket].push(res.ms);
        codes[res.status] = (codes[res.status] || 0) + 1;
      }
    })
  );

  clearTimeout(statsTimer);
  if (!statsCaptured && concurrency >= 100) {
    dockerStats = captureDockerStats();
  }

  const elapsedSec = (Date.now() - t0) / 1000;
  agent.destroy();

  const total = allLatencies.length;
  const ok2xx = Object.entries(codes)
    .filter(([k]) => Number(k) >= 200 && Number(k) < 300)
    .reduce((s, [, v]) => s + v, 0);
  const err4xx = Object.entries(codes)
    .filter(([k]) => Number(k) >= 400 && Number(k) < 500)
    .reduce((s, [, v]) => s + v, 0);
  const err5xx = Object.entries(codes)
    .filter(([k]) => Number(k) >= 500)
    .reduce((s, [, v]) => s + v, 0);
  const errConn = (codes[0] || 0) + (codes[408] || 0);
  const errorCount = total - ok2xx;
  const errorRatePct = total ? Number(((100 * errorCount) / total).toFixed(2)) : 0;

  const summary = summarizeLatencies(allLatencies);
  const slaPass = summary.p95Ms <= 500 && errorRatePct < 1;
  const breakingPoint = summary.p95Ms > 1000 || errorRatePct >= 1;

  return {
    vus: concurrency,
    durationSec: Number(elapsedSec.toFixed(2)),
    total,
    rps: Math.round(total / elapsedSec),
    ok2xx,
    err4xx,
    err5xx,
    errConn,
    errorRatePct,
    ...summary,
    slaPass,
    breakingPoint,
    statusCodes: codes,
    endpoints: {
      search: summarizeLatencies(buckets.search),
      detail: summarizeLatencies(buckets.detail),
      auth: summarizeLatencies(buckets.auth),
      order: summarizeLatencies(buckets.order),
    },
    dockerStats,
  };
}

(async () => {
  console.error(`Logging in once via http://${HOST}:${PORT}...`);
  const token = await fetchAuthToken();

  // Warm up all 4 endpoint buckets once before measuring
  const warm = new http.Agent({ keepAlive: true, maxSockets: 10 });
  for (let i = 0; i < 20; i++) {
    const w = pickWorkload(i, token);
    await sendRequest(warm, w.path, w.headers);
  }
  warm.destroy();

  const results = [];
  let brokeCount = 0;
  for (const vus of STAGES) {
    console.error(`[STAGE] ${vus} VUs for ${DURATION_SEC}s via ${HOST}:${PORT}...`);
    const res = await runStage(vus, DURATION_SEC, token);
    results.push(res);
    console.log(JSON.stringify(res));
    if (res.breakingPoint) brokeCount++;
    // Run one extra stage past the first breaking point so saturation curve is unmistakable, then stop cleanly
    if (brokeCount >= 2) {
      console.error('Breaking point confirmed across 2 consecutive stages; stopping ramp.');
      break;
    }
    await new Promise((r) => setTimeout(r, 2000));
  }

  const maxSla = [...results].reverse().find((r) => r.slaPass);
  const firstBreak = results.find((r) => r.breakingPoint);
  console.error('\n=== SUMMARY ===');
  console.error('Max SLA Stage (P95<=500ms & Err<1%):', maxSla ? `${maxSla.vus} VUs (${maxSla.rps} req/s, P95=${maxSla.p95Ms}ms)` : 'None');
  console.error('First Breaking Point (P95>1000ms or Err>=1%):', firstBreak ? `${firstBreak.vus} VUs (${firstBreak.rps} req/s, P95=${firstBreak.p95Ms}ms, Err=${firstBreak.errorRatePct}%)` : 'Not reached');
})();
