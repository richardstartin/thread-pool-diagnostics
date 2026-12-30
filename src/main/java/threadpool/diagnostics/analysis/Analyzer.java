package threadpool.diagnostics.analysis;

import java.util.ArrayList;
import java.util.List;

import threadpool.diagnostics.agent.Config;
import threadpool.diagnostics.stats.Histogram;
import threadpool.diagnostics.stats.PoolSnapshot;
import threadpool.diagnostics.stats.PoolSnapshot.Window;

/** Turns a window of pool statistics into sizing recommendations. Pure: no clock, no global state. */
public final class Analyzer {

    static final int MAX_THREADS = 1_000_000;
    /** CPU per task is floored at this when computing W/C, so zero-CPU samples don't divide by zero. */
    static final double MIN_CPU_NANOS = 1_000;
    /** Mean queue wait above this fraction of the mean task time counts as queueing. */
    static final double QUEUEING_WAIT_RATIO = 0.25;
    static final double HETEROGENEITY_CV = 1.5;
    static final double HETEROGENEITY_TAIL_RATIO = 20;
    static final double HOL_FRACTION = 0.05;
    /** Saturation is bursty when the p99 queue wait is at least this many mean run times (and the median less than one). */
    static final double BURST_TAIL_RATIO = 10;
    /** Isolation is suggested when the slow class is this many times slower than the fast class... */
    static final double ISOLATION_MEAN_RATIO = 10;
    /** ...and takes at least this share of the pool's time. */
    static final double ISOLATION_MIN_SHARE = 0.3;

    private Analyzer() {}

