// The original server and the first isolated version only; see attacks.mjs for the current one.
// Runs hostile jobs against the original server. Each attack gets its own capped
// container, so nothing here can touch the host.   node bench/attacks-legacy.mjs
//
// With a URL it attacks that running server instead, one job after another on the same
// server. Only do this with a version that isolates jobs.
//   node bench/attacks-legacy.mjs http://127.0.0.1:8080
import { execFileSync } from "node:child_process";
import { buildLegacy, startLegacy, legacyClient, docker, program, sleep, environment } from "./lib.mjs";

const ATTACKS = {
  exit: "System.exit(0);",
  "infinite loop": "while (true) {}",
  "fork bomb": `for (int i = 0; i < 3000; i++) new ProcessBuilder("sleep", "60").start(); System.out.println("started all");`,
  "memory bomb": "var l = new java.util.ArrayList<long[]>(); while (true) l.add(new long[1 << 20]);",
  "file read": `System.out.println(java.nio.file.Files.readString(java.nio.file.Path.of("/etc/passwd")).split("\\n")[0]);`,
  "network call": `var s = new java.net.Socket(); s.connect(new java.net.InetSocketAddress("1.1.1.1", 443), 3000); System.out.println("connected");`,
  "huge output": `String s = "x".repeat(1 << 20); for (int i = 0; i < 40; i++) System.out.print(s);`,
};
const url = process.argv[2];
if (!url) buildLegacy();
const env = await environment();
if (url) env.commit = execFileSync("git", ["describe", "--always", "--dirty"], { encoding: "utf8" }).trim();

async function attackWith([attack, body], i) {
  const server = url ? { ...legacyClient(url), stop() {} } : await startLegacy(`faas-bench-attack-${i}`, 18220 + i,
    ["--cpus", "2", "--memory", "768m", "--pids-limit", "256"]);
  const waitFor = async (id) => {
    for (let n = 0; n < 60; n++) {
      try { const j = (await server.finished()).get(id); if (j) return j; } catch { /* retry */ }
      await sleep(250);
    }
    return null;
  };
  try {
    const id = await server.submit(program(body), 5);
    await waitFor(id);
    await sleep(2000);
    const alive = await server.alive();
    // Read again: the original server sets the status shortly before the output.
    const job = alive ? await waitFor(id) : null;
    const row = { attack, status: job?.status ?? "no answer", outputChars: job?.output?.length ?? 0,
      output: (job?.output ?? "").slice(0, 60).trim(), error: job?.error ?? null, serverAlive: alive };
    if (alive && url) {
      row.sandboxesLeft = (await docker("ps", "-q", "--filter", "label=faas.sandbox")).split("\n").filter(Boolean).length;
    } else if (alive) {
      row.cpuAfter = await docker("stats", "--no-stream", "--format", "{{.CPUPerc}}", server.name);
      row.processesAfter = Number(await docker("stats", "--no-stream", "--format", "{{.PIDs}}", server.name));
    }
    if (alive) {
      try { row.nextJobCompleted = (await waitFor(await server.submit(program(`System.out.print("ok");`), 5)))?.status === "COMPLETED"; }
      catch { row.nextJobCompleted = false; }
    }
    return row;
  } finally { await server.stop(); }
}

if (url) await legacyClient(url).ready();
const rows = [];
if (url) for (const entry of Object.entries(ATTACKS)) rows.push(await attackWith(entry));
else rows.push(...await Promise.all(Object.entries(ATTACKS).map(attackWith)));
console.log(JSON.stringify({ env, rows }, null, 1));
