# Gap audit

Checked on 24 December 2026 against `c86f62e`, the first commit on `main` with isolated jobs.

- **Proven:** a repeatable test or a saved result shows it.
- **Built, unproven:** the code exists, but nothing repeatable covers it, or it was only tried once.
- **Missing:** not there, or shown not to work.

"Probe" means a one-off run on this commit during the audit. It is enough to show a fault, not to prove safety. [Tests] are in `JobIsolationTests`, which runs in CI on every pull request and on `main` ([first run](https://github.com/brinx04/faas/actions/runs/51621578987)).

[Tests]: ../faas-platform/src/test/java/com/example/faas/JobIsolationTests.java

## Faults in the isolated version

Found by this audit, in the order I would fix them.

| # | Fault | Evidence | Status |
|---|---|---|---|
| F1 | **Honest jobs time out.** The limit includes starting the container and compiling, and the UI and API default is 3 s. | Probe: 11 of 40 hello-world jobs submitted together ended as TIMEOUT; server time per job had a median of 2,408 ms and a maximum of 4,948 ms | Missing |
| F2 | **Containers leak.** If the limit passes while Docker is still creating the container, the clean-up runs first and finds nothing to remove. The container's own time limit does not help, because it never started. | Probe: 12 jobs with a 0 s limit left 10 containers in state "Created" | Missing |
| F3 | **Out of memory is misreported.** When the kernel kills the job for memory the exit code is 9, but the code only checks Docker's memory flag for 137. The user sees "exit code 9". | Probe: exit code 9 with `OOMKilled=true` | Missing |
| F4 | **Huge or negative `timeout` is accepted.** `1e15` holds a worker for good, so four such requests stop the service. | Probe: HTTP 200 for `1e15`, `0` and `-1`; `count=-5` also returns 200 | Missing |
| F5 | **A very long line that fails to compile is reported as "Output limit exceeded"**, because the compiler repeats the line in its message. | Probe: 30,000 statements on one line | Missing |
| F6 | **The README on `main` still credits Redis with "job/state handling".** Nothing is stored in Redis. | Reading the code | Missing |

## Stage 2: measurements

| Item | State | Evidence |
|---|---|---|
| 2.1 Same time window for every rate | Missing | The review is right: `bench/load.mjs` divides by the time of the last finished job. "50 concurrent, run 1" used 2.42 s, not 5 s: 14,855 per minute becomes 7,200. "100 concurrent, run 2" used 2.31 s: 10,646 becomes 4,908 |
| 2.2 Lead with correct jobs per minute | Missing | The review's figures match the raw data: 77 of 9,070 (0.85%) and 9 of 3,000. Correct jobs per minute over the planned 5 s: 1,296 to 1,776 at 1 concurrent, 36 to 204 at 10 to 100 |
| 2.3 Unfinished jobs beside p50 and p95 | Missing | The count is in the table, but the percentiles leave those jobs out |
| 2.4 Runs of 60 s, five times, median and range | Missing | Runs were 5 s, three times |
| 2.5 Steady arrival rate | Missing | Every client waits for its job first |
| 2.6 Time split by stage | Missing | Only one total per job is recorded |
| 2.7 Quiet machine, alternating versions | Missing | 14 other containers were running; versions were not alternated |
| 2.8 Dated correction beside the original table | Missing | Due with 2.1 |

## Stage 3: correctness and recovery

| Item | State | Evidence |
|---|---|---|
| 3.1 Correct under load | Built, unproven | [Tests]: 20 jobs together keep their own output. One-off: 100 of 100 correct, twice, with a 30 s limit. No 1,000-job run, and F1 applies at short limits |
| 3.2 Jobs and worker state in Redis | Missing | The queue and job list are still in memory, so any restart loses everything |
| 3.3 Worker killed, 20 trials | Missing | Only the original code was measured: 0 of 200 known after restart |
| 3.4 Leftover sandboxes after a worker dies | Built, unproven | One-off with an infinite loop: the sandbox ended itself about 30 s after the kill (20 s limit plus 10 s), but the stopped container stayed. Nothing removes it |
| 3.5 Slow workers cannot overwrite newer results | Missing | No leases or retries exist yet |
| 3.6 Exact wording on delivery | Missing | The plan says at-least-once; there is no retry to describe yet |
| 3.7 Crashing jobs go to a failed list | Missing | |
| 3.8 Bounded queue and 429 | Missing | The queue has no limit |
| 3.9 Job list safe under concurrent use | Missing | Still the unlocked map that lost up to 3,684 of 8,000 jobs in the first audit |

## Stage 4: sandbox

| Item | State | Evidence |
|---|---|---|
| 4.1 Normal jobs during an attack | Missing | Attacks were only followed by a normal job |
| 4.2 Compiling inside the sandbox | Proven | It was never in the worker: [Runner.java](../faas-sandbox/Runner.java) compiles in the container, and the compile-error test covers it. A deliberately slow compile has not been tested |
| 4.3 Disk, inodes, direct memory | Built, unproven | Probe: stopped by the 16 MB temp space, container memory and heap limit. The inode case is F3 |
| 4.3 Slow endless output, ignoring shutdown | Built, unproven | Probe: both ended as TIMEOUT |
| 4.3 Faking the runner's own status | Built, unproven | No markers to fake: status comes from the exit code. Probe: exiting with 120 shows "Compilation failed", for that job only |
| 4.3 Class metadata, `/proc`, very large source | Missing | Not tested. Source size is unlimited |
| 4.3 Negative or huge `count` and `timeout` | Missing | F4 |
| 4.4 Hardening | Built, unproven | Probe from inside: user 65534, no capabilities, `NoNewPrivs` 1, seccomp filter on, root read-only, no Docker socket, nothing secret in the environment. Swap is off in the command. Needs a test |
| 4.5 Docker socket threat model | Missing | The risk is described in [decision 1](decisions/0001-job-isolation.md). The API and the workers share one process, so the API has Docker access too |
| 4.6 Honest programs within the limits | Built, unproven | Probe: a pool of 40 threads, a parallel stream and 100 MB of heap all worked. A pool of 60 failed at thread 51, with JVM warnings mixed into the program's output |
| 4.7 Separate outcomes | Missing | Failures share one FAILED status and the exit code is only text. `System.exit(1)` is already FAILED, not success |
| 4.8 Callers kept apart | Missing | Probe: `/jobs` gives everyone every job and its code. The server listens only on localhost by default |
| 4.9 Each attack 10 times, in CI | Missing | Seven attacks ran once; six kinds are tested once per CI run |

## Stage 5

| Item | State | Evidence |
|---|---|---|
| A. Deploy once, invoke many times | Missing | Only one-off code can be run |
| B. Cost of isolation, one change at a time | Missing | Only early figures: 793-850 ms alone; about 2,400 ms median in the F1 probe with four workers |
| B. gVisor | Missing | A setting exists but is untested, and `runsc` is not installed here |
| C. How many ready sandboxes to keep | Missing | Optional and last |

## Finishing

| Item | State | Evidence |
|---|---|---|
| `main` exists and CI passes | Proven | [CI run](https://github.com/brinx04/faas/actions/runs/51621578987): backend, frontend and dependencies all passed |
| `main` is the default branch | Missing | Needs the owner's click |
| `docker compose up` | Missing | No Compose file |
| Fresh clone runs from the README | Missing | The README has no run steps |
| Job retention | Missing | Finished jobs stay in memory until restart |
| Sandbox image pinned and scanned | Missing | The base image uses a moving tag, and CI scans only Maven and npm packages |
| INTERVIEW.md, threat model, demo, resume bullets | Missing | |
