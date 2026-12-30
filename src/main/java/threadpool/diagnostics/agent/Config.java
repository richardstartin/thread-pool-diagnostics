package threadpool.diagnostics.agent;

import java.util.HashMap;
import java.util.Map;

/**
 * Agent configuration, parsed from {@code -javaagent:agent.jar=key=value,key=value}. Every key can
 * also be given as a system property {@code tpd.<key>}; agent arguments win.
 */
public final class Config {

    /** Milliseconds between refreshes of the estimates (HOL baseline). */
    public final long refreshMillis;
    /** Suppress informational log lines on stderr (warnings are always printed). */
    public final boolean quiet;

    /** CPU timer period in microseconds: each tick is one signal on the thread that consumed it. */
    public final long cpuIntervalMicros;
    /** Real-time signal used by the CPU timer, as an offset from SIGRTMIN. */
    public final int cpuSignal;
    /** Override the path of libtpd.so. */
    public final String nativeLibrary;

    /** Override the number of CPUs (default: Runtime.availableProcessors(), which is container aware). */
    public final int cpus;
    /** U in N_threads = N_cpu * U * (1 + W/C): target CPU utilization. */
    public final double targetUtilization;
    /** Target fraction of time a pool thread should be busy; leaves headroom against queueing. */
    public final double poolUtilization;
    /** Minimum completed tasks in a window before recommending anything. */
    public final long minTasks;
    /** Above this many threads, blocking-dominated pools are pointed at virtual threads. */
    public final int virtualThreadMinThreads;
    /** Fraction of wall time spent blocked above which virtual threads are considered. */
    public final double virtualThreadMinBlocking;
    /** Target overhead of measurement as a fraction of task execution time. */
    public final double samplingBudget;
    /** A priori cost of measuring one task, in nanoseconds. */
    public final double sampleCostNanos;
    /** Assumed cost of one ThreadMXBean.getCurrentThreadCpuTime() call, used without the native clock. */
    public final double mxBeanCallNanos;
    /**
     * Report through JFR, the agent's only output: slow-task, worker-statistics and pool-summary
     * events. With {@code false} the agent still measures, readable only through {@code Diagnostics}.
     */
    public final boolean jfr;
    /** Quantile of a worker's run times above which sampled tasks are recorded as JFR events. */
    public final double jfrQuantile;
    /** Seconds between a worker's WorkerStatistics JFR events (roughly: checked on sampled tasks). */
    public final long jfrStatisticsSeconds;
    /** Seconds between PoolSummary JFR events, committed by the reporter for each pool. */
    public final long jfrSummarySeconds;
    /** Upper bound on the sampling period: at least one task in this many is sampled. */
    public final long maxSamplePeriod;
    /** A task is head-of-line blocked when its wait per queue slot exceeds this multiple of the expected value. */
    public final double holFactor;

    private Config(Map<String, String> m) {
        refreshMillis = Math.max(100, longValue(m, "refreshMillis", 1000));
        quiet = bool(m, "quiet", false);
        cpuIntervalMicros = Math.max(10, longValue(m, "cpuIntervalMicros", 1000));
        cpuSignal = (int) longValue(m, "cpuSignal", 5);
        nativeLibrary = m.get("nativeLibrary");
        cpus = (int) longValue(m, "cpus", 0);
        targetUtilization = doubleValue(m, "targetUtilization", 1.0);
        poolUtilization = doubleValue(m, "poolUtilization", 0.8);
        minTasks = longValue(m, "minTasks", 100);
        virtualThreadMinThreads = (int) longValue(m, "virtualThreadMinThreads", 256);
        virtualThreadMinBlocking = doubleValue(m, "virtualThreadMinBlocking", 0.9);
        holFactor = doubleValue(m, "holFactor", 2.0);
        samplingBudget = Math.min(1, Math.max(1e-6, doubleValue(m, "samplingBudget", 0.01)));
        sampleCostNanos = Math.max(0, doubleValue(m, "sampleCostNanos", 100));
        maxSamplePeriod = Math.max(1, longValue(m, "maxSamplePeriod", 1024));
        mxBeanCallNanos = Math.max(0, doubleValue(m, "mxBeanCallNanos", 1000));
        jfr = bool(m, "jfr", true);
        jfrSummarySeconds = Math.max(1, longValue(m, "jfrSummarySeconds", 60));
        jfrStatisticsSeconds = Math.max(1, longValue(m, "jfrStatisticsSeconds", 60));
        jfrQuantile = Math.min(0.9999, Math.max(0.5, doubleValue(m, "jfrQuantile", 0.99)));
    }

    public static Config defaults() {
        return new Config(new HashMap<>());
    }

    public static Config parse(String args) {
        Map<String, String> m = new HashMap<>();
        System.getProperties().forEach((k, v) -> {
            String key = String.valueOf(k);
            if (key.startsWith("tpd.")) {
                m.put(key.substring(4), String.valueOf(v));
            }
        });
        if (args != null) {
            for (String part : args.split(",")) {
                if (part.isBlank()) {
                    continue;
                }
                int eq = part.indexOf('=');
                if (eq < 0) {
                    m.put(part.trim(), "true");
                } else {
                    m.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                }
            }
        }
        return new Config(m);
    }

    public int cpus() {
        return cpus > 0 ? cpus : Runtime.getRuntime().availableProcessors();
    }

    private static long longValue(Map<String, String> m, String key, long dflt) {
        String v = m.get(key);
        return v == null ? dflt : Long.parseLong(v);
    }

    private static double doubleValue(Map<String, String> m, String key, double dflt) {
        String v = m.get(key);
        return v == null ? dflt : Double.parseDouble(v);
    }

    private static boolean bool(Map<String, String> m, String key, boolean dflt) {
        String v = m.get(key);
        return v == null ? dflt : Boolean.parseBoolean(v);
    }
}