    public static PoolAnalysis analyze(Window w, Config cfg, int cpus) {
        List<String> findings = new ArrayList<>();
        double seconds = w.durationNanos() / 1e9;
        long n = w.completed();
        PoolSnapshot.Config pc = w.config();

        PoolAnalysis.TimeStats wall = stats(w.wall(), w.wallSum(), n);
        PoolAnalysis.TimeStats cpu = stats(w.cpu(), w.cpuSum(), w.cpuCount());
        PoolAnalysis.TimeStats queueWait = stats(w.queueWait(), w.waitSum(), w.waitCount());
        long samples = w.samples();

        long arrivals = w.arrivals();
        double arrivalRate = seconds > 0 ? arrivals / seconds : 0;
        double throughput = seconds > 0 ? n / seconds : 0;
        double rate = arrivalRate > 0 ? arrivalRate : throughput;
        double cpuCoverage = n == 0 ? 0 : Math.min(1, (double) w.cpuCount() / n);
        double meanQueue = w.waitCount() == 0 ? 0 : (double) w.queueLengthSum() / w.waitCount();
        double meanWall = wall.mean();
        double variance = n > 1 ? Math.max(0, w.wallSquares() / n - meanWall * meanWall) : 0;
        double cv = meanWall > 0 ? Math.sqrt(variance) / meanWall : 0;
        double slowestTenth = Histogram.massAbove(w.wall(), 0.9);
        double hol = w.waitCount() == 0 ? 0 : (double) w.headOfLineBlocked() / w.waitCount();
        // a terminated pool has no threads left: use the most it ever had
        int poolSize = pc == null ? 0 : Math.max(1, pc.shutdown() ? pc.largestPoolSize() : pc.poolSize());
        int effectiveMax = pc == null ? 0 : pc.effectiveMaximum();
        double busy = seconds > 0 && poolSize > 0 ? w.wallSum() / (w.durationNanos() * (double) poolSize) : 0;

        // CPU / blocking decomposition, over the tasks whose CPU time is known.
        boolean cpuMeasured = w.cpuCount() > 0 && cpuCoverage >= 0.5;
        // All-zero CPU time (tasks far shorter than the native clock's tick) leaves W/C undefined.
        boolean cpuKnown = cpuMeasured && w.cpuSum() > 0;
        double meanCpu = cpuKnown ? (double) w.cpuSum() / w.cpuCount() : Double.NaN;
        double meanWallCpuKnown = cpuKnown ? (double) w.cpuWallSum() / w.cpuCount() : Double.NaN;
        // Off-CPU time: blocked, but also runnable-and-waiting-for-a-CPU, which is not measured.
        double blocked = cpuKnown ? Math.max(0, meanWallCpuKnown - meanCpu) : Double.NaN;
        double ratio = cpuKnown ? blocked / Math.max(meanCpu, MIN_CPU_NANOS) : Double.NaN;
        double blockingFraction = cpuKnown && blocked + meanCpu > 0 ? blocked / (blocked + meanCpu) : 0;
        double u = cfg.targetUtilization;
        Integer ideal = cpuKnown ? clampThreads(Math.ceil(cpus * u * (1 + ratio))) : null;
        double demandThreads = cpuKnown ? rate * (meanCpu + blocked) / 1e9 : Double.NaN;
        double cpuDemand = cpuKnown ? rate * meanCpu / 1e9 : Double.NaN;

        Verdict verdict;
        String summary;
        // null unless there's a change to recommend: never fall back to the pool's maximum
        Integer recommendedThreads = null;
        Integer recommendedCores = null; // only ADD_CPUS changes the cores
        boolean queueing = w.waitCount() > 0 && queueWait.mean() > QUEUEING_WAIT_RATIO * meanWall && queueWait.mean() > 0;
        boolean saturated = queueing || busy >= cfg.poolUtilization;
        // From the merged wait sketch: sustained when the median task waits a run time or more, bursty
        // when the median passes straight through but the tail waits many run times. Threads busy
        // throughout also count as sustained (pools fed by execute(Runnable) have no queue waits).
        boolean waitsKnown = w.waitCount() > 0 && meanWall > 0;
        Saturation saturation;
        if ((waitsKnown && queueWait.p50() >= meanWall) || busy >= cfg.poolUtilization) {
            saturation = Saturation.SUSTAINED;
        } else if (waitsKnown && queueWait.p99() >= BURST_TAIL_RATIO * meanWall) {
            saturation = Saturation.BURSTY;
        } else {
            saturation = Saturation.NONE;
        }
        boolean virtualThreadsSuitable = false;

        if (pc == null) {
            verdict = Verdict.INSUFFICIENT_DATA;
            summary = "the pool has been garbage collected";
        } else if (samples < cfg.minTasks) {
            verdict = Verdict.INSUFFICIENT_DATA;
            summary = samples + " tasks were sampled in the window; at least " + cfg.minTasks + " are needed";
        } else if (cpuMeasured && !cpuKnown) {
            verdict = Verdict.INSUFFICIENT_DATA;
            summary = "no CPU time was observed for " + w.cpuCount() + " measured tasks (mean run time "
                    + Units.duration(meanWall) + "): tasks shorter than the CPU clock's resolution, so blocking"
                    + " cannot be separated from computation";
        } else if (!cpuKnown) {
            verdict = Verdict.INSUFFICIENT_DATA;
            summary = "CPU time was not measured for enough tasks (" + Units.percent(cpuCoverage)
                    + "), so blocking cannot be separated from computation";
            if (saturated) {
                findings.add("tasks are queueing (mean wait " + Units.duration(queueWait.mean()) + " vs mean run time "
                        + Units.duration(meanWall) + "), but without CPU time it is unknown whether threads or CPUs are short");
            }
        } else {
            int threadsForLoad = clampThreads(Math.ceil(demandThreads / cfg.poolUtilization));
            int coresNeeded = (int) Math.max(1, Math.ceil(cpuDemand / u));
            boolean cpuShortfall = cpuDemand > cpus * u;
            virtualThreadsSuitable = blockingFraction >= cfg.virtualThreadMinBlocking
                    && Math.max(ideal, threadsForLoad) >= cfg.virtualThreadMinThreads;

            if (cpuShortfall) {
                verdict = Verdict.ADD_CPUS;
                recommendedCores = coresNeeded;
                recommendedThreads = threadsForLoad;
                summary = "CPU-bound shortfall: at " + Units.decimal(rate) + " tasks/s x " + Units.duration(meanCpu)
                        + " CPU the pool needs " + Units.decimal(cpuDemand) + " cores but " + cpus
                        + " are available. Add CPUs (>= " + coresNeeded + "); more threads will not help";
            } else if (saturated && effectiveMax < threadsForLoad) {
                recommendedThreads = Math.max(effectiveMax + 1, Math.min(threadsForLoad, Math.max(ideal, (int) Math.ceil(demandThreads))));
                boolean virtual = virtualThreadsSuitable && recommendedThreads >= cfg.virtualThreadMinThreads;
                verdict = virtual ? Verdict.VIRTUAL_THREADS : Verdict.ADD_THREADS;
                summary = (virtual ? "blocking-dominated work needs ~" + recommendedThreads
                                + " threads: use virtual threads (or raise the pool to " + recommendedThreads + ")"
                                : "increase threads from " + effectiveMax + " to " + recommendedThreads)
                        + "; tasks block " + Units.percent(blockingFraction) + " of the time (W/C="
                        + Units.decimal(ratio) + ") and CPU is not the bottleneck (" + Units.decimal(cpuDemand)
                        + " of " + cpus + " cores needed)";
                if (pc.queueCapacity() < 0 && pc.maximumPoolSize() > pc.corePoolSize()) {
                    findings.add("the queue is unbounded, so the pool never grows past corePoolSize="
                            + pc.corePoolSize() + ": raise corePoolSize, not maximumPoolSize");
                }
            } else if (effectiveMax > 2 * ideal && pc.largestPoolSize() > ideal) {
                verdict = Verdict.REDUCE_THREADS;
                recommendedThreads = Math.max(ideal, Math.min(effectiveMax, threadsForLoad));
                summary = effectiveMax + " threads is more than twice the " + ideal + " that " + cpus
                        + " CPUs can keep busy at W/C=" + Units.decimal(ratio) + "; under load they would contend"
                        + " for CPU. Reduce to " + recommendedThreads;
            } else {
                verdict = Verdict.OK;
                // nothing to change: recommendedThreads stays null
                summary = effectiveMax + " threads serve the load: ~" + Units.decimal(demandThreads)
                        + " busy on average, CPUs saturate at " + ideal + ", " + Units.decimal(cpuDemand) + " of "
                        + cpus + " cores used";
            }
            if (virtualThreadsSuitable && verdict != Verdict.VIRTUAL_THREADS) {
                findings.add("tasks block " + Units.percent(blockingFraction) + " of the time; CPUs would saturate"
                        + " only at " + ideal + " threads, so virtual threads are a good fit");
            }
            if (cpuCoverage < 0.9) {
                findings.add("CPU time was measured for " + Units.percent(cpuCoverage) + " of tasks only");
            }
        }

        boolean heterogeneous = samples >= cfg.minTasks && heterogeneous(n, w.wallSum(), w.wallSquares(), w.wall());
        if (heterogeneous) {
            String detail = "task run times are heterogeneous (CV " + Units.decimal(cv) + ", p50 "
                    + Units.duration(wall.p50()) + ", p99 " + Units.duration(wall.p99())
                    + "); the slowest 10% of tasks take " + Units.percent(slowestTenth) + " of the pool's time";
            Histogram.Split split = Histogram.split(w.wall());
            if (split != null && split.slowMean() >= ISOLATION_MEAN_RATIO * split.fastMean()
                    && split.slowShare() >= ISOLATION_MIN_SHARE && (hol >= HOL_FRACTION || queueing)) {
                detail += ". Tasks over " + Units.duration(split.threshold()) + " (" + Units.percent(split.slowFraction())
                        + " of tasks, mean " + Units.duration(split.slowMean()) + ") take "
                        + Units.percent(split.slowShare()) + " of the pool's time and short tasks (mean "
                        + Units.duration(split.fastMean()) + ") queue behind them: consider isolating them in a separate pool";
            }
            findings.add(detail);
        }
        if (hol >= HOL_FRACTION) {
            findings.add(Units.percent(hol) + " of tasks waited far longer than their queue position explains"
                    + " (head-of-line blocking behind slow tasks)");
        }
        if (w.inFlightGrowth() > 0 && w.inFlightGrowth() >= 0.1 * Math.max(1, n)) {
            findings.add("the backlog grew by " + w.inFlightGrowth() + " tasks: arrivals exceed what the pool"
                    + " completes");
        }
        if (n > 0 && w.waitCount() < 0.9 * n) {
            findings.add("queue wait is known for " + Units.percent((double) w.waitCount() / n) + " of tasks only:"
                    + " tasks passed to execute(Runnable) or scheduled carry no submission time");
        }
        if (w.failed() > 0) {
            findings.add(w.failed() + " tasks threw an exception");
        }
        if (pc != null && pc.shutdown()) {
            findings.add(pc.terminated() ? "the pool has terminated" : "the pool is shutting down");
        }

        return new PoolAnalysis(w.name(), w.poolClass(), seconds, pc, cpus, verdict, summary, recommendedThreads,
                recommendedCores, arrivals, samples, n, w.failed(), arrivalRate, throughput, wall, cpu,
                queueWait, cpuCoverage, meanQueue, w.queueLengthMax(), ratio, blockingFraction, ideal,
                demandThreads, cpuDemand, busy, hol, cv, slowestTenth, heterogeneous, virtualThreadsSuitable, saturation,
                List.copyOf(findings));
    }

