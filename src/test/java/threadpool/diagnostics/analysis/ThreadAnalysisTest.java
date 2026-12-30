package threadpool.diagnostics.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import threadpool.diagnostics.agent.Config;
import threadpool.diagnostics.stats.Histogram;
import threadpool.diagnostics.stats.WorkerWindow;

class ThreadAnalysisTest {

    static final Config CONFIG = Config.defaults();
    /** Busy enough for balance to be judged (poolUtilization is 0.8 by default). */
    static final double BUSY = 0.9;

    /** A worker that ran {@code n} tasks of {@code wall} ns, plus {@code slow} tasks of {@code slowWall} ns. */
    static WorkerWindow worker(String name, boolean full, int n, long wall, int slow, long slowWall) {
        long[] h = new long[Histogram.BUCKETS];
        h[Histogram.index(wall)] += n;
        h[Histogram.index(slowWall)] += slow;
        long sum = n * wall + slow * slowWall;
        double squares = n * (double) wall * wall + slow * (double) slowWall * slowWall;
        return new WorkerWindow(name, full, n + slow, n + slow, sum, squares, sum / 2, h);
    }

    @Test
    void evenWorkIsBalanced() {
        ThreadAnalysis.Result r = ThreadAnalysis.analyze(List.of(
                worker("w-1", true, 1_000, 1_000_000, 0, 0),
                worker("w-2", true, 1_100, 1_000_000, 0, 0),
                worker("w-3", true, 950, 1_000_000, 0, 0)), CONFIG, BUSY);
        assertEquals(ThreadAnalysis.Balance.BALANCED, r.balance());
        assertEquals(3, r.threadsCompared());
        assertEquals(1_100 / (3_050 / 3.0), r.imbalance(), 1e-9);
        assertEquals("w-2", r.busiestThread());
        assertEquals("w-3", r.idlestThread());
        assertTrue(r.heterogeneousThreads().isEmpty());
    }

    @Test
    void oneBusyWorkerIsUnbalanced() {
        ThreadAnalysis.Result r = ThreadAnalysis.analyze(List.of(
                worker("w-1", true, 3_000, 1_000_000, 0, 0),
                worker("w-2", true, 500, 1_000_000, 0, 0),
                worker("w-3", true, 500, 1_000_000, 0, 0)), CONFIG, BUSY);
        assertEquals(ThreadAnalysis.Balance.UNBALANCED, r.balance());
        assertEquals(2.25, r.imbalance(), 1e-9);
        assertEquals("w-1", r.busiestThread());
    }

    @Test
    void workersNotAliveForTheWholeWindowAreNotCompared() {
        ThreadAnalysis.Result r = ThreadAnalysis.analyze(List.of(
                worker("w-1", true, 1_000, 1_000_000, 0, 0),
                worker("w-2", false, 10, 1_000_000, 0, 0)), CONFIG, BUSY);
        assertEquals(1, r.threadsCompared());
        assertTrue(Double.isNaN(r.imbalance()));
        assertEquals(ThreadAnalysis.Balance.NOT_JUDGED, r.balance(), "nothing to compare");
    }

    @Test
    void heterogeneityIsDetectedPerThread() {
        ThreadAnalysis.Result r = ThreadAnalysis.analyze(List.of(
                worker("uniform", true, 1_000, 100_000, 0, 0),
                worker("mixed", true, 980, 100_000, 20, 50_000_000),
                worker("too-few-samples", true, 10, 100_000, 5, 50_000_000)), CONFIG, BUSY);
        assertEquals(List.of("mixed"), r.heterogeneousThreads());
    }

    @Test
    void balanceIsNotJudgedInAQuietPool() {
        List<WorkerWindow> skewed = List.of(
                worker("w-1", true, 3_000, 1_000_000, 0, 0),
                worker("w-2", true, 500, 1_000_000, 0, 0));
        ThreadAnalysis.Result quiet = ThreadAnalysis.analyze(skewed, CONFIG, 0.5);
        assertEquals(ThreadAnalysis.Balance.NOT_JUDGED, quiet.balance());
        assertEquals(6_000 / 3_500.0, quiet.imbalance(), 1e-9, "the ratio is still reported");
        assertEquals("w-1", quiet.busiestThread());
        assertEquals(ThreadAnalysis.Balance.UNBALANCED, ThreadAnalysis.analyze(skewed, CONFIG, 0.8).balance(),
                "judged from poolUtilization up");
    }
}
