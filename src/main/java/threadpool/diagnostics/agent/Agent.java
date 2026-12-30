package threadpool.diagnostics.agent;

import java.lang.instrument.Instrumentation;
import java.util.Map;
import java.util.Set;

import threadpool.diagnostics.cpu.CpuClock;
import threadpool.diagnostics.instrument.ConcurrencyTransformer;
import threadpool.diagnostics.jfr.Jfr;
import threadpool.diagnostics.report.Reporter;

/**
 * The agent proper, loaded by the bootstrap class loader (see {@code Premain}).
 *
 * <p>Order matters: the transformer must be installed before anything loads
 * {@code java.util.concurrent.FutureTask} or {@code ThreadPoolExecutor}, because adding fields is
 * only possible when a class is first defined, never on retransformation.
 */
public final class Agent {

    private static volatile Config config = Config.defaults();
    private static volatile boolean started;
    private static volatile ConcurrencyTransformer transformer;

    private Agent() {}

    public static Config config() {
        return config;
    }

    public static boolean isStarted() {
        return started;
    }

    /** True once FutureTask, ThreadPoolExecutor and its Worker have been loaded with instrumentation. */
    public static boolean isInstrumented() {
        ConcurrencyTransformer t = transformer;
        return t != null && t.futureTaskInstrumented() && t.executorInstrumented() && t.workerInstrumented();
    }

    public static void start(String args, Instrumentation inst, String agentJar) {
        Config cfg = Config.parse(args);
        config = cfg;

        // The signal-based CPU clock where possible (Linux); otherwise ThreadMXBean, whose cost the
        // sampler budgets for. Loading the library uses no executors, so it cannot load the classes the
        // transformer must see first.
        if (!CpuClock.init(cfg, agentJar) && !cfg.quiet) {
            Log.info("native CPU clock unavailable (" + CpuClock.nativeStatus() + "): sampled tasks read CPU time"
                    + " with ThreadMXBean.getCurrentThreadCpuTime(), budgeted at " + cfg.mxBeanCallNanos + "ns a call");
        }

        Jfr.init(cfg.jfr);
        if (!Jfr.ENABLED) {
            Log.warn(cfg.jfr
                    ? "the jdk.jfr module is not available: the agent records statistics but reports nothing"
                            + " (only Diagnostics.analyze() can read them)"
                    : "jfr=false: the agent records statistics but reports nothing"
                            + " (only Diagnostics.analyze() can read them)");
        }

        // java.base must read the bootstrap loader's unnamed module, where the hooks live.
        Module javaBase = Object.class.getModule();
        inst.redefineModule(javaBase, Set.of(Agent.class.getModule()), Map.of(), Map.of(), Set.of(), Map.of());

        ConcurrencyTransformer transformer = new ConcurrencyTransformer();
        Agent.transformer = transformer;
        inst.addTransformer(transformer, false);
        for (Class<?> c : inst.getAllLoadedClasses()) {
            String name = c.getName();
            if ((name.equals(ConcurrencyTransformer.FUTURE_TASK_NAME) && !transformer.futureTaskInstrumented())
                    || (name.equals(ConcurrencyTransformer.EXECUTOR_NAME) && !transformer.executorInstrumented())
                    || (name.equals(ConcurrencyTransformer.WORKER_NAME) && !transformer.workerInstrumented())) {
                Log.warn(name + " was loaded before the agent started, so it cannot be instrumented. "
                        + "Make sure -javaagent comes first and no other agent uses executors in its premain.");
            }
        }

        Reporter.start(cfg);
        started = true;
    }
}
