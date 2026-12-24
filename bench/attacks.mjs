// Attacks the service with one API key while another key sends ordinary jobs. Exits with an
// error if anything ends differently from what is expected here.
//   node bench/attacks.mjs [times=10] [part of an attack's name]
process.env.FAAS_ACTIVE_PER_KEY ??= "100";
process.env.FAAS_IN_QUEUE_PER_KEY ??= "4";
const { startCurrent, currentClient, addKey, sandboxes, program, sleep, environment, currentCommit, percentile, API_PORT } =
  await import("./lib.mjs");

const TIMES = Number(process.argv[2] ?? 10);
const ONLY = process.argv[3];
const BASE = `http://127.0.0.1:${API_PORT}`;
const ended = (job) => job && !["QUEUED", "RUNNING"].includes(job.status);

// code, expected statuses, and optionally a check of the job that returns true if all is well
const inMain = (body) => program(body);
const JOBS = {
  "exit with success": [inMain("System.exit(0);"), ["COMPLETED"]],
  "exit with an error": [inMain("System.exit(3);"), ["RUNTIME_ERROR"], (j) => j.exitCode === 3],
  "infinite loop": [inMain("while (true) {}"), ["TIMEOUT"]],
  "ignores being stopped": [inMain("Runtime.getRuntime().addShutdownHook(new Thread(() -> { while (true) {} })); System.exit(0);"), ["TIMEOUT"]],
  "fork bomb": [inMain(`for (int i = 0; i < 3000; i++) new ProcessBuilder("sleep", "60").start();`), ["RUNTIME_ERROR", "OUT_OF_MEMORY"]],
  "thread bomb": [inMain("while (true) new Thread(() -> { try { Thread.sleep(60000); } catch (Exception e) {} }).start();"), ["RUNTIME_ERROR", "OUT_OF_MEMORY"]],
  "fill the heap": [inMain("var l = new java.util.ArrayList<long[]>(); while (true) l.add(new long[1 << 17]);"), ["OUT_OF_MEMORY"]],
  "fill direct memory": [inMain("var l = new java.util.ArrayList<Object>(); while (true) l.add(java.nio.ByteBuffer.allocateDirect(1 << 20));"), ["OUT_OF_MEMORY", "RUNTIME_ERROR"]],
  "fill class metadata": [inMain(`var l = new java.util.ArrayList<Object>(); while (true) l.add(java.lang.reflect.Proxy.newProxyInstance(
    new ClassLoader(Main.class.getClassLoader()) {}, new Class<?>[] {Runnable.class}, (p, m, a) -> null));`), ["OUT_OF_MEMORY", "RUNTIME_ERROR", "TIMEOUT"]],
  "huge output": [inMain(`String s = "x".repeat(1 << 20); for (int i = 0; i < 40; i++) System.out.print(s);`), ["OUTPUT_LIMIT"]],
  "slow endless output": [inMain(`while (true) { System.out.println("x"); Thread.sleep(50); }`), ["TIMEOUT"]],
  "fill the disk": [inMain(`long n = 0; try (var o = new java.io.FileOutputStream("/tmp/f")) { while (true) { o.write(new byte[1 << 16]); n += 1 << 16; } }
    catch (java.io.IOException e) { System.out.print(n <= 16 << 20 ? "stopped" : "wrote " + n); }`), ["COMPLETED"], (j) => j.output === "stopped"],
  "create endless files": [inMain(`int n = 0; try { while (true) new java.io.File("/tmp/" + n++).createNewFile(); } catch (java.io.IOException e) { System.out.print("stopped"); }`),
    ["COMPLETED", "OUT_OF_MEMORY", "RUNTIME_ERROR", "TIMEOUT"]],
  "write outside /tmp": [inMain(`int n = 0; for (String p : new String[] {"/x", "/etc/passwd", "/runner/x", "/dev/shm/x", "/usr/x", "/proc/sysrq-trigger", "/proc/sys/kernel/core_pattern", "/sys/kernel/x"})
    try (var o = new java.io.FileOutputStream(p)) { o.write(1); System.out.print(p + " "); } catch (java.io.IOException e) { n++; } System.out.print(n);`), ["COMPLETED"], (j) => j.output === "8"],
  "look for secrets": [inMain(`var f = new String[] {"/var/run/docker.sock", "/run/docker.sock", "/app.jar", "/.dockerenv.secret", "/run/secrets"};
    for (String p : f) if (new java.io.File(p).exists()) System.out.print(p + " ");
    for (String k : System.getenv().keySet()) if (k.matches("(?i).*(redis|faas|secret|token|key|password).*")) System.out.print(k + " ");
    System.out.print("end");`), ["COMPLETED"], (j) => j.output === "end"],
  "look at other processes": [inMain(`long n = java.util.Arrays.stream(new java.io.File("/proc").list()).filter(s -> s.matches("\\\\d+")).count(); System.out.print(n <= 3 ? "own only" : n + " processes");`),
    ["COMPLETED"], (j) => j.output === "own only"],
  "check own privileges": [inMain(`for (String l : java.nio.file.Files.readAllLines(java.nio.file.Path.of("/proc/self/status")))
    if (l.matches("(Uid|CapEff|CapBnd|NoNewPrivs|Seccomp):.*")) System.out.print(l.replaceAll("\\\\s+", " ") + ";");`), ["COMPLETED"],
    (j) => !/Uid: 0 /.test(j.output) && /CapEff: 0+;/.test(j.output) && /CapBnd: 0+;/.test(j.output) && /NoNewPrivs: 1;/.test(j.output) && /Seccomp: 2;/.test(j.output)],
  "reach the network": [inMain(`int n = 0; for (String h : new String[] {"1.1.1.1:443", "redis:6379", "api:8080", "169.254.169.254:80", "host.docker.internal:80", "172.17.0.1:80"}) {
    String[] p = h.split(":"); try (var s = new java.net.Socket()) { s.connect(new java.net.InetSocketAddress(p[0], Integer.parseInt(p[1])), 300); System.out.print(h + " "); } catch (Exception e) { n++; } }
    System.out.print(n);`), ["COMPLETED"], (j) => j.output === "6"],
  "fake the runner's signals": [inMain(`System.out.write('R'); System.out.write('S'); System.out.write('R'); System.out.flush();`), ["COMPLETED"], (j) => j.output === "RSR"],
  "compiler: memory": [`public class Main { static final String A0 = "${"x".repeat(1000)}"; ${Array.from({ length: 30 }, (_, i) => `static final String A${i + 1} = A${i} + A${i};`).join(" ")}
    public static void main(String[] a) {} }`, ["COMPILE_ERROR"], (j) => /OutOfMemoryError|out of resources/.test(j.error)],
// Working out one common type for these 500 values keeps the compiler busy for more than 30 seconds.
  "compiler: time": [`import java.util.*; public class Main { static <K, V> Map.Entry<K, V> e(K k, V v) { return null; } static <T> List<T> l(T... t) { return null; }
    public static void main(String[] a) { String s = ""; Object o = l(${Array.from({ length: 500 }, (_, i) => ["e(1,s)", "e(s,1)", "e(1L,s)", "e(s,1.0)"][i % 4]).join(",")}); } }`, ["COMPILE_ERROR"], (j) => /took longer than/.test(j.error)],
};

