package threadpool.diagnostics.stats;

import java.nio.ByteBuffer;

import threadpool.diagnostics.agent.Config;
import threadpool.diagnostics.bootstrap.TrackedTask;
import threadpool.diagnostics.cpu.CpuClock;

/**
 * Per-worker sampling state and statistics, held in a field woven into
 * {@code ThreadPoolExecutor$Worker}. Every field is written only by the worker's own thread, so plain
 * fields suffice; the statistics ({@link Tally}) are read racily by whoever sums the pool's totals.
 * About 1 KiB per worker, nothing shared on the task path.
 *
 * <p>Adaptive sampling: a sample costs roughly {@code sampleCostNanos} (two {@code nanoTime()} calls,
 * two CPU gauge loads, recording), plus {@code 2 * mxBeanCallNanos} when CPU time comes from
 * ThreadMXBean instead of the native gauge. To keep the expected overhead at {@code samplingBudget} of task
 * execution time, the worker samples one task in {@code period = ceil(sampleCostNanos / (budget *
 * meanLatency))}, where {@code meanLatency} is a moving average of this worker's sampled task
 * latency. With the defaults (100ns, 1%) every task is sampled at 10us or more, 1 in 10 at 1us.
 *
 * <p>The gap to the next sample is drawn uniformly from {@code [1, 2*period - 1]} (mean {@code
 * period}), so sampling cannot alias with a periodic task mix. Each sample is weighted by the length
 * of the gap it ends: weighted counts then equal task counts (up to the gap still open), and weighted
 * sums and distributions are unbiased because the gaps are independent of the tasks.
 */
public final class WorkerStats extends Tally {

    /** Samples before a worker's p99 is trusted enough to threshold JFR events. */
    static final long SLOW_MIN_SAMPLES = 128;
    /** Relative step of the slow-task threshold: about 10% per exceedance. */
    static final double QUANTILE_STEP = 0.1;

    /** Decremented by every task; the task that takes it to zero is sampled. Read by Hooks.run. */
    public int countdown = 1;

    final PoolStats pool;
    private final Thread thread;
    /** The native CPU gauge; null if the worker has no timer. */
    private ByteBuffer slot;
    /** Without a native gauge, read CPU time from ThreadMXBean (platform threads only). */
    private final boolean mxClock;
    /** Settings derived from the configuration, shared read-only by all workers. */
    private final Params params;
    /** The number of tasks the next sample stands for. */
    private int weight = 1;
    /**
     * Sampled tasks at least this slow are recorded as JFR events: a running estimate of this worker's
     * {@code jfrQuantile} run time (see {@link #trackQuantile}); +infinity until seeded.
     */
    private double slowThreshold = Double.POSITIVE_INFINITY;
    /** {@code nanoTime()} at or after which a sampled task commits a WorkerStatistics JFR event. */
    private long nextStatisticsEvent;
    /** Moving average of sampled task latency (wall time), nanoseconds. */
    private long meanWall;
    private long random;

    public WorkerStats(PoolStats pool, Thread thread, ByteBuffer slot, Config cfg) {
        this.pool = pool;
        this.thread = thread;
        this.slot = slot;
        this.mxClock = slot == null && CpuClock.usesMxBean() && !CpuClock.isVirtual(thread);
        this.params = Params.of(cfg);
        this.nextStatisticsEvent = System.nanoTime() + params.statisticsInterval;
        @SuppressWarnings("deprecation") // Thread.threadId() is JDK 19+
        long id = thread.getId();
        this.random = (System.nanoTime() ^ (id * 0x9E3779B97F4A7C15L)) | 1;
    }

    public Thread thread() {
        return thread;
    }

    public PoolStats pool() {
        return pool;
    }

    /** CPU time of the worker thread, or -1 if unknown. Only the worker may call this. */
    public long cpuNanos() {
        ByteBuffer s = slot;
        if (s != null) {
            return CpuClock.read(s);
        }
        return mxClock ? CpuClock.mxBeanCpuNanos() : -1;
    }

