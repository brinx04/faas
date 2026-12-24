# FaaS: audit results and plan

Living document: update the status list whenever a step lands, so a new session can continue from here.

## Status
- [ ] 1. `main`, build fix, benchmark scripts and baseline: done locally on `fix/build-and-baseline`, not pushed (needs a GitHub login)
- [ ] 2. CI and dependency upgrades: done locally on `ci/checks-and-upgrades`; the workflow has not run on GitHub yet
- [ ] 3. Isolation and attack table: done locally on `feat/sandbox`, stacked on step 2. Eight of the ten isolation tests were seen failing on the old code and the exit test killed the test process; the fork-bomb test was not run there
- [ ] 4. Redis state and recovery. Also: split the API from the workers, and remove stopped sandboxes left by a dead worker
- [ ] 5. API, then frontend
- [ ] 6. Load tests and tuning
- [ ] 7. README, INTERVIEW.md, resume bullets

Measured results live in [RESULTS.md](RESULTS.md). The audit figures below came from throwaway scripts; RESULTS.md is the formal baseline.

Audited 24 Dec 2026 at commit `68345ba`, in capped Linux containers (Java 21) on an i7-13650HX.

## Findings from the 24 December review
- **A1 confirmed, output mixed up:** 1 of 20 jobs had correct output, then 4 of 1,000. All 1,020 were marked COMPLETED.
- **A2 confirmed:** `System.exit(0)` stopped the server.
- **A3 confirmed:** three infinite loops marked TIMEOUT were still using 325% CPU five seconds later.
- **A4 confirmed:** a job read `/etc/passwd` and a planted env secret, and opened an internet connection, as root in my test container.
- **A5 partly right:** the error does say `ClassNotFoundException: Main`, but the compiler message reaches `output`, only because `System.err` is swapped.
- **A6 confirmed, worse than reported:** in 3 trials of 8,000 submits with `/jobs` being read, 11, 385 and 3,684 accepted jobs vanished from the map. `/jobs` returned nulls and some errors, and `/metrics` ended at 500 each time.
- **Status is visible before output (new):** `WorkerEngine` sets COMPLETED before it stores the output, so a client can briefly read a finished job with no output.
- **A7 confirmed:** 5 MB of code, `timeout=-1` and `count=-5` all return 200. All 1,020 temp folders were left behind. One memory bomb failed only its own job.
- **B1-B3, C1-C4 confirmed.** B1 and C4 are from reading the code. For C3, the README differs from `report.md` only by a final newline.

## What the review missed
- **Spring Boot 4.0 support ends 31 Dec 2026.** Move to 4.2.1. OSV lists 98 advisory matches across the packaged jars I checked (not triaged), and `npm audit` reports 18 (2 critical). After the upgrades, a scan of the full Maven dependency list went from 101 to 0 and `npm audit` to 0 (24 December 2026).
- **User exceptions are hidden:** the job reports `InvocationTargetException`, not the user's message. Missing `count` or non-text `code` gives a 500.
- **No login, and the server listens on all interfaces** (read), so others on your network could run code. Other websites can't: CORS returned 403.
- **Frontend (read):** `jobs.css` is never imported, two components are unused, and polling ignores errors.
- **`mvnw` was not executable** in Git, so `./mvnw` failed on Linux.
- **Secrets:** a pattern scan of all local history found none.

## Design I recommend
- **Isolation: a new locked-down container per job, never reused.** Compile and run took 793-850 ms, against 327-389 ms for a plain JVM process, which doesn't isolate files or network. gVisor is stronger but isn't installed here, so it becomes an optional runtime setting. nsjail in Docker generally needs privileged mode or loosened seccomp.
- **Docker socket:** only the worker gets it. It has no public port and uses a fixed container spec; users supply only source code. A filtering proxy that allows "create" is still close to root. The README will say to use a dedicated Linux host for untrusted users.
- **Trust:** job status comes from the container's exit and the worker's clock, never from what user code prints.
- **Queue: Redis Streams**, for its built-in pending list, delivery counts and claiming. Workers renew a lease; `XAUTOCLAIM` recovers dead workers' jobs. Three attempts, then a dead-letter stream. User errors, timeouts and out-of-memory are not retried.
- **Delivery:** at-least-once, so a job may run twice after a crash. An attempt number checked in a Lua script lets only the current attempt save a result. Redis append-only persistence is on, and measure the cost of syncing every write.
- **API:** `/api/v1` submit, status, cancel, paged list, health and metrics, with size limits, an idempotency key and expiring results. It binds to localhost by default.

## Order of work (one PR each, every fix with a test that failed first)
1. Sync, create and push `main`, fix the build, and commit the benchmark scripts with the **baseline from the old code**.
2. CI with tests, lint, build and dependency checks; upgrade Spring Boot and npm packages.
3. Isolation and the attack table.
4. Redis state, recovery and 20 worker-kill trials.
5. API, then the frontend.
6. Load tests at 1, 10, 50 and 100 jobs, then tuning, keeping results that didn't help.
7. README, `INTERVIEW.md`, resume bullets, and a check of the resume dates with the owner.

## Improvement ideas, best first
1. **Warm pool:** start single-use containers before jobs arrive. This targets the ~0.8 s start-up and gives a before/after number.
2. **Crash demo:** one script that kills a worker mid-job and shows recovery, recorded instead of a public demo.
3. **Compile cache** keyed by source and JDK, filled only by a sandbox that never runs user code, so one user can't poison another's classes.
4. **Live updates** over server-sent events instead of polling.
5. **Program input** (stdin and arguments), so jobs do more than print.
- **Remove:** unused components, DTOs and exceptions, `RedisConfig`, `HELP.md`, `report.md`, Lombok and the extra Jackson 2 dependency.

Sources: [Spring Boot support dates](https://endoflife.date/spring-boot), [XREADGROUP](https://redis.io/docs/latest/commands/xreadgroup/), [XAUTOCLAIM](https://redis.io/docs/latest/commands/xautoclaim/), [gVisor with Docker](https://gvisor.dev/docs/user_guide/docker), [nsjail](https://github.com/google/nsjail), [OSV](https://osv.dev).
