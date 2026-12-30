package threadpool.diagnostics.it;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import threadpool.diagnostics.Diagnostics;
import threadpool.diagnostics.analysis.PoolAnalysis;
import threadpool.diagnostics.analysis.Verdict;

/**
 * Workloads with a known answer, and the checks on what the agent concludes about them. Shared by the
 * JUnit integration tests and {@link SmokeMain}; must not depend on JUnit.
 */
public final class Scenarios {

    public static final int CPUS = Runtime.getRuntime().availableProcessors();
    private static volatile long sink;
    private static volatile long iterationsPerMilli;

    private Scenarios() {}

    /** Outcome of a scenario: the analysis and any failed expectations. */
    public record Outcome(String scenario, PoolAnalysis analysis, List<String> failures) {
        public boolean ok() {
            return failures.isEmpty();
        }

        public String describe() {
            return "scenario " + scenario + (ok() ? " passed" : " FAILED: " + failures) + "\n"
                    + (analysis == null ? "(no analysis)" : TextReport.render(scenario, List.of(analysis)));
        }
    }

    /** CPU-bound tasks on half the CPUs: almost no blocking, so the ideal size is about N_cpu. */
    public static Outcome cpuBound() {
        int threads = Math.max(1, CPUS / 2);
        ThreadPoolExecutor pool = fixed(threads, "cpu-bound");
        // offered at ~50% of the pool's capacity
        offer(pool, threads * 1000 * 0.5, 1500, () -> spin(1.0));
        PoolAnalysis a = finish(pool, true);
        List<String> f = new ArrayList<>();
        expectCpuMeasured(a, f);
        if (a != null) {
            check(f, a.blockingRatio() < 0.5, "W/C should be ~0 for CPU-bound work, was " + a.blockingRatio());
            check(f, a.idealThreads() != null && a.idealThreads() <= Math.ceil(CPUS * 1.5), "ideal threads should be ~" + CPUS + ", was " + a.idealThreads());
            check(f, a.cpu().mean() > 0.5e6 && a.cpu().mean() < 2e6, "mean CPU should be ~1ms, was " + a.cpu().mean());
            check(f, a.verdict() == Verdict.OK, "verdict should be OK, was " + a.verdict());
        }
        return new Outcome("cpu-bound", a, f);
    }

    /** Sleeping tasks offered faster than 4 threads can serve them, while the CPUs are idle. */
    public static Outcome blockingNeedsThreads() {
        ThreadPoolExecutor pool = fixed(4, "blocking");
        // capacity 4 / 2ms = 2000/s; offer 4000/s: needs ~8 busy threads
        offer(pool, 4000, 1500, () -> sleep(2));
        PoolAnalysis a = finish(pool, false);
        List<String> f = new ArrayList<>();
        expectCpuMeasured(a, f);
        if (a != null) {
            check(f, a.verdict() == Verdict.ADD_THREADS, "verdict should be ADD_THREADS, was " + a.verdict());
            check(f, a.blockingRatio() > 5, "W/C should be large for sleeping tasks, was " + a.blockingRatio());
            check(f, a.recommendedThreads() != null && a.recommendedThreads() >= 7 && a.recommendedThreads() <= 20,
                    "recommended threads should be ~10, was " + a.recommendedThreads());
            check(f, a.cpuDemandCores() < 1, "CPU demand should be tiny, was " + a.cpuDemandCores());
            check(f, a.queueWait().mean() > a.wall().mean(), "tasks should have queued");
            check(f, a.meanQueueLength() > 10, "queue length at submission should be large, was " + a.meanQueueLength());
        }
        return new Outcome("blocking-needs-threads", a, f);
    }

    /** Long sleeps at a high rate: hundreds of threads needed, nearly all blocked. */
    public static Outcome blockingNeedsVirtualThreads() {
        ThreadPoolExecutor pool = fixed(16, "very-blocking");
        // 3000/s x 100ms = 300 busy threads needed. Each task also computes for 0.5ms (still >99%
        // blocked): a bare sleep uses microseconds of CPU, which the native clock's 1ms tick often
        // misses altogether, and with no CPU time observed the analyzer makes no recommendation.
        Runnable compute = spin(0.5);
        Runnable nap = sleep(100);
        offer(pool, 3000, 1500, () -> () -> {
            compute.run();
            nap.run();
        });
        PoolAnalysis a = finish(pool, false);
        List<String> f = new ArrayList<>();
        expectCpuMeasured(a, f);
        if (a != null) {
            check(f, a.verdict() == Verdict.VIRTUAL_THREADS, "verdict should be VIRTUAL_THREADS, was " + a.verdict());
            check(f, a.recommendedThreads() != null && a.recommendedThreads() >= 256, "recommended threads should be >= 256, was " + a.recommendedThreads());
            check(f, a.blockingFraction() > 0.9, "blocking fraction should be > 90%, was " + a.blockingFraction());
        }
        return new Outcome("blocking-needs-virtual-threads", a, f);
    }

