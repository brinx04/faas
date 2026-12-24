// Restarts or breaks each part of the service while jobs are in progress, and checks
// what happened to every job.   node bench/recovery.mjs
import { startCurrent, compose, docker, sandboxes, program, sleep, environment, currentCommit } from "./lib.mjs";

const server = await startCurrent();
const env = await environment(currentCommit());
const container = (service) => compose("ps", "--all", "--quiet", service);
const worker = await container("worker"), api = await container("api"), redis = await container("redis");
const ended = (job) => job && !["QUEUED", "RUNNING"].includes(job.status);
const get = async (id) => { try { return await server.get(id); } catch { return undefined; } };
const until = async (test, ms = 60_000) => {
  const start = performance.now();
  while (performance.now() - start < ms) { if (await test()) return Math.round(performance.now() - start); await sleep(100); }
  return null;
};
const submitMix = (n, tag) => Promise.all(Array.from({ length: n }, async (_, i) => {
  const text = `${tag}-${i}`;
  return { text, id: await server.submit(program(`Thread.sleep(${i % 2 ? 2500 : 0}); System.out.println("${text}");`), 10) };
}));
async function check(jobs) {
  const allEndedMs = await until(async () => (await Promise.all(jobs.map((j) => get(j.id)))).every(ended), 90_000);
  const ends = await Promise.all(jobs.map((j) => get(j.id)));
  return { accepted: jobs.length, correct: ends.filter((e, i) => e?.status === "COMPLETED" && e.output === `${jobs[i].text}\n`).length,
    startedMoreThanOnce: ends.filter((e) => e?.attempts > 1).length, allEndedMs };
}
const results = {};
const scenario = async (name, body) => {
  results[name] = await body();
  console.error(name, JSON.stringify(results[name]));
  await server.ready();
};

try {
  for (const [name, act] of Object.entries({
    "API restarted": () => docker("restart", api),
    "API killed": async () => { await docker("kill", api); await docker("start", api); },
    "worker restarted normally": () => docker("restart", "--time", "30", worker),
    "Redis restarted normally": () => docker("restart", redis),
    "Redis killed": async () => { await docker("kill", redis); await docker("start", redis); },
  })) {
    await scenario(name, async () => {
      const jobs = await submitMix(12, name.replaceAll(" ", "-"));
      await sleep(1500);
      await act();
      return check(jobs);
    });
  }

  await scenario("worker killed during an infinite loop, then nothing restarts it for 5 s", async () => {
    const id = await server.submit(program("while (true) {}"), 60);
    await until(async () => (await sandboxes()).length > 0);
    await sleep(1500);
    const [orphan] = await sandboxes();
    await docker("kill", worker);
    const killed = performance.now();
    await sleep(5000);
    const stillRunning = (await sandboxes()).includes(orphan);
    await docker("start", worker);
    await until(async () => !(await sandboxes("--all")).includes(orphan));
    const orphanGoneMs = Math.round(performance.now() - killed);
    await fetch(`http://127.0.0.1:18080/api/v1/jobs/${id}/cancel`, { method: "POST" });
    const allGoneMs = await until(async () => !(await sandboxes("--all")).length);
    return { orphanStillRunningAfter5s: stillRunning, orphanGoneMs, finalStatus: (await get(id)).status, sandboxesLeft: allGoneMs === null ? "some" : 0 };
  });

  await scenario("worker frozen for 25 s while another takes over", async () => {
    const job = { text: "frozen", id: await server.submit(program(`Thread.sleep(3000); System.out.println("frozen");`), 10) };
    await until(async () => (await get(job.id))?.status === "RUNNING");
    const first = (await get(job.id)).workerId;
    await sleep(1000);
    await docker("pause", worker);
    await compose("up", "--detach", "--no-recreate", "--scale", "worker=2", "worker").catch(() => {});
    await sleep(25_000);
    const during = await get(job.id);
    const recordedBefore = (await server.metrics()).finished.COMPLETED;
    await docker("unpause", worker);
    await sleep(5000);
    const after = await get(job.id);
    const log = await compose("logs", "worker");
    const result = { ...await check([job]), takenByAnotherWorker: during.workerId !== first,
      resultUnchangedByLateWorker: JSON.stringify(during) === JSON.stringify(after),
      recordedMoreAfterThaw: (await server.metrics()).finished.COMPLETED - recordedBefore,
      lateWorkerLogged: /Stopped job|Discarded a late result/.test(log) };
    await compose("up", "--detach", "--no-recreate", "--scale", "worker=1", "worker");
    return result;
  });

  await scenario("job whose worker dies every time", async () => {
    const current = await container("worker");
    const id = await server.submit(program("Thread.sleep(50_000);"), 60);
    for (let attempt = 1; attempt <= 3; attempt++) {
      await until(async () => (await get(id)).attempts === attempt && (await sandboxes()).length > 0);
      await docker("kill", current);
      await docker("start", current);
    }
    await until(async () => ended(await get(id)));
    const listed = (await (await fetch("http://127.0.0.1:18080/api/v1/jobs/abandoned")).json()).some((j) => j.id === id);
    const job = await get(id);
    return { status: job.status, attempts: job.attempts, listedAsAbandoned: listed, error: job.error };
  });

  await scenario("1,300 jobs sent at once to a queue of 1,000", async () => {
    const ids = await Promise.all(Array.from({ length: 1300 }, () => server.submit(program("Thread.sleep(200);"), 5)));
    const accepted = ids.filter(Boolean);
    const times = [];
    for (let i = 0; i < 20; i++) { const t = performance.now(); if (!await server.alive()) times.push(Infinity); times.push(performance.now() - t); }
    const metrics = await server.metrics();
    await Promise.all(accepted.map((id) => fetch(`http://127.0.0.1:18080/api/v1/jobs/${id}/cancel`, { method: "POST" })));
    const drainedMs = await until(async () => { const m = await server.metrics(); return m.waiting + m.running === 0; });
    return { accepted: accepted.length, refusedWith429: ids.length - accepted.length, waitingAndRunning: metrics.waiting + metrics.running,
      slowestHealthCheckMs: Math.round(Math.max(...times)), drainedAfterCancelMs: drainedMs,
      acceptsAgain: Boolean(await server.submit(program(""), 5)) };
  });
  console.log(JSON.stringify({ env, results }, null, 1));
} finally { await server.stop(); }