    /** Detaches the native gauge, returning it (once) so the caller can disarm the timer. */
    public ByteBuffer detachSlot() {
        ByteBuffer s = slot;
        slot = null;
        return s;
    }

    /**
     * Records a sampled task and schedules the next sample. Called by the worker after the task ran.
     * Returns the task's CPU time as recorded (corrected for MXBean readings), or -1 if unknown.
     */
    public long record(Runnable task, long start, long end, long cpuStart, long cpuEnd, boolean completedNormally) {
        int w = weight;
        long wall = Math.max(0, end - start);
        long mean = samples++ == 0 ? wall : meanWall + ((wall - meanWall) >> 3);
        meanWall = mean;
        int gap = nextGap(period(mean, params.costOverBudget(mxClock), params.maxPeriod));
        // schedule the next sample before anything that could throw
        countdown = gap;
        weight = gap;

        completed += w;
        if (!completedNormally) {
            failed += w;
        }
        wallSum += w * wall;
        wallSquares += w * (double) wall * wall;
        histograms[WALL + Histogram.index(wall)] += w;
        trackQuantile(wall);
        long cpu = -1;
        if (cpuStart >= 0 && cpuEnd >= cpuStart) {
            cpu = mxClock ? mxBeanCpu(cpuEnd - cpuStart, CpuClock.mxBeanOverheadNanos(), wall) : cpuEnd - cpuStart;
            cpuCount += w;
            cpuSum += w * cpu;
            cpuWallSum += w * wall;
            histograms[CPU + Histogram.index(cpu)] += w;
        }
        if (task instanceof TrackedTask tracked && tracked.tpd$pool() == pool) {
            long wait = Math.max(0, start - tracked.tpd$submitNanos());
            int queueLength = tracked.tpd$queueLength();
            waitCount += w;
            waitSum += w * wait;
            histograms[WAIT + Histogram.index(wait)] += w;
            queueLengthSum += (long) w * queueLength;
            if (queueLength > queueLengthMax) {
                queueLengthMax = queueLength;
            }
            // Head-of-line blocking: each task ahead in the queue should cost about meanWall / threads
            // of waiting. Waiting much longer per slot means the queue was stuck behind slow tasks.
            // The estimates are refreshed by the reporter; workers only read them.
            double poolMeanWall = pool.meanWallEstimate;
            int threads = pool.threadsEstimate;
            if (poolMeanWall > 0 && threads > 0 && wait > poolMeanWall
                    && wait / (queueLength + 1.0) > params.holFactor * poolMeanWall / threads) {
                headOfLineBlocked += w;
            }
        }
        return cpu;
    }

    /**
     * Corrects an MXBean CPU reading: subtracts the calibrated cost of the measurement itself, and caps
     * the result at wall time (a thread cannot use more CPU than wall time over the same interval).
     * Not applied to the native gauge, whose interval-sized steps are only unbiased uncorrected.
     */
    static long mxBeanCpu(long raw, long overhead, long wall) {
        return Math.min(wall, Math.max(0, raw - overhead));
    }

    /**
     * Whether a statistics event is due at {@code now} (a sampled task's end time); if so, schedules
     * the next one. One comparison per sample.
     */
    public boolean statisticsDue(long now) {
        if (now - nextStatisticsEvent < 0) {
            return false;
        }
        nextStatisticsEvent = now + params.statisticsInterval;
        return true;
    }

    // cumulative totals, for the statistics event: read on the worker's own thread

    public long completed() {
        return completed;
    }

    public long samples() {
        return samples;
    }

    public long wallSum() {
        return wallSum;
    }

    public long cpuSum() {
        return cpuSum;
    }

    /** Wall, CPU and wait histograms back to back, 32 buckets each. The worker's own array: do not modify. */
    public long[] histograms() {
        return histograms;
    }

