import http from 'http';

const HOST = process.env.PERF_HOST || '127.0.0.1';
const PORT = Number(process.env.PERF_PORT || 80);

function pct(sorted, p) {
  if (!sorted.length) return 0;
  return sorted[Math.min(sorted.length - 1, Math.floor((p / 100) * sorted.length))];
}

function postJson(reqPath, payload) {
  return new Promise((resolve) => {
    const body = JSON.stringify(payload);
    const t0 = process.hrtime.bigint();
    const r = http.request(
      {
        host: HOST,
        port: PORT,
        path: reqPath,
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Content-Length': Buffer.byteLength(body),
        },
        timeout: 15000,
      },
      (res) => {
        res.on('data', () => {});
        res.on('end', () => resolve({ status: res.statusCode || 0, ms: Number(process.hrtime.bigint() - t0) / 1e6 }));
      }
    );
    r.on('error', () => resolve({ status: 0, ms: Number(process.hrtime.bigint() - t0) / 1e6 }));
    r.write(body);
    r.end();
  });
}

(async () => {
  const email = process.env.PERF_USER_EMAIL || 'user1@gmail.com';
  const password = process.env.PERF_USER_PASSWORD || 'user12345';

  // Fire 30 simultaneous login requests from 1 IP to measure both BCrypt CPU saturation & LoginRateLimitFilter (20/min/IP)
  const t0 = Date.now();
  const res = await Promise.all(
    Array.from({ length: 30 }, () => postJson('/api/v1/auth/users/login', { email, password }))
  );
  const elapsedMs = Date.now() - t0;

  const ok = res.filter((x) => x.status === 200).map((x) => x.ms).sort((a, b) => a - b);
  const rateLimited = res.filter((x) => x.status === 429).map((x) => x.ms).sort((a, b) => a - b);
  const others = res.filter((x) => x.status !== 200 && x.status !== 429).map((x) => x.status);

  const avg = (arr) => (arr.length ? Number((arr.reduce((a, b) => a + b, 0) / arr.length).toFixed(1)) : 0);

  console.log(
    JSON.stringify(
      {
        concurrentLoginRequests: 30,
        totalElapsedMs: elapsedMs,
        http200_bcryptVerified: ok.length,
        http429_rateLimited: rateLimited.length,
        otherStatuses: others,
        bcryptAuthAvgMs: avg(ok),
        bcryptAuthP95Ms: ok.length ? Number(pct(ok, 95).toFixed(1)) : 0,
        rateLimitRejectAvgMs: avg(rateLimited),
      },
      null,
      2
    )
  );
})();
