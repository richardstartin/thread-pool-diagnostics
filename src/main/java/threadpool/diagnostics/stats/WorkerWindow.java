package threadpool.diagnostics.stats;

/**
 * What one worker did between two periodic summaries.
 *
 * @param fullWindow the worker was alive for the whole window (it existed at the previous summary
 *     and still does), so its busy time is comparable with other full-window workers
 * @param wall the worker's wall-time histogram over the window
 */
public record WorkerWindow(String thread, boolean fullWindow, long samples, long tasks, long wallSum,
        double wallSquares, long cpuSum, long[] wall) {}
