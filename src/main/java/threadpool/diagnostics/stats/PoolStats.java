package threadpool.diagnostics.stats;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadPoolExecutor;

import threadpool.diagnostics.bootstrap.TrackedExecutor;

/**
 * Cumulative statistics of one ThreadPoolExecutor. Task statistics live in each worker's own
 * {@link WorkerStats}, written only by that worker; this class keeps the list of live workers and the
 * totals of workers that have exited, and sums them on demand. Workers take the lock here only when
 * they start and exit, never per task. Workers record only sampled tasks, each weighted by the number
 * of tasks it stands for, so counts and sums are estimates of the totals over all tasks. The pool is referenced weakly; the pool references its statistics strongly through the
 * field woven into it.
 */
public final class PoolStats {

    private static final List<PoolStats> REGISTRY = new CopyOnWriteArrayList<>();
    private static final Object LOCK = new Object();

    private final WeakReference<ThreadPoolExecutor> pool;
    private final String poolClass;
    private final int identity;
    private volatile String name;

    /** Live workers; guarded by this. */
    private final List<WorkerStats> workers = new ArrayList<>();
    /** Totals of workers that have exited; guarded by this. */
    private final Tally retired = new Tally();
    /** Each worker's tally at the previous periodic summary; guarded by this, used only by the reporter. */
    private Map<WorkerStats, Tally> summaryBaselines = new IdentityHashMap<>();
    /** Workers that exited since the previous summary (only kept while summaries run); guarded by this. */
    private final List<WorkerStats> exitedSinceSummary = new ArrayList<>();
    private boolean summariesActive;
    /** When the first worker started: the start of the first window. */
    private volatile long startNanos;

    /** Refreshed by the reporter, read by workers: baseline for head-of-line blocking detection. */
    volatile double meanWallEstimate;
    volatile int threadsEstimate;

    private PoolStats(ThreadPoolExecutor executor) {
        this.pool = new WeakReference<>(executor);
        this.poolClass = executor.getClass().getName();
        this.identity = System.identityHashCode(executor);
    }

    /** The statistics of a pool, created on first use. */
    public static PoolStats of(ThreadPoolExecutor executor) {
        TrackedExecutor tracked = (TrackedExecutor) (Object) executor;
        Object stats = tracked.tpd$stats();
        if (stats == null) {
            synchronized (LOCK) {
                stats = tracked.tpd$stats();
                if (stats == null) {
                    PoolStats created = new PoolStats(executor);
                    tracked.tpd$setStats(created);
                    REGISTRY.add(created);
                    stats = created;
                }
            }
        }
        return (PoolStats) stats;
    }

    /** Statistics of an existing pool, or null if it never ran a tracked task. */
    public static PoolStats peek(ThreadPoolExecutor executor) {
        Object stats = ((TrackedExecutor) (Object) executor).tpd$stats();
        return stats instanceof PoolStats ? (PoolStats) stats : null;
    }

    public static List<PoolStats> all() {
        return new ArrayList<>(REGISTRY);
    }

    public static void forget(PoolStats stats) {
        REGISTRY.remove(stats);
    }

    /** Called once by each worker thread when it starts. */
    public void addWorker(WorkerStats worker) {
        if (name == null) {
            // name the pool after its threads
            name = deriveName(worker.thread().getName());
        }
        if (startNanos == 0) {
            startNanos = System.nanoTime();
        }
        synchronized (this) {
            workers.add(worker);
        }
    }

    /** Called once by each worker thread as it exits: folds its statistics into the retired totals. */
    public void removeWorker(WorkerStats worker) {
        synchronized (this) {
            if (workers.remove(worker)) {
                worker.addTo(retired);
                if (summariesActive) {
                    exitedSinceSummary.add(worker);
                }
            }
        }
    }

