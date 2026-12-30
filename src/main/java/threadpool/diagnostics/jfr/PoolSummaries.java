package threadpool.diagnostics.jfr;

import threadpool.diagnostics.analysis.PoolAnalysis;
import threadpool.diagnostics.analysis.Saturation;
import threadpool.diagnostics.analysis.ThreadAnalysis;

/** Commits {@link PoolSummaryEvent}s; only called when {@link Jfr#ENABLED}. */
public final class PoolSummaries {

    /** Thread names listed in an event, at most. */
    static final int MAX_NAMES = 16;

    private PoolSummaries() {}

    /** Whether any recording would accept a summary: lets the reporter skip the work otherwise. */
    public static boolean enabled() {
        return new PoolSummaryEvent().isEnabled();
    }

    public static void commit(PoolAnalysis a, ThreadAnalysis.Result threads, long windowNanos) {
        PoolSummaryEvent e = new PoolSummaryEvent();
        if (!e.shouldCommit()) {
            return;
        }
        e.pool = a.pool();
        e.window = windowNanos;
        if (a.config() != null) {
            e.threads = a.config().poolSize();
            e.corePoolSize = a.config().corePoolSize();
            e.maximumPoolSize = a.config().maximumPoolSize();
            e.queueClass = a.config().queueClass();
            e.queueCapacity = a.config().queueCapacity();
            e.queueBounded = a.config().queueCapacity() >= 0;
            e.queueLength = a.config().queueSize();
        }
        e.tasks = a.completed();
        e.arrivals = a.arrivals();
        e.busy = a.busyFraction();
        e.saturation = a.saturation().name();
        e.saturated = a.saturation() != Saturation.NONE;
        e.medianWait = a.queueWait().p50();
        e.p99Wait = a.queueWait().p99();
        e.meanRunTime = (long) a.wall().mean();
        e.totalWallTime = (long) (a.wall().mean() * a.wall().count());
        e.totalCpuTime = (long) (a.cpu().mean() * a.cpu().count());
        e.idealThreads = a.idealThreads() == null ? 0 : a.idealThreads();
        e.recommendedThreads = a.recommendedThreads() == null ? 0 : a.recommendedThreads();
        e.verdict = a.verdict().name();
        e.heterogeneous = a.heterogeneous();
        e.heterogeneousThreadCount = threads.heterogeneousThreads().size();
        e.heterogeneousThreads = names(threads.heterogeneousThreads());
        e.balance = threads.balance().name();
        e.imbalance = threads.imbalance();
        e.threadsCompared = threads.threadsCompared();
        e.busiestThread = threads.busiestThread();
        e.idlestThread = threads.idlestThread();
        e.commit();
    }

    static String names(java.util.List<String> names) {
        if (names.size() <= MAX_NAMES) {
            return String.join(",", names);
        }
        return String.join(",", names.subList(0, MAX_NAMES)) + ",... (" + names.size() + " in all)";
    }
}
