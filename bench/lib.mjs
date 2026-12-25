// Shared helpers for the benchmark scripts. Needs Node 20+, git and Docker.
import { execFile, execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { appendFileSync, writeFileSync } from "node:fs";
import os from "node:os";
import { promisify } from "node:util";

export const BASELINE_COMMIT = "5eb6580251ebb3f03236c64e6ccc225e8ab5a7fb";
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
// Asynchronous on purpose: a blocking call would stall timers and health checks
// belonging to other servers being measured at the same time.
export const docker = async (...args) => (await promisify(execFile)("docker", args)).stdout.trim();

export const program = (body) =>
  `public class Main { public static void main(String[] args) throws Exception { ${body} } }`;

/** Working out one common type for these 500 values keeps the compiler busy for more than 30 seconds. */
export const slowCompile = `import java.util.*; public class Main { static <K, V> Map.Entry<K, V> e(K k, V v) { return null; } static <T> List<T> l(T... t) { return null; }
    public static void main(String[] a) { String s = ""; Object o = l(${Array.from({ length: 500 }, (_, i) => ["e(1,s)", "e(s,1)", "e(1L,s)", "e(s,1.0)"][i % 4]).join(",")}); } }`;

// autocrlf off: `git archive` would otherwise write Windows line endings into Linux scripts.
const git = (...a) => execFileSync("git", ["-c", "core.autocrlf=false", ...a], { maxBuffer: 1 << 28 });

/** The fixed isolated version, before Redis. */
export const ISOLATED_COMMIT = "47a346c";

export function buildIsolated() {
  const root = git("rev-parse", "--show-toplevel").toString().trim();
  execFileSync("docker", ["build", "-q", "-t", "faas-isolated", "-"], { input: git("-C", root, "archive", "--format=tar",
    "--add-file=bench/isolated/Dockerfile", ISOLATED_COMMIT) });
  execFileSync("docker", ["build", "-q", "-t", "faas-sandbox-isolated", "-"],
    { input: git("-C", root, "archive", "--format=tar", `${ISOLATED_COMMIT}:faas-sandbox`) });
}

export async function startIsolated(name, port) {
  await docker("run", "-d", "--name", name, "-p", `127.0.0.1:${port}:8080`,
    "-v", "/var/run/docker.sock:/var/run/docker.sock", "faas-isolated");
  const server = legacyClient(`http://127.0.0.1:${port}`);
  await server.ready();
  return { ...server, stop: () => docker("rm", "-f", name) };
}

export function buildLegacy() {
  const root = git("rev-parse", "--show-toplevel").toString().trim();
  const context = git("-C", root, "archive", "--format=tar",
    "--add-file=bench/legacy/Dockerfile", `${BASELINE_COMMIT}:faas-platform`);
  execFileSync("docker", ["build", "-q", "-t", "faas-legacy", "-"], { input: context });
}

/** Starts a fresh copy of the original server. Always bound to localhost only. */
export async function startLegacy(name, port, flags = []) {
  await docker("run", "-d", "--name", name, "--memory", "2g", "--pids-limit", "1024",
    "-p", `127.0.0.1:${port}:8080`, ...flags, "faas-legacy");
  const server = legacyClient(`http://127.0.0.1:${port}`);
  await server.ready();
  return { ...server, name, stop: () => docker("rm", "-f", name) };
}

export const API_PORT = 18080;
const PROJECT = "faas-bench";
let settings = {};
/** Runs docker compose for a copy of the service that is separate from any other. */
export const compose = async (...args) =>
  (await promisify(execFile)("docker", ["compose", "-p", PROJECT, ...args], {
    maxBuffer: 1 << 28,
    cwd: execFileSync("git", ["rev-parse", "--show-toplevel"], { encoding: "utf8" }).trim(),
    // One key does all the work in these tests, so it may use the whole queue and every slot.
    env: { FAAS_ACTIVE_PER_KEY: "1000", FAAS_IN_QUEUE_PER_KEY: process.env.FAAS_WORKER_SLOTS ?? "4",
      ...process.env, ...settings, FAAS_API_PORT: String(API_PORT) },
  })).stdout.trim();
export const sandboxes = async (...filters) =>
  (await docker("ps", "--filter", `label=faas.sandbox=${PROJECT}`, "--format", "{{.Names}}", ...filters))
    .split("\n").filter(Boolean);

/** Makes an API key for a new or existing owner. */
export async function addKey(owner) {
  for (let attempt = 1; ; attempt++) {
    try { return await compose("exec", "-T", "api", "keys", "add", owner); }
    catch (e) { if (attempt === 10) throw e; await sleep(1000); }
  }
}

/** Timings are not worth much on a machine that is short of memory, so refuse to start. */
export function requireFreeMemory(gb = 4) {
  const free = os.freemem() / 2 ** 30;
  if (free < gb) throw new Error(`only ${free.toFixed(1)} GB of memory is free, and ${gb} GB is needed`);
  return +free.toFixed(1);
}

/**
 * Runs some work while checking memory every second, and fails at once if too little is free.
 * Returns what the work returned, with the least memory seen.
 */
export async function whileMemoryLasts(work, gb = 4) {
  let least = requireFreeMemory(gb), timer;
  const low = new Promise((_, reject) => {
    timer = setInterval(() => {
      least = Math.min(least, os.freemem() / 2 ** 30);
      if (least >= gb) return;
      clearInterval(timer);
      // The abandoned work will fail when its server is removed. That is expected.
      process.on("unhandledRejection", () => {});
      reject(new Error(`stopped because free memory fell to ${least.toFixed(2)} GB, and ${gb} GB is needed`));
    }, 1000);
  });
  try { return { ...await Promise.race([work(), low]), leastFreeGb: +least.toFixed(2) }; } finally { clearInterval(timer); }
}

let workerLog;
/**
 * Prints the results so far, or keeps them in a file, so that a stopped test loses nothing.
 * With a file, the worker's log of every run goes next to it.
 */
export const saver = (file) => {
  workerLog = file?.replace(/(\.json)?$/, "-worker.log");
  return (results, last = false) => {
    if (file) writeFileSync(file, JSON.stringify(results));
    else if (last) console.log(JSON.stringify(results));
  };
};

/** Starts this checkout with Docker Compose and empty data. */
export async function startCurrent(only = {}) {
  settings = only;
  await compose("down", "--volumes");
  await compose("up", "--detach", "--build", "redis", "sandbox-image", "api", "worker");
  const server = currentClient(`http://127.0.0.1:${API_PORT}`, await addKey("bench"));
  await server.ready();
  return { ...server, async stop() {
    if (workerLog) appendFileSync(workerLog, `=== ${new Date().toISOString()}\n${await compose("logs", "--no-color", "--no-log-prefix", "worker")}\n`);
    await compose("down", "--volumes");
  } };
}

export function currentClient(base, key) {
  const auth = { Authorization: `Bearer ${key}` };
  const stats = { refused: 0 };
  const jobs = `${base}/api/v1/jobs`;
  const client = {
    stats,
    async alive() {
      try { return (await fetch(`${base}/api/v1/health`, { signal: AbortSignal.timeout(3000) })).ok; } catch { return false; }
    },
    async ready() {
      for (let i = 0; i < 480; i++) {
        if (await client.alive() && (await client.metrics()).workers.length) return;
        await sleep(250);
      }
      throw new Error("server did not start");
    },
    metrics: async () => (await fetch(`${base}/api/v1/metrics`, { headers: auth })).json(),
    /** The idempotency key makes it safe to send again after any network error. */
    async submit(code, timeoutSeconds) {
      const request = { method: "POST", body: JSON.stringify({ code, timeoutSeconds }),
        headers: { ...auth, "Content-Type": "application/json", "Idempotency-Key": randomUUID() } };
      for (let attempt = 1; ; attempt++) {
        let res;
        try { res = await fetch(jobs, request); } catch (e) {
          if (attempt === 40) throw e;
          stats.refused++;
          await sleep(Math.min(1000, 25 * attempt));
          continue;
        }
        if (res.status === 429) return null;
        if (res.status === 503 && attempt < 40) { await sleep(500); continue; }
        if (!res.ok) throw new Error(`submit: HTTP ${res.status}`);
        return (await res.json()).id;
      }
    },
    async get(id) {
      const res = await fetch(`${jobs}/${id}`, { headers: auth });
      if (res.status === 404) return null;
      if (!res.ok) throw new Error(`job: HTTP ${res.status}`);
      return res.json();
    },
    /** Deploys a function and waits until it can be called. */
    async deploy(name, code) {
      const functions = `${base}/api/v1/functions`;
      const res = await fetch(functions, { method: "POST", body: JSON.stringify({ name, code }), headers: { ...auth, "Content-Type": "application/json" } });
      if (!res.ok) throw new Error(`deploy: HTTP ${res.status}`);
      for (let i = 0; i < 240; i++) {
        const [latest] = await (await fetch(`${functions}/${name}/versions`, { headers: auth })).json();
        if (latest.status === "READY") return;
        if (latest.status === "FAILED") throw new Error(`deploy: ${latest.error}`);
        await sleep(250);
      }
      throw new Error("the function was not built");
    },
    /** One HTTP request that answers when the call has ended. Null if it was refused. */
    async call(name, input) {
      const res = await fetch(`${base}/api/v1/functions/${name}/invoke`, { method: "POST", body: JSON.stringify(input),
        headers: { ...auth, "Content-Type": "application/json" } });
      if (res.status === 429) return null;
      if (!res.ok) throw new Error(`call: HTTP ${res.status}`);
      return res.json();
    },
    cancel: (id) => fetch(`${jobs}/${id}/cancel`, { method: "POST", headers: auth }),
    abandoned: async () => (await fetch(`${jobs}/abandoned`, { headers: auth })).json(),
    async finished(ids) {
      const done = new Map();
      const todo = [...ids];
      await Promise.all(Array.from({ length: 16 }, async () => {
        for (let id = todo.pop(); id; id = todo.pop()) {
          const job = await client.get(id);
          if (job && !["QUEUED", "RUNNING"].includes(job.status)) done.set(id, { ...job, output: job.output ?? "" });
        }
      }));
      return done;
    },
  };
  return client;
}

/** The operations the benchmarks need, so another version can supply its own client. */
export function legacyClient(base) {
  const stats = { refused: 0 };
  return {
    stats,
    async ready() {
      for (let i = 0; i < 240; i++) {
        try { if ((await fetch(`${base}/health`)).ok) return; } catch { /* still starting */ }
        await sleep(250);
      }
      throw new Error("server did not start");
    },
    async alive() {
      try { return (await fetch(`${base}/health`, { signal: AbortSignal.timeout(3000) })).ok; }
      catch { return false; }
    },
    async submit(code, timeout) {
      let res;
      for (let attempt = 1; !res; attempt++) {
        try {
          res = await fetch(`${base}/run`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ code, timeout }),
          });
        } catch (e) {
          // Refused means the server never saw the request, so a retry cannot create a
          // second job. Any other error might mean it did, so that is not retried.
          if (e.cause?.code !== "ECONNREFUSED" || attempt === 20) throw e;
          stats.refused++;
          await sleep(25 * attempt);
        }
      }
      if (res.status === 429) return null;
      if (!res.ok) throw new Error(`submit: HTTP ${res.status}`);
      return (await res.json()).id;
    },
    /** Finished jobs by id. There is no single-job endpoint, so this lists them all. */
    async finished() {
      const res = await fetch(`${base}/jobs`);
      if (!res.ok) throw new Error(`jobs: HTTP ${res.status}`);
      // The list can contain nulls because the server's map is corrupted by races.
      return new Map((await res.json())
        .filter((j) => j && j.status !== "PENDING" && j.status !== "RUNNING")
        .map((j) => [j.id, j]));
    },
  };
}

