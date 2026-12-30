package threadpool.diagnostics.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import threadpool.diagnostics.agent.Config;
import threadpool.diagnostics.stats.Histogram;
import threadpool.diagnostics.stats.PoolSnapshot;

/** Synthetic windows with known answers. 8 CPUs, 10 second windows throughout. */
class AnalyzerTest {

    static final int CPUS = 8;
    static final long WINDOW = 10_000_000_000L;
    static final Config CONFIG = Config.defaults();

    /** Builds a window from per-task samples. */
    static final class WindowBuilder {
        int threads = 8;
        long queueCapacity = -1;
        int core = -1;
        long arrivals = -1;
        long count;
        long wallSum;
        double wallSquares;
        long cpuSum;
        long waitSum;
        long queueSum;
        long hol;
        final long[] wall = new long[Histogram.BUCKETS];
        final long[] cpu = new long[Histogram.BUCKETS];
        final long[] wait = new long[Histogram.BUCKETS];

        WindowBuilder threads(int n) {
            threads = n;
            return this;
        }

        WindowBuilder tasks(long n, long wallNanos, long cpuNanos, long waitNanos, int queueLength) {
            for (long i = 0; i < n; i++) {
                task(wallNanos, cpuNanos, waitNanos, queueLength);
            }
            return this;
        }

        WindowBuilder task(long wallNanos, long cpuNanos, long waitNanos, int queueLength) {
            count++;
            wallSum += wallNanos;
            wallSquares += (double) wallNanos * wallNanos;
            cpuSum += cpuNanos;
            waitSum += waitNanos;
            queueSum += queueLength;
            wall[index(wallNanos)]++;
            cpu[index(cpuNanos)]++;
            wait[index(waitNanos)]++;
            return this;
        }

        /** Arrivals in the window; those beyond the completed tasks grew the backlog. */
        WindowBuilder arrivals(long n) {
            arrivals = n;
            return this;
        }

        WindowBuilder headOfLine(long n) {
            hol = n;
            return this;
        }

        WindowBuilder boundedQueue(long capacity) {
            queueCapacity = capacity;
            return this;
        }

        WindowBuilder core(int n) {
            core = n;
            return this;
        }

        PoolSnapshot.Window build() {
            int corePoolSize = core < 0 ? threads : core;
            PoolSnapshot.Config config = new PoolSnapshot.Config(corePoolSize, threads, threads, threads, threads, 0,
                    queueCapacity, "java.util.concurrent.LinkedBlockingQueue", false, false);
            return new PoolSnapshot.Window("test", "java.util.concurrent.ThreadPoolExecutor", WINDOW, config,
                    arrivals < 0 ? 0 : arrivals - count, count, count, 0, wallSum, wallSquares, count, cpuSum,
                    wallSum, count, waitSum, queueSum, 0, hol, wall, cpu, wait);
        }

        PoolAnalysis analyze() {
            return Analyzer.analyze(build(), CONFIG, CPUS);
        }

        private static int index(long v) {
            return Histogram.index(v);
        }
    }

    @Test
    void classicFormula() {
        // 1ms CPU + 9ms blocked: W/C = 9, ideal = 8 * (1 + 9) = 80
        PoolAnalysis a = new WindowBuilder().tasks(1000, 10_000_000, 1_000_000, 0, 0).analyze();
        assertEquals(9, a.blockingRatio(), 1e-9);
        assertEquals(80, a.idealThreads());
        assertEquals(0.9, a.blockingFraction(), 1e-9);
    }

    @Test
    void lightlyLoadedPoolIsOk() {
        // 100 tasks/s x 10ms = 1 busy thread out of 8
        PoolAnalysis a = new WindowBuilder().tasks(1000, 10_000_000, 1_000_000, 10_000, 0).analyze();
        assertEquals(Verdict.OK, a.verdict(), a.summary());
        assertNull(a.recommendedThreads(), "nothing to change");
        assertNull(a.recommendedCores());
        assertEquals(1, a.demandThreads(), 1e-9);
        assertEquals(0.1, a.cpuDemandCores(), 1e-9);
    }

