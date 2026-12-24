# FaaS Platform

Submit a Java program over HTTP; it is compiled and run in its own throwaway Docker container, with limits on time, memory, processes, network and output.

> **Work in progress.** [docs/GAPS.md](docs/GAPS.md) lists what is proven and what is not, and [docs/RESULTS.md](docs/RESULTS.md) has the measurements.

## Run it

You need Docker with Compose.

```sh
docker compose up --build      # web page: http://localhost:8081, API: http://localhost:8080
```

```sh
curl -X POST localhost:8080/api/v1/jobs -H "Content-Type: application/json" \
  -d '{"code":"public class Main { public static void main(String[] a) { System.out.println(42); } }","timeoutSeconds":3}'
curl localhost:8080/api/v1/jobs
```

Tests: `cd faas-platform && ./mvnw verify` (needs JDK 21 or newer). They start real containers, so Docker must be running.

## How it works

1. The **API** checks a job and puts it in a queue in **Redis**. It has no access to Docker.
2. A **worker** takes the job on a 10-second lease, and renews the lease while the job runs.
3. The worker starts a new **sandbox** container for that job, sends it the code, and removes it afterwards.
4. The worker saves the result in Redis. If the worker dies first, the lease ends and another worker runs the job again.

So a job can start more than once, but only one result is recorded. After three lost attempts it is marked ABANDONED. See [decision 2](docs/decisions/0002-queue-and-recovery.md).

## API

| Endpoint | Purpose |
|---|---|
| `POST /api/v1/jobs` | Submit a job: `code`, and `timeoutSeconds` (1 to 60, default 3). An `Idempotency-Key` header makes it safe to send again |
| `GET /api/v1/jobs`, `GET /api/v1/jobs/{id}` | Recent jobs, or one job with its code |
| `POST /api/v1/jobs/{id}/cancel` | Cancel a waiting or running job |
| `GET /api/v1/jobs/abandoned` | Jobs given up after three attempts |
| `GET /api/v1/metrics`, `GET /api/v1/health` | Counts and workers, and whether the service is up |

| `POST /api/v1/functions` | Deploy a function: `name` and `code`. It is compiled once |
| `POST /api/v1/functions/{name}/invoke` | Call it with JSON and get JSON back. Optional `?version=` and `?timeoutSeconds=` |
| `GET /api/v1/functions`, `GET /api/v1/functions/{name}/versions` | List functions, or one function's versions and build errors |
| `DELETE /api/v1/functions/{name}` | Delete a function and all its versions |

Bad input gets 400. When 1,000 jobs are waiting or running, new ones get 429 with `Retry-After`. Finished jobs, and their idempotency keys, are kept for 1 hour, or less if together they use more than 40% of Redis's memory limit. New work gets 429 once Redis is 75% full, and `/health` then says `STORAGE_FULL`.

## Deploy once, call many times

```sh
curl -X POST localhost:8080/api/v1/functions -H "Content-Type: application/json" \
  -d '{"name":"echo","code":"public class Main { public static String handle(String input) { return input; } }"}'
curl -X POST localhost:8080/api/v1/functions/echo/invoke -H "Content-Type: application/json" -d '{"n":1}'
```

Each call runs in its own new sandbox, but skips compiling. See [decision 3](docs/decisions/0003-functions.md).

## Limits on each job

- No network, no Linux capabilities, a non-root user and a read-only filesystem with 16 MB of temporary space
- 1 CPU, 256 MB of memory (128 MB Java heap) and 64 processes or threads
- 64 KB each of stdout and stderr, and 100,000 bytes of source code
- `timeoutSeconds` covers only the program itself; starting the container and compiling have their own limits

The reasoning and the known weaknesses are in [docs/decisions/0001-job-isolation.md](docs/decisions/0001-job-isolation.md).

## Before you expose it

The ports are open only on your own machine, and there is no login: anyone who can reach the API can run code and read every job. The worker controls Docker, which is close to root on the host. Do not put it on a network.
