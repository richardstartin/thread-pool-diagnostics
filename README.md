# thread-pool-diagnostics

A Java agent that watches every `ThreadPoolExecutor` in a JVM and recommends how many threads, and how many CPUs, each one needs. It records what the tasks actually do: when they were queued, how long they waited, how long they ran, and how much of that was on a CPU.

It reports only through JFR, with three events:
- `threadpool.diagnostics.PoolSummary`: every 60 s per pool. It covers saturation (none, sustained or bursty), total task wall and CPU time, the ideal and recommended size, heterogeneity of the pool and of each thread, and balance across threads.
- `threadpool.diagnostics.WorkerStatistics`: every 60 s per worker thread. It carries cumulative totals and every bucket of the wall, CPU and queue-wait histograms.
- `threadpool.diagnostics.TaskExecution`: the slowest 1% of sampled tasks on each worker, with their wall time, CPU time and task class.

Start a recording as usual, e.g. `-XX:StartFlightRecording` or `jcmd <pid> JFR.start`; the events are enabled by default.

## Usage

The agent is published to Maven Central as `io.github.richardstartin:threadpool-diagnostics`; the jar is self-contained, with ASM shaded and the native library for each Linux target bundled.

```sh
java -javaagent:threadpool-diagnostics-<version>.jar[=key=value,...] -jar app.jar
```

