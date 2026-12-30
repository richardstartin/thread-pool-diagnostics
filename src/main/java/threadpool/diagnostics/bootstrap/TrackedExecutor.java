package threadpool.diagnostics.bootstrap;

/** Implemented by {@code java.util.concurrent.ThreadPoolExecutor} after instrumentation. */
public interface TrackedExecutor {

    Object tpd$stats();

    void tpd$setStats(Object stats);
}
