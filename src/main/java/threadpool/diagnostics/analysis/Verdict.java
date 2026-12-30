package threadpool.diagnostics.analysis;

/** The primary conclusion for a pool, most actionable first. */
public enum Verdict {
    /** The pool's CPU demand at the observed arrival rate exceeds the CPUs available: more threads will not help. */
    ADD_CPUS,
    /** Tasks queue for lack of threads while CPU capacity is available. */
    ADD_THREADS,
    /** More threads are needed, so many (blocking-dominated work) that virtual threads fit better. */
    VIRTUAL_THREADS,
    /** More threads than the CPUs can serve: they compete for CPU and inflate latency. */
    REDUCE_THREADS,
    /** The pool's size matches its load. */
    OK,
    /** Too few tasks, or no CPU time, to say anything. */
    INSUFFICIENT_DATA
}
