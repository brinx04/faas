// Correctness, throughput and latency.
//
//   node bench/load.mjs --version=current --seconds=60 --runs=5 --levels=1,10,50,100
//   node bench/load.mjs --version=legacy,isolated,current     alternates the versions, run by run
//   node bench/load.mjs --version=current --rates=0.5,1,2      jobs per second, sent on a fixed schedule
//   node bench/load.mjs --version=current --burst=1000
//   node bench/load.mjs --version=current --find=1,1.5,2,2.5   finds the highest of these rates that is fast enough
//   node bench/load.mjs --version=limit5,limit10,limit30 --levels=24 --busy=20   with 20 containers using up the processor
//   Add --out=file.json to save after every run.
//   node bench/load.mjs --version=current --rates=2,4 --kind=call    calls a deployed function instead
//
// Rules, the same for every version:
// - Correct means COMPLETED with exactly the unique text that job printed.
// - Rates divide by the whole planned window, whatever happened in it. Only jobs that
//   finished inside the window count towards them.
// - Every job sent counts. Refused, wrong, failed and unfinished jobs are failures, and
//   percentiles treat them as infinitely slow, so a percentile that lands on one is null.
// - With --rates, latency runs from the moment a job was due to be sent, so a slow
//   server cannot make itself look better by delaying the client.
import { docker, buildLegacy, buildIsolated, startLegacy, startIsolated, startCurrent, program, sleep, environment, currentCommit, percentile, whileMemoryLasts, saver, ISOLATED_COMMIT }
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
const CALLS = options.kind === "call"; // only for versions that have functions
const POLL_MS = 20;
const SLOTS = Number(process.env.FAAS_WORKER_SLOTS ?? 4);
const WARM_UP_JOBS = 5;
/** How long to wait for the last jobs once no more are being sent. */
const STRAGGLER_MS = Number(options.stragglers ?? 60) * 1000;
let serial = 0;

/**
 * Splits the time of the worker's slots, per job, using only the server's own times. The parts add
 * up to slots x time / jobs, so they show directly what limits the number of jobs per minute.
 * - sandbox: creating and starting the container, compiling and running
 * - handover: the rest of the time between taking a job and recording its result
 * - gap: from recording one result to taking the next job
 */
function slotTime(results, windowMs, slots) {
  const all = results.map((r) => ({ from: +new Date(r.startedAt), to: +new Date(r.finishedAt),
    sandbox: ["create", "start", "compile", "run"].reduce((sum, k) => sum + (r.timings?.[k] ?? 0), 0) }));
  if (all.length < 2 || !windowMs) return null;
  const from = Math.min(...all.map((j) => j.from)), to = from + windowMs;
  const done = all.filter((j) => j.to <= to);
  const busy = all.reduce((sum, j) => sum + Math.max(0, Math.min(j.to, to) - j.from), 0);
  const mean = (pick) => Math.round(done.reduce((sum, j) => sum + pick(j), 0) / done.length);
  return { jobs: done.length, sandbox: mean((j) => j.sandbox), handover: mean((j) => j.to - j.from - j.sandbox),
    gap: Math.round((slots * windowMs - busy) / done.length) };
}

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
    if (CALLS) {
      try { job.result = await server.call("bench", text); } catch (e) { job.problem = `${e.message} ${e.cause?.code ?? ""}`.trim().slice(0, 80); job.result = {}; }
      if (job.result === null) { job.refused = true; return; }
      if (job.result.status !== "QUEUED" && job.result.status !== "RUNNING") job.finished = performance.now();
      job.expected = JSON.stringify([text]);
      job.id = job.result.id;
      job.result.output = JSON.stringify(job.result.result);
      return;
    }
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

  // Calls the API stopped waiting for. What became of them is recorded, but they still count as failures.
  const unanswered = [];
  if (CALLS) {
    for (const job of jobs.filter((j) => j.id && j.finished === undefined)) {
      let later;
      for (let i = 0; i < 120; i++) {
        later = await server.get(job.id);
        if (!later || !["QUEUED", "RUNNING"].includes(later.status)) break;
        await sleep(500);
      }
      unanswered.push({ call: jobs.indexOf(job), id: job.id, status: later?.status ?? "UNKNOWN", attempts: later?.attempts,
        submittedAt: later?.submittedAt, finishedAt: later?.finishedAt, correct: later?.output === job.expected });
    }
  }

  // The original server marks a job COMPLETED just before storing its output, so look again.
  let final = new Map();
  for (let i = 0; i < 10 && !final.size && jobs.some((j) => j.finished); i++) {
    try { final = await server.finished(jobs.filter((j) => j.id).map((j) => j.id)); } catch { listErrors++; await sleep(500); }
  }
  for (const job of jobs) {
    // A call is judged by the answer it got, and only its times are looked up.
    const result = CALLS ? { ...job.result, timings: final.get(job.id)?.timings } : final.get(job.id) ?? job.result;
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
    const s = j.refused ? "REFUSED" : j.problem ?? (j.finished === undefined ? (CALLS ? "NOT_ANSWERED_IN_TIME" : "UNFINISHED") : j.result.status);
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
    // How long Docker took, slowest included, to compare with the worker's limit for each step.
    startTimes: Object.fromEntries(["create", "start"].map((step) => {
      const ms = jobs.map((j) => j.result?.timings?.[step]).filter(Number.isFinite);
      return [step, { count: ms.length, p50: percentile(ms, 50), p99: percentile(ms, 99), max: percentile(ms, 100) }];
    })),
    ...(CALLS && { unanswered }),
    slotTime: slotTime(jobs.map((j) => j.result).filter((r) => r?.startedAt && r.finishedAt), seconds * 1000, server.slots),
    listErrors, refusedConnections: server.stats.refused,
    latenciesMs: latencies.map((ms) => (Number.isFinite(ms) ? Math.round(ms) : null)),
  };
}

