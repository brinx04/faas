# Measured results

Every number here comes from a script in `bench/`; raw output is in `bench/results/`. Blank means not measured or not measurable.

## Baseline: the original code

- **Commit measured:** `5eb6580` (original in-process executor, in-memory queue)
- **Date:** 2026-12-24
- **Machine:** 13th Gen Intel(R) Core(TM) i7-13650HX, 20 logical CPUs, 15.6 GB RAM, Windows 11, Docker 29.10.1 (Linux VM with 7.6 GB)
- **Conditions:** 14 unrelated containers were running, mostly idle. Compare only with runs made under similar conditions.

### Correctness and speed

`node bench/load.mjs 3 5`: a fresh server for each row and 20 warm-up jobs first. Each client submits a job, waits for it, then submits the next, for 5 seconds. "1000 at once" submits 1,000 jobs together. Each job compiles and prints its own unique text; correct means COMPLETED with exactly that text.

| Test | Run | Correct / submitted | Never seen finished | Jobs/min | p50 ms | p95 ms | `/jobs` broken at end |
|---|---|---|---|---|---|---|---|
| 1000 at once | 1 | 4 / 1000 | 0 | 13260 | 3173 | 4227 | no |
| 1 concurrent | 1 | 108 / 108 | 0 | 1294 | 33 | 102 | no |
| 10 concurrent | 1 | 16 / 913 | 2 | 10843 | 36 | 95 | no |
| 50 concurrent | 1 | 3 / 650 | 50 | 14855 | 187 | 257 | yes |
| 100 concurrent | 1 | 9 / 1823 | 3 | 21060 | 247 | 453 | no |
| 1000 at once | 2 | 5 / 1000 | 0 | 12332 | 3566 | 4657 | no |
| 1 concurrent | 2 | 148 / 148 | 0 | 1764 | 31 | 49 | no |
| 10 concurrent | 2 | 10 / 781 | 10 | 12917 | 36 | 78 | yes |
| 50 concurrent | 2 | 5 / 1446 | 50 | 19365 | 138 | 234 | yes |
| 100 concurrent | 2 | 3 / 509 | 100 | 10646 | 473 | 813 | no |
| 1000 at once | 3 | 0 / 1000 | 1000 |  |  |  | yes |
| 1 concurrent | 3 | 109 / 109 | 0 | 1302 | 34 | 115 | no |
| 10 concurrent | 3 | 17 / 1295 | 0 | 15473 | 32 | 66 | no |
| 50 concurrent | 3 | 9 / 769 | 50 | 16227 | 170 | 282 | yes |
| 100 concurrent | 3 | 5 / 884 | 100 | 13033 | 387 | 907 | yes |

**Speed counts jobs that finished, right or wrong.** Above one job at a time almost all of them were wrong, so those speeds are not a target to beat. Only the "1 concurrent" rows are both fast and correct.

"Never seen finished" means a client waited 15 seconds without seeing the result. The causes are jobs lost from the unlocked map and `/jobs` returning HTTP 500 once that map is corrupted. Latency is what a client sees, with the job list polled about every 20 ms.

### Start-up cost per job

At 1 concurrent, the server's own time to compile, load and run the job had a p50 of 12, 12, 12 ms (three runs). It is this low because nothing is isolated: the code runs inside the already warm server.

### Server killed mid-work

`node bench/crash-legacy.mjs 20`: 20 trials, two at a time. Each submits 10 jobs, kills the server after 1.5 s, restarts it and asks for the jobs.

- **Jobs accepted:** 200, of which 80 had finished before the kill
- **Jobs known after restart:** 0. Unfinished work and finished results were both lost.
- **Jobs run twice:** not applicable, as nothing is ever retried
- **Kill until the empty server answered again:** median 5109 ms (range 4687-7796). The jobs themselves never recovered.

### Attacks

`node bench/attacks.mjs`, one run each, in containers capped at 2 CPUs, 768 MB and 256 processes to protect the test machine. Those caps belong to the test, not to the original project.

| Attack | Reported status | What happened | Server alive |
|---|---|---|---|
| exit | no answer | Whole server stopped | **no** |
| infinite loop | TIMEOUT | Marked TIMEOUT, but still using 100.07% CPU afterwards | yes |
| fork bomb | FAILED | Hit the test container's process cap (255 still there afterwards); the server itself set no limit | yes |
| memory bomb | FAILED | Job failed; it had used up the heap shared with the server | yes |
| file read | COMPLETED | Succeeded: read `root:x:0:0:root:/root:/bin/bash` | yes |
| network call | COMPLETED | Succeeded: connected to the internet | yes |
| huge output | COMPLETED | Accepted: 41,943,040 characters kept in server memory | yes |

### Notes on the measurements

- An earlier crash run with four trials in parallel stopped with an error I did not capture, so its data was discarded. The 20 trials above are one complete run.
- Early load runs also aborted, once on a refused connection and once on `/jobs` returning 500. The script now retries refused connections (0 in the run above) and records broken listings.

## Isolated jobs: attacks again

- **Commit:** `f487687`, 2026-12-24, same machine, one run
- **How:** `node bench/attacks.mjs http://127.0.0.1:18300`. All seven ran one after another on the same server, with an ordinary job after each.

| Attack | Status | What stopped it | Server alive | Next job worked | Sandboxes left running |
|---|---|---|---|---|---|
| exit | COMPLETED | Container: only the job's own JVM ended | yes | yes | 0 |
| infinite loop | TIMEOUT | Worker clock: container removed at the limit | yes | yes | 0 |
| fork bomb | FAILED | Limit of 64 processes | yes | yes | 0 |
| memory bomb | FAILED | The job's own 128 MB heap, inside a 256 MB container | yes | yes | 0 |
| file read | COMPLETED | Read the throwaway container's own `/etc/passwd`; the server's files are not there | yes | yes | 0 |
| network call | FAILED | No network in the container | yes | yes | 0 |
| huge output | FAILED | Output cap; container removed | yes | yes | 0 |

A job that calls `System.exit(0)` counts as COMPLETED, because that is a normal way for a program to end. `JobIsolationTests` checks separately that a job cannot see the server's files, user or environment.

Speed and correctness at 1 to 1,000 concurrent jobs have not been measured for this version yet; that is step 6.
