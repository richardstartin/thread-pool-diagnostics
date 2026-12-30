package threadpool.diagnostics.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

import org.junit.jupiter.api.Test;

class JfrTest {

    static final String EVENT = "threadpool.diagnostics.TaskExecution";

    /** Parks for 300-600us: long enough to be sampled every time under either CPU clock. */
    static void work() {
        long end = System.nanoTime() + ThreadLocalRandom.current().nextLong(300_000, 600_000);
        while (System.nanoTime() < end) {
            LockSupport.parkNanos(end - System.nanoTime());
        }
    }

    static final class SlowCallable implements Callable<Integer> {
        @Override
        public Integer call() {
            work();
            return 1;
        }
    }

    static final class SubmittedRunnable implements Runnable {
        @Override
        public void run() {
            work();
        }
    }

    static final class ExecutedRunnable implements Runnable {
        @Override
        public void run() {
            work();
        }
    }

    @Test
    void slowestTasksAreRecordedWithWhatRan() throws Exception {
        Path file = Files.createTempFile("tpd", ".jfr");
        int perKind = 1_500;
        try (Recording recording = new Recording()) {
            recording.enable(EVENT);
            recording.start();
            ThreadPoolExecutor pool = Scenarios.fixed(4, "jfr");
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < perKind; i++) {
                futures.add(pool.submit(new SlowCallable()));
                futures.add(pool.submit(new SubmittedRunnable()));
                pool.execute(new ExecutedRunnable());
            }
            for (Future<?> f : futures) {
                f.get();
            }
            pool.shutdown();
            assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
            recording.stop();
            recording.dump(file);
        }
        List<RecordedEvent> events = RecordingFile.readAllEvents(file);
        Files.deleteIfExists(file);
        Map<String, Integer> byClass = new HashMap<>();
        for (RecordedEvent e : events) {
            if (!e.getEventType().getName().equals(EVENT)) {
                continue;
            }
            byClass.merge(e.getClass("taskClass").getName(), 1, Integer::sum);
            Duration wall = e.getDuration("wallTime");
            Duration threshold = e.getDuration("threshold");
            assertTrue(wall.compareTo(threshold) >= 0, "recorded below threshold: " + e);
            assertTrue(wall.toNanos() > 400_000, "only the slow tail is recorded: " + e);
            // the event's own duration is JFR's TSC-based clock: not comparable to wallTime, not checked
            assertTrue(e.getString("pool").startsWith("jfr"), e.getString("pool"));
            assertFalse(e.getDuration("cpuTime").isNegative(), "cpu time: " + e);
        }
        int total = byClass.values().stream().mapToInt(Integer::intValue).sum();
        System.out.println("slow-task events: " + total + " of " + 3 * perKind + " tasks: " + byClass);
        // ~1% of tasks once each worker has 128 samples; generous bounds
        assertTrue(total >= 10 && total <= 3 * perKind * 4 / 100, "expected ~1% of tasks, got " + total);
        for (Class<?> kind : List.of(SlowCallable.class, SubmittedRunnable.class, ExecutedRunnable.class)) {
            assertTrue(byClass.containsKey(kind.getName()), kind + " missing from " + byClass);
        }
        assertEquals(3, byClass.size(), "only the task classes themselves, never FutureTask or the adapter: " + byClass);
    }

    static final String STATS = "threadpool.diagnostics.WorkerStatistics";

    @Test
    void workersReportCumulativeStatisticsPeriodicallyAndOnExit() throws Exception {
        // the integration tests run with jfrStatisticsSeconds=1
        Path file = Files.createTempFile("tpd", ".jfr");
        int workers = 2;
        try (Recording recording = new Recording()) {
            recording.enable(STATS);
            recording.start();
            ThreadPoolExecutor pool = Scenarios.fixed(workers, "jfr-stats");
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2_500);
            List<Future<?>> futures = new java.util.ArrayList<>();
            while (System.nanoTime() < end) {
                futures.add(pool.submit(new SlowCallable()));
                LockSupport.parkNanos(200_000);
            }
            for (Future<?> f : futures) {
                f.get();
            }
            pool.shutdown();
            assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
            Thread.sleep(200); // workers commit their last event on their way out
            recording.stop();
            recording.dump(file);
        }
        Map<String, List<RecordedEvent>> byThread = new HashMap<>();
        for (RecordedEvent e : RecordingFile.readAllEvents(file)) {
            if (e.getEventType().getName().equals(STATS) && e.getString("pool").startsWith("jfr-stats")) {
                byThread.computeIfAbsent(e.getThread().getJavaName(), k -> new java.util.ArrayList<>()).add(e);
            }
        }
        Files.deleteIfExists(file);
        assertEquals(workers, byThread.size(), "one series per worker thread: " + byThread.keySet());
        long tasks = 0;
        for (Map.Entry<String, List<RecordedEvent>> series : byThread.entrySet()) {
            List<RecordedEvent> events = series.getValue();
            assertTrue(series.getKey().startsWith("jfr-stats-"), "committed on the worker: " + series.getKey());
            assertTrue(events.size() >= 2, "periodic events plus one on exit: " + events.size());
            long previous = -1;
            for (RecordedEvent e : events) {
                long t = e.getLong("tasks");
                assertTrue(t >= previous, "cumulative");
                previous = t;
                assertEquals(t, sum(e, "wall"), "wall buckets add up to the task count");
                assertEquals(t, sum(e, "wait"), "every task was submitted, so every task has a queue wait");
                assertTrue(sum(e, "cpu") <= t);
                assertTrue(e.getDuration("totalWallTime").toNanos() >= t * 250_000, "tasks take 300-600us");
                assertTrue(e.getDuration("totalCpuTime").toNanos() >= 0);
            }
            tasks += previous;
        }
        System.out.println("worker statistics: " + byThread.values().stream().mapToInt(List::size).sum()
                + " events, " + tasks + " tasks");
        assertTrue(tasks > 1_000, "tasks: " + tasks);
    }

    private static long sum(RecordedEvent e, String histogram) {
        long total = 0;
        for (int i = 0; i < 32; i++) {
            total += e.getLong(histogram + i);
        }
        return total;
    }

    static final String SUMMARY = "threadpool.diagnostics.PoolSummary";

    /** 2% of tasks take 20ms, the rest 100us: every worker's run times are heterogeneous. */
    static final class MixedTask implements Runnable {
        @Override
        public void run() {
            long nanos = ThreadLocalRandom.current().nextInt(100) < 2 ? 20_000_000 : 100_000;
            long end = System.nanoTime() + nanos;
            while (System.nanoTime() < end) {
                LockSupport.parkNanos(end - System.nanoTime());
            }
        }
    }

    @Test
    void poolSummariesReportBurstsHeterogeneityAndBalance() throws Exception {
        // the integration tests run with jfrSummarySeconds=1
        Path file = Files.createTempFile("tpd", ".jfr");
        int workers = 4;
        try (Recording recording = new Recording()) {
            recording.enable(SUMMARY);
            recording.start();
            ThreadPoolExecutor pool = Scenarios.fixed(workers, "jfr-summary");
            AtomicInteger boundedThreads = new AtomicInteger();
            ThreadPoolExecutor bounded = new ThreadPoolExecutor(1, 2, 1, TimeUnit.MINUTES,
                    new java.util.concurrent.ArrayBlockingQueue<>(1_000), r -> {
                        Thread t = new Thread(r, "jfr-bounded-" + boundedThreads.incrementAndGet());
                        t.setDaemon(true);
                        return t;
                    });
            long start = System.nanoTime();
            long nextBurst = start;
            while (System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(3_500)) {
                // a trickle the pool absorbs without queueing...
                pool.submit(new MixedTask());
                bounded.submit(new SlowCallable());
                // ...and every 500ms a burst that queues
                if (System.nanoTime() - nextBurst >= 0) {
                    nextBurst += TimeUnit.MILLISECONDS.toNanos(500);
                    for (int i = 0; i < 100; i++) {
                        pool.submit(new MixedTask());
                    }
                }
                LockSupport.parkNanos(1_000_000);
            }
            pool.shutdown();
            bounded.shutdown();
            assertTrue(pool.awaitTermination(1, TimeUnit.MINUTES));
            assertTrue(bounded.awaitTermination(1, TimeUnit.MINUTES));
            Thread.sleep(1_500); // one more summary after the pool drained
            recording.stop();
            recording.dump(file);
        }
        List<RecordedEvent> events = new java.util.ArrayList<>();
        List<RecordedEvent> boundedEvents = new java.util.ArrayList<>();
        for (RecordedEvent e : RecordingFile.readAllEvents(file)) {
            if (e.getEventType().getName().equals(SUMMARY) && e.getString("pool").startsWith("jfr-summary")) {
                events.add(e);
            } else if (e.getEventType().getName().equals(SUMMARY) && e.getString("pool").startsWith("jfr-bounded")) {
                boundedEvents.add(e);
            }
        }
        Files.deleteIfExists(file);
        for (RecordedEvent e : events) {
            System.out.println("summary: saturation=" + e.getString("saturation") + " busy=" + e.getDouble("busy")
                    + " medianWait=" + e.getDuration("medianWait") + " p99Wait=" + e.getDuration("p99Wait")
                    + " meanRun=" + e.getDuration("meanRunTime") + " tasks=" + e.getLong("tasks")
                    + " ideal=" + e.getInt("idealThreads") + " heterogeneousThreads=" + e.getInt("heterogeneousThreadCount")
                    + " compared=" + e.getInt("threadsCompared") + " imbalance=" + e.getDouble("imbalance")
                    + " balance=" + e.getString("balance"));
        }
        assertTrue(events.size() >= 3, "a summary per second: " + events.size());
        assertTrue(boundedEvents.size() >= 3, "a summary per second: " + boundedEvents.size());
        for (RecordedEvent e : events) {
            if (e.getString("queueClass") != null) { // null only after the pool was collected
                assertEquals("java.util.concurrent.LinkedBlockingQueue", e.getString("queueClass"));
                assertFalse(e.getBoolean("queueBounded"));
                assertEquals(-1, e.getLong("queueCapacity"));
                assertEquals(workers, e.getInt("corePoolSize"));
                assertEquals(workers, e.getInt("maximumPoolSize"));
            }
        }
        for (RecordedEvent e : boundedEvents) {
            if (e.getString("queueClass") != null) {
                assertEquals("java.util.concurrent.ArrayBlockingQueue", e.getString("queueClass"));
                assertTrue(e.getBoolean("queueBounded"));
                assertEquals(1_000, e.getLong("queueCapacity"));
                assertEquals(1, e.getInt("corePoolSize"));
                assertEquals(2, e.getInt("maximumPoolSize"));
            }
        }
        assertTrue(events.stream().anyMatch(e -> e.getString("saturation").equals("BURSTY")), "bursts detected");
        assertTrue(events.stream().anyMatch(e -> e.getInt("heterogeneousThreadCount") >= 1), "per-thread heterogeneity");
        assertTrue(events.stream().anyMatch(e -> e.getInt("threadsCompared") == workers), "all workers compared");
        for (RecordedEvent e : events) {
            // the pool is about 15% busy: which worker drew the slow tasks is chance, not imbalance
            assertEquals("NOT_JUDGED", e.getString("balance"), "busy=" + e.getDouble("busy"));
        }
        for (RecordedEvent e : events) {
            if (e.getLong("tasks") > 0) {
                assertTrue(e.getDuration("totalWallTime").toNanos() > 0);
                assertTrue(e.getDuration("totalCpuTime").toNanos() >= 0);
                if (e.getDuration("totalCpuTime").toNanos() > 0) {
                    assertTrue(e.getInt("idealThreads") > 0, "CPU time is known on every worker");
                }
            }
        }
    }
}