export const currentCommit = () =>
  execFileSync("git", ["describe", "--always", "--dirty"], { encoding: "utf8" }).trim();

export const percentile = (values, p) => {
  if (!values.length) return null;
  const sorted = [...values].sort((a, b) => a - b);
  return Math.round(sorted[Math.max(0, Math.ceil((p / 100) * sorted.length) - 1)]);
};

export async function environment(commit = BASELINE_COMMIT.slice(0, 7)) {
  return {
    date: new Date().toISOString(),
    commit,
    ...(process.env.GITHUB_RUN_ID && {
      runUrl: `${process.env.GITHUB_SERVER_URL}/${process.env.GITHUB_REPOSITORY}/actions/runs/${process.env.GITHUB_RUN_ID}`,
      runAttempt: Number(process.env.GITHUB_RUN_ATTEMPT), job: process.env.GITHUB_JOB, checkedOut: process.env.GITHUB_SHA,
    }),
    loadGenerator: "on the same machine",
    cpu: os.cpus()[0].model.trim(),
    logicalCpus: os.cpus().length,
    hostMemoryGb: +(os.totalmem() / 2 ** 30).toFixed(1),
    os: `${os.type()} ${os.release()}`,
    docker: await docker("version", "--format", "{{.Server.Version}}"),
    dockerMemoryGb: +((await docker("info", "--format", "{{.MemTotal}}")) / 2 ** 30).toFixed(1),
    otherContainersRunning: (await docker("ps", "-q")).split("\n").filter(Boolean).length,
  };
}
