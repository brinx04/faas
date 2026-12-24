#!/bin/sh
# Usage: run.sh <hard limit in seconds> <run|build|call>. See Runner.java for the modes.
# `timeout` is process 1 here, so user code cannot kill it, and when it ends every
# other process in the container ends too. It is the backstop for a dead worker;
# normally the worker enforces its own, shorter limits.
# JVM warnings go to stderr so they never mix with the program's output.
exec timeout -s KILL "$1" java \
  -Xmx128m -XX:MaxMetaspaceSize=96m -XX:ReservedCodeCacheSize=48m \
  -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xshare:auto \
  -Xlog:disable -Xlog:all=warning:stderr \
  -cp /runner Runner "$2"
