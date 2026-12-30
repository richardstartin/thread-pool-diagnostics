package threadpool.diagnostics.cpu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.function.LongSupplier;

import org.junit.jupiter.api.Test;

class CpuClockTest {

    @Test
    void calibrationMeasuresTheCostOfTheReadsThemselves() {
        // a fake clock that advances 700ns per read: the second read in a round is 700ns later
        long[] now = {0};
        assertEquals(700, CpuClock.calibrate(() -> now[0] += 700, 10, 1_000));
    }

    @Test
    void calibrationAveragesQuantizedReadingsAndDropsOutliers() {
        // 1us resolution, real cost 300ns: 30% of rounds see a 1us step; 1 round in 200 is descheduled
        long[] reads = {0};
        LongSupplier clock = () -> {
            long n = reads[0]++;
            long round = n / 2;
            if (n % 2 == 0) {
                return round * 1_000_000;
            }
            if (round % 200 == 7) {
                return round * 1_000_000 + 5_000_000;
            }
            return round * 1_000_000 + (round % 10 < 3 ? 1_000 : 0);
        };
        assertEquals(300, CpuClock.calibrate(clock, 0, 10_000), 20);
    }
}
