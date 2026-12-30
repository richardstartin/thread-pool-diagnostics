package threadpool.diagnostics.analysis;

import java.util.ArrayList;
import java.util.List;

import threadpool.diagnostics.agent.Config;
import threadpool.diagnostics.stats.WorkerWindow;

/** Per-thread analysis of a window: heterogeneity within each worker, and balance across workers. */
public final class ThreadAnalysis {

    /** Work is unbalanced when the busiest worker's wall time exceeds this multiple of the mean. */
    static final double IMBALANCE_RATIO = 1.5;

    private ThreadAnalysis() {}

    /** Whether work spread evenly across the pool's threads. */
    public enum Balance {
        BALANCED,
        /** The busiest worker's wall time exceeds {@link #IMBALANCE_RATIO} times the mean. */
        UNBALANCED,
        /**
         * The pool was busy less than {@code poolUtilization} of the time, or fewer than two workers
         * lived through the whole window. In a quiet pool every idle worker can take the next task,
         * so differences between workers only show which ones happened to draw the slow tasks.
         */
        NOT_JUDGED
    }

    /**
     * @param heterogeneousThreads workers whose own run times are heterogeneous
     * @param threadsCompared full-window workers compared for balance
     * @param imbalance the busiest compared worker's wall time over the mean; NaN with fewer than two.
     *     Reported even when balance is not judged.
     */
    public record Result(List<String> heterogeneousThreads, int threadsCompared, double imbalance, Balance balance,
            String busiestThread, String idlestThread) {}

    /** @param busy the fraction of the pool's thread time spent running tasks in the window */
    public static Result analyze(List<WorkerWindow> workers, Config cfg, double busy) {
        List<String> heterogeneous = new ArrayList<>();
        double total = 0;
        int compared = 0;
        WorkerWindow busiest = null;
        WorkerWindow idlest = null;
        for (WorkerWindow w : workers) {
            if (w.samples() >= cfg.minTasks
                    && Analyzer.heterogeneous(w.tasks(), w.wallSum(), w.wallSquares(), w.wall())) {
                heterogeneous.add(w.thread());
            }
            if (w.fullWindow()) {
                compared++;
                total += w.wallSum();
                if (busiest == null || w.wallSum() > busiest.wallSum()) {
                    busiest = w;
                }
                if (idlest == null || w.wallSum() < idlest.wallSum()) {
                    idlest = w;
                }
            }
        }
        if (compared < 2 || total <= 0) {
            return new Result(List.copyOf(heterogeneous), compared, Double.NaN, Balance.NOT_JUDGED, null, null);
        }
        double imbalance = busiest.wallSum() / (total / compared);
        Balance balance = busy < cfg.poolUtilization ? Balance.NOT_JUDGED
                : imbalance <= IMBALANCE_RATIO ? Balance.BALANCED : Balance.UNBALANCED;
        return new Result(List.copyOf(heterogeneous), compared, imbalance, balance, busiest.thread(), idlest.thread());
    }
}