    /**
     * Run times are heterogeneous: coefficient of variation above {@link #HETEROGENEITY_CV}, or the p99
     * more than {@link #HETEROGENEITY_TAIL_RATIO} times the p50 (from the wall-time sketch).
     */
    static boolean heterogeneous(long count, long wallSum, double wallSquares, long[] wallHistogram) {
        if (count <= 1) {
            return false;
        }
        double mean = (double) wallSum / count;
        double variance = Math.max(0, wallSquares / count - mean * mean);
        double cv = mean > 0 ? Math.sqrt(variance) / mean : 0;
        long p50 = Histogram.quantile(wallHistogram, 0.5);
        long p99 = Histogram.quantile(wallHistogram, 0.99);
        return cv > HETEROGENEITY_CV || (p50 > 0 && p99 > HETEROGENEITY_TAIL_RATIO * p50);
    }

    static PoolAnalysis.TimeStats stats(long[] histogram, long sum, long count) {
        if (count <= 0) {
            return PoolAnalysis.TimeStats.EMPTY;
        }
        return new PoolAnalysis.TimeStats(count, (double) sum / count, Histogram.quantile(histogram, 0.5),
                Histogram.quantile(histogram, 0.9), Histogram.quantile(histogram, 0.99), Histogram.max(histogram));
    }

    static int clampThreads(double threads) {
        if (Double.isNaN(threads)) {
            return 0;
        }
        return (int) Math.max(1, Math.min(MAX_THREADS, threads));
    }
}
