package threadpool.diagnostics.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.Test;

import threadpool.diagnostics.Diagnostics;
import threadpool.diagnostics.analysis.PoolAnalysis;
import threadpool.diagnostics.bootstrap.TrackedExecutor;
import threadpool.diagnostics.bootstrap.TrackedTask;

class InstrumentationTest {

    static final boolean LINUX = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("linux");


    @Test
    void jdkClassesAreInstrumented() {
        assertTrue(Diagnostics.isInstrumented());
        assertTrue(TrackedTask.class.isAssignableFrom(FutureTask.class));
        assertTrue(TrackedExecutor.class.isAssignableFrom(ThreadPoolExecutor.class));
        assertEquals(null, TrackedTask.class.getClassLoader(), "hooks must be loaded by the bootstrap loader");
    }

    @Test
    void nativeClockIsActiveOnLinux() {
        assumeTrue(LINUX, "the native clock is Linux-only");
        System.out.println("cpu clock: " + Diagnostics.cpuClock());
        assertTrue(Diagnostics.isNativeCpuClock(), Diagnostics.cpuClock());
    }

    @Test
    void onlyPoolWorkersGetNativeTimers() throws Exception {
        assumeTrue(LINUX, "the native clock is Linux-only");
        List<String> failures = Scenarios.nativeTimersOnlyOnWorkers();
        assertTrue(failures.isEmpty(), failures::toString);
    }

    /**
     * Tasks this long are always sampled with the default budget (from 10us with the native clock,
     * 210us with ThreadMXBean), so counts are exact.
     */
    private static void work() {
        long end = System.nanoTime() + 300_000;
        while (System.nanoTime() < end) {
            LockSupport.parkNanos(end - System.nanoTime());
        }
    }

    @Test
    void allTasksAreMeasuredButOnlySubmittedOnesHaveQueueWait() throws Exception {
        ThreadPoolExecutor pool = (ThreadPoolExecutor) Executors.newFixedThreadPool(2);
        try {
            ExecutorCompletionService<Integer> ecs = new ExecutorCompletionService<>(pool);
            for (int i = 0; i < 20; i++) {
                int v = i;
                pool.submit(() -> { work(); return v; }).get();
                ecs.submit(() -> { work(); return v; });
                pool.execute(InstrumentationTest::work);
            }
            for (int i = 0; i < 20; i++) {
                ecs.take().get();
            }
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
        PoolAnalysis a = Diagnostics.analyze(pool);
        assertNotNull(a);
        assertEquals(60, a.arrivals(), "the pool has drained: arrivals equal completions");
        assertEquals(60, a.samples(), "tasks of 300us are all sampled");
        assertEquals(60, a.completed());
        assertEquals(40, a.queueWait().count());
    }

    @Test
    void scheduledTasksAreMeasuredWithoutQueueWait() throws Exception {
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(1);
        try {
            pool.schedule(InstrumentationTest::work, 1, TimeUnit.MILLISECONDS).get();
            pool.submit(InstrumentationTest::work).get();
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
        // STPE queues through its delayed work queue, not ThreadPoolExecutor.execute: no submission
        // time, but its workers run tasks through runWorker, so they are measured
        PoolAnalysis a = Diagnostics.analyze(pool);
        assertNotNull(a);
        assertEquals(2, a.completed());
        assertEquals(0, a.queueWait().count());
    }

    @Test
    void exceptionsPropagateAndThoseEscapingRunAreCounted() throws Exception {
        ThreadPoolExecutor pool = (ThreadPoolExecutor) Executors.newFixedThreadPool(1, r -> {
            Thread t = new Thread(r);
            t.setUncaughtExceptionHandler((th, e) -> { });
            return t;
        });
        try {
            // FutureTask captures the exception: the task completes normally as far as the pool can see
            java.util.concurrent.Future<?> f = pool.submit(() -> { work(); throw new IllegalStateException("boom"); });
            java.util.concurrent.ExecutionException e = org.junit.jupiter.api.Assertions.assertThrows(
                    java.util.concurrent.ExecutionException.class, f::get);
            assertTrue(e.getCause() instanceof IllegalStateException);
            // a plain Runnable's exception escapes run() and kills the worker
            pool.execute(() -> { work(); throw new IllegalStateException("boom"); });
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
        PoolAnalysis a = Diagnostics.analyze(pool);
        assertNotNull(a);
        assertEquals(2, a.completed());
        assertEquals(1, a.failed());
    }
}
