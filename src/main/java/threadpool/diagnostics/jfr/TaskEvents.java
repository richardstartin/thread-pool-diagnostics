package threadpool.diagnostics.jfr;

import threadpool.diagnostics.bootstrap.TrackedAdapter;
import threadpool.diagnostics.bootstrap.TrackedTask;
import threadpool.diagnostics.stats.WorkerStats;

/**
 * Creates and commits {@link TaskExecutionEvent}s. The only class the hooks call that touches
 * {@code jdk.jfr}: callers check {@link threadpool.diagnostics.jfr.Jfr#ENABLED} first, so the agent
 * works on a runtime without the jdk.jfr module.
 */
public final class TaskEvents {

    private TaskEvents() {}

    /**
     * Called before a sampled task runs. Returns a begun event, or null if the event is disabled in
     * every recording (then nothing else is done). The task's class is resolved here because
     * FutureTask clears its Callable when it completes.
     */
    public static Object begin(Runnable task) {
        TaskExecutionEvent event = new TaskExecutionEvent();
        if (!event.isEnabled()) {
            return null;
        }
        event.taskClass = taskClass(task);
        event.begin();
        return event;
    }

    /** Ends and commits a begun event. {@code cpuNanos} is -1 when unknown. */
    public static void commit(Object begun, String pool, long wallNanos, long cpuNanos, long thresholdNanos) {
        TaskExecutionEvent event = (TaskExecutionEvent) begun;
        event.end();
        if (event.shouldCommit()) {
            event.pool = pool;
            event.wallTime = wallNanos;
            event.cpuTime = cpuNanos < 0 ? Long.MIN_VALUE : cpuNanos; // Long.MIN_VALUE shows as N/A
            event.threshold = thresholdNanos;
            event.commit();
        }
    }

    /**
     * Commits a {@link WorkerStatisticsEvent} with the worker's cumulative statistics. Called on the
     * worker's own thread, which is the only writer of what it reads.
     */
    public static void commitWorkerStatistics(WorkerStats worker) {
        WorkerStatisticsEvent event = new WorkerStatisticsEvent();
        if (!event.shouldCommit()) {
            return;
        }
        event.pool = worker.pool().name();
        event.tasks = worker.completed();
        event.samples = worker.samples();
        event.totalWallTime = worker.wallSum();
        event.totalCpuTime = worker.cpuSum();
        event.setBuckets(worker.histograms());
        event.commit();
    }

    /** The class of what actually runs: unwraps FutureTask and Executors.callable(Runnable). */
    static Class<?> taskClass(Object task) {
        Object t = task;
        if (t instanceof TrackedTask tracked) {
            Object callable = tracked.tpd$callable();
            if (callable != null) {
                t = callable;
            }
        }
        if (t instanceof TrackedAdapter adapter) {
            Object runnable = adapter.tpd$task();
            if (runnable != null) {
                t = runnable;
            }
        }
        return t.getClass();
    }
}
