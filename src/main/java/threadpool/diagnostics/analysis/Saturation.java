package threadpool.diagnostics.analysis;

/** Whether, and how, a pool was saturated over a window; from the merged queue-wait sketch. */
public enum Saturation {
    /** Tasks barely queue and threads have headroom. */
    NONE,
    /**
     * Queueing is the norm: the median task waits at least the mean run time, or the threads are busy
     * at least {@code poolUtilization} of the time.
     */
    SUSTAINED,
    /** Most tasks pass straight through, but the tail waits at least 10x the mean run time: queues build in bursts. */
    BURSTY
}