On Linux (x86-64 and aarch64, glibc and musl) the agent reads CPU time from its native, signal-based clock. Elsewhere (for example macOS), or when the timer signal already has a handler, it logs why and falls back to `ThreadMXBean.getCurrentThreadCpuTime()` on sampled tasks. That call is far more expensive, so the sampler measures fewer tasks; see [Sampling](#sampling).

The agent must be installed at startup. Dynamic attach is refused: the agent adds fields to `FutureTask` and `ThreadPoolExecutor`, which is only possible when those classes are first loaded. On JDK 24+, add `--enable-native-access=ALL-UNNAMED` to silence the warning `System.load` prints. The JVM also prints `Sharing is only supported for boot loader classes because bootstrap classpath has been appended`, which is expected: the agent's hooks must live on the bootstrap class path.

Nothing is written to stdout, stderr or files apart from a few log lines; the data is in JFR. Applications and tests can also query the agent directly through `threadpool.diagnostics.Diagnostics` (`analyze()`, `analyze(pool)`), which returns cumulative analyses. Without the `jdk.jfr` module, or with `jfr=false`, the agent still measures, but warns at startup that `Diagnostics` is the only way to read its data.

| option | default | |
|---|---|---|
| `quiet` | `false` | no informational log lines (warnings are always printed) |
| `cpuIntervalMicros` | `1000` | CPU timer period |
| `cpuSignal` | `5` | timer signal as an offset from `SIGRTMIN` |
| `nativeLibrary` | bundled | path to a `libtpd.so` to use instead |
| `cpus` | `availableProcessors()` | CPUs to size for |
| `targetUtilization` | `1.0` | U in `N_cpu * U * (1 + W/C)` |
| `poolUtilization` | `0.8` | target busy fraction per thread; headroom against queueing |
| `minTasks` | `100` | sampled tasks needed in a window before recommending |
| `virtualThreadMinThreads` | `256` | thread count above which blocking pools are pointed at virtual threads |
| `virtualThreadMinBlocking` | `0.9` | blocked fraction needed for that |
| `holFactor` | `2.0` | head-of-line threshold: wait per queue slot vs expected |
| `samplingBudget` | `0.01` | target measurement overhead as a fraction of task run time |
| `sampleCostNanos` | `100` | assumed cost of measuring one task |
| `maxSamplePeriod` | `1024` | at least one task in this many is sampled; `1` measures every task |
| `jfr` | `true` | report through JFR (the only output) |
| `jfrStatisticsSeconds` | `60` | roughly how often each worker commits a `WorkerStatistics` JFR event |
| `jfrSummarySeconds` | `60` | how often the reporter commits a `PoolSummary` JFR event per pool |
| `jfrQuantile` | `0.99` | per-worker run-time quantile above which sampled tasks become JFR events |
| `mxBeanCallNanos` | `1000` | assumed cost of one `ThreadMXBean.getCurrentThreadCpuTime()` call, without the native clock |

Every option can also be set as a system property: `-Dtpd.<option>=...`.

## How it works

### Instrumentation (load time, bootstrap class path)

`Premain` appends the agent jar to the bootstrap class path and starts the agent through the bootstrap loader, so there is exactly one copy of the hooks and JDK code can call them. Before `FutureTask` or `ThreadPoolExecutor` can load, it registers an ASM transformer that makes these changes:

- **`FutureTask`** implements `TrackedTask` and gains three fields: the pool's statistics, the submission `nanoTime`, and the queue length at submission. The submitting thread stores them in the task, and the worker that runs it reads them back.
- **`FutureTask.tpd$callable()`** returns its `callable` field, and **`Executors$RunnableAdapter`** (what `submit(Runnable)` wraps a Runnable in) implements `TrackedAdapter`, whose `tpd$task()` returns the wrapped Runnable. Together they name the class of what a task actually runs.
- **`ThreadPoolExecutor`** implements `TrackedExecutor` and gains a field for its statistics. `execute(Runnable)` calls `Hooks.onExecute` on entry, before the task is queued. For a `FutureTask`, that call writes the arrival `nanoTime` and the queue length into the task, and nothing else: no shared counters. The worker that runs the task does the rest.
- **`ThreadPoolExecutor$Worker`** gains a field, `tpd$worker`, holding its `WorkerStats`. `Worker.run()`, the first code a worker thread runs, sets it on entry to `Hooks.onWorkerStart(this.thread, this.this$0)`. That arms the worker's native CPU timer.
- **`ThreadPoolExecutor.runWorker(Worker w)`**: the single `task.run()` is replaced by `Hooks.run(task, w.tpd$worker)`, which decides whether to measure the task (see [Sampling](#sampling)).
- **`ThreadPoolExecutor.processWorkerExit(Worker w, boolean)`**, which every worker runs on its own thread just before it dies, calls `Hooks.onWorkerExit(w.tpd$worker)` on entry. That disarms the timer.

Both worker hooks act only when the Worker's `thread` is the current thread.

### Sampling

Measuring a task costs two `nanoTime()` calls, two CPU gauge loads and the recording, about `sampleCostNanos`. Instrumentation can't control how often it runs, so the cost is held to `samplingBudget` of task run time instead. Each worker keeps a moving average `L` of its sampled task latency and samples one task in `period = ceil(sampleCostNanos / (samplingBudget × L))`, capped at `maxSamplePeriod`. With the defaults, every task is sampled at 10 µs or more, 1 in 10 at 1 µs, and 1 in 100 at 100 ns. Without the native clock, each sample also makes two `ThreadMXBean` calls, adding `2 × mxBeanCallNanos` to its cost: 2.1 µs in all. Every task is then sampled from 210 µs, 1 in 10 at 21 µs, and 1 in 210 at 1 µs.

All of this state lives in plain fields of the worker's `WorkerStats`, which only the worker thread touches. An unsampled task costs a field decrement and a branch. The gap to the next sample is drawn uniformly from `[1, 2 × period − 1]`, so sampling can't lock onto a periodic task mix. Each sample is weighted by the length of the gap it ends. Weighted counts then equal task counts (up to each worker's open gap), and weighted sums and histograms are unbiased estimates over all tasks. `minTasks` applies to samples, not to estimated tasks.

Only the worker side is sampled. Every `execute()` still stamps a submission time and reads the queue length on the submitting thread.

### Per-worker statistics

Each worker accumulates its own statistics in its `WorkerStats`: 13 counters and sums, plus three histograms (wall, CPU and queue wait) in one `long[96]`. With the JFR state, that's 968 bytes per worker. Settings derived from the configuration live in one read-only object that all workers share. Only the worker writes them, with plain stores: no atomics, no shared cache lines, no contention between workers. A pool's totals are the totals of its exited workers plus a lock-free read of each live worker. Workers take the pool's lock only when they start and when they exit, which is also when an exiting worker's totals are folded in. The reporter reads the totals once per `refreshMillis` and refreshes the two per-pool estimates the head-of-line check uses. Workers only read those estimates.

The histograms are exponential: one bucket per power of two above 256 ns, 32 buckets, with the last starting at about 4.6 minutes. A bucket is reported as 1.5 × its lower bound, so quantiles are within ⅓ of the reported value. Means are exact, since they come from the sums, not the histograms.

### CPU time without JNI on the read path (`native/tpd.c`)

Only `ThreadPoolExecutor` worker threads are signalled. When a worker starts, `CpuClock.registerCurrentThread()` calls the native `register0()` once on that thread. It creates a POSIX timer on `CLOCK_THREAD_CPUTIME_ID` that sends a real-time signal to that same thread (`SIGEV_THREAD_ID`) every `cpuIntervalMicros` of CPU the thread consumes. The timer's `sigev_value` points at a small per-thread slot. The signal handler adds `interval * (1 + si_overrun)` to the slot's 64-bit gauge, so expirations the kernel coalesced into one signal are still counted. The handler is a few instructions, needs no thread-local lookup, and is async-signal-safe.

`register0()` returns a direct buffer over the slot, and Java keeps it in the worker's `WorkerStats`. From then on Java reads the thread's CPU time with a single memory load (`VarHandle.getOpaque` on the buffer), with no JNI transition and no syscall. Each reading is rounded to the timer interval, but the gauge accumulates continuously across tasks, so totals and means over many tasks are unbiased.

When the worker exits, `unregister0(buffer)`, called on the same thread, blocks the signal, deletes the timer and recycles the slot. It refuses a buffer that isn't a live slot owned by the calling thread.

Both natives are bound with `RegisterNatives` in `JNI_OnLoad`. `JNI_OnLoad` also installs the signal handler, and only if the signal has no handler yet; the library exports nothing else and uses no JVMTI.

Timers are created with raw syscalls, so the library behaves the same on glibc and musl and needs no librt. Slots are recycled, never freed, so a late signal can only touch valid memory.

Workers of a pool whose thread factory creates virtual threads get no timer, because a per-thread timer would follow the carrier. Their tasks record CPU time as unknown, and the report shows the reduced CPU coverage.

Without the native library, CPU time comes from `ThreadMXBean.getCurrentThreadCpuTime()`, a syscall or its equivalent on every read. It's read only on sampled tasks, and its cost is part of the sampling budget, so the overhead stays bounded however short tasks are. The MXBean is created on the reporter thread, not in premain, because initializing `java.management` that early interferes with applications that configure logging later. Tasks sampled before it exists record CPU time as unknown.

The MXBean calls also measure part of themselves: the CPU interval spans both clock reads and part of each CPU read. On the reporter thread, the agent times that sequence with nothing in between (a warm-up pass, then the mean of 10,000 rounds with the slowest 1% dropped). It subtracts that overhead from every MXBean sample and caps the result at the sample's wall time, since a thread can't use more CPU than wall time. The report shows the calibrated overhead: about 680 ns on macOS/aarch64 and 350 ns on Linux/aarch64 in testing. Native-timer samples are left alone, because their interval-sized steps are only unbiased uncorrected.


### Slow-task JFR events

The agent can record the slowest 1% of each worker's tasks as `threadpool.diagnostics.TaskExecution` JFR events (category "Thread Pool Diagnostics", no stack trace). Each event carries:
- the class of what ran: the `Callable` or `Runnable` inside a `FutureTask` (unwrapping `submit(Runnable)`'s adapter), or the `Runnable` itself;
- the pool, the measured wall time and CPU time (N/A without a CPU clock), and the threshold it exceeded.

An event is created only for a sampled task, and only if some recording enables the event type. It's created before the clocks are read, so its own cost isn't timed. The task's class is resolved before the task runs, because `FutureTask` clears its `Callable` when it completes. The event's own start time and duration come from JFR's TSC-based ticks. They place the event on a timeline, but the duration isn't comparable to `wallTime`; use `wallTime` as the task's run time.

**Threshold.** Each worker keeps a running estimate of its p99 run time (`jfrQuantile`), using stochastic quantile estimation. A sample above the threshold raises it by a factor of `1 + 0.1 × q`; any other sample lowers it by `1 − 0.1 × (1 − q)`. The two moves balance only when 1% of samples exceed the threshold, so it settles at the p99 whatever the distribution, and follows it as it drifts. The coarse histogram can't place a p99 precisely: interpolating within a bucket twice as wide as its lower bound can land above every task. It only seeds the estimate, after 128 samples, at the lower bound of the bucket holding the p99. That is at most the true p99, and from below the estimate climbs in a few exceedances. Because samples are a random subset of tasks, the slowest 1% of samples stands for the slowest 1% of tasks.

### Worker statistics JFR events

Each worker also commits a `threadpool.diagnostics.WorkerStatistics` event, on its own thread, about every `jfrStatisticsSeconds` (60 s by default), plus once when it exits. An event carries:
- the pool, and the worker's task and sample counts;
- total wall time, and total CPU time over the tasks whose CPU time is known;
- one field per histogram bucket: `wall0`…`wall31`, `cpu0`…`cpu31` and `wait0`…`wait31`, each labelled with its range. JFR events can't hold arrays.

Values are cumulative since the worker started, so diff consecutive events of a thread to get an interval. Per-interval values would need a second copy of the histograms in every worker, past the 1 KiB budget. The worker checks whether an event is due only on sampled tasks, by comparing the timestamp the sample already took. So "every 60 s" is approximate: an idle worker emits nothing until it next samples a task, and has nothing new to report anyway.

### Pool summary JFR events

Every `jfrSummarySeconds` (60 s by default), the reporter thread commits a `threadpool.diagnostics.PoolSummary` event for each pool active in the window. All values cover the window, and come from the merged wall-time, CPU-time and queue-wait sketches and sums:

| field | meaning |
|---|---|
| `saturated`, `saturation` | `SUSTAINED` if the median queue wait is at least the mean run time, or threads are busy at least `poolUtilization` of the time. `BURSTY` if instead the median passes straight through but the p99 wait is at least 10× the mean run time. `NONE` otherwise. `medianWait`, `p99Wait` and `meanRunTime` give the inputs |
| `totalWallTime`, `totalCpuTime` | total task execution wall and CPU time in the window |
| `queueClass`, `queueBounded`, `queueCapacity`, `queueLength`, `corePoolSize`, `maximumPoolSize`, `threads` | the executor's work queue and sizes at the end of the window; `queueCapacity` is −1 when unbounded, in which case the pool never grows past `corePoolSize` |
| `idealThreads`, `recommendedThreads`, `verdict` | `N_cpu × U × (1 + W/C)`, and the analyzer's recommendation. There's no recommendation with `OK`, since there's nothing to change, or with `INSUFFICIENT_DATA`, which includes windows where every measured task recorded zero CPU time (tasks far shorter than the native clock's tick), since `W/C` is then undefined. A missing value is 0 in the event, because JFR has no null `int`; `Diagnostics.analyze()` returns null |
| `heterogeneous` | the pool's run times are heterogeneous (coefficient of variation above 1.5, or p99 above 20× p50) |
| `heterogeneousThreadCount`, `heterogeneousThreads` | workers whose *own* run times are heterogeneous by the same test, with at least `minTasks` samples in the window (up to 16 names) |
| `balance`, `imbalance`, `busiestThread`, `idlestThread`, `threadsCompared` | `imbalance` is the busiest worker's wall time over the mean, among workers alive for the whole window. `balance` is `BALANCED` if that's at most 1.5, `UNBALANCED` above it, and `NOT_JUDGED` when the pool was busy less than `poolUtilization` of the time or fewer than two workers can be compared. A quiet pool's idle workers all compete for the next task, so their differences only show which ones drew the slow tasks. The ratio is reported either way |

Per-thread values need each worker's state from the previous summary. The reporter keeps a copy (about 900 bytes per worker, on the reporter's side, never touched by the worker). It also briefly holds on to workers that exited during the window so their last activity is included. Workers that started or exited during the window count towards heterogeneity but not balance. The first summary after startup compares no threads.

Without the `jdk.jfr` module, or with `jfr=false`, no JFR classes are loaded.

### Sizing

For each pool and window, with per-task means `C` (CPU), `B = wall − C` (off CPU), and arrival rate `λ`. Arrivals are not counted on submission. They're the window's completions plus the growth in tasks queued or running, which the reporter reads once per summary: `λ = (completed + Δ(queued + active)) / window`. While a backlog builds, `λ` exceeds throughput; the summary's `arrivals` and `tasks` show it.

| quantity | formula | meaning |
|---|---|---|
| `W/C` | `B / C` | blocking ratio |
| ideal threads | `N_cpu × U × (1 + W/C)` | busy threads at which the CPUs saturate |
| demand threads | `λ × (C + B)` | threads busy on average at this load (Little's law) |
| CPU demand | `λ × C` | cores this pool consumes at this load |

Demand exceeds ideal exactly when CPU demand exceeds `N_cpu × U`. That equivalence is what separates "needs more threads" from "needs more CPUs":

| verdict | when |
|---|---|
| `ADD_CPUS` | CPU demand > available CPUs |
| `REDUCE_THREADS` | the pool can grow to more than twice the ideal, and has grown past it |
| `ADD_THREADS` | tasks queue (or threads are busy ≥ `poolUtilization`), CPU is available, and the pool can't reach `demand / poolUtilization` threads |
| `VIRTUAL_THREADS` | as `ADD_THREADS`, but ≥ `virtualThreadMinThreads` threads would be needed and tasks are ≥ 90% blocked |
| `OK` | the pool's size matches its load |
| `INSUFFICIENT_DATA` | too few tasks, or CPU time unknown |

Secondary findings:

- **Heterogeneity**: the coefficient of variation of task wall time, p99/p50, and the share of pool time taken by the slowest 10% of tasks.
- **Isolation**: the wall-time histogram is split in two with Otsu's method on log-scaled buckets. If the slow class is ≥ 10× slower, takes ≥ 30% of the pool's time, and short tasks are queueing, the analysis names a threshold above which tasks should go to a separate pool.
- **Head-of-line blocking**: each task ahead in the queue should cost about `mean run time / threads` of waiting. Tasks whose wait per queue slot is more than `holFactor` times that were stuck behind slow tasks.
- **Unbounded queues**: with an unbounded queue a pool never grows past `corePoolSize`, so raising `maximumPoolSize` does nothing.

### Limitations

- Every task a `ThreadPoolExecutor` worker runs is eligible for sampling, including plain `execute(Runnable)` tasks and `ScheduledThreadPoolExecutor` tasks. Only `FutureTask`s that go through `ThreadPoolExecutor.execute` carry a submission time, which covers `submit`, `invokeAll` and `ExecutorCompletionService`. So queue wait, queue length at submission and head-of-line blocking are known for those tasks only. `ForkJoinPool` and `CompletableFuture.*Async` are not covered.
- A task's run time is the whole `run()` of what the worker executes, `FutureTask` bookkeeping included; a cancelled `FutureTask` shows up as a near-zero run.
- Failures are counted only when an exception escapes `run()`, as it does for a plain `Runnable`. A `FutureTask` captures its task's exception, so those failures aren't seen.
- Tasks run by a `CallerRunsPolicy` caller aren't measured: they never reach a worker.
- The arrival rate is a window average. A short window right after a burst can overstate demand, and one spent draining a backlog shows arrivals below throughput. Read consecutive summaries together. Rejected submissions never enter the pool, so they don't count as arrivals.
- Off-CPU time `B` includes time a thread was runnable but waiting for a CPU; run-queue delay isn't measured, to keep `/proc` reads out of the agent. When the CPUs are saturated, `B`, `W/C` and the ideal thread count are overestimated. The `ADD_CPUS` verdict doesn't depend on `B`, since it compares CPU demand with the CPUs available.
- `ideal threads` assumes the pool has all the CPUs to itself; CPU used by other pools or processes isn't accounted for.

## Building

```sh
./gradlew buildNative       # libtpd.so for linux-{x86_64,aarch64}-{glibc,musl}, in Docker
./gradlew test shadowJar    # build/libs/thread-pool-diagnostics-agent.jar (bundles whatever natives were built)
```

The native libraries are compiled in `native/docker/Dockerfile.{glibc,musl}`. The glibc build fails if it references any symbol newer than glibc 2.17; currently the newest is 2.4 on x86-64 and 2.17 on aarch64. Pass `-PrequireNative=true` to refuse to build an agent jar without all four libraries.

## Testing

| | command | runs on |
|---|---|---|
| unit | `./gradlew test` | analyzer, histogram, transformer output |
| integration | `./gradlew integrationTestAll` | JUnit with the agent attached, on JDK 17, 21 and 25 (toolchains are downloaded if missing); the native-clock tests are skipped off Linux |
| Linux end to end | `./gradlew shadowJar smokeJar && scripts/linux-test.sh` | `{x86_64, aarch64} × {glibc, musl} × {17, 21, 25}` in Docker, requiring the native clock |

The scenarios in `src/integrationTest/.../Scenarios.java` are workloads with known answers: CPU-bound, blocking with too few threads, blocking with very many threads, CPU overload, and heterogeneous. Each checks that the agent reaches the right verdict. CI (`.github/workflows/build.yml`) builds each native library on a runner of its own architecture, then runs all three suites on x86-64 and aarch64 runners.

## Releasing

Pushing a tag `vX.Y.Z` runs `.github/workflows/release.yml`:

1. The whole `build.yml` matrix runs for version `X.Y.Z`. Each `libtpd.so` is built on a runner of its own architecture, and the agent jar assembled from all four is tested on every arch × libc × JDK.
2. A final `publish` job collects those native libraries and assembles the agent jar again. It checks the jar is byte-identical to the one that passed the matrix (the build is reproducible), then signs it and uploads it to the Central Portal together with the POM, sources and javadoc.

One-time setup:

- The `io.github.richardstartin` namespace must be verified in the [Central Portal](https://central.sonatype.com); GitHub sign-in verifies it automatically.
- Create a GitHub environment named `maven-central` with these secrets:
  - `MAVEN_CENTRAL_USERNAME` / `MAVEN_CENTRAL_PASSWORD`: a Central Portal user token.
  - `MAVEN_SIGNING_KEY`: an ASCII-armored GPG secret key, whose public key is published to a keyserver such as `keys.openpgp.org`.
  - `MAVEN_SIGNING_KEY_PASSWORD`: the key's passphrase.
- Deployments are `USER_MANAGED` by default: they are validated, then wait for you to press Publish in the portal. Set the repository variable `CENTRAL_PUBLISHING_TYPE=AUTOMATIC` to skip that step.

Locally, `./gradlew -Pversion=X.Y.Z publishMavenPublicationToStagingRepository` writes exactly what would be uploaded to `build/staging-repo`, signed if `ORG_GRADLE_PROJECT_signingInMemoryKey` is set. `publishAllPublicationsToCentralPortal` refuses to run for a snapshot version, without a signing key or credentials, or (like any release-version build) without all four native libraries.

