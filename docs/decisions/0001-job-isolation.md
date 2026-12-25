# 1. Run every job in its own throwaway container

**Date:** 24 December 2026

## Problem
Jobs ran inside the server. They mixed up each other's output, could stop the server, and could read its files and environment.

## Options
| Option | Isolation | Cost seen here | Ease of running |
|---|---|---|---|
| Separate JVM process | Separate memory only; same files, network and user | 327-389 ms per job | Easiest |
| Locked-down container | Own files, no network, kernel limits; shares the host kernel | 793-850 ms per job | Needs Docker |
| gVisor (`runsc`) | Also puts a user-space kernel between the job and the host | Not measured: not installed here | Needs a Linux host set up for it |
| nsjail | Similar kernel features to a container | Not measured | Inside Docker it generally needs `--privileged` or a loosened seccomp profile |

Times are for compiling and running a one-line program, 8 runs each, on the machine described in RESULTS.md.

## Decision
One new container per job, never reused. gVisor can be switched on with `faas.sandbox.runtime=runsc`; this has not been tested.

- No network, no capabilities, non-root user, read-only files plus 16 MB of temporary space.
- 1 CPU, 256 MB of memory with no swap, 64 processes or threads, 64 KB each of stdout and stderr.
- Source code arrives on stdin, so it never touches a command line or the host's disk.
- Compiling also happens inside the container, because the compiler is reading untrusted input.
- The result comes from the container's exit code and the worker's clock, not from anything the program prints.
- **A container that does not start is replaced once.** Docker sometimes hangs, so creating and starting may take 10 seconds each. The code is sent only after the runner says it has started, so replacing the container cannot run anything twice. If the second one fails too, the job waits for its lease to end and is tried again. The worker logs each replacement, and `/metrics` counts them.
- Starting, compiling (20 s) and running (the job's own limit) are timed separately. The runner in the container signals when it has started and when it has compiled. Both signals come before any user code runs, so user code cannot fake them.
- `timeout` runs as process 1 in the container and ends it 10 seconds after all three limits together, even if the server has died.
- The container is created and started in two steps. Creating is always waited for, so the clean-up always has a container to remove.

## The Docker socket
Whatever starts containers can control the host, so access to the socket is close to root. A filtering proxy does not change that while it allows creating containers. Here the service builds the whole `docker run` command itself and takes nothing from the request except the source code. The API and the workers are separate processes, and only the workers have Docker access.

## Trade-offs and known limits
- Starting a container for each job is much slower than running it in the server. Containers started in advance, still used only once, could reduce this; that has not been measured.
- Containers share the host's kernel, so a kernel bug could let a job out. Use a dedicated host, and gVisor, for people you do not trust.
- If a worker dies, its containers stay until another worker, or its own restart, removes them. See [decision 2](0002-queue-and-recovery.md).
