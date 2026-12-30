package threadpool.diagnostics.cpu;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.LongSupplier;
import java.util.concurrent.atomic.AtomicInteger;

import threadpool.diagnostics.agent.Config;

/**
 * Per-thread CPU time without JNI on the read path.
 *
 * <p>Only ThreadPoolExecutor workers are signalled. When a worker starts running, the instrumented
 * {@code ThreadPoolExecutor$Worker.run()} calls {@link #registerCurrentThread()}, which calls into the
 * native library (JNI, once per worker) to arm a CPU-time timer for that thread and obtain a direct
 * buffer over its gauge. The buffer is kept in the worker's {@code WorkerStats}, a field of the
 * Worker, and reads are plain loads from it ({@link #read}), with no JNI and no ThreadLocal. When the
 * worker exits, {@code ThreadPoolExecutor.processWorkerExit} calls {@link #unregisterCurrentThread}.
 *
 * <p>Without the native library (any OS but Linux, or the signal already taken), sampled tasks read
 * {@code ThreadMXBean.getCurrentThreadCpuTime()} instead: a syscall or equivalent, so far more
 * expensive (budgeted at {@code mxBeanCallNanos} per call), which the sampler accounts for by sampling
 * fewer tasks. The MXBean is created on the reporter thread, not in premain, because initializing
 * java.management that early interferes with applications that configure logging later.
 *
 * <p>Virtual-thread workers get no clock (a timer would follow the carrier, and ThreadMXBean does not
 * report virtual threads): their tasks record CPU time as unknown. There is deliberately no fallback to
 * {@code ThreadMXBean.getCurrentThreadCpuTime()}: that is a syscall per read, and instrumentation
 * cannot control how often it runs. Without the native library the agent does not start.
 */
public final class CpuClock {

    /** Status codes reported by the native library; see native/tpd.c. */
    private static final String[] STATUS = {"ok", "signal in use", "sigaction failed", "Java linkage failed"};

    private static final VarHandle LONGS = MethodHandles.byteBufferViewVarHandle(long[].class, ByteOrder.nativeOrder());
    /** Offset of the CPU gauge in the native slot; see native/tpd.c. */
    private static final int CPU_NS_OFFSET = 0;
    /** Threads whose native timer is currently armed. */
    private static final AtomicInteger REGISTERED = new AtomicInteger();
    /** Thread.isVirtual(), JDK 21+; null on JDK 17. */
    private static final MethodHandle IS_VIRTUAL = isVirtualHandle();

    private static volatile Config config = Config.defaults();
    private static volatile boolean nativeActive;
    private static volatile String nativeDescription = "not loaded";
    /** The ThreadMXBean fallback, once the reporter thread has created it; null until then or if unsupported. */
    private static volatile ThreadMXBean mxBean;
    private static volatile String mxBeanDescription = "not yet initialized";
    /** CPU time a sampled task's own measurement adds to an MXBean reading; see {@link #calibrate}. */
    private static volatile long mxBeanOverheadNanos;

    private CpuClock() {}

    /**
     * Loads the native library and installs its signal handler. Called from premain, before any
     * instrumentation is installed. Returns true if the native CPU clock is active.
     */
    public static boolean init(Config cfg, String agentJar) {
        config = cfg;
        String failure = NativeLibrary.load(cfg, agentJar);
        if (failure != null) {
            nativeDescription = failure;
        }
        return nativeActive;
    }

    /**
     * CPU time consumed by the thread owning {@code slot}, in nanoseconds, or -1 if {@code slot} is null.
     * A single memory load; the value advances in steps of the timer interval, which is unbiased when
     * summed over many tasks. Must only be called by the owning thread.
     */
    public static long read(ByteBuffer slot) {
        return slot == null ? -1 : (long) LONGS.getOpaque(slot, CPU_NS_OFFSET);
    }

    /**
     * Arms the native CPU timer for the calling thread and returns its gauge, or null if the native
     * clock is not active, arming failed, or the thread is virtual (a per-thread timer would follow
     * its carrier, not the virtual thread). Called once per worker.
     */
    public static ByteBuffer registerCurrentThread() {
        if (!nativeActive || isVirtual(Thread.currentThread())) {
            return null;
        }
        ByteBuffer slot = register0();
        if (slot != null) {
            REGISTERED.incrementAndGet();
        }
        return slot;
    }

    /** Disarms the calling thread's native CPU timer; {@code slot} is what registration returned. */
    public static void unregisterCurrentThread(ByteBuffer slot) {
        unregister0(slot);
        REGISTERED.decrementAndGet();
    }

    /** Whether sampled tasks of a new platform-thread worker should use the ThreadMXBean fallback. */
    public static boolean usesMxBean() {
        return !nativeActive;
    }

