# Threat model

What this service protects, from whom, and what it does not protect against.

## Who is who

| | Trusted? | Can do |
|---|---|---|
| Whoever runs the service | Yes | Everything: Docker, Redis, API keys |
| A caller with an API key | **No** | Submit any Java code, and use its own jobs and functions |
| Submitted code | **No** | Anything it likes inside its own sandbox |
| Someone without a key | **No** | Ask `/api/v1/health` |

## What is protected
1. The host, Docker, Redis and the API keys, from submitted code.
2. One caller's code, input, output and functions, from every other caller.
3. The service itself, from one caller using up its time, memory or storage.

## Where the boundaries are

```
caller --key--> API --> Redis <-- worker --Docker socket--> Docker --> sandbox
(not trusted)   no Docker access    trusted, close to root            not trusted
```

## Threats and answers

| Threat | Answer | Evidence |
|---|---|---|
| Code reads the host's files, secrets or other processes | Own filesystem and process list; nothing secret is passed in | `attacks.mjs`: look for secrets, look at other processes |
| Code gains rights | Not root, no capabilities, no new privileges, seccomp filter, read-only files | `attacks.mjs`: check own privileges, write outside /tmp |
| Code reaches Redis, the API, the internet or a cloud metadata address | No network at all | `attacks.mjs`: reach the network |
| Code uses up CPU, memory, processes, disk or output | A limit on each, set outside the code's reach | `attacks.mjs`: loops, bombs, disk, files, output |
| The compiler is attacked by the source | It runs in the same sandbox, with a 20 s limit | `attacks.mjs`: compiler memory and time |
| Code fakes its own result | It can only change its own job. Success and failure come from the container's exit and the worker's clock | `attacks.mjs`: fake the runner's signals |
| Code leaves something for the next job | Each sandbox runs one job and is then deleted | `FunctionTests`: calls do not share memory |
| A build plants code that runs elsewhere | Building never runs the code, and built classes are only loaded in a sandbox | `FunctionTests`: a build never runs the code |
| A caller reads or changes another's work | Every lookup checks the owner, and others' jobs answer 404 | `OwnerTests`, `attacks.mjs` |
| A caller floods the queue | 100 jobs per caller, and only 4 of them in the shared queue | `OwnerTests`, `attacks.mjs` |
| A caller fills storage | 10% of Redis per caller for finished jobs, 20 function versions, and new work is refused at 75% | `StorageTests`, `attacks.mjs` |
| A key is stolen from Redis | Only hashes are stored | `OwnerTests` |

## What is not protected
- **A flaw in the Linux kernel, Docker or runc.** Sandboxes share the host's kernel, so such a flaw could let code out. That code would then be on a machine where the worker has root-like rights. gVisor would add a layer, but has not been tried here.
- **The worker.** It holds the Docker socket, which is close to root on the host. It has no open port and passes no caller text on a command line, but a flaw in it would be serious.
- **Several callers working together.** Limits are per key. About seven keys that each fill their share could reach the 75% line, and new work would then be refused for everyone. Give keys only to people you know.
- **Slow neighbours together.** One key may hold all slots but one. Two busy keys can still fill every slot, so a third caller's next job may wait for up to the longest time limit plus start-up and compiling. This also happens to one key if `FAAS_IN_QUEUE_PER_KEY` is not kept below the number of worker slots.
- **CPU timing attacks** between sandboxes on the same processor.
- **Traffic is not encrypted.** Compose opens ports only on the local machine. Anything more needs TLS in front.
- **Requests are not rate limited.** Only stored and running work is.

## Use it for
Code from people you know, on a machine that holds nothing else of value. For strangers' code, use a dedicated host and a stronger sandbox such as gVisor or a virtual machine per job.
