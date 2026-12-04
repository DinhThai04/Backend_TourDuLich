import http from 'http';
import { execSync } from 'child_process';
import fs from 'fs';
import path from 'path';

const HOST = process.env.PERF_HOST || '127.0.0.1';
const PORT = Number(process.env.PERF_PORT || 80);

function readRedisPassword() {
  if (process.env.REDIS_PASSWORD) return process.env.REDIS_PASSWORD;
  try {
    const envPath = path.resolve(process.cwd(), '.env');
    const txt = fs.readFileSync(envPath, 'utf8');
    const line = txt.split('\n').find((l) => l.startsWith('REDIS_PASSWORD='));
    return line ? line.split('=', 2)[1].trim() : '';
  } catch {
    return '';
  }
}

function flushRedis(password) {
  const cmd = password
    ? `docker exec sgu-tour-redis-1 redis-cli -a "${password}" FLUSHALL`
    : 'docker exec sgu-tour-redis-1 redis-cli FLUSHALL';
  execSync(cmd, { stdio: 'ignore' });
}

function pct(sorted, p) {
  if (!sorted.length) return 0;
  return sorted[Math.min(sorted.length - 1, Math.floor((p / 100) * sorted.length))];
}

function req(agent, reqPath) {
  return new Promise((resolve) => {
    const t0 = process.hrtime.bigint();
    const r = http.request(
      { host: HOST, port: PORT, path: reqPath, method: 'GET', agent, timeout: 10000 },
      (res) => {
        res.on('data', () => {});
        res.on('end', () => resolve({ status: res.statusCode || 0, ms: Number(process.hrtime.bigint() - t0) / 1e6 }));
      }
    );
    r.on('error', () => resolve({ status: 0, ms: Number(process.hrtime.bigint() - t0) / 1e6 }));
    r.end();
  });
}

(async () => {
  const redisPw = readRedisPassword();
  const agent = new http.Agent({ keepAlive: true, maxSockets: 60 });

  const keywords = ['Ha Noi', 'Da Nang', 'Phu Quoc', 'Sapa', 'Nha Trang', 'Da Lat', 'Hue', 'Ninh Binh', 'Ha Long', 'Moc Chau', 'Mien Trung', 'Tay Bac', 'Dong Bac', 'Bien', 'Nui'];
  const priceBuckets = ['', 'under5', '5to10', '10to20', 'over20'];

  // Build 600 genuinely distinct (q, basePrice, departureDate) permutations so EVERY Cold Miss query hits MySQL!
  const missQueries = [];
  for (let i = 0; i < 600; i++) {
    const kw = encodeURIComponent(keywords[i % keywords.length]);
    const bp = priceBuckets[Math.floor(i / keywords.length) % priceBuckets.length];
    const dayOffset = Math.floor(i / (keywords.length * priceBuckets.length));
    const dateStr = `2026-12-${String((dayOffset % 28) + 1).padStart(2, '0')}`;
    missQueries.push(`/api/v1/search/tours/search?q=${kw}&basePrice=${bp}&departureDate=${dateStr}&page=0&size=10`);
  }

  // 1. Cold Cache Misses (1 VU sequential): Flush Redis once and query 40 distinct filter permutations
  console.error('Flushing Redis for Cold Cache Miss test (1 VU)...');
  flushRedis(redisPw);
  const missLatencies = [];
  const tMiss0 = Date.now();
  for (let i = 0; i < 40; i++) {
    const r = await req(agent, missQueries[i]);
    if (r.status === 200) missLatencies.push(r.ms);
  }
  const missTotalSec = (Date.now() - tMiss0) / 1000;
  missLatencies.sort((a, b) => a - b);

  // 2. Warm Cache Hits (1 VU sequential on exact same 40 queries — now cached in Redis)
  const hitSeqLatencies = [];
  const tHitSeq0 = Date.now();
  for (let i = 0; i < 40; i++) {
    const r = await req(agent, missQueries[i]);
    if (r.status === 200) hitSeqLatencies.push(r.ms);
  }
  const hitSeqTotalSec = (Date.now() - tHitSeq0) / 1000;
  hitSeqLatencies.sort((a, b) => a - b);

  // 3. Concurrent Cache Miss (20 VUs querying unique uncached permutations -> MySQL FULLTEXT under concurrency)
  console.error('Flushing Redis for 20-VU Concurrent Cache Miss test...');
  flushRedis(redisPw);
  const miss20Latencies = [];
  const tMiss20 = Date.now();
  // Query up to 500 distinct uncached filter keys with 20 workers
  let nextIdx = 40;
  await Promise.all(
    Array.from({ length: 20 }, async () => {
      while (true) {
        const idx = nextIdx++;
        if (idx >= missQueries.length) break;
        const r = await req(agent, missQueries[idx]);
        if (r.status === 200) miss20Latencies.push(r.ms);
      }
    })
  );
  const miss20Sec = (Date.now() - tMiss20) / 1000;
  miss20Latencies.sort((a, b) => a - b);

  // 4. Warm Cache Hits under 20 concurrent VUs for 5s (hitting cached 40 queries)
  const hit20Latencies = [];
  const tHit20 = Date.now();
  const endHit20 = tHit20 + 5000;
  await Promise.all(
    Array.from({ length: 20 }, async (_, wid) => {
      let i = wid;
      while (Date.now() < endHit20) {
        const r = await req(agent, missQueries[i % 40]);
        if (r.status === 200) hit20Latencies.push(r.ms);
        i++;
      }
    })
  );
  const hit20Sec = (Date.now() - tHit20) / 1000;
  hit20Latencies.sort((a, b) => a - b);

  // 5. Warm Cache Hits under 50 concurrent VUs for 6s
  const hit50Latencies = [];
  const tHit50 = Date.now();
  const end50 = tHit50 + 6000;
  await Promise.all(
    Array.from({ length: 50 }, async (_, wid) => {
      let i = wid;
      while (Date.now() < end50) {
        const r = await req(agent, missQueries[i % 40]);
        if (r.status === 200) hit50Latencies.push(r.ms);
        i++;
      }
    })
  );
  const hit50Sec = (Date.now() - tHit50) / 1000;
  hit50Latencies.sort((a, b) => a - b);
  agent.destroy();

  const stats = (arr, sec) => {
    const avg = arr.reduce((a, b) => a + b, 0) / arr.length;
    return {
      count: arr.length,
      rps: Math.round(arr.length / sec),
      avgMs: Number(avg.toFixed(2)),
      p50Ms: Number(pct(arr, 50).toFixed(2)),
      p95Ms: Number(pct(arr, 95).toFixed(2)),
    };
  };

  const cold = stats(missLatencies, missTotalSec);
  const warmSeq = stats(hitSeqLatencies, hitSeqTotalSec);
  const cold20 = stats(miss20Latencies, miss20Sec);
  const warm20 = stats(hit20Latencies, hit20Sec);
  const warm50 = stats(hit50Latencies, hit50Sec);

  console.log(
    JSON.stringify(
      {
        coldCacheMiss_1VU: cold,
        warmCacheHit_1VU: warmSeq,
        coldCacheMiss_20VUs: cold20,
        warmCacheHit_20VUs: warm20,
        warmCacheHit_50VUs: warm50,
        speedupAvg_1VU: Number((cold.avgMs / warmSeq.avgMs).toFixed(2)),
        speedupRps_20VUs: Number((warm20.rps / cold20.rps).toFixed(2)),
        speedupP95_20VUs: Number((cold20.p95Ms / warm20.p95Ms).toFixed(2)),
      },
      null,
      2
    )
  );
})();