    /**
     * Creates the ThreadMXBean fallback, if the native clock is not active. Called once, on the
     * reporter thread.
     */
    public static void initMxBean() {
        if (nativeActive || mxBean != null) {
            return;
        }
        try {
            ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            if (!bean.isCurrentThreadCpuTimeSupported()) {
                mxBeanDescription = "unsupported by this JVM";
                return;
            }
            if (!bean.isThreadCpuTimeEnabled()) {
                bean.setThreadCpuTimeEnabled(true);
            }
            long overhead = calibrate(bean::getCurrentThreadCpuTime, 2_000, 10_000);
            mxBeanOverheadNanos = overhead;
            mxBean = bean;
            mxBeanDescription = "active, measurement overhead " + overhead + "ns";
        } catch (Throwable t) {
            mxBeanDescription = "failed: " + t;
        }
    }

    /**
     * The CPU time the measurement itself adds to a sampled task: the sampled path reads CPU, then
     * {@code nanoTime()}, runs the task, then {@code nanoTime()} and CPU again, so the CPU interval
     * includes both clock reads and part of each CPU read. Timed here with no task in between, after
     * {@code warmup} untimed rounds; the mean of {@code rounds} with the slowest 1% dropped (a mean,
     * not a median, because readings may be quantized, e.g. to microseconds).
     */
    static long calibrate(LongSupplier cpuClock, int warmup, int rounds) {
        long sink = 0;
        for (int i = 0; i < warmup; i++) {
            sink += cpuClock.getAsLong() + System.nanoTime();
        }
        long[] samples = new long[rounds];
        for (int i = 0; i < rounds; i++) {
            long cpu0 = cpuClock.getAsLong();
            long t0 = System.nanoTime();
            long t1 = System.nanoTime();
            long cpu1 = cpuClock.getAsLong();
            sink += t1 - t0;
            samples[i] = Math.max(0, cpu1 - cpu0);
        }
        Arrays.sort(samples);
        int kept = Math.max(1, rounds - rounds / 100);
        long sum = 0;
        for (int i = 0; i < kept; i++) {
            sum += samples[i];
        }
        return sink == 42 ? 0 : sum / kept; // sink keeps the clock reads from being optimized away
    }

    /** The calibrated measurement overhead of an MXBean-timed sample, nanoseconds. */
    public static long mxBeanOverheadNanos() {
        return mxBeanOverheadNanos;
    }

    /** CPU time of the current (platform) thread from ThreadMXBean, or -1 if not available. */
    public static long mxBeanCpuNanos() {
        ThreadMXBean bean = mxBean;
        return bean == null ? -1 : bean.getCurrentThreadCpuTime();
    }

    /** Number of threads whose native timer is currently armed. */
    public static int registeredThreads() {
        return REGISTERED.get();
    }

    public static boolean isVirtual(Thread thread) {
        if (IS_VIRTUAL == null) {
            return false;
        }
        try {
            return (boolean) IS_VIRTUAL.invokeExact(thread);
        } catch (Throwable t) {
            return false;
        }
    }

    private static MethodHandle isVirtualHandle() {
        try {
            return MethodHandles.publicLookup().findVirtual(Thread.class, "isVirtual", MethodType.methodType(boolean.class));
        } catch (NoSuchMethodException | IllegalAccessException e) {
            return null;
        }
    }

    public static boolean isNativeActive() {
        return nativeActive;
    }

    /** Why the native clock is not active (or its parameters if it is). */
    public static String nativeStatus() {
        return nativeDescription;
    }

    /** Human-readable description of the CPU clock. */
    public static String describe() {
        if (nativeActive) {
            return "native timer (" + nativeDescription + ")";
        }
        return "ThreadMXBean on sampled tasks, " + mxBeanDescription + " (native timer unavailable: "
                + nativeDescription + ")";
    }

    // ---- natives, bound by libtpd.so's JNI_OnLoad with RegisterNatives ----

    /** Arms the calling thread's CPU timer; returns a buffer over its slot, or null on failure. */
    private static native ByteBuffer register0();

    /** Disarms the calling thread's CPU timer; the buffer must be the one register0 returned to this thread. */
    private static native void unregister0(ByteBuffer slot);

    // ---- upcalls from JNI_OnLoad ----

    static int nativeSignalOffset() {
        return config.cpuSignal;
    }

    static long nativeIntervalNanos() {
        return config.cpuIntervalMicros * 1000L;
    }

    static void nativeInitialized(int status, int signal, long intervalNanos, String message) {
        if (status == 0) {
            nativeActive = true;
            nativeDescription = "signal " + signal + ", interval " + (intervalNanos / 1000) + "us";
        } else {
            String what = status < STATUS.length ? STATUS[status] : "error " + status;
            nativeDescription = what + ": " + message;
        }
    }
}