    @Test
    void queueingPoolWithSpareCpuNeedsThreads() {
        // 4 threads; 1000 tasks/s x 10ms (90% blocked) = 10 busy threads needed, 1 core
        PoolAnalysis a = new WindowBuilder().threads(4).arrivals(10_000)
                .tasks(4_000, 10_000_000, 1_000_000, 500_000_000, 200).analyze();
        assertEquals(Verdict.ADD_THREADS, a.verdict(), a.summary());
        assertEquals(10, a.demandThreads(), 1e-9);
        // 10 / 0.8 target utilization
        assertEquals(13, a.recommendedThreads());
        assertNull(a.recommendedCores(), "only ADD_CPUS recommends cores");
    }

    @Test
    void unboundedQueueAdviceMentionsCorePoolSize() {
        PoolAnalysis a = new WindowBuilder().threads(16).core(4).arrivals(10_000)
                .tasks(4_000, 10_000_000, 1_000_000, 500_000_000, 200).analyze();
        // the pool can only reach core=4 threads with an unbounded queue
        assertEquals(Verdict.ADD_THREADS, a.verdict(), a.summary());
        assertTrue(a.findings().stream().anyMatch(f -> f.contains("corePoolSize")), a.findings().toString());
    }

    @Test
    void cpuBoundOverloadNeedsCpus() {
        // 2000 tasks/s x 10ms CPU = 20 cores > 8
        PoolAnalysis a = new WindowBuilder().threads(16).arrivals(20_000)
                .tasks(8_000, 20_000_000, 10_000_000, 1_000_000_000, 5_000).analyze();
        assertEquals(Verdict.ADD_CPUS, a.verdict(), a.summary());
        assertEquals(20, a.cpuDemandCores(), 1e-9);
        assertEquals(20, a.recommendedCores());
        // the wall - cpu gap is counted as off-CPU time, whatever its cause
        assertEquals(1, a.blockingRatio(), 1e-9);
    }

    @Test
    void hugelyBlockingWorkloadSuggestsVirtualThreads() {
        // 5000 tasks/s x 100ms = 500 threads, 99.9% blocked
        PoolAnalysis a = new WindowBuilder().threads(50).arrivals(50_000)
                .tasks(5_000, 100_000_000, 100_000, 2_000_000_000, 10_000).analyze();
        assertEquals(Verdict.VIRTUAL_THREADS, a.verdict(), a.summary());
        assertTrue(a.virtualThreadsSuitable());
        assertTrue(a.recommendedThreads() >= 500);
    }

    @Test
    void oversizedButIdlePoolIsLeftAlone() {
        // 64 threads, but only ~1 busy: no contention in practice
        PoolAnalysis a = new WindowBuilder().threads(64).tasks(1_000, 10_000_000, 10_000_000, 0, 0).analyze();
        // largestPoolSize == 64 > ideal, so it is flagged; recommendation stays at the ideal size
        assertEquals(Verdict.REDUCE_THREADS, a.verdict(), a.summary());
        assertEquals(8, a.recommendedThreads());
    }

    @Test
    void tooFewTasks() {
        PoolAnalysis a = new WindowBuilder().tasks(10, 1_000_000, 1_000_000, 0, 0).analyze();
        assertEquals(Verdict.INSUFFICIENT_DATA, a.verdict());
    }

    @Test
    void unknownCpu() {
        WindowBuilder b = new WindowBuilder().tasks(1_000, 1_000_000, 1_000_000, 0, 0);
        PoolSnapshot.Window w = b.build();
        PoolSnapshot.Window noCpu = new PoolSnapshot.Window(w.name(), w.poolClass(), w.durationNanos(), w.config(),
                w.inFlightGrowth(), w.samples(), w.completed(), 0, w.wallSum(), w.wallSquares(), 0, 0, 0, w.waitCount(),
                w.waitSum(), w.queueLengthSum(), 0, 0, w.wall(), new long[Histogram.BUCKETS], w.queueWait());
        assertEquals(Verdict.INSUFFICIENT_DATA, Analyzer.analyze(noCpu, CONFIG, CPUS).verdict());
    }

