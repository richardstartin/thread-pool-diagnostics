package threadpool.diagnostics.report;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import threadpool.diagnostics.agent.Config;
import threadpool.diagnostics.agent.Log;
import threadpool.diagnostics.analysis.Analyzer;
import threadpool.diagnostics.analysis.PoolAnalysis;
import threadpool.diagnostics.analysis.ThreadAnalysis;
import threadpool.diagnostics.cpu.CpuClock;
import threadpool.diagnostics.jfr.Jfr;
import threadpool.diagnostics.jfr.PoolSummaries;
import threadpool.diagnostics.stats.PoolSnapshot;
import threadpool.diagnostics.stats.PoolStats;
import threadpool.diagnostics.stats.WorkerWindow;

/**
 * Background thread (a plain daemon thread, never an executor) that refreshes the hot-path
 * estimates, forgets collected pools, and commits a PoolSummary JFR event per pool every
 * {@code jfrSummarySeconds}. JFR is the agent's only output.
 */
public final class Reporter implements Runnable {

    private static volatile Config config = Config.defaults();
    private static final Object REFRESH_LOCK = new Object();

    /** Each pool's snapshot at the previous summary. */
    private final Map<PoolStats, PoolSnapshot> previous = new IdentityHashMap<>();

    private Reporter() {}

    public static void start(Config cfg) {
        config = cfg;
        Thread thread = new Thread(new Reporter(), "thread-pool-diagnostics-reporter");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void run() {
        CpuClock.initMxBean();
        long summaryNanos = config.jfrSummarySeconds * 1_000_000_000L;
        long nextSummary = System.nanoTime() + summaryNanos;
        while (true) {
            try {
                Thread.sleep(config.refreshMillis);
                refreshAll();
                if (Jfr.ENABLED && System.nanoTime() - nextSummary >= 0) {
                    nextSummary += summaryNanos;
                    summaries();
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) {
                Log.warn("reporter failed", t);
            }
        }
    }

    /**
     * Refreshes the hot-path estimates of every pool, and forgets pools that
     * have been garbage collected (their statistics are only reachable from the registry then).
     */
    public static void refreshAll() {
        synchronized (REFRESH_LOCK) {
            for (PoolStats stats : PoolStats.all()) {
                if (stats.executor() == null) {
                    PoolStats.forget(stats);
                } else {
                    stats.refresh();
                }
            }
        }
    }

    /**
     * One PoolSummary JFR event per pool, over the window since the previous summary. The baselines are
     * kept up to date even when no recording takes the event, so a window is always one period.
     */
    private void summaries() {
        boolean enabled = PoolSummaries.enabled();
        int cpus = config.cpus();
        for (PoolStats stats : PoolStats.all()) {
            PoolSnapshot current = stats.snapshot();
            PoolSnapshot before = previous.put(stats, current);
            List<WorkerWindow> workers = stats.workerWindows();
            PoolSnapshot.Window window = current.since(before);
            if (enabled && (window.completed() > 0 || window.inFlightGrowth() != 0)) {
                PoolAnalysis analysis = Analyzer.analyze(window, config, cpus);
                PoolSummaries.commit(analysis, ThreadAnalysis.analyze(workers, config, analysis.busyFraction()),
                        window.durationNanos());
            }
            if (current.config() == null) {
                PoolStats.forget(stats); // collected since the last refresh; its final window is out
            }
        }
        // drop baselines of pools forgotten here or by refreshAll
        Set<PoolStats> live = Collections.newSetFromMap(new IdentityHashMap<>());
        live.addAll(PoolStats.all());
        previous.keySet().retainAll(live);
    }

    /** Cumulative analysis of every live pool since its first worker started. */
    public static List<PoolAnalysis> analyzeAll() {
        refreshAll();
        List<PoolAnalysis> analyses = new ArrayList<>();
        int cpus = config.cpus();
        for (PoolStats stats : PoolStats.all()) {
            PoolSnapshot.Window window = stats.snapshot().since(null);
            if (window.completed() > 0) {
                analyses.add(Analyzer.analyze(window, config, cpus));
            }
        }
        return analyses;
    }
}
