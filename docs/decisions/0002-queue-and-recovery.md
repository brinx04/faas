# 2. Keep jobs in Redis Streams, and recover them with leases

**Date:** 24 December 2026

## Problem
Jobs and results lived in the server's memory. A restart lost all of them, and nothing limited how many could wait.

## Decision
- **One Redis stream holds the queue.** A consumer group hands each entry to one worker. Streams were chosen because they record who holds each entry and for how long, which a plain list does not.
- **A worker holds a job on a 10-second lease** and renews it every 2 seconds. If the worker dies, the lease runs out and another worker takes the job.
- **Every change of state is one Lua script.** A crash therefore cannot leave a job half changed, for example taken from the queue but not marked as running.
- **Three attempts, then ABANDONED.** Only a lost worker or a sandbox that could not run causes a retry. Wrong code, timeouts and memory failures are the job's own result and are not retried.
- **The API and the workers are separate processes.** Only the worker has the Docker socket.
- **The queue holds at most 1,000 waiting and running jobs.** After that, submitting returns 429.
- **Redis writes to disk before it answers** (`appendfsync always`) and never evicts. Writing once a second instead was not faster in the [timed tests](../RESULTS.md#in-memory-version-against-redis).

## Sharing the worker slots
One key may have at most 3 jobs running or next in line, one fewer than the 4 worker slots. The rest wait in that key's own line. With a limit of 4, one key's slow jobs could hold every slot and make everyone else wait.

- **The cost:** a key that is alone cannot use the last slot, which stays empty.
- **Why not lend the last slot out?** It could only be given back by stopping a running job, which wastes the work already done.
- The limit is a fixed number, so change it together with the number of slots.

## Storage
Added because Redis could fill up: results were kept for 24 hours with no limit on their total size, and a full Redis also stopped workers from saving results and renewing leases.

- **Finished jobs are deleted, oldest first,** after 1 hour, or sooner if together they use more than 40% of Redis's memory limit. A job, its idempotency key and its place in every list go together.
- **New work is refused at 75%.** The rest is room for the results of jobs already accepted.
- **Work already accepted is never blocked by a full Redis.** The scripts that save results, renew leases and delete old jobs are allowed to run above the limit.
- The limits are shares of Redis's own `maxmemory`. Without a `maxmemory`, only the age limit applies.

## What is promised
**A job can start more than once, but only one result is recorded.** This is at-least-once running. If a worker dies after running a job and before saving the result, the job runs again. Sandboxes have no network, so a repeated run has no outside effects.

A worker that was only slow, not dead, may finish a job that another worker has taken over. Its result is refused because it no longer owns the job.

## Known limits
- Recovery takes about one lease, because a dead worker and a slow one look the same until the lease ends. A shorter lease recovers sooner but takes more jobs from slow workers.
- There is one Redis. If its disk is lost, so are the jobs.
- `appendfsync always` protects against Redis or its container being killed, which is tested. Losing power to the machine has not been tested.
