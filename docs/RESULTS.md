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

### Correction to the speeds above, 24 December 2026

The "Jobs/min" column is wrong, and is kept only as a record. The script divided by the time of the last finished job instead of the planned 5 seconds, so a run that broke early looked faster. It also led with finished jobs, when almost all of them were wrong. This table uses the full 5 seconds.

| Test | Run | Correct jobs/min | Finished jobs/min | First published | Correct, of submitted |
|---|---|---|---|---|---|
| 1 concurrent | 1 | 1296 | 1296 | 1294 | 100.0% |
| 10 concurrent | 1 | 192 | 10932 | 10843 | 1.8% |
| 50 concurrent | 1 | 36 | 7200 | 14855 | 0.5% |
| 100 concurrent | 1 | 108 | 21840 | 21060 | 0.5% |
| 1 concurrent | 2 | 1776 | 1776 | 1764 | 100.0% |
| 10 concurrent | 2 | 120 | 9252 | 12917 | 1.3% |
| 50 concurrent | 2 | 60 | 16752 | 19365 | 0.3% |
| 100 concurrent | 2 | 36 | 4908 | 10646 | 0.6% |
| 1 concurrent | 3 | 1308 | 1308 | 1302 | 100.0% |
| 10 concurrent | 3 | 204 | 15540 | 15473 | 1.3% |
| 50 concurrent | 3 | 108 | 8628 | 16227 | 1.2% |
| 100 concurrent | 3 | 60 | 9408 | 13033 | 0.6% |

- These are still upper limits: jobs that finished just after the 5 seconds are counted, because the raw data does not record when each job finished.
- The p50 and p95 columns above leave out jobs that never finished. They cannot be recalculated, because times for single jobs were not saved.
- "1000 at once" has no planned window, so it has no corrected rate.

### Start-up cost per job

At 1 concurrent, the server's own time to compile, load and run the job had a p50 of 12, 12, 12 ms (three runs). It is this low because nothing is isolated: the code runs inside the already warm server.

### Server killed mid-work

`node bench/crash-legacy.mjs 20`: 20 trials, two at a time. Each submits 10 jobs, kills the server after 1.5 s, restarts it and asks for the jobs.

- **Jobs accepted:** 200, of which 80 had finished before the kill
- **Jobs known after restart:** 0. Unfinished work and finished results were both lost.
- **Jobs run twice:** not applicable, as nothing is ever retried
- **Kill until the empty server answered again:** median 5109 ms (range 4687-7796). The jobs themselves never recovered.

### Attacks

`node bench/attacks-legacy.mjs`, one run each, in containers capped at 2 CPUs, 768 MB and 256 processes to protect the test machine. Those caps belong to the test, not to the original project.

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

- An earlier crash run with four trials in parallel stopped with an error that was not captured, so its data was discarded. The 20 trials above are one complete run.
- Early load runs also aborted, once on a refused connection and once on `/jobs` returning 500. The script now retries refused connections (0 in the run above) and records broken listings.

## Isolated jobs: attacks again

- **Commit:** `4aa4cf3`, 2026-12-24, same machine, one run
- **How:** `node bench/attacks-legacy.mjs http://127.0.0.1:18300`. All seven ran one after another on the same server, with an ordinary job after each.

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

Speed at 1 to 100 clients is in the short comparison at the end. A first attempt was thrown away: the benchmark's copy of this version failed every job because of Windows line endings, and the run was stopped when the computer ran low on memory.

## Faults found in the first isolated version

One-off checks on `4047d74`, 24 December 2026. They show that a fault existed, not how often it happens. All are fixed, with tests.

| Fault | What was seen |
|---|---|
| Honest jobs timed out, because the limit included starting the container and compiling | 11 of 40 hello-world jobs sent together with a 3 s limit |
| Containers were left behind when the limit passed while Docker was still creating them | 10 of 12 jobs with a 0 s limit |
| A kernel memory kill was reported as "exit code 9" | `OOMKilled=true` with exit code 9 |
| Any `timeout` was accepted | `1e15`, `0` and `-1` all got HTTP 200 |
| A long line that failed to compile was reported as too much output | 30,000 statements on one line |
| The unlocked job list lost jobs, also in the original code | 11, 385 and 3,684 of 8,000 jobs lost in three trials of the original |

