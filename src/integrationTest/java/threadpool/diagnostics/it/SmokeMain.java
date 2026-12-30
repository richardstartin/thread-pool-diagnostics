package threadpool.diagnostics.it;

import java.util.List;
import java.util.Locale;

import threadpool.diagnostics.Diagnostics;

/**
 * End-to-end check for Linux containers: java -javaagent:agent.jar -jar smoke.jar
 * Exits non-zero if the agent did not start (it refuses to without the native CPU clock) or if any
 * scenario's conclusion is wrong.
 */
public final class SmokeMain {

    private SmokeMain() {}

    public static void main(String[] args) throws InterruptedException {
        System.out.println("java " + System.getProperty("java.version") + " on "
                + System.getProperty("os.name") + "/" + System.getProperty("os.arch").toLowerCase(Locale.ROOT)
                + ", cpus=" + Scenarios.CPUS);
        System.out.println("cpu clock: " + Diagnostics.cpuClock());
        if (!Diagnostics.isInstrumented()) {
            fail("agent not running or JDK classes not instrumented");
        }
        boolean ok = true;
        List<String> timerFailures = Scenarios.nativeTimersOnlyOnWorkers();
        System.out.println("native timers only on pool workers: " + (timerFailures.isEmpty() ? "passed" : "FAILED " + timerFailures));
        ok &= timerFailures.isEmpty();
        for (Scenarios.Outcome outcome : Scenarios.all()) {
            System.out.println(outcome.describe());
            ok &= outcome.ok();
        }
        if (!ok) {
            fail("some scenarios failed");
        }
        System.out.println("SMOKE TEST PASSED");
    }

    private static void fail(String message) {
        System.out.println("SMOKE TEST FAILED: " + message);
        System.exit(1);
    }
}
