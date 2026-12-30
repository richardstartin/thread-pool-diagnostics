package threadpool.diagnostics.jfr;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Percentage;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;

/** A summary of one thread pool over the last {@code jfrSummarySeconds}, committed by the reporter thread. */
@Name("threadpool.diagnostics.PoolSummary")
@Label("Thread Pool Summary")
@Description("Saturation, run and CPU time, ideal size, heterogeneity and balance of a thread pool over a window")
@Category({"Thread Pool Diagnostics"})
@StackTrace(false)
final class PoolSummaryEvent extends jdk.jfr.Event {

    @Label("Pool")
    String pool;

    @Label("Window")
    @Timespan(Timespan.NANOSECONDS)
    long window;

    @Label("Threads")
    @Description("Threads in the pool at the end of the window")
    int threads;

    @Label("Core Pool Size")
    int corePoolSize;

    @Label("Maximum Pool Size")
    int maximumPoolSize;

    @Label("Queue Class")
    @Description("Class of the executor's work queue")
    String queueClass;

    @Label("Queue Bounded")
    @Description("With an unbounded queue a ThreadPoolExecutor never grows past its core pool size")
    boolean queueBounded;

    @Label("Queue Capacity")
    @Description("Size plus remaining capacity of the queue; -1 when unbounded (Integer.MAX_VALUE or more)")
    long queueCapacity;

    @Label("Queue Length")
    @Description("Tasks queued at the end of the window")
    int queueLength;

    @Label("Tasks")
    @Description("Tasks completed in the window (estimated from samples)")
    long tasks;

    @Label("Arrivals")
    long arrivals;

    @Label("Busy")
    @Description("Fraction of the pool's thread time spent running tasks")
    @Percentage
    double busy;

    @Label("Saturated")
    boolean saturated;

    @Label("Saturation")
    @Description("NONE, SUSTAINED (the median task waits at least the mean run time, or threads are busy"
            + " throughout) or BURSTY (the median task passes straight through, the p99 waits 10x the mean run time)")
    String saturation;

    @Label("Median Queue Wait")
    @Timespan(Timespan.NANOSECONDS)
    long medianWait;

    @Label("P99 Queue Wait")
    @Timespan(Timespan.NANOSECONDS)
    long p99Wait;

    @Label("Mean Run Time")
    @Timespan(Timespan.NANOSECONDS)
    long meanRunTime;

    @Label("Total Wall Time")
    @Description("Total task execution wall time in the window")
    @Timespan(Timespan.NANOSECONDS)
    long totalWallTime;

    @Label("Total CPU Time")
    @Description("Total task execution CPU time in the window, over the tasks whose CPU time is known")
    @Timespan(Timespan.NANOSECONDS)
    long totalCpuTime;

    @Label("Ideal Threads")
    @Description("N_cpu x U x (1 + W/C); 0 (JFR has no null int) when CPU time is unknown or zero for every task")
    int idealThreads;

    @Label("Recommended Threads")
    @Description("0 (JFR has no null int) when there is no recommendation: the verdict is INSUFFICIENT_DATA or OK")
    int recommendedThreads;

    @Label("Verdict")
    String verdict;

    @Label("Heterogeneous")
    @Description("Task run times across the whole pool are heterogeneous")
    boolean heterogeneous;

    @Label("Heterogeneous Threads")
    @Description("Number of worker threads whose own task run times are heterogeneous")
    int heterogeneousThreadCount;

    @Label("Heterogeneous Thread Names")
    String heterogeneousThreads;

    @Label("Balance")
    @Description("BALANCED or UNBALANCED (the busiest worker's wall time is more than 1.5x the mean of the workers"
            + " compared), or NOT_JUDGED when the pool was busy less than poolUtilization of the time or fewer"
            + " than two workers lived through the window")
    String balance;

    @Label("Imbalance")
    @Description("Busiest worker's wall time over the mean, among workers alive for the whole window; NaN if"
            + " fewer than two. Reported even when balance is not judged")
    double imbalance;

    @Label("Threads Compared")
    int threadsCompared;

    @Label("Busiest Thread")
    String busiestThread;

    @Label("Idlest Thread")
    String idlestThread;
}