const FIND = numbers(options.find);
if (!TESTS.length && !FIND.length) throw new Error("give at least one of --levels, --rates, --burst or --find");
if (VERSIONS.includes("legacy")) buildLegacy();
if (VERSIONS.includes("isolated")) buildIsolated();
const start = { legacy: () => startLegacy("faas-bench-load", 18200),
  isolated: () => startIsolated("faas-bench-isolated", 18202),
  // One key with the limit raised, so this is what the whole service can do.
  current: startCurrent,
  // The same with other numbers of slots, to compare them within one test.
  ...Object.fromEntries([4, 8, 12].map((n) => [`slots${n}`, () => startCurrent({ FAAS_WORKER_SLOTS: String(n), FAAS_IN_QUEUE_PER_KEY: String(n) })])),
  // The same with other limits for creating and starting a container.
  ...Object.fromEntries([5, 10, 30].map((n) => [`limit${n}`, () => startCurrent({ FAAS_START_LIMIT: `${n}s` })])),
  // One key with the default limit, which leaves a slot free for other keys.
  shipped: () => startCurrent({ FAAS_IN_QUEUE_PER_KEY: String(SLOTS - 1) }),
  // The same, but Redis writes to disk once a second instead of before every answer.
  everysec: () => startCurrent({ FAAS_REDIS_FSYNC: "everysec" }) };
const env = await environment([...new Set(VERSIONS.map((v) => ({ legacy: "5eb6580", isolated: ISOLATED_COMMIT })[v] ?? currentCommit()))].join(", "));
const rows = [];
let problem, found;
const save = saver(options.out);
const results = () => ({ env, slots: SLOTS, options, ...(problem && { problem }), ...(found !== undefined && { found }), rows });

/** Containers that only use up the processor, to make the machine slow. Each counts as much as one sandbox. */
const BUSY = Array.from({ length: Number(options.busy ?? 0) }, (_, i) => `faas-bench-busy-${i}`);
const makeBusy = () => Promise.all(BUSY.map((name) => docker("run", "--detach", "--rm", "--name", name, "--network", "none", "--cpus", "1",
  "--entrypoint", "sh", "redis:8.12-alpine", "-c", "while :; do :; done")));
const stopBusy = () => Promise.all(BUSY.map((name) => docker("rm", "--force", name).catch(() => {})));

async function measure(version, test, run, seconds, extra = {}) {
  const slots = Number(/^slots(\d+)$/.exec(version)?.[1] ?? SLOTS);
  const server = { ...await start[version](), slots };
  try {
    const row = { version, test: test.name, run, ...extra, ...await whileMemoryLasts(async () => {
      if (CALLS) await server.deploy("bench", `public class Main { public static String handle(String input) { return "[" + input + "]"; } }`);
      for (let i = 0; i < WARM_UP_JOBS; i++) await drive(server, { burst: 1 }, 0);
      await makeBusy();
      const row = await drive(server, test, seconds);
      return { ...row, sandboxRetries: (await server.metrics?.())?.sandboxRetries };
    }) };
    rows.push(row);
    console.error(JSON.stringify({ ...row, latenciesMs: undefined }));
    save(results());
    return row;
  } finally { await stopBusy(); await server.stop(); }
}

/** Fast enough: every job correct, and 95% of them done within 2 seconds of being due. */
const good = (row) => row.failed === 0 && row.p95 !== null && row.p95 < 2000;

/**
 * Finds the highest rate that is good in every run. One 20-second probe per rate says where to
 * begin. Only the full runs decide, and the rate above the answer always gets full runs too.
 */
async function find(version) {
  const rate = (i) => ({ name: `${FIND[i]} per second`, rate: FIND[i] });
  let probe = 0;
  while (probe < FIND.length && good(await measure(version, rate(probe), 0, 20, { probe: true }))) probe++;
  const passes = async (i) => {
    let all = true;
    for (let run = 1; run <= RUNS; run++) all = good(await measure(version, rate(i), run, SECONDS)) && all;
    return all;
  };
  let i = Math.max(0, probe - 1);
  if (await passes(i)) {
    while (i + 1 < FIND.length && await passes(i + 1)) i++;
    return { rate: FIND[i], nextRateFailed: i + 1 < FIND.length };
  }
  while (--i >= 0) if (await passes(i)) return { rate: FIND[i], nextRateFailed: true };
  return { rate: null, nextRateFailed: true };
}

try {
  if (FIND.length) for (const version of VERSIONS) found = { ...found, [version]: await find(version) };
  for (const test of TESTS) for (let run = 1; run <= RUNS; run++) for (const version of VERSIONS) await measure(version, test, run, SECONDS);
} catch (e) { problem = e.message; console.error(`stopped: ${problem}`); }
save(results(), true);
process.exit(problem ? 1 : 0);
