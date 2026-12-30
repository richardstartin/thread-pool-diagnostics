package threadpool.diagnostics.stats;

/**
 * Exponential histogram of non-negative nanosecond values, as a plain {@code long[BUCKETS]} owned by
 * one thread (see {@link Tally}). Values are bucketed by their number of leading zeros after dropping
 * the low {@link #SHIFT} bits: bucket 0 holds [0, 256ns), bucket k holds [2^(k-1), 2^k) x 256ns, and
 * the last bucket holds everything from 2^30 x 256ns (about 4.6 minutes) up. A bucket is reported as
 * 1.5 x its lower bound, so a value in it is within 1/3 of the reported value (the report can exceed
 * a value at the bottom of the bucket by 50%). 32 buckets keep three histograms per worker
 * under 1 KiB; means are computed from exact sums, not from the histogram.
 */
public final class Histogram {

    /** Values below 2^SHIFT ns share bucket 0. */
    static final int SHIFT = 8;
    public static final int BUCKETS = 32;

    private Histogram() {}

    /** Bucket of a value: one shift and a leading-zero count. */
    public static int index(long value) {
        return value <= 0 ? 0 : Math.min(BUCKETS - 1, 64 - Long.numberOfLeadingZeros(value >>> SHIFT));
    }

    static long lowerBound(int index) {
        return index == 0 ? 0 : 1L << (index - 1 + SHIFT);
    }

    static long upperBound(int index) {
        return index == BUCKETS - 1 ? Long.MAX_VALUE : (1L << (index + SHIFT)) - 1;
    }

    /** A representative value for a bucket: 1.5 x its lower bound (half of 2^SHIFT for bucket 0). */
    static long midpoint(int index) {
        return index == 0 ? 1L << (SHIFT - 1) : lowerBound(index) + (lowerBound(index) >>> 1);
    }

    /**
     * Lower bound of the bucket holding quantile q of the histogram at
     * {@code counts[offset .. offset + BUCKETS)}: at most the true quantile. Long.MAX_VALUE if empty.
     */
    public static long quantileLowerBound(long[] counts, int offset, double q) {
        long total = 0;
        for (int i = 0; i < BUCKETS; i++) {
            total += counts[offset + i];
        }
        if (total == 0) {
            return Long.MAX_VALUE;
        }
        long rank = Math.max(1, (long) Math.ceil(q * total));
        long seen = 0;
        for (int i = 0; i < BUCKETS; i++) {
            seen += counts[offset + i];
            if (seen >= rank) {
                return lowerBound(i);
            }
        }
        return lowerBound(BUCKETS - 1);
    }

    /** Element-wise difference of two cumulative snapshots. */
    public static long[] minus(long[] current, long[] previous) {
        long[] result = new long[BUCKETS];
        for (int i = 0; i < BUCKETS; i++) {
            result[i] = current[i] - (previous == null ? 0 : previous[i]);
        }
        return result;
    }

    public static long count(long[] counts) {
        long total = 0;
        for (long c : counts) {
            total += c;
        }
        return total;
    }

    /** Value at quantile q (0..1) of a bucket count array, or 0 if empty. */
    public static long quantile(long[] counts, double q) {
        long total = count(counts);
        if (total == 0) {
            return 0;
        }
        long rank = Math.max(1, (long) Math.ceil(q * total));
        long seen = 0;
        for (int i = 0; i < counts.length; i++) {
            seen += counts[i];
            if (seen >= rank) {
                return midpoint(i);
            }
        }
        return midpoint(counts.length - 1);
    }

    /** Upper bound of the highest populated bucket (its lower bound for the open-ended last bucket). */
    public static long max(long[] counts) {
        for (int i = counts.length - 1; i >= 0; i--) {
            if (counts[i] > 0) {
                return i == BUCKETS - 1 ? lowerBound(i) : upperBound(i);
            }
        }
        return 0;
    }

    /**
     * Fraction of the total (value-weighted) mass held by values above quantile q: e.g. how much of the
     * pool's time went to the slowest 10% of tasks.
     */
    public static double massAbove(long[] counts, double q) {
        long total = count(counts);
        if (total == 0) {
            return 0;
        }
        long rank = (long) Math.ceil(q * total);
        double all = 0;
        double above = 0;
        long seen = 0;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == 0) {
                continue;
            }
            double mass = (double) counts[i] * midpoint(i);
            all += mass;
            long before = seen;
            seen += counts[i];
            if (before >= rank) {
                above += mass;
            } else if (seen > rank) {
                above += (double) (seen - rank) * midpoint(i);
            }
        }
        return all == 0 ? 0 : above / all;
    }

    /**
     * Splits a distribution in two where it separates best: Otsu's method (maximum between-class
     * variance) over log-scaled bucket values. Returns null if fewer than two buckets are populated.
     */
    public static Split split(long[] counts) {
        long total = count(counts);
        int populated = 0;
        double sumAll = 0;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > 0) {
                populated++;
                sumAll += counts[i] * log(i);
            }
        }
        if (populated < 2) {
            return null;
        }
        double bestVariance = -1;
        int best = -1;
        long weightLow = 0;
        double sumLow = 0;
        for (int i = 0; i < counts.length - 1; i++) {
            if (counts[i] == 0) {
                continue;
            }
            weightLow += counts[i];
            sumLow += counts[i] * log(i);
            long weightHigh = total - weightLow;
            if (weightHigh == 0) {
                break;
            }
            double meanLow = sumLow / weightLow;
            double meanHigh = (sumAll - sumLow) / weightHigh;
            double variance = (double) weightLow * weightHigh * (meanLow - meanHigh) * (meanLow - meanHigh);
            if (variance > bestVariance) {
                bestVariance = variance;
                best = i;
            }
        }
        long low = 0;
        double massLow = 0;
        double massAll = 0;
        for (int i = 0; i < counts.length; i++) {
            double mass = (double) counts[i] * midpoint(i);
            massAll += mass;
            if (i <= best) {
                low += counts[i];
                massLow += mass;
            }
        }
        long high = total - low;
        double meanLow = low == 0 ? 0 : massLow / low;
        double meanHigh = high == 0 ? 0 : (massAll - massLow) / high;
        return new Split(upperBound(best), (double) high / total, massAll == 0 ? 0 : (massAll - massLow) / massAll,
                meanLow, meanHigh);
    }

    private static double log(int index) {
        return Math.log(Math.max(1, midpoint(index)));
    }

    /**
     * Two-class split of a distribution.
     *
     * @param threshold values above this belong to the slow class
     * @param slowFraction fraction of samples in the slow class
     * @param slowShare fraction of the total value (time) in the slow class
     */
    public record Split(long threshold, double slowFraction, double slowShare, double fastMean, double slowMean) {}
}