    /**
     * What each worker did since the previous call, including workers that exited in between. Called
     * by the reporter for its periodic summary; keeps a copy of every live worker's tally (about 900
     * bytes each, on the reporter's side) as the next baseline.
     */
    public synchronized List<WorkerWindow> workerWindows() {
        summariesActive = true;
        List<WorkerWindow> windows = new ArrayList<>(workers.size() + exitedSinceSummary.size());
        Map<WorkerStats, Tally> next = new IdentityHashMap<>();
        for (WorkerStats worker : workers) {
            Tally now = worker.copy();
            Tally before = summaryBaselines.get(worker);
            windows.add(window(worker, now, before, before != null));
            next.put(worker, now);
        }
        for (WorkerStats worker : exitedSinceSummary) {
            windows.add(window(worker, worker.copy(), summaryBaselines.get(worker), false));
        }
        exitedSinceSummary.clear();
        summaryBaselines = next;
        return windows;
    }

    private static WorkerWindow window(WorkerStats worker, Tally now, Tally before, boolean fullWindow) {
        long[] wall = now.histogram(Tally.WALL);
        if (before == null) {
            return new WorkerWindow(worker.thread().getName(), fullWindow, now.samples, now.completed, now.wallSum,
                    now.wallSquares, now.cpuSum, wall);
        }
        return new WorkerWindow(worker.thread().getName(), fullWindow, now.samples - before.samples,
                now.completed - before.completed, now.wallSum - before.wallSum, now.wallSquares - before.wallSquares,
                now.cpuSum - before.cpuSum, Histogram.minus(wall, before.histogram(Tally.WALL)));
    }

    /** Retired totals plus a (racy) read of every live worker. */
    synchronized Tally totals() {
        Tally sum = new Tally();
        retired.addTo(sum);
        for (WorkerStats worker : workers) {
            worker.addTo(sum);
        }
        return sum;
    }

    /** Refreshes the estimates used on the hot path. Called periodically by the reporter thread. */
    public void refresh() {
        Tally t = totals();
        if (t.completed > 0) {
            meanWallEstimate = (double) t.wallSum / t.completed;
        }
        ThreadPoolExecutor executor = pool.get();
        if (executor != null) {
            threadsEstimate = Math.max(1, executor.getPoolSize());
        }
    }

    public String name() {
        String n = name;
        String base = n != null ? n : poolClass.substring(poolClass.lastIndexOf('.') + 1);
        return base + "@" + Integer.toHexString(identity);
    }

    public String poolClass() {
        return poolClass;
    }

    public ThreadPoolExecutor executor() {
        return pool.get();
    }

    public PoolSnapshot snapshot() {
        ThreadPoolExecutor executor = pool.get();
        PoolSnapshot.Config config = null;
        if (executor != null) {
            BlockingQueue<Runnable> queue = executor.getQueue();
            long capacity = (long) queue.size() + queue.remainingCapacity();
            config = new PoolSnapshot.Config(executor.getCorePoolSize(), executor.getMaximumPoolSize(),
                    executor.getPoolSize(), executor.getLargestPoolSize(), executor.getActiveCount(), queue.size(),
                    capacity >= Integer.MAX_VALUE ? -1 : capacity, queue.getClass().getName(),
                    executor.isShutdown(), executor.isTerminated());
        }
        Tally t = totals();
        return new PoolSnapshot(name(), poolClass, System.nanoTime(), startNanos, config, t.samples, t.completed, t.failed, t.wallSum, t.wallSquares, t.cpuCount, t.cpuSum,
                t.cpuWallSum, t.waitCount, t.waitSum, t.queueLengthSum, t.queueLengthMax, t.headOfLineBlocked,
                t.histogram(Tally.WALL), t.histogram(Tally.CPU), t.histogram(Tally.WAIT));
    }

    /** "pool-3-thread-7" becomes "pool-3-thread", "io-worker#12" becomes "io-worker". */
    static String deriveName(String threadName) {
        int end = threadName.length();
        while (end > 0 && Character.isDigit(threadName.charAt(end - 1))) {
            end--;
        }
        while (end > 0 && "-_#. ".indexOf(threadName.charAt(end - 1)) >= 0) {
            end--;
        }
        return end == 0 ? threadName : threadName.substring(0, end);
    }
}