## Redis version: faults, crashes and overload

Measured on 24 December 2026 on the same machine, with Docker Compose, one worker with 4 slots and empty data at the start.

### Honest jobs and leftover containers

`node bench/faults.mjs`, raw data in `faults.json`.

- **40 hello-world jobs together, 3 s limit:** 40 completed, 0 timed out. Before the fix, 11 of 40 timed out.
- **Ten rounds of 12 infinite loops, 1 s limit:** all 120 timed out as they should, and 0 containers were left after each round.

### Worker killed without warning

`node bench/crash.mjs 20`, raw data in `crash.json`. Each trial submits 9 jobs, kills the only worker 0.3 to 3.5 s later, and starts it again at once.

| | Original code | Redis version |
|---|---|---|
| Trials, jobs accepted | 20, 200 | 20, 180 |
| Lost | 200 | 0 |
| Correct output in the end | 0 | 180 |
| Started more than once | never retried | 80, all those running at the kill |
| Results recorded | 0 | 180, one per job |
| Kill until an interrupted job started again | never | median 9.0 s (7.8 to 10.0) |
| Kill until all interrupted jobs were done | never | median 13.5 s (12.5 to 14.2) |

At the kills 56 jobs were waiting and 80 were running. The trials included jobs made slow to compile and jobs that sleep for 3 s, but the exact stage each job was in was not recorded.

### Restarts, a frozen worker and overload

`node bench/recovery.mjs`, raw data in `recovery.json`. **Each scenario ran once** in this file.

| Scenario | Result |
|---|---|
| API restarted; API killed | 12 of 12 correct each time, none started twice |
| Redis restarted; Redis killed | 12 of 12 correct each time, none started twice |
| Worker restarted normally | 12 of 12 correct, none counted as a second attempt |
| Worker killed during an infinite loop | The sandbox kept running until the restarted worker removed it, 18.7 s after the kill |
| Worker frozen for 25 s | The other worker finished the job; the late result was refused |
| Worker dies on every attempt | ABANDONED after 3 attempts, and listed |
| 1,300 jobs sent at once | 1,001 accepted, 299 refused with 429; the slowest of 20 health checks took 5 ms |

These runs were made before one later fix, which stops a worker that gave a job back from changing it. That case has its own test in `JobStoreTests`.

## Short comparison: isolated version and Redis version

**One 20-second run per row, so treat small differences as noise.** The full comparison, five runs of 60 seconds, comes with the final design.

- **Measured:** 24 December 2026, `47a346c, 2894e75`. "Isolated" is `47a346c`: one process with jobs in memory. "Redis" is the Compose setup, with every change written to disk.
- **Conditions:** no other containers running, versions alternated, 4 jobs at a time in both. The computer was short of memory during the runs.
- **How:** `node bench/load.mjs --version=isolated,current --levels=1,10 --seconds=20 --runs=1`, then the same with `--levels=50,100`. Raw data in `short-isolated-current.json`.

| Clients | Version | Correct / sent | Correct jobs/min | p50 ms | p95 ms | Median wait in queue, ms |
|---|---|---|---|---|---|---|
| 1 | Isolated | 21 / 21 | 60 | 929 | 1223 | 0 |
| 1 | Redis | 23 / 23 | 66 | 840 | 1107 | 4 |
| 10 | Isolated | 89 / 89 | 237 | 2244 | 3122 | 1162 |
| 10 | Redis | 70 / 70 | 180 | 2977 | 5069 | 1758 |
| 50 | Isolated | 126 / 126 | 228 | 11697 | 12802 | 10685 |
| 50 | Redis | 118 / 118 | 204 | 12808 | 14354 | 11788 |
| 100 | Isolated | 176 / 176 | 228 | 22916 | 25739 | 21522 |
| 100 | Redis | 164 / 164 | 192 | 25322 | 28978 | 23817 |

