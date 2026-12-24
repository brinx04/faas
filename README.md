# FaaS Platform

Submit a Java program over HTTP; it is compiled and run in its own throwaway Docker container, with limits on time, memory, processes, network and output.

> **Work in progress.** Jobs are kept in memory, so a restart loses them. Redis and crash recovery are being built next. [docs/GAPS.md](docs/GAPS.md) lists what is proven and what is not, and [docs/RESULTS.md](docs/RESULTS.md) has the measurements.

## Run it

You need Docker (running), a JDK 21 or newer, and Node 24.

```sh
docker build -t faas-sandbox faas-sandbox        # the image jobs run in
cd faas-platform && ./mvnw spring-boot:run       # http://localhost:8080 (Windows: mvnw.cmd)
cd faas-frontend && npm ci && npm run dev        # http://localhost:5173, in a second terminal
```

```sh
curl -X POST localhost:8080/run -H "Content-Type: application/json" \
  -d '{"code":"public class Main { public static void main(String[] a) { System.out.println(42); } }","timeout":3}'
curl localhost:8080/jobs
```

Tests: `cd faas-platform && ./mvnw verify`. They start real containers, so Docker must be running.

## API

| Endpoint | Purpose |
|---|---|
| `POST /run` | Submit one job: `code`, and `timeout` in seconds (1 to 60, default 3) |
| `POST /run/batch` | Submit the same code `count` times (1 to 50), all accepted or none |
| `GET /jobs` | Every job since the server started |
| `GET /metrics`, `GET /health` | Counts, and whether the server is up |
| `GET /health/redis` | Whether Redis answers. Nothing uses Redis yet |

Bad input gets 400. When 1,000 jobs are already waiting, new ones get 429 with `Retry-After`.

## Limits on each job

- No network, no Linux capabilities, a non-root user and a read-only filesystem with 16 MB of temporary space
- 1 CPU, 256 MB of memory (128 MB Java heap) and 64 processes or threads
- 64 KB each of stdout and stderr, and 100,000 bytes of source code
- `timeout` covers only the program itself; starting the container and compiling have their own limits

The reasoning and the known weaknesses are in [docs/decisions/0001-job-isolation.md](docs/decisions/0001-job-isolation.md).

## Before you expose it

The server listens only on your own machine, and has no login: anyone who can reach it can run code and read every job. It also controls Docker, which is close to root on the host. Do not put it on a network.
