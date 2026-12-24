# 3. Compile a function once, and call it in a new sandbox each time

**Date:** 24 December 2026

## Problem
Every job compiled its code again. In a small check with one caller, compiling took about 400 ms of the roughly 860 ms a job needed.

## Decision
- **Deploying makes a numbered version** and compiles it in a sandbox that never runs the code. The classes are stored in Redis.
- **A version never changes.** Calls use the newest version that built successfully, or one the caller names. A failed build leaves the previous version in use.
- **Every call still gets its own new container**, which is removed afterwards. Nothing in memory or on disk carries over from one call to the next.
- **Input and output are JSON**: `public static String handle(String input)`. Anything the function prints is returned as logs, not as its result.

## Why the stored classes can be trusted as much as the source
The compiler runs with annotation processing off, so submitted code cannot run during a build and change what is stored. Stored classes are only ever loaded inside a sandbox, never in the worker.

## Known limits
- A call still pays for starting a container and a JVM. Keeping unused sandboxes ready is a separate experiment.
- There are no accounts yet, so anyone who can reach the API can call, replace or delete any function.
- All functions together can have 200 versions, which stay until their function is deleted.