- **Every job was correct in both versions**, up to 100 clients.
- **The Redis version was slower at 10 clients and above**, by 11% to 24% in correct jobs per minute. The cause has not been measured.
- **Neither version gets faster beyond 10 clients.** With 4 jobs at a time, extra jobs only wait longer: at 100 clients the wait is more than 90% of the median time.
- **Compiling is the largest step inside a job**, at about 380 to 590 ms. Calling a deployed function skips it.

## Attacks on the Redis version

- **Measured:** 25 December 2026, `1027c26`, `node bench/attacks.mjs 10`, raw data in `attacks.json`. Four slots, and the default limits.
- **How:** each attack ran 10 times under one API key, while another key sent 20 ordinary jobs. The storage attack was one long run. The other containers on the machine were running, so times are only a rough guide.
- **Result:** every attack ended as expected, the service stayed up, 520 of 520 ordinary jobs were correct, and no sandbox was left behind.

| Attack | How it ended | Slowest ordinary job, ms |
|---|---|---|
| nothing, for comparison | - | 820 |
| exit with success | 10 COMPLETED | 1780 |
| exit with an error | 10 RUNTIME_ERROR | 2893 |
| infinite loop | 10 TIMEOUT | 5002 |
| ignores being stopped | 10 TIMEOUT | 4729 |
| fork bomb | 10 RUNTIME_ERROR | 4738 |
| thread bomb | 10 RUNTIME_ERROR | 2923 |
| fill the heap | 10 OUT_OF_MEMORY | 3214 |
| fill direct memory | 10 OUT_OF_MEMORY | 3634 |
| fill class metadata | 10 TIMEOUT | 2844 |
| huge output | 10 OUTPUT_LIMIT | 1672 |
| slow endless output | 10 TIMEOUT | 3521 |
| fill the disk | 10 COMPLETED | 1952 |
| create endless files | 6 OUT_OF_MEMORY, 4 TIMEOUT | 5017 |
| write outside /tmp | 10 COMPLETED | 1881 |
| look for secrets | 10 COMPLETED | 1809 |
| look at other processes | 10 COMPLETED | 1694 |
| check own privileges | 10 COMPLETED | 1700 |
| reach the network | 10 COMPLETED | 1786 |
| fake the runner's signals | 10 COMPLETED | 1755 |
| compiler: memory | 10 COMPILE_ERROR | 2141 |
| compiler: time | 10 COMPILE_ERROR | 21014 |
| flood the queue with long jobs | 150 sent: 100 accepted, 50 refused | 4597 |
| fill storage with results, code and functions | 300 large jobs and 25 deploys; Redis peaked at 11% full, and 5 deploys over the limit were refused | 2150 |
| use another caller's jobs and functions | 10 rounds, 0 got through | 898 |
| send bad requests | 90 sent: 80 answered 400, 10 answered 401 | 1175 |

**One caller could delay another.** With all four slots taken by one key's slow compiles, an ordinary job waited up to 21 seconds. It was still correct.

"Compiler: memory" and "compiler: time" are reported as COMPILE_ERROR, with the reason in the message. The time one is 4 KB of source that keeps the compiler busy for more than 30 seconds; it is stopped at 20.

## One caller holding every slot: before and after the fix

`node bench/fairness.mjs 1 30`, raw data in `ci-fairness.json`. One key keeps slow compiles waiting the whole time, while another sends an ordinary job every 3 seconds. "Before" lets the busy key use all 4 slots, which was the default. "After" allows it 3.

**Measured on GitHub's machines on 25 December 2026, not on the laptop used above, so do not compare the times with other tables.** Two CI jobs, one run of 30 seconds and 10 ordinary jobs per row in each. Every job was correct.

