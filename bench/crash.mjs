// Kills the only worker without warning while jobs are waiting, starting, compiling and
// running, starts it again, and checks every accepted job.   node bench/crash.mjs [trials=20] [file to save in after every trial]
import { startCurrent, compose, docker, sandboxes, program, sleep, environment, currentCommit, whileMemoryLasts, saver } from "./lib.mjs";

const TRIALS = Number(process.argv[2] ?? 20);
const GIVE_UP_MS = 90_000;
const slowToCompile = (text) => `public class Main { public static void main(String[] a) { System.out.println("${text}"); }
${Array.from({ length: 900 }, (_, i) => `static <T extends Comparable<T>> java.util.List<T> m${i}(java.util.List<T> l){return l.stream().sorted().toList();}`).join("\n").slice(0, 98_000).replace(/\n[^\n]*$/, "")}
}`;
const kinds = {
  quick: (t) => program(`System.out.println("${t}");`),
  compiling: slowToCompile,
  running: (t) => program(`Thread.sleep(3000); System.out.println("${t}");`),
};

const server = await startCurrent();
const env = await environment(currentCommit());
const worker = await compose("ps", "--quiet", "worker");
const rows = [];
let accepted = 0, recorded, problem;
const save = saver(process.argv[3]);
const results = () => ({ env, accepted, recorded, ...(problem && { problem }), rows });
try {
  for (let trial = 1; trial <= TRIALS; trial++) await whileMemoryLasts(async () => {
    const names = Object.keys(kinds);
    const jobs = await Promise.all(Array.from({ length: 9 }, async (_, i) => {
      const kind = names[(i + trial) % 3], text = `t${trial}-${i}`;
      return { kind, text, id: await server.submit(kinds[kind](text), 10) };
    }));
    accepted += jobs.length;
    await sleep(300 + (trial % 10) * 350); // 0.3 to 3.5 s, to catch different stages

    await docker("kill", worker);
    const killed = performance.now();
    for (const job of jobs) job.atKill = (await server.get(job.id)).status;
    const left = (await sandboxes()).length;
    await docker("start", worker);

    const interrupted = new Set(jobs.filter((j) => j.atKill === "RUNNING").map((j) => j.id));
    let restartedMs = null, recoveredMs = null, open = new Set(jobs.map((j) => j.id));
    while (open.size && performance.now() - killed < GIVE_UP_MS) {
      for (const job of jobs.filter((j) => open.has(j.id))) {
        job.end = await server.get(job.id);
        if (interrupted.has(job.id) && job.end.attempts > 1) restartedMs ??= Math.round(performance.now() - killed);
        if (!["QUEUED", "RUNNING"].includes(job.end.status)) open.delete(job.id);
      }
      if (recoveredMs === null && interrupted.size && ![...interrupted].some((id) => open.has(id))) {
        recoveredMs = Math.round(performance.now() - killed);
      }
      await sleep(100);
    }
    let sandboxesLeft = -1;
    for (let i = 0; i < 60 && sandboxesLeft !== 0; i++) { sandboxesLeft = (await sandboxes("--all")).length; if (sandboxesLeft) await sleep(500); }
    const row = {
      trial, accepted: jobs.length, waitingAtKill: jobs.filter((j) => j.atKill === "QUEUED").length,
      runningAtKill: interrupted.size, kindsRunningAtKill: jobs.filter((j) => interrupted.has(j.id)).map((j) => j.kind),
      sandboxesRunningAfterKill: left,
      lost: jobs.filter((j) => !j.end || j.end.status !== "COMPLETED").length,
      wrong: jobs.filter((j) => j.end?.status === "COMPLETED" && j.end.output !== `${j.text}\n`).length,
      startedMoreThanOnce: jobs.filter((j) => j.end?.attempts > 1).length,
      firstRestartMs: restartedMs, interruptedAllDoneMs: recoveredMs, sandboxesLeft,
    };
    rows.push(row);
    console.error(JSON.stringify(row));
    save(results());
    await server.ready();
  });
  recorded = (await server.metrics()).yours.finished;
  console.error("accepted", accepted, "recorded", JSON.stringify(recorded));
} catch (e) { problem = e.message; console.error(`stopped: ${problem}`); } finally { await server.stop(); }
save(results(), true);
process.exit(problem ? 1 : 0);