    @Test
    void heterogeneousWorkloadWithHeadOfLineBlockingSuggestsIsolation() {
        WindowBuilder b = new WindowBuilder().threads(4);
        Random random = new Random(3);
        for (int i = 0; i < 2_000; i++) {
            if (i % 50 == 0) {
                b.task(50_000_000, 1_000_000, 20_000_000, 10); // 2% slow
            } else {
                b.task(100_000 + random.nextInt(20_000), 100_000, 10_000_000, 10);
            }
        }
        PoolAnalysis a = b.headOfLine(300).analyze();
        assertTrue(a.heterogeneous());
        assertTrue(a.headOfLineFraction() > 0.1);
        assertTrue(a.findings().stream().anyMatch(f -> f.contains("separate pool")), a.findings().toString());
    }

    @Test
    void homogeneousWorkloadIsNotFlagged() {
        PoolAnalysis a = new WindowBuilder().tasks(1_000, 1_000_000, 500_000, 0, 0).analyze();
        assertFalse(a.heterogeneous());
        assertEquals(0, a.wallCoefficientOfVariation(), 1e-6);
    }

    @Test
    void arrivalsIncludeBacklogGrowth() {
        // 4,000 completed and the backlog grew by 6,000: 10,000 arrivals in 10s
        PoolAnalysis a = new WindowBuilder().threads(4).arrivals(10_000)
                .tasks(4_000, 10_000_000, 1_000_000, 500_000_000, 200).analyze();
        assertEquals(10_000, a.arrivals());
        assertEquals(1_000, a.arrivalRate(), 1e-9);
        assertEquals(400, a.throughput(), 1e-9);
        assertTrue(a.findings().stream().anyMatch(f -> f.contains("backlog grew by 6000")), a.findings().toString());
    }

    @Test
    void saturationIsClassifiedFromTheWaitSketch() {
        // no queueing, threads mostly idle
        assertEquals(Saturation.NONE, new WindowBuilder().tasks(1_000, 10_000_000, 1_000_000, 0, 0).analyze().saturation());
        // every task waits 50 run times: sustained
        assertEquals(Saturation.SUSTAINED, new WindowBuilder().threads(4).arrivals(10_000)
                .tasks(4_000, 10_000_000, 1_000_000, 500_000_000, 200).analyze().saturation());
        // 97% pass straight through, 3% wait 20 run times: bursty
        WindowBuilder bursty = new WindowBuilder().threads(4);
        for (int i = 0; i < 1_000; i++) {
            bursty.task(1_000_000, 100_000, i % 100 < 3 ? 20_000_000 : 1_000, i % 100 < 3 ? 50 : 0);
        }
        assertEquals(Saturation.BURSTY, bursty.analyze().saturation());
        // a tail that waits 5 run times is neither: the median passes straight through
        WindowBuilder tail = new WindowBuilder().threads(4);
        for (int i = 0; i < 1_000; i++) {
            tail.task(1_000_000, 100_000, i % 100 < 3 ? 5_000_000 : 1_000, 0);
        }
        assertEquals(Saturation.NONE, tail.analyze().saturation());
    }

    @Test
    void noRecommendationWithoutEnoughData() {
        PoolAnalysis a = new WindowBuilder().threads(16).tasks(10, 10_000_000, 1_000_000, 0, 0).analyze();
        assertEquals(Verdict.INSUFFICIENT_DATA, a.verdict(), a.summary());
        assertNull(a.recommendedThreads(), "never the pool's maximum");
        assertNull(a.recommendedCores());
    }

    @Test
    void noSizingWhenEveryTaskHadZeroCpuTime() {
        // 50us tasks under a 1ms CPU tick: no task observed a tick
        PoolAnalysis a = new WindowBuilder().threads(16).tasks(1_000, 50_000, 0, 0, 0).analyze();
        assertEquals(Verdict.INSUFFICIENT_DATA, a.verdict(), a.summary());
        assertTrue(a.summary().contains("no CPU time was observed"), a.summary());
        assertNull(a.idealThreads());
        assertNull(a.recommendedThreads());
        assertNull(a.recommendedCores());
        assertTrue(Double.isNaN(a.blockingRatio()));
    }
}
