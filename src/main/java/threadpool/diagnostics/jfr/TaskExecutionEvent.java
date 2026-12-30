package threadpool.diagnostics.jfr;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;

/**
 * A sampled task slower than its worker's p99. Recorded only for sampled tasks; see
 * {@code WorkerStats}. {@code wallTime} and {@code cpuTime} are the agent's measurements. The event's
 * own start time and duration come from JFR's TSC-based ticks: they place the event on a timeline,
 * but the duration is not comparable to {@code wallTime} and should not be used as the task's run time.
 */
@Name("threadpool.diagnostics.TaskExecution")
@Label("Slow Task Execution")
@Description("A sampled thread pool task slower than its worker thread's p99 run time")
@Category({"Thread Pool Diagnostics"})
@StackTrace(false) // the stack would only show the worker loop
final class TaskExecutionEvent extends jdk.jfr.Event {

    @Label("Task Class")
    @Description("What ran: the Callable or Runnable inside a FutureTask, or the Runnable itself")
    Class<?> taskClass;

    @Label("Pool")
    String pool;

    @Label("Wall Time")
    @Timespan(Timespan.NANOSECONDS)
    long wallTime;

    @Label("CPU Time")
    @Description("Unknown (N/A) when the worker has no CPU clock")
    @Timespan(Timespan.NANOSECONDS)
    long cpuTime;

    @Label("Threshold")
    @Description("The worker's p99 run time when the task ran")
    @Timespan(Timespan.NANOSECONDS)
    long threshold;
}
