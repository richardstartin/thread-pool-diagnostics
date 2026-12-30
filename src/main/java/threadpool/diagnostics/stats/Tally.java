package threadpool.diagnostics.stats;

/**
 * Cumulative, weighted task statistics. Each worker owns one (its {@link WorkerStats}) and is its only
 * writer, so the fields are plain: no atomics, no shared cache lines. Other threads only read them,
 * racily, when summing a pool's totals; on a 64-bit JVM long fields do not tear, and a total read
 * mid-update is off by at most the one sample being recorded.
 *
 * <p>Size: 13 counters and one {@code long[96]} (three 32-bucket histograms), about 900 bytes.
 */
class Tally {

    static final int WALL = 0;
    static final int CPU = Histogram.BUCKETS;
    static final int WAIT = 2 * Histogram.BUCKETS;

    long samples;
    long completed;
    long failed;
    long wallSum;
    double wallSquares;
    long cpuCount;
    long cpuSum;
    long cpuWallSum;
    long waitCount;
    long waitSum;
    long queueLengthSum;
    long queueLengthMax;
    long headOfLineBlocked;
    /** Wall, CPU and queue-wait histograms, back to back. */
    final long[] histograms = new long[3 * Histogram.BUCKETS];

    /** Adds this tally into {@code sum}. */
    void addTo(Tally sum) {
        sum.samples += samples;
        sum.completed += completed;
        sum.failed += failed;
        sum.wallSum += wallSum;
        sum.wallSquares += wallSquares;
        sum.cpuCount += cpuCount;
        sum.cpuSum += cpuSum;
        sum.cpuWallSum += cpuWallSum;
        sum.waitCount += waitCount;
        sum.waitSum += waitSum;
        sum.queueLengthSum += queueLengthSum;
        sum.queueLengthMax = Math.max(sum.queueLengthMax, queueLengthMax);
        sum.headOfLineBlocked += headOfLineBlocked;
        for (int i = 0; i < histograms.length; i++) {
            sum.histograms[i] += histograms[i];
        }
    }

    /** A copy of this tally (a racy read if another thread is its writer). */
    Tally copy() {
        Tally t = new Tally();
        addTo(t);
        return t;
    }

    long[] histogram(int offset) {
        return java.util.Arrays.copyOfRange(histograms, offset, offset + Histogram.BUCKETS);
    }
}