    /** CPU-bound tasks offered at three times what the machine's CPUs can process. */
    public static Outcome cpuShortfall() {
        ThreadPoolExecutor pool = fixed(2 * CPUS, "cpu-shortfall");
        offer(pool, 3.0 * CPUS * 1000, 1500, () -> spin(1.0));
        PoolAnalysis a = finish(pool, false);
        List<String> f = new ArrayList<>();
        expectCpuMeasured(a, f);
        if (a != null) {
            check(f, a.verdict() == Verdict.ADD_CPUS, "verdict should be ADD_CPUS, was " + a.verdict());
            check(f, a.recommendedCores() != null && a.recommendedCores() > CPUS, "recommended cores should exceed " + CPUS + ", was " + a.recommendedCores());
            check(f, a.cpuDemandCores() > CPUS * 1.5, "CPU demand should be ~" + 3 * CPUS + " cores, was " + a.cpuDemandCores());
        }
        return new Outcome("cpu-shortfall", a, f);
    }

    /** Mostly short tasks with a few long ones: heterogeneous durations, short tasks stuck behind long ones. */
    public static Outcome heterogeneous() {
        ThreadPoolExecutor pool = fixed(4, "mixed");
        offer(pool, 2000, 1500, () -> ThreadLocalRandom.current().nextInt(100) < 2 ? sleep(50) : spin(0.1));
        PoolAnalysis a = finish(pool, true);
        List<String> f = new ArrayList<>();
        expectCpuMeasured(a, f);
        if (a != null) {
            check(f, a.heterogeneous(), "durations should be flagged heterogeneous (CV " + a.wallCoefficientOfVariation() + ")");
            check(f, a.slowestTenthShare() > 0.5, "slowest 10% should dominate pool time, was " + a.slowestTenthShare());
            check(f, a.findings().stream().anyMatch(s -> s.contains("separate pool")), "expected an isolation finding");
        }
        return new Outcome("heterogeneous", a, f);
    }

    /**
     * A million sub-microsecond tasks: few are sampled, but the weighted task count matches the real
     * one (exactly, up to each worker's open sampling gap).
     */
    public static Outcome shortTasksAreSampled() {
        int threads = 4;
        int tasks = 1_000_000;
        ThreadPoolExecutor pool = fixed(threads, "short");
        Runnable tiny = () -> sink = spinIterations(10);
        for (int i = 0; i < tasks; i++) {
            pool.execute(tiny);
        }
        PoolAnalysis a = finish(pool, true);
        List<String> f = new ArrayList<>();
        if (a == null) {
            f.add("pool was not tracked");
        } else {
            long openGaps = threads * 2L * 1024;
            check(f, a.samples() > 0 && a.samples() < tasks / 10,
                    "short tasks should be sampled rarely: " + a.samples() + " of " + tasks);
            check(f, Math.abs(a.completed() - tasks) <= openGaps,
                    "weighted count should be " + tasks + " +/- " + openGaps + ", was " + a.completed());
            check(f, a.wall().mean() < 50_000, "mean run time should be well under 50us, was " + a.wall().mean());
        }
        return new Outcome("short-tasks-are-sampled", a, f);
    }

    private static long spinIterations(int n) {
        long x = n;
        for (int i = 0; i < n; i++) {
            x = x * 6364136223846793005L + 1442695040888963407L;
        }
        return x;
    }