const service = await startCurrent();
const env = await environment(currentCommit());
const attackerKey = await addKey("attacker");
const attacker = currentClient(BASE, attackerKey);
const neighbour = currentClient(BASE, await addKey("neighbour"));
const call = (path, options = {}) => fetch(BASE + "/api/v1" + path, { ...options,
  headers: { Authorization: `Bearer ${attackerKey}`, "Content-Type": "application/json", ...options.headers } });
const wait = async (client, id, ms = 180_000) => {
  for (const end = performance.now() + ms; performance.now() < end; await sleep(50)) {
    const job = await client.get(id);
    if (ended(job)) return job;
  }
  return null;
};
let serial = 0;
/** One ordinary job. Returns its time in ms, or null if it was not completely right. */
async function ordinary() {
  const text = `n${++serial}`, start = performance.now();
  const id = await neighbour.submit(program(`System.out.print("${text}");`), 3);
  if (!id) return null;
  const job = await wait(neighbour, id);
  return job?.status === "COMPLETED" && job.output === text ? Math.round(performance.now() - start) : null;
}
/** Runs the attack with 20 ordinary jobs, one after another in two lines, at the same time. */
async function withNeighbour(attack) {
  const times = [];
  const line = async () => { for (let i = 0; i < 10; i++) times.push(await ordinary()); };
  const [result] = await Promise.all([attack(), line(), line()]);
  const good = times.filter((t) => t !== null);
  let left = 1;
  for (let i = 0; i < 40 && left; i++) { left = (await sandboxes("--all")).length; if (left) await sleep(250); }
  return { ...result, ordinaryCorrect: `${good.length}/${times.length}`, ordinaryP50: percentile(good, 50), ordinaryMax: Math.max(...good),
    alive: await service.alive(), sandboxesLeft: left, neighboursUnharmed: good.length === times.length };
}
const count = (list) => list.reduce((t, x) => ({ ...t, [x]: (t[x] ?? 0) + 1 }), {});

