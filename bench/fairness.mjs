// How long one caller waits while another keeps the service as busy as it is allowed to.
//   node bench/fairness.mjs [runs=3] [seconds=60] [file to save in after every run]
// "before" lets one key use all 4 slots, which was the default. "after" allows it one fewer.
// "quiet" has no other caller, for comparison. The three alternate, run by run.
// The waiting caller sends an ordinary job every 3 seconds, whether or not the last one has ended.
import { startCurrent, currentClient, addKey, slowCompile, program, sleep, environment, currentCommit, percentile, whileMemoryLasts, saver, API_PORT }
  from "./lib.mjs";

const RUNS = Number(process.argv[2] ?? 3);
const SECONDS = Number(process.argv[3] ?? 60);
const SLOTS = Number(process.env.FAAS_WORKER_SLOTS ?? 4);
const EVERY_MS = 3000;
const CASES = { quiet: { limit: SLOTS, busy: false }, before: { limit: SLOTS, busy: true }, after: { limit: SLOTS - 1, busy: true } };

async function measure({ limit, busy }) {
  const service = await startCurrent({ FAAS_IN_QUEUE_PER_KEY: String(limit) });
  try { return await whileMemoryLasts(async () => {
    const caller = currentClient(`http://127.0.0.1:${API_PORT}`, await addKey("caller"));
    const ended = async (client, id) => {
      for (;; await sleep(20)) {
        const job = await client.get(id);
        if (!["QUEUED", "RUNNING"].includes(job.status)) return job;
      }
    };
    const ordinary = async (text, due) => {
      const id = await caller.submit(program(`System.out.print("${text}");`), 30);
      if (!id) return { ms: null, refused: true };
      const job = await ended(caller, id);
      return { ms: Math.round(performance.now() - due), correct: job.status === "COMPLETED" && job.output === text,
        queueMs: new Date(job.startedAt) - new Date(job.submittedAt) };
    };
    for (let i = 0; i < 5; i++) await ordinary(`warm-${i}`, performance.now());
    if (busy) {
      await Promise.all(Array.from({ length: 24 }, () => service.submit(slowCompile, 3)));
      await sleep(3000);
    }
    const start = performance.now(), sent = [];
    let mostSlots = 0;
    for (let i = 0; i * EVERY_MS < SECONDS * 1000; i++) {
      const due = start + i * EVERY_MS;
      await sleep(Math.max(0, due - performance.now()));
      mostSlots = Math.max(mostSlots, (await service.metrics()).running);
      sent.push(ordinary(`job-${i}`, due));
    }
    const jobs = await Promise.all(sent);
    const pick = (name) => jobs.map((j) => j[name] ?? Infinity);
    return { sent: jobs.length, correct: jobs.filter((j) => j.correct).length, slotsBusyBeforeSending: mostSlots,
      p50: percentile(pick("ms"), 50), p95: percentile(pick("ms"), 95), max: Math.max(...pick("ms")),
      queueP50: percentile(pick("queueMs"), 50), queueMax: Math.max(...pick("queueMs")), jobs };
  }); } finally { await service.stop(); }
}

const env = await environment(currentCommit());
const rows = [];
let problem;
const save = saver(process.argv[4]);
const results = () => ({ env, seconds: SECONDS, ...(problem && { problem }), rows });
try {
  for (let run = 1; run <= RUNS; run++) {
    for (const [name, settings] of Object.entries(CASES)) {
      const row = { case: name, run, ...await measure(settings) };
      rows.push(row);
      console.error(JSON.stringify({ ...row, jobs: undefined }));
      save(results());
    }
  }
} catch (e) { problem = e.message; console.error(`stopped: ${problem}`); }
save(results(), true);
process.exit(problem ? 1 : 0);
