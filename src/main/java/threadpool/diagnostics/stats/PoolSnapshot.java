package threadpool.diagnostics.stats;

/**
 * Cumulative statistics of a pool at one instant. Two snapshots of the same pool subtract to a window.
 * {@code samples} counts measured tasks; all other counts and sums are weighted estimates over all
 * tasks. {@code waitCount} counts the tasks whose queue wait (and queue length) is known.
 *
 * @param startNanos when the pool's first worker started
 */
public record PoolSnapshot(
        String name,
        String poolClass,
        long timeNanos,
        long startNanos,
        Config config,
        long samples,
        long completed,
        long failed,
        long wallSum,
        double wallSquares,
        long cpuCount,
        long cpuSum,
        long cpuWallSum,
        long waitCount,
        long waitSum,
        long queueLengthSum,
        long queueLengthMax,
        long headOfLineBlocked,
        long[] wall,
        long[] cpu,
        long[] queueWait) {

    /**
     * Executor configuration at snapshot time; null when the pool has been garbage collected.
     *
     * @param queueCapacity -1 when unbounded
     */
    public record Config(int corePoolSize, int maximumPoolSize, int poolSize, int largestPoolSize, int activeCount,
            int queueSize, long queueCapacity, String queueClass, boolean shutdown, boolean terminated) {

        /** Threads the pool can actually reach: with an unbounded queue it never grows past core. */
        public int effectiveMaximum() {
            return queueCapacity < 0 ? corePoolSize : maximumPoolSize;
        }

        /** Tasks that have arrived but not completed: queued or running. */
        long inFlight() {
            return (long) queueSize + activeCount;
        }
    }

    /** Statistics accumulated between {@code previous} (or the pool's start, if null) and this snapshot. */
    public Window since(PoolSnapshot previous) {
        long from = previous != null ? previous.timeNanos : startNanos;
        long duration = from == 0 ? 0 : Math.max(0, timeNanos - from);
        // arrivals = completions + growth of the tasks queued or running
        long inFlightNow = config == null ? 0 : config.inFlight();
        long inFlightBefore = previous == null || previous.config == null ? 0 : previous.config.inFlight();
        long growth = config == null ? 0 : inFlightNow - inFlightBefore;
        if (previous == null) {
            return new Window(name, poolClass, duration, config, growth, samples, completed, failed, wallSum,
                    wallSquares, cpuCount, cpuSum, cpuWallSum, waitCount, waitSum, queueLengthSum, queueLengthMax,
                    headOfLineBlocked, wall.clone(), cpu.clone(), queueWait.clone());
        }
        return new Window(name, poolClass, duration, config, growth, samples - previous.samples,
                completed - previous.completed, failed - previous.failed, wallSum - previous.wallSum,
                wallSquares - previous.wallSquares, cpuCount - previous.cpuCount, cpuSum - previous.cpuSum,
                cpuWallSum - previous.cpuWallSum, waitCount - previous.waitCount, waitSum - previous.waitSum,
                queueLengthSum - previous.queueLengthSum, queueLengthMax,
                headOfLineBlocked - previous.headOfLineBlocked,
                Histogram.minus(wall, previous.wall), Histogram.minus(cpu, previous.cpu),
                Histogram.minus(queueWait, previous.queueWait));
    }

    /**
     * Statistics over an interval of {@code durationNanos}. {@code queueLengthMax} is the maximum since
     * the pool was created.
     *
     * @param inFlightGrowth change over the window in the number of tasks queued or running
     */
    public record Window(
            String name,
            String poolClass,
            long durationNanos,
            Config config,
            long inFlightGrowth,
            long samples,
            long completed,
            long failed,
            long wallSum,
            double wallSquares,
            long cpuCount,
            long cpuSum,
            long cpuWallSum,
            long waitCount,
            long waitSum,
            long queueLengthSum,
            long queueLengthMax,
            long headOfLineBlocked,
            long[] wall,
            long[] cpu,
            long[] queueWait) {

        /** Tasks that arrived in the window: completions plus growth of the queued and running tasks. */
        public long arrivals() {
            return Math.max(0, completed + inFlightGrowth);
        }
    }
}
