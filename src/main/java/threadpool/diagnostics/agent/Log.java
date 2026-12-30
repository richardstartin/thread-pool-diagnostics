package threadpool.diagnostics.agent;

/** Minimal stderr logging; the agent must not initialize any logging framework. */
public final class Log {

    private static final String PREFIX = "[thread-pool-diagnostics] ";

    private Log() {}

    public static void info(String message) {
        System.err.println(PREFIX + message);
    }

    public static void warn(String message) {
        System.err.println(PREFIX + "WARNING: " + message);
    }

    public static void warn(String message, Throwable t) {
        warn(message + ": " + t);
    }
}
