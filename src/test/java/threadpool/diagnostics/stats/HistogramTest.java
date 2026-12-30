package threadpool.diagnostics.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

class HistogramTest {

    static long[] histogram(long... values) {
        long[] counts = new long[Histogram.BUCKETS];
        for (long v : values) {
            counts[Histogram.index(v)]++;
        }
        return counts;
    }

    @Test
    void bucketsContainTheirValues() {
        Random random = new Random(42);
        for (int i = 0; i < 100_000; i++) {
            long v = i < 1000 ? i : random.nextLong() >>> (1 + random.nextInt(63));
            int index = Histogram.index(v);
            assertTrue(index >= 0 && index < Histogram.BUCKETS, "index " + index + " for " + v);
            assertTrue(Histogram.lowerBound(index) <= v && v <= Histogram.upperBound(index),
                    v + " not in [" + Histogram.lowerBound(index) + ", " + Histogram.upperBound(index) + "]");
        }
        assertEquals(0, Histogram.index(-5));
        assertEquals(0, Histogram.index(255));
        assertEquals(1, Histogram.index(256));
        assertEquals(Histogram.BUCKETS - 1, Histogram.index(Long.MAX_VALUE));
        assertEquals(Histogram.BUCKETS - 1, Histogram.index(300_000_000_000L), "5 minutes is in the last bucket");
        assertEquals(Histogram.BUCKETS - 2, Histogram.index(200_000_000_000L));
    }

    @Test
    void relativeErrorIsBounded() {
        // within the bucketed range, the reported value is within 1/3 of the reported value
        for (long v = 256; v < (1L << 38); v = v * 3 / 2 + 7) {
            long mid = Histogram.midpoint(Histogram.index(v));
            assertTrue(Math.abs(mid - v) <= mid / 3.0 + 1, v + " reported as " + mid);
        }
    }

    @Test
    void quantilesOfUniformDistribution() {
        long[] counts = new long[Histogram.BUCKETS];
        for (long v = 1; v <= 10_000; v++) {
            counts[Histogram.index(v * 1000)]++;
        }
        assertEquals(10_000, Histogram.count(counts));
        assertWithin(5_000_000, Histogram.quantile(counts, 0.5), 0.34);
        assertWithin(9_000_000, Histogram.quantile(counts, 0.9), 0.34);
        assertWithin(9_900_000, Histogram.quantile(counts, 0.99), 0.34);
        assertTrue(Histogram.max(counts) >= 10_000_000);
    }

    @Test
    void windowsSubtract() {
        long[] first = histogram(1000);
        long[] second = histogram(1000, 1000, 1_000_000);
        long[] window = Histogram.minus(second, first);
        assertEquals(2, Histogram.count(window));
        assertEquals(1, window[Histogram.index(1000)]);
    }

    @Test
    void massAboveFindsTailShare() {
        long[] counts = new long[Histogram.BUCKETS];
        counts[Histogram.index(1_000)] += 90;
        counts[Histogram.index(1_000_000)] += 10;
        // 10 tasks of 1ms vs 90 of 1us: the slowest 10% hold ~99% of the time
        assertTrue(Histogram.massAbove(counts, 0.9) > 0.98);
    }

    @Test
    void splitSeparatesBimodalDistribution() {
        long[] counts = new long[Histogram.BUCKETS];
        Random random = new Random(1);
        for (int i = 0; i < 980; i++) {
            counts[Histogram.index(100_000 + random.nextInt(50_000))]++; // ~100us
        }
        for (int i = 0; i < 20; i++) {
            counts[Histogram.index(50_000_000 + random.nextInt(5_000_000))]++; // ~50ms
        }
        Histogram.Split split = Histogram.split(counts);
        assertNotNull(split);
        assertTrue(split.threshold() >= 150_000 && split.threshold() < 50_000_000, "threshold " + split.threshold());
        assertEquals(0.02, split.slowFraction(), 1e-9);
        assertTrue(split.slowShare() > 0.85, "slow share " + split.slowShare());
        assertTrue(split.slowMean() > 100 * split.fastMean());
    }

    @Test
    void splitNeedsTwoBuckets() {
        assertNull(Histogram.split(histogram(5, 5)));
    }

    @Test
    void deriveName() {
        assertEquals("pool-3-thread", PoolStats.deriveName("pool-3-thread-7"));
        assertEquals("io-worker", PoolStats.deriveName("io-worker#12"));
        assertEquals("main", PoolStats.deriveName("main"));
        assertEquals("42", PoolStats.deriveName("42"));
    }

    /** The true value is within {@code tolerance} of the reported one. */
    private static void assertWithin(long expected, long actual, double tolerance) {
        assertTrue(Math.abs(actual - expected) <= actual * tolerance, "expected ~" + expected + " but was " + actual);
    }
}
