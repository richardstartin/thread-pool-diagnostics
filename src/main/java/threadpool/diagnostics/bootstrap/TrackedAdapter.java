package threadpool.diagnostics.bootstrap;

/**
 * Implemented by {@code java.util.concurrent.Executors$RunnableAdapter} after instrumentation, the
 * Callable that {@code submit(Runnable)} wraps around a Runnable.
 */
public interface TrackedAdapter {

    /** The wrapped Runnable. */
    Object tpd$task();
}
