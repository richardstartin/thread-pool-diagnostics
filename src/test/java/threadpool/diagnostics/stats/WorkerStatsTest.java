package threadpool.diagnostics.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import threadpool.diagnostics.agent.Config;

class WorkerStatsTest {

    /** Defaults: 100ns per sample / 1% budget. */
    static final long COST_OVER_BUDGET = 10_000;
    /** The native library is not loaded in unit tests: price samples as if the native gauge were in use. */
    static final Config NATIVE_COST = Config.parse("mxBeanCallNanos=0");

    @Test
    void periodKeepsOverheadWithinBudget() {
        assertEquals(1, WorkerStats.period(10_000, COST_OVER_BUDGET, 1024), "10us tasks: sample every task");
        assertEquals(1, WorkerStats.period(1_000_000, COST_OVER_BUDGET, 1024));
        assertEquals(10, WorkerStats.period(1_000, COST_OVER_BUDGET, 1024), "1us tasks: 1 in 10");
        assertEquals(100, WorkerStats.period(100, COST_OVER_BUDGET, 1024));
        assertEquals(2, WorkerStats.period(9_999, COST_OVER_BUDGET, 1024), "rounds up");
        assertEquals(1024, WorkerStats.period(1, COST_OVER_BUDGET, 1024), "capped");
        assertEquals(1024, WorkerStats.period(0, COST_OVER_BUDGET, 1024), "no estimate yet is not a division by zero");
    }

    @Test
    void costOverBudgetComesFromConfig() {
        Config cfg = Config.parse("samplingBudget=0.05,sampleCostNanos=200,maxSamplePeriod=64");
        WorkerStats w = new WorkerStats(null, Thread.currentThread(), null, cfg);
        assertEquals(64, w.period(), "no samples yet: capped until the first latency is seen");
        assertEquals(-1, w.cpuNanos(), "no native timer");
    }

    @Test
    void gapsAreUniformWithMeanPeriod() {
        WorkerStats w = new WorkerStats(null, Thread.currentThread(), null, Config.defaults());
        for (long period : new long[] {1, 2, 10, 1024}) {
            long n = 200_000;
            long sum = 0;
            int min = Integer.MAX_VALUE;
            int max = 0;
            for (long i = 0; i < n; i++) {
                int gap = w.nextGap(period);
                sum += gap;
                min = Math.min(min, gap);
                max = Math.max(max, gap);
            }
            assertEquals(period, (double) sum / n, period * 0.02, "mean gap at period " + period);
            assertEquals(1, min);
            assertEquals(2 * period - 1, max);
        }
    }

    @Test
    void firstTaskIsSampled() {
        WorkerStats w = new WorkerStats(null, Thread.currentThread(), null, Config.defaults());
        assertEquals(1, w.countdown);
        assertTrue(--w.countdown <= 0);
    }

    @Test
    void sampledTasksAreWeightedByTheirGap() {
        // 1us tasks: period 10 once the latency estimate settles
        WorkerStats w = new WorkerStats(null, Thread.currentThread(), null, NATIVE_COST);
        Runnable task = () -> { };
        long tasks = 1_000_000;
        long clock = 0;
        for (long i = 0; i < tasks; i++) {
            if (--w.countdown > 0) {
                continue;
            }
            w.record(task, clock, clock + 1_000, -1, -1, true);
            clock += 2_000;
        }
        assertTrue(w.samples > 0.08 * tasks && w.samples < 0.12 * tasks, "about 1 in 10 sampled: " + w.samples);
        assertTrue(Math.abs(w.completed - tasks) < 2 * w.period(), "weighted count " + w.completed + " vs " + tasks);
        assertEquals(w.completed * 1_000, w.wallSum, "weighted wall sum");
        assertEquals(w.completed, w.histograms[Tally.WALL + Histogram.index(1_000)], "weighted histogram");
        assertEquals(0, w.cpuCount, "no CPU clock");
        assertEquals(0, w.waitCount, "plain Runnables carry no submission time");
    }

