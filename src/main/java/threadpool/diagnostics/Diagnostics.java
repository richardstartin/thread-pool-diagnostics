package threadpool.diagnostics;

import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;

import threadpool.diagnostics.agent.Agent;
import threadpool.diagnostics.analysis.Analyzer;
import threadpool.diagnostics.analysis.PoolAnalysis;
import threadpool.diagnostics.cpu.CpuClock;
import threadpool.diagnostics.report.Reporter;
import threadpool.diagnostics.stats.PoolStats;

/**
 * Programmatic access for applications and tests running with the agent. Compile against the agent
 * jar; at runtime these classes resolve to the agent's (bootstrap) copies.
 */
public final class Diagnostics {

    private Diagnostics() {}

    /** True if the agent is running and has instrumented the JDK's concurrency classes. */
    public static boolean isInstrumented() {
        // classes load lazily: make sure both have been defined (and so transformed) before asking
        return Agent.isStarted() && FutureTask.class != null && ThreadPoolExecutor.class != null
                && loadWorker() && Agent.isInstrumented();
    }

    private static boolean loadWorker() {
        try {
            Class.forName("java.util.concurrent.ThreadPoolExecutor$Worker", false, null);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Number of threads (ThreadPoolExecutor workers) whose native CPU timer is currently armed. */
    public static int nativeTimerThreads() {
        return CpuClock.registeredThreads();
    }

    public static boolean isNativeCpuClock() {
        return CpuClock.isNativeActive();
    }

    public static String cpuClock() {
        return CpuClock.describe();
    }

    /** Cumulative analysis of every pool that has run tracked tasks. */
    public static List<PoolAnalysis> analyze() {
        return Reporter.analyzeAll();
    }

    /** Cumulative analysis of one pool, from its first submission until now; null if it ran no tracked task. */
    public static PoolAnalysis analyze(ThreadPoolExecutor pool) {
        PoolStats stats = PoolStats.peek(pool);
        if (stats == null) {
            return null;
        }
        Reporter.refreshAll();
        return Analyzer.analyze(stats.snapshot().since(null), Agent.config(), Agent.config().cpus());
    }

}
