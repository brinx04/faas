// The original server only. Kills it mid-work, restarts it, and counts the accepted jobs it still knows.
//   node bench/crash-legacy.mjs [trials=20]
import { buildLegacy, startLegacy, docker, legacyClient, program, sleep, environment } from "./lib.mjs";

const TRIALS = Number(process.argv[2] ?? 20);
const JOBS = 10, LANES = 2;
buildLegacy();
const env = await environment();
const rows = [];
let next = 0;

await Promise.all(Array.from({ length: LANES }, async (_, lane) => {
  while (next < TRIALS) {
    const trial = ++next;
    const port = 18210 + lane;
    const server = await startLegacy(`faas-bench-crash-${lane}`, port);
    try {
      const code = program(`Thread.sleep(700); System.out.println("done");`);
      const ids = await Promise.all(Array.from({ length: JOBS }, () => server.submit(code, 10)));
      await sleep(1500);
      const before = await server.finished();
      const killed = performance.now();
      await docker("kill", server.name);
      await docker("start", server.name);
      await server.ready();
      const restartMs = Math.round(performance.now() - killed);
      await sleep(3000);
      const after = await legacyClient(`http://127.0.0.1:${port}`).finished();
      const row = { trial, accepted: JOBS, finishedBeforeKill: ids.filter((i) => before.has(i)).length,
        knownAfterRestart: ids.filter((i) => after.has(i)).length, restartMs };
      rows.push(row);
      console.error(JSON.stringify(row));
    } finally { await server.stop(); }
  }
}));
console.log(JSON.stringify({ env, rows }, null, 1));