    /**
     * Only ThreadPoolExecutor workers get a native timer, and workers disarm it when they exit.
     * Returns the failed expectations.
     */
    public static List<String> nativeTimersOnlyOnWorkers() throws InterruptedException {
        List<String> f = new ArrayList<>();
        check(f, Diagnostics.isNativeCpuClock(), "native CPU clock not active: " + Diagnostics.cpuClock());
        int before = Diagnostics.nativeTimerThreads();
        Thread plain = new Thread(() -> { });
        plain.start();
        plain.join();
        check(f, Diagnostics.nativeTimerThreads() == before, "a plain thread armed a native timer");

        int workers = 3;
        ThreadPoolExecutor pool = fixed(workers, "timer-check");
        CountDownLatch running = new CountDownLatch(workers);
        CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < workers; i++) {
            pool.execute(() -> {
                running.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        check(f, running.await(10, TimeUnit.SECONDS), "workers did not start");
        int during = Diagnostics.nativeTimerThreads();
        release.countDown();
        pool.shutdown();
        check(f, pool.awaitTermination(10, TimeUnit.SECONDS), "pool did not terminate");
        // Termination does not wait for processWorkerExit: an idle worker decrements the worker count in
        // getTask() before it leaves runWorker, so the pool can terminate while workers are still on their
        // way to processWorkerExit, where they disarm. Give them a bounded time to get there.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (Diagnostics.nativeTimerThreads() != before && System.nanoTime() < deadline) {
            LockSupport.parkNanos(1_000_000);
        }
        int after = Diagnostics.nativeTimerThreads();
        check(f, during == before + workers, "armed timers while running: expected " + (before + workers) + ", was " + during);
        check(f, after == before, "armed timers 10s after termination: expected " + before + ", was " + after);
        return f;
    }

    public static List<Outcome> all() {
        List<Outcome> outcomes = new ArrayList<>();
        outcomes.add(cpuBound());
        outcomes.add(blockingNeedsThreads());
        outcomes.add(blockingNeedsVirtualThreads());
        outcomes.add(cpuShortfall());
        outcomes.add(heterogeneous());
        outcomes.add(shortTasksAreSampled());
        return outcomes;
    }

    // ---- helpers ----

    public static ThreadPoolExecutor fixed(int threads, String name) {
        AtomicInteger counter = new AtomicInteger();
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, name + "-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** Submits tasks at a steady rate for a while. */
    static void offer(ExecutorService pool, double perSecond, long millis, java.util.function.Supplier<Runnable> task) {
        long start = System.nanoTime();
        long end = start + TimeUnit.MILLISECONDS.toNanos(millis);
        long submitted = 0;
        long now;
        while ((now = System.nanoTime()) < end) {
            long due = (long) ((now - start) / 1e9 * perSecond);
            while (submitted < due) {
                pool.submit(task.get());
                submitted++;
            }
            LockSupport.parkNanos(500_000);
        }
    }

    /**
     * Analyzes the pool. With {@code drain}, waits for queued tasks to complete first; otherwise analyzes
     * at the end of the offered load, while it is still backlogged, and discards the backlog.
     */
    static PoolAnalysis finish(ThreadPoolExecutor pool, boolean drain) {
        try {
            if (drain) {
                pool.shutdown();
                pool.awaitTermination(1, TimeUnit.MINUTES);
                return Diagnostics.analyze(pool);
            }
            PoolAnalysis a = Diagnostics.analyze(pool);
            pool.shutdownNow();
            pool.awaitTermination(1, TimeUnit.MINUTES);
            return a;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    static Runnable spin(double millis) {
        long iterations = (long) (calibrate() * millis);
        return () -> sink += work(iterations);
    }

    static Runnable sleep(long millis) {
        return () -> {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }

    static long work(long iterations) {
        long x = 0x9E3779B97F4A7C15L;
        for (long i = 0; i < iterations; i++) {
            x ^= x << 13;
            x ^= x >>> 7;
            x ^= x << 17;
        }
        return x;
    }

    /** Loop iterations per millisecond of CPU on this machine. */
    static long calibrate() {
        long cached = iterationsPerMilli;
        if (cached > 0) {
            return cached;
        }
        long iterations = 1_000_000;
        sink += work(iterations); // warm up
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            long t0 = System.nanoTime();
            sink += work(iterations);
            best = Math.min(best, System.nanoTime() - t0);
        }
        iterationsPerMilli = Math.max(1, iterations * 1_000_000L / best);
        return iterationsPerMilli;
    }

    static void expectCpuMeasured(PoolAnalysis a, List<String> f) {
        if (a == null) {
            f.add("pool was not tracked");
            return;
        }
        check(f, a.cpuCoverage() > 0.95, "CPU time should be known for all tasks, coverage " + a.cpuCoverage());
    }

    static void check(List<String> failures, boolean condition, String message) {
        if (!condition) {
            failures.add(message);
        }
    }
}
