package threadpool.diagnostics.bootstrap;

import java.nio.ByteBuffer;
import java.util.concurrent.ThreadPoolExecutor;

import threadpool.diagnostics.agent.Agent;
import threadpool.diagnostics.cpu.CpuClock;
import threadpool.diagnostics.jfr.Jfr;
import threadpool.diagnostics.jfr.TaskEvents;
import threadpool.diagnostics.stats.PoolStats;
import threadpool.diagnostics.stats.WorkerStats;

/**
 * Static entry points called from instrumented JDK code. They must never throw anything except what
 * the task itself throws, and must not use executors (they run inside ThreadPoolExecutor.execute).
 */
public final class Hooks {

    private Hooks() {}

    /**
     * Called on entry to {@code ThreadPoolExecutor$Worker.run()}, the first code a worker thread runs,
     * with the Worker's {@code thread} and enclosing pool. Arms the native CPU timer for the worker
     * thread and returns the worker's sampling state, which is stored in a field of the Worker.
     */
    public static WorkerStats onWorkerStart(Thread workerThread, ThreadPoolExecutor executor) {
        try {
            if (workerThread != Thread.currentThread()) {
                return null;
            }
            PoolStats pool = PoolStats.of(executor);
            WorkerStats worker = new WorkerStats(pool, workerThread, CpuClock.registerCurrentThread(), Agent.config());
            pool.addWorker(worker);
            return worker;
        } catch (Throwable ignored) {
            return null; // the worker's tasks are not measured
        }
    }

    /**
     * Called on entry to {@code ThreadPoolExecutor.processWorkerExit(Worker, boolean)}, which every
     * worker runs on its own thread just before it dies: hands its statistics to the pool and disarms
     * the native CPU timer.
     */
    public static void onWorkerExit(WorkerStats worker) {
        try {
            if (worker != null && worker.thread() == Thread.currentThread()) {
                if (Jfr.ENABLED) {
                    // the worker's final totals
                    TaskEvents.commitWorkerStatistics(worker);
                }
                worker.pool().removeWorker(worker);
                ByteBuffer slot = worker.detachSlot();
                if (slot != null) {
                    CpuClock.unregisterCurrentThread(slot);
                }
            }
        } catch (Throwable ignored) {
            // nothing to undo
        }
    }

    /**
     * Called on entry to {@code ThreadPoolExecutor.execute(Runnable)}, before the task is queued: stamps
     * a FutureTask with its arrival time and the queue length. Writes nothing shared.
     */
    public static void onExecute(Object executor, Object command) {
        try {
            if (command instanceof TrackedTask tracked) {
                ThreadPoolExecutor pool = (ThreadPoolExecutor) executor;
                PoolStats stats = PoolStats.of(pool);
                // only the stamp: the worker that runs the task does everything else
                tracked.tpd$onSubmit(stats, System.nanoTime(), pool.getQueue().size());
            }
        } catch (Throwable ignored) {
            // never interfere with task submission
        }
    }

    /**
     * Replaces {@code task.run()} in {@code ThreadPoolExecutor.runWorker(Worker)}. Unsampled tasks
     * cost a field decrement and a branch; see {@link WorkerStats} for how tasks are chosen.
     */
    public static void run(Runnable task, WorkerStats worker) {
        if (worker == null || --worker.countdown > 0) {
            task.run();
            return;
        }
        runSampled(task, worker);
    }

    private static Object beginEvent(Runnable task) {
        try {
            return TaskEvents.begin(task);
        } catch (Throwable t) {
            Jfr.ENABLED = false; // e.g. JFR refuses the event class: stop trying
            return null;
        }
    }

    private static void runSampled(Runnable task, WorkerStats worker) {
        // created only for sampled tasks, before the clocks are read so its cost is not timed
        Object event = Jfr.ENABLED ? beginEvent(task) : null;
        long cpuStart = worker.cpuNanos();
        long start = System.nanoTime();
        boolean completedNormally = false;
        try {
            task.run();
            completedNormally = true;
        } finally {
            long end = System.nanoTime();
            long cpuEnd = worker.cpuNanos();
            try {
                long threshold = worker.slowThreshold(); // before this sample moves it
                long cpu = worker.record(task, start, end, cpuStart, cpuEnd, completedNormally);
                long wall = end - start;
                if (event != null && wall >= threshold) {
                    TaskEvents.commit(event, worker.pool().name(), wall, cpu, threshold);
                }
                if (Jfr.ENABLED && worker.statisticsDue(end)) {
                    TaskEvents.commitWorkerStatistics(worker);
                }
            } catch (Throwable ignored) {
                // statistics are best effort; never sample every task because recording failed
                worker.countdown = Math.max(worker.countdown, 1);
            }
        }
    }
}
