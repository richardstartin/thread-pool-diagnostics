package threadpool.diagnostics.bootstrap;

/**
 * Implemented by {@code java.util.concurrent.FutureTask} after instrumentation. The state set at
 * submission travels inside the task to the worker thread that runs it.
 */
public interface TrackedTask {

    /** Records the submission: the pool's statistics, {@code System.nanoTime()} and the queue length. */
    void tpd$onSubmit(Object poolStats, long submitNanos, int queueLength);

    /** The pool's statistics, or null if the task was not submitted through ThreadPoolExecutor.execute. */
    Object tpd$pool();

    long tpd$submitNanos();

    int tpd$queueLength();

    /** The task's Callable; null once the task has completed (FutureTask clears it). */
    Object tpd$callable();
}