    /** Sampled tasks at least this slow (nanoseconds) are recorded as JFR events. */
    public long slowThreshold() {
        double t = slowThreshold;
        return t >= Long.MAX_VALUE ? Long.MAX_VALUE : (long) t;
    }

    /**
     * Stochastic quantile estimation: a sample above the threshold raises it by a factor
     * {@code 1 + step * q}, any other lowers it by {@code 1 - step * (1 - q)}. The moves balance only
     * when a fraction {@code 1 - q} of samples exceed the threshold, so it settles at the q-quantile
     * whatever the distribution, and follows it as it drifts. The sketch is too coarse for that (one
     * bucket per power of two), but it seeds the estimate: the lower bound of the bucket holding its
     * q-quantile is at most the true quantile, and from below the estimate climbs in a few
     * exceedances, while from above it would fall only slowly.
     */
    private void trackQuantile(long wall) {
        double t = slowThreshold;
        if (t == Double.POSITIVE_INFINITY) {
            if (samples >= SLOW_MIN_SAMPLES) {
                slowThreshold = Math.max(1, Histogram.quantileLowerBound(histograms, WALL, params.jfrQuantile));
            }
            return;
        }
        slowThreshold = wall > t ? t * params.thresholdUp : t * params.thresholdDown;
    }

    /** Current sampling period: this worker samples about one task in this many. */
    public long period() {
        return period(meanWall, params.costOverBudget(mxClock), params.maxPeriod);
    }

    /** {@code ceil(costOverBudget / meanWall)}, clamped to {@code [1, maxPeriod]}. */
    static long period(long meanWall, long costOverBudget, int maxPeriod) {
        long mean = Math.max(1, meanWall);
        return Math.max(1, Math.min(maxPeriod, (costOverBudget + mean - 1) / mean));
    }

    /** Uniform in {@code [1, 2 * period - 1]}, mean {@code period}. */
    int nextGap(long period) {
        return period <= 1 ? 1 : 1 + (int) (((nextRandom() >>> 32) * (2 * period - 1)) >>> 32);
    }

    private long nextRandom() {
        long x = random;
        x ^= x << 13;
        x ^= x >>> 7;
        x ^= x << 17;
        random = x;
        return x;
    }

    /**
     * Per-worker constants derived from the configuration. One instance per configuration, shared by
     * every worker and never written after construction, so it costs one reference per worker.
     */
    static final class Params {
        private static volatile Params last;

        final Config config;
        final long costOverBudgetNative;
        final long costOverBudgetMxBean;
        final int maxPeriod;
        final double holFactor;
        final double jfrQuantile;
        final double thresholdUp;
        final double thresholdDown;
        final long statisticsInterval;

        private Params(Config cfg) {
            config = cfg;
            costOverBudgetNative = Math.max(1, (long) (cfg.sampleCostNanos / cfg.samplingBudget));
            costOverBudgetMxBean = Math.max(1,
                    (long) ((cfg.sampleCostNanos + 2 * cfg.mxBeanCallNanos) / cfg.samplingBudget));
            maxPeriod = (int) Math.max(1, Math.min(1 << 20, cfg.maxSamplePeriod));
            holFactor = cfg.holFactor;
            jfrQuantile = cfg.jfrQuantile;
            thresholdUp = 1 + QUANTILE_STEP * cfg.jfrQuantile;
            thresholdDown = 1 - QUANTILE_STEP * (1 - cfg.jfrQuantile);
            statisticsInterval = Math.max(1, cfg.jfrStatisticsSeconds) * 1_000_000_000L;
        }

        static Params of(Config cfg) {
            Params p = last;
            if (p == null || p.config != cfg) {
                p = new Params(cfg);
                last = p;
            }
            return p;
        }

        /** {@code sampleCost / samplingBudget}; a sample costs two MXBean calls more without the native gauge. */
        long costOverBudget(boolean mxClock) {
            return mxClock ? costOverBudgetMxBean : costOverBudgetNative;
        }
    }
}