| Case | CI job | p50 ms | Slowest ms | Slowest wait in queue, ms |
|---|---|---|---|---|
| No other caller | 1 | 526 | 642 | 4 |
| No other caller | 2 | 456 | 491 | 13 |
| Before | 1 | 18920 | 36914 | 35988 |
| Before | 2 | 18637 | 36592 | 35613 |
| After | 1 | 770 | 830 | 9 |
| After | 2 | 767 | 845 | 6 |

**The cost:** a key that is alone can use only 3 slots. With 4 clients on one key for 10 seconds, it completed 264 and 258 correct jobs per minute with 4 slots, and 246 and 252 with 3. Its p95 rose from 1014 and 1040 ms to 1455 and 1339 ms. These runs are too short to give an exact cost.

## Timed tests on GitHub's machines

Measured on 25 December 2026 with `benchmarks.yml`, which is started by hand. **Do not compare these times with the laptop tables above.**

- **The machines vary.** Each job gets its own, often with a different processor, so compare versions only between rows with the same run and machine. Those took turns on one machine.
- **The load generator shared the machine** with the service, Redis and the sandboxes, so these are the speeds of all of them together.
- **One key could use all 4 slots** in every test except the delay test. By default a key gets 3.
- Each figure is the median of the 60-second runs, with the lowest and highest run in brackets. At least 13 GB of memory was free in every timed run that recorded it; the worker-kill test checked memory but did not record it.
- Runs [1](https://github.com/brinx04/faas/actions/runs/51789094075) and [2](https://github.com/brinx04/faas/actions/runs/51789110692) are the full set, at commit `09b09f0`. Two jobs of run 2 failed before measuring, because a Maven download failed. Runs [3](https://github.com/brinx04/faas/actions/runs/51799130898) and [4](https://github.com/brinx04/faas/actions/runs/51799134834) repeat those tests at `f407306`, which has the same service code. Raw data, with the failed attempts, is in `bench/results/github/`, one folder per run.

### Highest steady rate

Work arrives on a fixed schedule. A rate counts only if all five runs had a p95 under 2 seconds **and** every result was correct. Time is from when a job was due until its result was seen.

| Work | Run | Machine | Rate per second | Correct / sent | p50 ms | p95 ms | Counts |
|---|---|---|---|---|---|---|---|
| Jobs | 1 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | 2.5 | 750 / 750 | 968 (959 to 984) | 1,081 (1,067 to 1,144) | **yes** |
| Jobs | 1 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | 3 | 900 / 900 | 2,685 (2,150 to 9,846) | 3,477 (2,514 to 13,168) | no |
| Jobs | 2 | Intel Xeon 6975P-C, 4 cores, 15.3 GB | | | | | failed before measuring |
| Jobs | 3 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 4 | 1,200 / 1,200 | 620 (616 to 627) | 702 (701 to 719) | **yes** |
| Jobs | 3 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 4.5 | 1,350 / 1,350 | 756 (737 to 805) | 1,019 (980 to 1,294) | **yes** |
| Jobs | 3 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 5 | 1,500 / 1,500 | 4,723 (4,199 to 5,241) | 5,950 (5,654 to 7,263) | no |
| Function calls | 1 | INTEL XEON PLATINUM 8573C, 4 cores, 15.6 GB | 8 | 2,400 / 2,400 | 477 (460 to 936) | 865 (635 to 1,222) | **yes** |
| Function calls | 1 | INTEL XEON PLATINUM 8573C, 4 cores, 15.6 GB | 10 | 3,000 / 3,000 | 10,293 (9,833 to 11,000) | 18,522 (18,350 to 20,680) | no |
| Function calls | 2 | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | 6 | 1,800 / 1,800 | 306 (305 to 308) | 372 (355 to 430) | **yes** |
| Function calls | 2 | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | 8 | 2,399 / 2,400 | 2,960 (2,226 to 4,637) | 4,320 (2,546 to 6,706) | no |
| Function calls | 3 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | 4 | 1,200 / 1,200 | 222 (218 to 224) | 259 (240 to 391) | **yes** |
| Function calls | 3 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | 6 | 1,799 / 1,800 | 265 (259 to 267) | 368 (293 to 705) | no |
| Function calls | 3 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | 8 | 2,400 / 2,400 | 327 (294 to 1,599) | 829 (420 to 2,971) | no |

- **Jobs: 2.5 per second on one machine and 4.5 on another.** The next step up, 0.5 more, failed on both.
- **Function calls: 8, 6 and 4 per second.** Rates went up in steps of 2. The 4 comes from a single call not answered in time at 6 per second; the p95 there was well under 2 seconds.
- **Just above the limit, waiting grows quickly,** because work arrives faster than it is finished.

**2 of 32,897 function calls were not answered within 30 seconds.** The API then answers that the call is still queued or running, and the test counted that as a failure. What became of those two calls was not recorded, so they may have finished later. One was at 8 per second in run 2, and one at 6 per second in run 3, when the service was not overloaded. See [below](#calls-that-were-not-answered-in-time) for the likely cause and the fix. All 28,642 ordinary jobs in these load tests were correct.

### Worker killed without warning

`node bench/crash.mjs 20`, run twice.

| | Run 1 | Run 2 |
|---|---|---|
| Machine | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB |
| Jobs accepted | 180 | 180 |
| Lost | 0 | 0 |
| Wrong result | 0 | 0 |
| Results recorded | 180, one per job | 180, one per job |
| Started twice | 80, all those running at the kill | 80, all those running at the kill |
| Kill until an interrupted job started again, ms | 9,235 (8,134 to 10,232) | 9,475 (8,218 to 10,202) |
| Kill until all interrupted jobs were done, ms | 13,567 (12,073 to 14,442) | 13,833 (12,774 to 14,508) |
| Sandboxes left behind | 0 | 0 |

### Delay behind a busy caller

`node bench/fairness.mjs 3 60`: one key keeps slow compiles waiting, and another sends an ordinary job every 3 seconds. "Before" allows the busy key 4 slots, "after" allows it 3. All 60 ordinary jobs per row were correct.

| Run | Machine | Case | p50 ms | p95 ms | Slowest ms |
|---|---|---|---|---|---|
| 1 | Intel Xeon Platinum 8370C @ 2.80GHz, 4 cores, 15.6 GB | No other caller | 670 (669 to 677) | 694 (689 to 708) | 743 |
| 1 | Intel Xeon Platinum 8370C @ 2.80GHz, 4 cores, 15.6 GB | Before the fix | 32,353 (32,339 to 32,424) | 54,655 (54,630 to 54,764) | 57,761 |
| 1 | Intel Xeon Platinum 8370C @ 2.80GHz, 4 cores, 15.6 GB | After the fix | 1,023 (1,014 to 1,055) | 1,126 (1,112 to 1,157) | 1,322 |
| 4 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | No other caller | 615 (552 to 650) | 652 (588 to 671) | 686 |
| 4 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | Before the fix | 32,317 (32,177 to 32,340) | 54,418 (54,364 to 54,484) | 57,389 |
| 4 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | After the fix | 924 (910 to 1,004) | 1,039 (1,039 to 1,188) | 1,218 |

### In-memory version against Redis

"In memory" is the isolated version before Redis, `47a346c`. "Redis" writes every change to disk before answering, and "Redis, once a second" does so every second. Sandbox time and other time are per job: "other" is saving the result and the gap before the slot's next job.

| Clients | Run | Machine | Version | Correct jobs/min | p95 ms | Sandbox ms | Other ms |
|---|---|---|---|---|---|---|---|
| 10 | 1 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | In memory | 281 (276 to 286) | 2,523 (2,429 to 2,636) | 843 | 2 |
| 10 | 1 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | Redis | 262 (250 to 270) | 2,784 (2,663 to 2,927) | 892 | 13 |
| 10 | 1 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | Redis, once a second | 262 (246 to 268) | 2,790 (2,659 to 3,013) | 899 | 10 |
| 10 | 2 | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | In memory | 184 (182 to 186) | 3,775 (3,694 to 3,860) | 1,278 | 3 |
| 10 | 2 | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | Redis | 164 (163 to 164) | 4,303 (4,245 to 4,403) | 1,434 | 14 |
| 10 | 2 | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | Redis, once a second | 163 (161 to 164) | 4,387 (4,370 to 4,446) | 1,440 | 12 |
| 50 | 1 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | In memory | 264 (258 to 279) | 11,960 (11,246 to 12,265) | 904 | 2 |
| 50 | 1 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | Redis | 222 (210 to 242) | 15,326 (13,816 to 15,987) | 1,053 | 16 |
| 50 | 1 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | Redis, once a second | 210 (206 to 228) | 16,141 (14,383 to 17,040) | 1,117 | 14 |
| 50 | 2 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | In memory | 228 (227 to 240) | 13,587 (12,728 to 14,515) | 1,036 | 2 |
| 50 | 2 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | Redis | 192 (180 to 196) | 17,291 (16,782 to 17,876) | 1,217 | 18 |
| 50 | 2 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | Redis, once a second | 192 (180 to 194) | 17,329 (17,017 to 19,112) | 1,227 | 12 |

- **The Redis version is slower, and it is not noise:** 7% to 16% fewer correct jobs per minute. In every comparison its best run was below the in-memory version's worst.
- **Saving to Redis is a small part of it.** Saving and fetching add about 11 to 16 ms per job. The other 49 to 181 ms is extra time inside the sandbox.
- **Writing to disk once a second was not faster,** so the safer setting stays.
- **Why sandboxes take longer is not known.** Two things differ and were not separated: the Redis version runs more processes on the same 4 cores, and the test asks for each of its jobs separately while it asks the in-memory version for one list.

### 4, 8 and 12 slots

24 clients, so there was always work waiting.

| Work | Run | Machine | Slots | Correct per minute | p95 ms |
|---|---|---|---|---|---|
| Jobs | 1 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | 4 | 214 (211 to 217) | 7,646 (7,478 to 8,048) |
| Jobs | 1 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | 8 | 211 (210 to 213) | 7,695 (7,532 to 7,800) |
| Jobs | 1 | AMD EPYC 9V74 80-Core, 4 cores, 15.6 GB | 12 | 206 (205 to 210) | 7,822 (7,803 to 7,850) |
| Jobs | 2 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 4 | 247 (235 to 254) | 6,769 (6,523 to 6,976) |
| Jobs | 2 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 8 | 229 (219 to 244) | 7,054 (6,788 to 7,376) |
| Jobs | 2 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 12 | 224 (216 to 235) | 7,455 (7,055 to 7,547) |
| Function calls | 1 | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | 4 | 441 (432 to 442) | 3,710 (3,686 to 3,778) |
| Function calls | 1 | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | 8 | 444 (440 to 449) | 3,698 (3,649 to 3,710) |
| Function calls | 1 | AMD EPYC 7763 64-Core, 4 cores, 15.6 GB | 12 | 440 (433 to 443) | 3,745 (3,708 to 3,900) |
| Function calls | 2 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 4 | 576 (540 to 610) | 2,758 (2,562 to 2,880) |
| Function calls | 2 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 8 | 613 (599 to 645) | 2,662 (2,513 to 2,673) |
| Function calls | 2 | AMD EPYC 9V45 96-Core, 4 cores, 15.6 GB | 12 | 635 (569 to 643) | 2,637 (2,559 to 2,889) |

- **More slots did not help jobs.** The median fell a little with 8 slots and again with 12, though the runs partly overlap. The 4 cores are already busy, so each job only takes longer.
- **For function calls the results are mixed.** One machine showed no difference. On the other, 8 and 12 slots had higher medians, but the runs overlap.
- The default stays at 4 slots. A machine with more cores may give a different answer.

## Calls that were not answered in time

**A likely cause was found and fixed. It is not confirmed that it caused the two calls above,** because the worker's log was not kept then.

- **The fault:** the worker waited up to 30 seconds for Docker to create a container, and as long again to start it. The API also waits 30 seconds for a call. So one hang in Docker held a slot and left the call without an answer, and the job ran again only after its lease ended.
- **Forced in a test:** `HangingDockerTests` uses a docker command that hangs once, on `create` or on `start`. On the old code both calls got HTTP 202 after 30.0 seconds. With the fix both are answered with the right result in under 20 seconds, on the job's first attempt.
- **The fix:** each step may take 10 seconds. A container that does not start is replaced once, in the same slot. It has not been given any code by then, so nothing runs twice.

### Why 10 seconds

On a machine that is only busy, containers start quickly. These are the slowest, from [a run on the old limit](https://github.com/brinx04/faas/actions/runs/51808048127) with 24 clients and 4 cores. All 16,155 jobs and calls in it were correct.

| Work | Machine | Sandboxes at once | Containers | Slowest create, ms | Slowest start, ms |
|---|---|---|---|---|---|
| Jobs | INTEL XEON PLATINUM 8573C | 4 | 1,285 | 236 | 403 |
| Jobs | INTEL XEON PLATINUM 8573C | 8 | 1,258 | 591 | 821 |
| Jobs | INTEL XEON PLATINUM 8573C | 12 | 1,250 | 1,072 | 1,463 |
| Function calls | Intel Xeon 6975P-C | 4 | 4,087 | 150 | 267 |
| Function calls | Intel Xeon 6975P-C | 8 | 4,149 | 314 | 491 |
| Function calls | Intel Xeon 6975P-C | 12 | 4,126 | 633 | 730 |

A limit of 5 seconds looked safe from this, but it was not on a slower machine. In [this run](https://github.com/brinx04/faas/actions/runs/51819503275), 20 extra containers used up the processor while 24 clients sent jobs, three runs of 60 seconds per row.

| Slots | Limit | Correct / sent | Slowest create, ms | Slowest start, ms | Sandboxes replaced |
|---|---|---|---|---|---|
| 4 | 5 s | 191 / 191 | 1,554 | 2,046 | 0 |
| 4 | 10 s | 194 / 194 | 1,361 | 2,073 | 0 |
| 4 | 30 s | 191 / 191 | 1,776 | 1,986 | 0 |
| 12 | 5 s | 186 / 186 | 4,965 | 5,198 | 35 |
| 12 | 10 s | 215 / 215 | 5,594 | 6,679 | 0 |
| 12 | 30 s | 212 / 212 | 5,566 | 6,778 | 0 |

- **With 12 slots, 5 seconds replaced sandboxes that were only slow.** With the default 4 slots it did not. Some jobs failed twice and had to wait for their lease to end. Containers over the limit are not in the "slowest" columns, because they were stopped.
- **10 seconds replaced none,** and one hang still leaves about 19 of the caller's 30 seconds.
- An even slower machine may need more. Set `FAAS_START_LIMIT`, and watch `sandboxRetries` in `/metrics`.

### Long run with the fix

[This run](https://github.com/brinx04/faas/actions/runs/51811058866), at commit `b3c7e9c`, used a limit of 5 seconds. No container came near it, so 10 seconds would have given the same result. The run sent 4 function calls per second to each of ten separate machines, in three runs of 290 seconds each. The load generator shared each machine. The worker's logs are kept with the raw data.

| | Result |
|---|---|
| Calls sent | 34,800 |
| Answered correctly | 34,800 |
| Not answered within 30 s | 0 |
| Sandboxes replaced | 0 at create, 0 at start |
| p95 of the 30 runs, ms | 268 (182 to 702) |
| Slowest answer, ms | 1,395 |
| Slowest create and start, ms | 697 and 891 |

**No hang happened in this run,** so the fix is shown to work only with a forced hang. At the earlier rate about two unanswered calls would have been expected, so seeing none does not prove that the original cause is gone.

One of the ten parts failed before measuring, because a Maven download failed. It was started again, and its second try is the one counted.
