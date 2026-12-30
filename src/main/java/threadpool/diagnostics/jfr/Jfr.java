package threadpool.diagnostics.jfr;

/** Whether slow-task JFR events can be emitted: the jdk.jfr module is present and {@code jfr} is on. */
public final class Jfr {

    /** Set once at startup, before any worker exists. */
    public static volatile boolean ENABLED;

    private Jfr() {}

    public static void init(boolean wanted) {
        ENABLED = wanted && ModuleLayer.boot().findModule("jdk.jfr").isPresent();
    }
}
