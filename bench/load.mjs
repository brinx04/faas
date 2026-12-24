// Correctness, throughput and latency.
//
//   node bench/load.mjs --version=current --seconds=60 --runs=5 --levels=1,10,50,100
//   node bench/load.mjs --version=legacy,isolated,current     alternates the versions, run by run
//   node bench/load.mjs --version=current --rates=0.5,1,2      jobs per second, sent on a fixed schedule
//   node bench/load.mjs --version=current --burst=1000
//
// Rules, the same for every version:
// - Correct means COMPLETED with exactly the unique text that job printed.
// - Rates divide by the whole planned window, whatever happened in it. Only jobs that
//   finished inside the window count towards them.
// - Every job sent counts. Refused, wrong, failed and unfinished jobs are failures, and
//   percentiles treat them as infinitely slow, so a percentile that lands on one is null.
// - With --rates, latency runs from the moment a job was due to be sent, so a slow
//   server cannot make itself look better by delaying the client.
import { buildLegacy, buildIsolated, startLegacy, startIsolated, startCurrent, program, sleep, environment, currentCommit, percentile, ISOLATED_COMMIT }
  from "./lib.mjs";

const options = Object.fromEntries(process.argv.slice(2).map((a) => a.replace(/^--/, "").split("=")));
const list = (text) => (text ? text.split(",") : []);
const numbers = (text) => list(text).map(Number);
const SECONDS = Number(options.seconds ?? 60);
const RUNS = Number(options.runs ?? 5);
const VERSIONS = list(options.version ?? "current");
const TESTS = [
  ...numbers(options.levels).map((clients) => ({ name: `${clients} concurrent`, clients })),
  ...numbers(options.rates).map((rate) => ({ name: `${rate} per second`, rate })),
  ...numbers(options.burst).map((burst) => ({ name: `${burst} at once`, burst })),
];
const POLL_MS = 20;
const WARM_UP_JOBS = 5;
/** How long to wait for the last jobs once no more are being sent. */
const STRAGGLER_MS = Number(options.stragglers ?? 60) * 1000;
let serial = 0;

async function drive(server, test, seconds) {
  const jobs = [];
  const waiting = new Map();
  let polling = true, listErrors = 0;

  const poller = (async () => {
    while (polling) {
      try {
        const done = await server.finished([...waiting.keys()]);
        const now = performance.now();
        for (const [id, job] of waiting) {
          const seen = done.get(id);
          if (!seen) continue;
          waiting.delete(id);
          job.finished = now;
          job.result = seen;
          job.resolve();
        }
      } catch { listErrors++; }
      await sleep(POLL_MS);
    }
  })();

  async function send(due) {
    const text = `job-${++serial}`;
    const job = { due, expected: `${text}\n` };
    jobs.push(job);
    const done = new Promise((resolve) => { job.resolve = resolve; });
    const id = await server.submit(program(`System.out.println("${text}");`), 30);
    if (id === null) { job.refused = true; return; }
    job.id = id;
    waiting.set(id, job);
    await done;
  }

  const start = performance.now();
  const end = start + seconds * 1000;
  const sending = [];
  if (test.burst) {
    for (let i = 0; i < test.burst; i++) sending.push(send(start));
  } else if (test.rate) {
    for (let i = 0; i < test.rate * seconds; i++) {
      const due = start + (i * 1000) / test.rate;
      await sleep(Math.max(0, due - performance.now()));
      sending.push(send(due));
    }
    await sleep(Math.max(0, end - performance.now()));
  } else {
    for (let c = 0; c < test.clients; c++) {
      sending.push((async () => {
        while (performance.now() < end) {
          await send(performance.now());
          if (jobs.at(-1)?.refused) await sleep(100);
        }
      })());
    }
    await sleep(end - performance.now());
  }
  await Promise.race([Promise.all(sending), sleep(STRAGGLER_MS)]);
  polling = false;
  await poller;

  // The original server marks a job COMPLETED just before storing its output, so look again.
  let final = new Map();
  for (let i = 0; i < 10 && !final.size && jobs.some((j) => j.finished); i++) {
    try { final = await server.finished(jobs.filter((j) => j.id).map((j) => j.id)); } catch { listErrors++; await sleep(500); }
  }
  for (const job of jobs) {
    const result = final.get(job.id) ?? job.result;
    job.correct = job.finished !== undefined && result.status === "COMPLETED" && result.output === job.expected;
    job.result = result;
  }

  // A burst has no planned window: it lasts until its last job, or until waiting is given up.
  const lastFinish = Math.max(...jobs.map((j) => j.finished ?? start + STRAGGLER_MS));
  const windowMs = test.burst ? lastFinish - start : seconds * 1000;
  const inWindow = (j) => j.finished !== undefined && j.finished <= start + windowMs;
  const perMinute = (n) => +(n / windowMs * 60_000).toFixed(1);
  const latencies = jobs.map((j) => (j.correct ? j.finished - j.due : Infinity));
  const finite = (ms) => (Number.isFinite(ms) ? ms : null);
  const statuses = {};
  for (const j of jobs) {
    const s = j.refused ? "REFUSED" : j.finished === undefined ? "UNFINISHED" : j.result.status;
    statuses[s] = (statuses[s] ?? 0) + 1;
  }
  const stage = (pick) => percentile(jobs.filter((j) => j.correct).map((j) => pick(j.result))
    .filter((ms) => Number.isFinite(ms)), 50);

  return {
    windowSeconds: +(windowMs / 1000).toFixed(2),
    sent: jobs.length, correct: jobs.filter((j) => j.correct).length,
    failed: jobs.filter((j) => !j.correct).length, statuses,
    correctPerMin: perMinute(jobs.filter((j) => j.correct && inWindow(j)).length),
    finishedPerMin: perMinute(jobs.filter(inWindow).length),
    p50: finite(percentile(latencies, 50)), p95: finite(percentile(latencies, 95)), p99: finite(percentile(latencies, 99)),
    // Server-side medians, for versions that record them.
    stagesP50: {
      queue: stage((r) => new Date(r.startedAt) - new Date(r.submittedAt)),
      create: stage((r) => r.timings?.create), start: stage((r) => r.timings?.start),
      compile: stage((r) => r.timings?.compile), run: stage((r) => r.timings?.run),
    },
    listErrors, refusedConnections: server.stats.refused,
    latenciesMs: latencies.map((ms) => (Number.isFinite(ms) ? Math.round(ms) : null)),
  };
}

if (!TESTS.length) throw new Error("give at least one of --levels, --rates or --burst");
if (VERSIONS.includes("legacy")) buildLegacy();
if (VERSIONS.includes("isolated")) buildIsolated();
const start = { legacy: () => startLegacy("faas-bench-load", 18200),
  isolated: () => startIsolated("faas-bench-isolated", 18202),
  current: startCurrent };
const env = await environment(VERSIONS.map((v) => ({ legacy: "5eb6580", isolated: ISOLATED_COMMIT })[v] ?? currentCommit()).join(", "));
const rows = [];
for (const test of TESTS) {
  for (let run = 1; run <= RUNS; run++) {
    for (const version of VERSIONS) {
      const server = await start[version]();
      try {
        for (let i = 0; i < WARM_UP_JOBS; i++) await drive(server, { burst: 1 }, 0);
        const row = { version, test: test.name, run, ...await drive(server, test, SECONDS) };
        rows.push(row);
        console.error(JSON.stringify({ ...row, latenciesMs: undefined }));
      } finally { await server.stop(); }
    }
  }
}
console.log(JSON.stringify({ env, options, rows }));
process.exit(0);
