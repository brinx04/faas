// Repeats two faults found on 24 December 2026: honest jobs that timed out because
// start-up counted against them, and containers left behind.   node bench/faults.mjs
import { startCurrent, sandboxes, program, sleep, environment, currentCommit } from "./lib.mjs";

const server = await startCurrent();
const env = await environment(currentCommit());
const run = async (count, code, timeout) => {
  const ids = await Promise.all(Array.from({ length: count }, () => server.submit(code, timeout)));
  let done = new Map();
  for (const end = performance.now() + 120_000; done.size < count && performance.now() < end; await sleep(100)) {
    done = await server.finished(ids);
  }
  return ids.map((id) => done.get(id));
};
const tally = (jobs) => jobs.reduce((t, j) => ({ ...t, [j?.status ?? "UNFINISHED"]: (t[j?.status ?? "UNFINISHED"] ?? 0) + 1 }), {});
try {
  const honest = await run(40, program(`System.out.println("Hello from FaaS");`), 3);
  const slowest = Object.fromEntries(["create", "start", "compile", "run"].map((k) => [k, Math.max(...honest.map((j) => j.timings[k] ?? 0))]));
  console.error("hello-world, 3 s limit:", JSON.stringify(tally(honest)), "slowest stage ms:", JSON.stringify(slowest));
  const leaks = [];
  for (let round = 1; round <= 10; round++) {
    const statuses = tally(await run(12, program("while (true) {}"), 1));
    await sleep(3000);
    const row = { round, statuses, containersLeft: (await sandboxes("--all")).length };
    leaks.push(row);
    console.error(JSON.stringify(row));
  }
  console.log(JSON.stringify({ env, honest: tally(honest), slowest, leaks }, null, 1));
} finally { await server.stop(); }
