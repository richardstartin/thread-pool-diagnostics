package threadpool.diagnostics.premain;

import java.io.File;
import java.lang.instrument.Instrumentation;
import java.util.jar.JarFile;

/**
 * Entry point named by the agent jar's manifest.
 *
 * <p>This class is loaded by the application class loader. It appends the agent jar to the
 * bootstrap class path and then starts the real agent <em>through the bootstrap loader</em>, so
 * that the hooks woven into {@code java.util.concurrent} and the agent itself resolve to one
 * single copy of every class. Nothing else may be referenced from here: any agent class touched
 * before the append would be defined a second time by the application loader.
 */
public final class Premain {

    private static final String AGENT = "threadpool.diagnostics.agent.Agent";

    private Premain() {}

    public static void premain(String args, Instrumentation inst) {
        try {
            File jar = new File(Premain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            inst.appendToBootstrapClassLoaderSearch(new JarFile(jar));
            Class.forName(AGENT, true, null)
                    .getMethod("start", String.class, Instrumentation.class, String.class)
                    .invoke(null, args, inst, jar.getAbsolutePath());
        } catch (Throwable t) {
            System.err.println("[thread-pool-diagnostics] failed to start, continuing without it: " + t);
            t.printStackTrace();
        }
    }

    public static void agentmain(String args, Instrumentation inst) {
        System.err.println("[thread-pool-diagnostics] dynamic attach is not supported: the agent adds fields to "
                + "java.util.concurrent.FutureTask and ThreadPoolExecutor, which is only possible before they are "
                + "loaded. Start the JVM with -javaagent instead.");
    }
}
