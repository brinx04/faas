// Correctness and latency. A job counts as correct only if it is COMPLETED and
// its output is exactly the unique text that job printed.
//   node bench/load.mjs [runs=3] [secondsPerLevel=5]
import { buildLegacy, startLegacy, program, sleep, percentile, environment } from "./lib.mjs";

const RUNS = Number(process.argv[2] ?? 3);
const SECONDS = Number(process.argv[3] ?? 5);
const LEVELS = [1, 10, 50, 100];
const STRAGGLER_MS = 15_000; // a job not finished by then is reported as neverSeen
const WARM_UP_JOBS = 20;
const POLL_MS = 20;
let serial = 0;

async function drive(server, { clients, more }) {
  const waiting = new Map();
  const results = [];
  let pollErrors = 0, polling = true, lastFinish = 0;

  const poller = (async () => {
    while (polling) {
      try {
        const done = await server.finished();
        const now = performance.now();
        for (const [id, w] of waiting) {
          const job = done.get(id);
          if (!job) continue;
          waiting.delete(id);
          lastFinish = now;
          results.push({ id, job, expected: w.expected, ms: now - w.start });
          w.resolve();
        }
      } catch { pollErrors++; }
      await sleep(POLL_MS);
    }
  })();

  const started = performance.now();
  let submitted = 0;
  await Promise.all(Array.from({ length: clients }, async () => {
    while (more(submitted, performance.now() - started)) {
      submitted++;
      const text = `job-${++serial}`;
      const start = performance.now();
      const id = await server.submit(program(`System.out.println("${text}");`), 30);
      await Promise.race([
        new Promise((resolve) => waiting.set(id, { start, expected: `${text}\n`, resolve })),
        sleep(STRAGGLER_MS),
      ]);
    }
  }));
  const wallMs = lastFinish - started;
  polling = false;
  await poller;

  // Judge correctness from the final state: the original server marks a job
  // COMPLETED slightly before it stores the output. That delay is not counted as wrong.
  // Its job list can also fail for good once its map is corrupted; then the job is
  // judged as it looked when it was first seen finished.
  let final = null, finalReadErrors = 0;
  while (!final && finalReadErrors < 10) {
    await sleep(500);
    try { final = await server.finished(); } catch { finalReadErrors++; }
  }
  for (const r of results) {
    const job = final?.get(r.id) ?? r.job;
    r.correct = job.status === "COMPLETED" && job.output === r.expected;
    r.execMs = job.executionTimeMs;
  }

  const ms = results.map((r) => r.ms);
  return { submitted, finished: results.length, correct: results.filter((r) => r.correct).length,
    neverSeen: waiting.size, jobsPerMin: Math.round(results.length / wallMs * 60_000),
    p50: percentile(ms, 50), p95: percentile(ms, 95),
    serverExecP50: percentile(results.map((r) => r.execMs), 50), pollErrors, finalReadErrors,
    refusedThenRetried: server.stats.refused };
}

console.error("building the baseline image...");
buildLegacy();
const env = await environment();
const rows = [];
for (let run = 1; run <= RUNS; run++) {
  for (const test of ["burst", ...LEVELS]) {
    const server = await startLegacy(`faas-bench-load`, 18200);
    try {
      const plan = test === "burst"
        ? { clients: 1000, more: (n) => n < 1000 }
        : { clients: test, more: (_, ms) => ms < SECONDS * 1000 };
      await drive(server, { clients: 1, more: (n) => n < WARM_UP_JOBS });
      const row = { run, test: test === "burst" ? "1000 at once" : `${test} concurrent`, ...await drive(server, plan) };
      rows.push(row);
      console.error(JSON.stringify(row));
    } finally { await server.stop(); }
  }
}
console.log(JSON.stringify({ env, secondsPerLevel: SECONDS, rows }, null, 1));
process.exit(0);
