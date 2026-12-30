package threadpool.diagnostics.jfr;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import threadpool.diagnostics.bootstrap.TrackedAdapter;
import threadpool.diagnostics.bootstrap.TrackedTask;

/** Class resolution against stand-ins for the instrumented FutureTask and RunnableAdapter. */
class TaskEventsTest {

    static final class Work implements Runnable {
        @Override
        public void run() {}
    }

    record Adapter(Object task) implements TrackedAdapter {
        @Override
        public Object tpd$task() {
            return task;
        }
    }

    record Future(Object callable) implements TrackedTask, Runnable {
        @Override
        public void tpd$onSubmit(Object poolStats, long submitNanos, int queueLength) {}

        @Override
        public Object tpd$pool() {
            return null;
        }

        @Override
        public long tpd$submitNanos() {
            return 0;
        }

        @Override
        public int tpd$queueLength() {
            return 0;
        }

        @Override
        public Object tpd$callable() {
            return callable;
        }

        @Override
        public void run() {}
    }

    @Test
    void unwrapsFutureTaskAndRunnableAdapter() {
        assertEquals(Work.class, TaskEvents.taskClass(new Work()), "plain Runnable");
        assertEquals(Adapter.class, TaskEvents.taskClass(new Future(new Adapter(null))), "adapter without a task");
        assertEquals(Work.class, TaskEvents.taskClass(new Future(new Adapter(new Work()))), "submit(Runnable)");
        assertEquals(Work.class, TaskEvents.taskClass(new Future(new Work())), "submit(Callable)-like");
        assertEquals(Future.class, TaskEvents.taskClass(new Future(null)), "completed FutureTask: callable cleared");
    }
}
