# Gap audit

First checked on 24 December 2026 against `c86f62e`, the first commit on `main` with isolated jobs. Updated the same day for the fault fixes and the Redis version.

- **Proven:** a repeatable test or a saved result shows it.
- **Built, unproven:** the code exists, but nothing repeatable covers it, or it was only tried once.
- **Missing:** not there, or shown not to work.

"Probe" means a one-off run on this commit during the audit. It is enough to show a fault, not to prove safety. [Tests] are in `JobIsolationTests`, which runs in CI on every pull request and on `main` ([first run](https://github.com/brinx04/faas/actions/runs/51621578987)).

[Tests]: ../faas-platform/src/test/java/com/example/faas/JobIsolationTests.java

## Faults in the isolated version

Found by this audit. All six are fixed; the evidence column shows how each one was found.

| # | Fault | Evidence | Status |
|---|---|---|---|
| F1 | **Honest jobs time out.** The limit includes starting the container and compiling, and the UI and API default is 3 s. | Probe: 11 of 40 hello-world jobs submitted together ended as TIMEOUT; server time per job had a median of 2,408 ms and a maximum of 4,948 ms | Fixed |
| F2 | **Containers leak.** If the limit passes while Docker is still creating the container, the clean-up runs first and finds nothing to remove. The container's own time limit does not help, because it never started. | Probe: 12 jobs with a 0 s limit left 10 containers in state "Created" | Fixed |
| F3 | **Out of memory is misreported.** When the kernel kills the job for memory the exit code is 9, but the code only checks Docker's memory flag for 137. The user sees "exit code 9". | Probe: exit code 9 with `OOMKilled=true` | Fixed |
| F4 | **Huge or negative `timeout` is accepted.** `1e15` holds a worker for good, so four such requests stop the service. | Probe: HTTP 200 for `1e15`, `0` and `-1`; `count=-5` also returns 200 | Fixed |
| F5 | **A very long line that fails to compile is reported as "Output limit exceeded"**, because the compiler repeats the line in its message. | Probe: 30,000 statements on one line | Fixed |
| F6 | **The README on `main` still credits Redis with "job/state handling".** Nothing is stored in Redis. | Reading the code | Fixed |

## Stage 2: measurements

| Item | State | Evidence |
|---|---|---|
| 2.1 Same time window for every rate | Built, unproven | `load.mjs` now uses the full window. Short runs only so far |
| 2.2 Lead with correct jobs per minute | Built, unproven | Corrected in [RESULTS](RESULTS.md); the new script leads with correct jobs |
| 2.3 Unfinished jobs beside p50 and p95 | Built, unproven | The new script counts failures as infinitely slow. Short runs only so far |
| 2.4 Runs of 60 s, five times, median and range | Missing | Runs were 5 s, three times |
| 2.5 Steady arrival rate | Built, unproven | `--rates` sends on a fixed schedule. Not run yet |
| 2.6 Time split by stage | Built, unproven | Every job records its create, start, compile and run times |
| 2.7 Quiet machine, alternating versions | Missing | 14 other containers were running; versions were not alternated |
| 2.8 Dated correction beside the original table | Proven | [RESULTS](RESULTS.md), with the original table kept |

## Stage 3: correctness and recovery

| Item | State | Evidence |
|---|---|---|
| 3.1 Correct under load | Built, unproven | 100% correct at 1 to 100 clients, one run each: [RESULTS](RESULTS.md). No 1,000-job run yet |
| 3.2 Jobs and worker state in Redis | Proven | API, worker and Redis restarts lost nothing: [RESULTS](RESULTS.md) |
| 3.3 Worker killed, 20 trials | Proven | 180 accepted, 0 lost in 20 trials: [RESULTS](RESULTS.md) |
| 3.4 Leftover sandboxes after a worker dies | Proven | Test in `JobIsolationTests`, and [RESULTS](RESULTS.md) |
| 3.5 Slow workers cannot overwrite newer results | Proven | Tests in `JobStoreTests`, and the frozen worker in [RESULTS](RESULTS.md) |
| 3.6 Exact wording on delivery | Proven | [Decision 2](decisions/0002-queue-and-recovery.md) |
| 3.7 Crashing jobs go to a failed list | Proven | Test in `JobStoreTests`, and [RESULTS](RESULTS.md) |
| 3.8 Bounded queue and 429 | Proven | Tests in `JobApiTests`, and 1,300 jobs in [RESULTS](RESULTS.md) |
| 3.9 Job list safe under concurrent use | Proven | Jobs are in Redis and every change is one script; 100 jobs, each taken once, in `JobStoreTests` |

## Stage 4: sandbox

| Item | State | Evidence |
|---|---|---|
| 4.1 Normal jobs during an attack | Missing | Attacks were only followed by a normal job |
| 4.2 Compiling inside the sandbox | Proven | It was never in the worker: [Runner.java](../faas-sandbox/Runner.java) compiles in the container, and the compile-error test covers it. A deliberately slow compile has not been tested |
| 4.3 Disk, inodes, direct memory | Built, unproven | Probe: stopped by the 16 MB temp space, container memory and heap limit. The inode case is F3 |
| 4.3 Slow endless output, ignoring shutdown | Built, unproven | Probe: both ended as TIMEOUT |
| 4.3 Faking the runner's own status | Built, unproven | No markers to fake: status comes from the exit code. Probe: exiting with 120 shows "Compilation failed", for that job only |
| 4.3 Class metadata, `/proc`, very large source | Missing | Not tested. Source size is unlimited |
| 4.3 Negative or huge `count` and `timeout` | Proven | Tests in `JobApiTests`; `count` no longer exists |
| 4.4 Hardening | Built, unproven | Probe from inside: user 65534, no capabilities, `NoNewPrivs` 1, seccomp filter on, root read-only, no Docker socket, nothing secret in the environment. Swap is off in the command. Needs a test |
| 4.5 Docker socket threat model | Missing | The API no longer has Docker access; only the worker does. The threat model is still to be written |
| 4.6 Honest programs within the limits | Built, unproven | Probe: a pool of 40 threads, a parallel stream and 100 MB of heap all worked. A pool of 60 failed at thread 51, with JVM warnings mixed into the program's output |
| 4.7 Separate outcomes | Proven | Each outcome has its own status, with the exit code: `JobIsolationTests` |
| 4.8 Callers kept apart | Missing | Probe: `/jobs` gives everyone every job and its code. The server listens only on localhost by default |
| 4.9 Each attack 10 times, in CI | Missing | Seven attacks ran once; six kinds are tested once per CI run |

## Stage 5

| Item | State | Evidence |
|---|---|---|
| A. Deploy once, invoke many times | Proven | `FunctionStoreTests` and `FunctionTests`, in real sandboxes. The speed gain has only been seen in a 15-call check, not measured properly |
| B. Cost of isolation, one change at a time | Missing | Only early figures: 793-850 ms alone; about 2,400 ms median in the F1 probe with four workers |
| B. gVisor | Missing | A setting exists but is untested, and `runsc` is not installed here |
| C. How many ready sandboxes to keep | Missing | Optional and last |

## Finishing

| Item | State | Evidence |
|---|---|---|
| `main` exists and CI passes | Proven | [CI run](https://github.com/brinx04/faas/actions/runs/51621578987): backend, frontend and dependencies all passed |
| `main` is the default branch | Proven | Switched on 24 December 2026 |
| `docker compose up` | Built, unproven | Redis, API and worker were started this way for every run above. The web page has not been checked in a browser |
| Fresh clone runs from the README | Built, unproven | Steps are in the README; not tried on a fresh clone |
| Job retention and storage limits | Proven | `StorageTests` (Redis limited to 20 MB) and `TrimmingTests` |
| Sandbox image pinned and scanned | Missing | The base image uses a moving tag, and CI scans only Maven and npm packages |
| INTERVIEW.md, threat model, demo, resume bullets | Missing | |
