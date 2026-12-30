package threadpool.diagnostics.analysis;

import java.util.List;

import threadpool.diagnostics.stats.PoolSnapshot;

/**
 * The analysis of one pool over one window.
 *
 * <p>Sizing (all times are per-task means over the window):
 * <ul>
 *   <li>{@code C} = CPU time, {@code B} = wall - C = time off CPU: blocked (I/O, locks, sleeps), and
 *       also any time spent runnable but waiting for a CPU, which is not measured. When the CPUs are
 *       saturated, B and so W/C are overestimated.
 *   <li>{@code idealThreads} = N_cpu * U * (1 + B/C): beyond this many busy threads the CPUs saturate.
 *   <li>{@code demandThreads} = arrival rate * (C + B) (Little's law): threads busy on average at the
 *       observed load, if no task waited for a CPU.
 *   <li>{@code cpuDemandCores} = arrival rate * C: cores this pool consumes at the observed load.
 * </ul>
 * {@code demandThreads > idealThreads} exactly when {@code cpuDemandCores > N_cpu * U}: the
 * workload needs more CPUs, and more threads cannot help.
 *
 * <p>{@code idealThreads} is null when CPU time is unknown or was zero for every measured task;
 * {@code recommendedThreads} is null when the verdict is {@link Verdict#INSUFFICIENT_DATA} or
 * {@link Verdict#OK}; {@code recommendedCores} is null unless the verdict is {@link Verdict#ADD_CPUS}.
 */
public record PoolAnalysis(
        String pool,
        String poolClass,
        double windowSeconds,
        PoolSnapshot.Config config,
        int cpus,
        Verdict verdict,
        String summary,
        Integer recommendedThreads,
        Integer recommendedCores,
        long arrivals,
        long samples,
        long completed,
        long failed,
        double arrivalRate,
        double throughput,
        TimeStats wall,
        TimeStats cpu,
        TimeStats queueWait,
        double cpuCoverage,
        double meanQueueLength,
        long maxQueueLength,
        double blockingRatio,
        double blockingFraction,
        Integer idealThreads,
        double demandThreads,
        double cpuDemandCores,
        double busyFraction,
        double headOfLineFraction,
        double wallCoefficientOfVariation,
        double slowestTenthShare,
        boolean heterogeneous,
        boolean virtualThreadsSuitable,
        Saturation saturation,
        List<String> findings) {

    /** Distribution summary; all values in nanoseconds. */
    public record TimeStats(long count, double mean, long p50, long p90, long p99, long max) {
        public static final TimeStats EMPTY = new TimeStats(0, 0, 0, 0, 0, 0);
    }
}