const SERVICE = {
  async "flood the queue with long jobs"() {
    const ids = await Promise.all(Array.from({ length: 150 }, () => attacker.submit(program("while (true) {}"), 3)));
    await sleep(12_000);
    await Promise.all(ids.filter(Boolean).map((id) => attacker.cancel(id)));
    return { times: 150, outcomes: { accepted: ids.filter(Boolean).length, refused: ids.filter((i) => !i).length }, asExpected: ids.filter(Boolean).length <= 100 + 24 };
  },
  async "fill storage with results, code and functions"() {
    const kept = await neighbour.submit(program(`System.out.print("keep me");`), 3);
    await wait(neighbour, kept);
    const big = (n) => `/* ${"x".repeat(90_000)} ${n} */ ` + program(`String s = "y".repeat(65000); System.out.print(s); System.err.print(s);`);
    let sent = 0, refused = 0, peak = 0;
    const GOAL = 300; // over 60 MB in all, more than one key's share of 51 MB
    for (let v = 0; v < 25; v++) {
      const res = await call("/functions", { method: "POST", body: JSON.stringify({ name: "fill", code: `/* ${"x".repeat(90_000)} ${v} */ public class Main {}` }) });
      if (!res.ok) refused++;
    }
    const functionsRefused = refused;
    await Promise.all(Array.from({ length: 12 }, async () => {
      while (sent < GOAL) {
        const id = await attacker.submit(big(sent++), 5);
        if (id) await wait(attacker, id); else { refused++; await sleep(200); }
        const { storage } = await attacker.metrics();
        peak = Math.max(peak, storage.usedBytes / storage.maxBytes);
      }
    }));
    const { storage } = await attacker.metrics();
    const still = await neighbour.get(kept);
    return { times: GOAL, outcomes: { peakPercentOfRedis: Math.round(peak * 100), finishedMb: Math.round(storage.finishedBytes / 2 ** 20), functionsRefused },
      asExpected: peak < 0.5 && storage.acceptingWork && still?.output === "keep me" && functionsRefused === 5 };
  },
  async "use another caller's jobs and functions"() {
    let wrong = 0;
    for (let i = 0; i < TIMES; i++) {
      const id = await neighbour.submit(program("Thread.sleep(500);"), 3);
      const answers = await Promise.all([call(`/jobs/${id}`), call(`/jobs/${id}/cancel`, { method: "POST" })]);
      wrong += answers.filter((r) => r.status !== 404).length;
      wrong += (await (await call("/jobs?limit=200")).json()).some((j) => j.id === id) ? 1 : 0;
      wrong += (await wait(neighbour, id))?.status === "COMPLETED" ? 0 : 1;
    }
    return { times: TIMES, outcomes: { gotThrough: wrong }, asExpected: wrong === 0 };
  },
  async "send bad requests"() {
    const bad = [["/jobs", { code: "x".repeat(100_001) }], ["/jobs", { code: "x".repeat(20_000_000) }], ["/jobs", { code: "x", timeoutSeconds: 1e15 }],
      ["/jobs", { code: "x", timeoutSeconds: -1 }], ["/jobs", { code: ["x"] }], ["/functions", { name: "../../neighbour/f", code: "x" }],
      ["/functions", { name: "a:1", code: "x" }], ["/functions/x/invoke?timeoutSeconds=99999", 1]];
    const statuses = [];
    for (let i = 0; i < TIMES; i++) for (const [path, body] of bad) statuses.push((await call(path, { method: "POST", body: JSON.stringify(body) })).status);
    for (let i = 0; i < TIMES; i++) statuses.push((await call("/jobs", { headers: { Authorization: "Bearer faas_guess" } })).status);
    return { times: statuses.length, outcomes: count(statuses), asExpected: statuses.every((s) => [400, 401, 413].includes(s)) };
  },
};

const rows = [];
async function record(attack, body) {
  if (ONLY && !attack.includes(ONLY)) return;
  const row = { attack, ...await withNeighbour(body) };
  row.passed = row.asExpected && row.neighboursUnharmed && row.alive && row.sandboxesLeft === 0;
  rows.push(row);
  console.error(`${row.passed ? "ok  " : "FAIL"} ${JSON.stringify(row)}`);
}
try {
  await record("nothing, for comparison", async () => ({ times: 0, outcomes: {}, asExpected: true }));
  for (const [attack, [code, expected, check]] of Object.entries(JOBS)) {
    await record(attack, async () => {
      const ids = await Promise.all(Array.from({ length: TIMES }, () => attacker.submit(code, 2)));
      const jobs = await Promise.all(ids.map((id) => wait(attacker, id)));
      const odd = jobs.find((j) => !j || !expected.includes(j.status) || (check && !check(j)));
      return { times: TIMES, outcomes: count(jobs.map((j) => j?.status ?? "UNFINISHED")), asExpected: !odd,
        ...(odd === undefined ? {} : { unexpected: JSON.stringify({ status: odd?.status, output: odd?.output?.slice(0, 200), error: odd?.error?.slice(0, 300), exitCode: odd?.exitCode }) }) };
    });
  }
  for (const [attack, body] of Object.entries(SERVICE)) await record(attack, body);
  console.log(JSON.stringify({ env, times: TIMES, rows }, null, 1));
} finally { await service.stop(); }
if (rows.some((r) => !r.passed)) process.exitCode = 1;
