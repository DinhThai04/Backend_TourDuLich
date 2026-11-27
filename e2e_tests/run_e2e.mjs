#!/usr/bin/env node
import { spawn } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const TESTS_DIR = path.join(__dirname, 'tests');

function parseArgs(argv) {
  let mode = (process.env.E2E_MODE || 'live').trim().toLowerCase();
  let tier = (process.env.E2E_TIER || 'all').trim().toLowerCase();
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg.startsWith('--mode=')) {
      mode = arg.slice('--mode='.length).trim().toLowerCase();
    } else if (arg === '--mode' && i + 1 < argv.length) {
      mode = String(argv[++i]).trim().toLowerCase();
    } else if (arg.startsWith('--tier=')) {
      tier = arg.slice('--tier='.length).trim().toLowerCase();
    } else if (arg === '--tier' && i + 1 < argv.length) {
      tier = String(argv[++i]).trim().toLowerCase();
    } else if (arg === '--help' || arg === '-h') {
      console.log(`Usage: node run_e2e.mjs [--mode=live|mock] [--tier=all|self|1|2|3|4]`);
      process.exit(0);
    } else {
      console.error(`Unknown argument: ${arg}`);
      process.exit(2);
    }
  }
  if (mode !== 'live' && mode !== 'mock') {
    console.error(`Invalid --mode="${mode}". Expected "live" or "mock".`);
    process.exit(2);
  }
  return { mode, tier };
}

function selectTestFiles(tier) {
  const map = {
    self: ['self_test.harness.test.mjs'],
    1: ['tier1_feature_coverage.test.mjs'],
    2: ['tier2_boundary_corner.test.mjs'],
    3: ['tier3_cross_feature.test.mjs'],
    4: ['tier4_real_world.test.mjs'],
    all: [
      'self_test.harness.test.mjs',
      'tier1_feature_coverage.test.mjs',
      'tier2_boundary_corner.test.mjs',
      'tier3_cross_feature.test.mjs',
      'tier4_real_world.test.mjs',
    ],
  };
  if (!map[tier]) {
    console.error(`Invalid --tier="${tier}". Expected all|self|1|2|3|4.`);
    process.exit(2);
  }
  return map[tier].map((f) => path.join(TESTS_DIR, f));
}

const { mode, tier } = parseArgs(process.argv.slice(2));
const files = selectTestFiles(tier);

console.log(`[SGU Tour E2E] Running mode=${mode} tier=${tier} files=${files.length}`);

// Run sequential test files via node --test --test-concurrency=1 so the single Admin session
// is never invalidated by concurrent admin logins, and rate-limit tests execute cleanly last in Tier 2.
const child = spawn(
  process.execPath,
  ['--test', '--test-concurrency=1', ...files],
  {
    stdio: 'inherit',
    env: {
      ...process.env,
      E2E_MODE: mode,
      E2E_TIER: tier,
    },
  },
);

child.on('exit', (code, signal) => {
  if (signal) {
    console.error(`[SGU Tour E2E] Terminated by signal ${signal}`);
    process.exit(1);
  }
  if (code === 0) {
    console.log(`[SGU Tour E2E] PASSED (mode=${mode}, tier=${tier})`);
  } else {
    console.error(`[SGU Tour E2E] FAILED with exit code ${code} (mode=${mode}, tier=${tier})`);
  }
  process.exit(code ?? 1);
});
