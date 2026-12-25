# FaaS Platform

Submit a Java program over HTTP; it is compiled and run in its own throwaway Docker container, with limits on time, memory, processes, network and output.

Measurements are in [docs/RESULTS.md](docs/RESULTS.md), and what is still untested is under [Known limits](#known-limits).

## Run it

You need Docker with Compose.

```sh
docker compose up --build --detach      # web page: http://localhost:8081, API: http://localhost:8080
docker compose exec api keys add me     # prints your API key, once
```

```sh
curl -X POST -H "Authorization: Bearer $KEY" localhost:8080/api/v1/jobs -H "Content-Type: application/json" \
  -d '{"code":"public class Main { public static void main(String[] a) { System.out.println(42); } }","timeoutSeconds":3}'
curl -H "Authorization: Bearer $KEY" localhost:8080/api/v1/jobs
```

Tests: `cd faas-platform && ./mvnw verify` (needs JDK 21 or newer). They start real containers, so Docker must be running.

## How it works

1. The **API** checks a job and puts it in a queue in **Redis**. It has no access to Docker.
2. A **worker** takes the job on a 10-second lease, and renews the lease while the job runs.
3. The worker starts a new **sandbox** container for that job, sends it the code, and removes it afterwards.
4. The worker saves the result in Redis. If the worker dies first, the lease ends and another worker runs the job again.

So a job can start more than once, but only one result is recorded. After three lost attempts it is marked ABANDONED. See [decision 2](docs/decisions/0002-queue-and-recovery.md).

## API keys

Everything except `/api/v1/health` needs a key. Each key belongs to a name, and that name sees and changes only its own jobs and functions. `keys revoke <name>` removes all its keys.

| Limit per name | Default |
|---|---|
| Waiting and running jobs | 100 |
| Jobs running or next in line; the rest wait behind other callers | 3, one fewer than the worker slots |
| Function versions | 20 |
| Storage for finished jobs | 10% of Redis |

## API

| Endpoint | Purpose |
|---|---|
| `POST /api/v1/jobs` | Submit a job: `code`, and `timeoutSeconds` (1 to 60, default 3). An `Idempotency-Key` header makes it safe to send again |
| `GET /api/v1/jobs`, `GET /api/v1/jobs/{id}` | Recent jobs, or one job with its code |
| `POST /api/v1/jobs/{id}/cancel` | Cancel a waiting or running job |
| `GET /api/v1/jobs/abandoned` | Jobs given up after three attempts |
| `GET /api/v1/metrics`, `GET /api/v1/health` | Your own counts, the workers, storage and replaced sandboxes, and whether the service is up |
| `POST /api/v1/functions` | Deploy a function: `name` and `code`. It is compiled once |
| `POST /api/v1/functions/{name}/invoke` | Call it with JSON and get JSON back. Optional `?version=` and `?timeoutSeconds=` |
| `GET /api/v1/functions`, `GET /api/v1/functions/{name}/versions` | List functions, or one function's versions and build errors |
| `DELETE /api/v1/functions/{name}` | Delete a function and all its versions |

Bad input gets 400. When 1,000 jobs are waiting or running, new ones get 429 with `Retry-After`. Finished jobs, and their idempotency keys, are kept for 1 hour, or less if together they use more than 40% of Redis's memory limit. New work gets 429 once Redis is 75% full, and `/health` then says `STORAGE_FULL`.

## Deploy once, call many times

```sh
curl -X POST -H "Authorization: Bearer $KEY" localhost:8080/api/v1/functions -H "Content-Type: application/json" \
  -d '{"name":"echo","code":"public class Main { public static String handle(String input) { return input; } }"}'
curl -X POST -H "Authorization: Bearer $KEY" localhost:8080/api/v1/functions/echo/invoke -H "Content-Type: application/json" -d '{"n":1}'
```

Each call runs in its own new sandbox, but skips compiling. See [decision 3](docs/decisions/0003-functions.md).

## Limits on each job

- No network, no Linux capabilities, a non-root user and a read-only filesystem with 16 MB of temporary space
- 1 CPU, 256 MB of memory (128 MB Java heap) and 64 processes or threads
- 64 KB each of stdout and stderr, and 100,000 bytes of source code
- `timeoutSeconds` covers only the program itself; starting the container and compiling have their own limits

The reasoning and the known weaknesses are in [docs/decisions/0001-job-isolation.md](docs/decisions/0001-job-isolation.md).

## Measured

On GitHub's 4-core machines, 25 December 2026. Details, ranges and raw data are in [docs/RESULTS.md](docs/RESULTS.md#timed-tests-on-githubs-machines).

| Question | Result |
|---|---|
| Highest steady rate with p95 under 2 s and every result correct, 4 slots | Jobs: 2.5 and 4.5 per second on two machines. Function calls: 4, 6 and 8 per second on three |
| Worker killed 40 times with 360 jobs accepted | 0 lost, 0 wrong. All 160 running jobs were started again, after a median of about 9 s |
| Median time of an ordinary job while another caller keeps the service busy, before and after the slot limit | About 32 s before, about 1 s after |
| 4, 8 or 12 slots | More slots did not make jobs faster on 4 cores |

## Known limits

- **Callers can still delay each other.** One key always leaves a worker slot free, but two busy keys together can fill every slot.
- **It is a single-machine setup.** There is one Redis, and losing its disk loses the jobs. A power cut has not been tested.
- **A function call may be answered late.** In the load tests, 2 of 32,897 calls were not answered within 30 seconds. A hang in Docker could cause that and is now handled, but it is not confirmed as the cause. In a later run all 34,800 calls were answered.
- **The Redis version is slower than the older in-memory one,** by 7% to 16% in jobs per minute. Most of the extra time is inside the sandbox, not in Redis.
- **Speed depends on the machine.** The rates above come from 4-core machines with the load generator on the same machine. A run of 1,000 jobs sent at once has not been measured.
- **gVisor is untested.** A setting for it exists, but it has never been run.
- **Container images are not scanned.** CI scans the Maven and npm packages only, and the base images use moving tags.
- **The web page has no automated tests.**

## Before you expose it

The ports are open only on your own machine, and everything travels unencrypted, API keys included. The worker controls Docker, which is close to root on the host. Do not put it on a network. The [threat model](docs/THREAT_MODEL.md) says what is protected and what is not.

## Licence

[MIT](LICENSE)