    @Test
    void tallySumsWorkers() {
        WorkerStats a = new WorkerStats(null, Thread.currentThread(), null, Config.defaults());
        WorkerStats b = new WorkerStats(null, Thread.currentThread(), null, Config.defaults());
        a.record(() -> { }, 0, 50_000, 0, 40_000, true);
        b.record(() -> { }, 0, 70_000, -1, -1, false);
        Tally sum = new Tally();
        a.addTo(sum);
        b.addTo(sum);
        assertEquals(2, sum.samples);
        assertEquals(2, sum.completed);
        assertEquals(1, sum.failed);
        assertEquals(120_000, sum.wallSum);
        assertEquals(1, sum.cpuCount);
        assertEquals(40_000, sum.cpuSum);
        assertEquals(2, Histogram.count(sum.histogram(Tally.WALL)));
    }

    @Test
    void mxBeanCostLowersTheSampleRate() {
        // without the native gauge a sample costs 100ns + 2 x 1us: every task only from 210us
        WorkerStats w = new WorkerStats(null, Thread.currentThread(), null, Config.defaults());
        w.record(() -> { }, 0, 1_000, -1, -1, true);
        assertEquals(210, w.period(), "1us tasks: 1 in 210");
        WorkerStats slow = new WorkerStats(null, Thread.currentThread(), null, Config.defaults());
        slow.record(() -> { }, 0, 210_000, -1, -1, true);
        assertEquals(1, slow.period(), "210us tasks: every task");
        WorkerStats nativeCost = new WorkerStats(null, Thread.currentThread(), null, NATIVE_COST);
        nativeCost.record(() -> { }, 0, 1_000, -1, -1, true);
        assertEquals(10, nativeCost.period());
    }

    @Test
    void mxBeanCpuIsCorrectedForOverheadAndCappedAtWall() {
        assertEquals(400, WorkerStats.mxBeanCpu(1_000, 600, 50_000), "overhead subtracted");
        assertEquals(0, WorkerStats.mxBeanCpu(500, 600, 50_000), "never negative");
        assertEquals(50, WorkerStats.mxBeanCpu(1_800, 600, 50), "capped at wall time");
        // in unit tests there is no native library, so workers on platform threads use the MXBean path
        WorkerStats w = new WorkerStats(null, Thread.currentThread(), null, Config.defaults());
        w.record(() -> { }, 0, 50, 10_000, 12_000, true);
        assertEquals(50, w.cpuSum, "a 50ns task cannot have used 2us of CPU");
    }

    @Test
    void slowThresholdConvergesToThe99thPercentile() {
        // uniform 300-600us: p99 = 597us, inside the sketch's [524us, 1.05ms) bucket
        WorkerStats w = new WorkerStats(null, Thread.currentThread(), null, NATIVE_COST);
        Random random = new Random(7);
        long exceeded = 0;
        long counted = 0;
        for (int i = 0; i < 20_000; i++) {
            long wall = 300_000 + random.nextInt(300_000);
            long threshold = w.slowThreshold();
            w.record(() -> { }, 0, wall, -1, -1, true);
            if (i >= 5_000) {
                counted++;
                if (wall >= threshold) {
                    exceeded++;
                }
            }
        }
        assertEquals(0.01, (double) exceeded / counted, 0.004, "fraction of samples above the threshold");
        assertEquals(597_000, w.slowThreshold(), 30_000);
    }

    @Test
    void slowThresholdIsUnsetUntilEnoughSamples() {
        WorkerStats w = new WorkerStats(null, Thread.currentThread(), null, NATIVE_COST);
        for (int i = 0; i < WorkerStats.SLOW_MIN_SAMPLES - 1; i++) {
            w.record(() -> { }, 0, 1_000_000, -1, -1, true);
        }
        assertEquals(Long.MAX_VALUE, w.slowThreshold());
        w.record(() -> { }, 0, 1_000_000, -1, -1, true);
        assertEquals(524_288, w.slowThreshold(), "seeded from the lower bound of the p99 bucket");
    }
}
