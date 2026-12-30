package threadpool.diagnostics.jfr;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;

/**
 * Cumulative statistics of one worker thread, committed by the worker itself about every
 * {@code jfrStatsInterval} seconds while it runs tasks, and once more when it exits. Values are
 * totals since the worker started, estimated from its weighted samples: diff consecutive events of a
 * thread for an interval. Bucket {@code k} of each histogram holds tasks in
 * {@code [2^(k-1), 2^k) x 256ns} (bucket 0: under 256ns; bucket 31: from about 275s).
 *
 * <p>Generated: one field per bucket, because JFR events cannot hold arrays.
 */
@Name("threadpool.diagnostics.WorkerStatistics")
@Label("Thread Pool Worker Statistics")
@Description("Cumulative task statistics and run-time, CPU-time and queue-wait histograms of one worker thread")
@Category({"Thread Pool Diagnostics"})
@StackTrace(false)
final class WorkerStatisticsEvent extends jdk.jfr.Event {

    @Label("Pool")
    String pool;

    @Label("Tasks")
    @Description("Tasks run by this worker (estimated from samples)")
    long tasks;

    @Label("Samples")
    @Description("Tasks measured")
    long samples;

    @Label("Total Wall Time")
    @Timespan(Timespan.NANOSECONDS)
    long totalWallTime;

    @Label("Total CPU Time")
    @Description("Over the tasks whose CPU time is known")
    @Timespan(Timespan.NANOSECONDS)
    long totalCpuTime;

    @Label("Wall < 256ns")
    @Description("Tasks with wall time in [0, 256) ns")
    long wall0;

    @Label("Wall 256ns-512ns")
    @Description("Tasks with wall time in [256, 512) ns")
    long wall1;

    @Label("Wall 512ns-1.02us")
    @Description("Tasks with wall time in [512, 1024) ns")
    long wall2;

    @Label("Wall 1.02us-2.05us")
    @Description("Tasks with wall time in [1024, 2048) ns")
    long wall3;

    @Label("Wall 2.05us-4.1us")
    @Description("Tasks with wall time in [2048, 4096) ns")
    long wall4;

    @Label("Wall 4.1us-8.19us")
    @Description("Tasks with wall time in [4096, 8192) ns")
    long wall5;

    @Label("Wall 8.19us-16.4us")
    @Description("Tasks with wall time in [8192, 16384) ns")
    long wall6;

    @Label("Wall 16.4us-32.8us")
    @Description("Tasks with wall time in [16384, 32768) ns")
    long wall7;

    @Label("Wall 32.8us-65.5us")
    @Description("Tasks with wall time in [32768, 65536) ns")
    long wall8;

    @Label("Wall 65.5us-131us")
    @Description("Tasks with wall time in [65536, 131072) ns")
    long wall9;

    @Label("Wall 131us-262us")
    @Description("Tasks with wall time in [131072, 262144) ns")
    long wall10;

    @Label("Wall 262us-524us")
    @Description("Tasks with wall time in [262144, 524288) ns")
    long wall11;

    @Label("Wall 524us-1.05ms")
    @Description("Tasks with wall time in [524288, 1048576) ns")
    long wall12;

    @Label("Wall 1.05ms-2.1ms")
    @Description("Tasks with wall time in [1048576, 2097152) ns")
    long wall13;

    @Label("Wall 2.1ms-4.19ms")
    @Description("Tasks with wall time in [2097152, 4194304) ns")
    long wall14;

    @Label("Wall 4.19ms-8.39ms")
    @Description("Tasks with wall time in [4194304, 8388608) ns")
    long wall15;

    @Label("Wall 8.39ms-16.8ms")
    @Description("Tasks with wall time in [8388608, 16777216) ns")
    long wall16;

    @Label("Wall 16.8ms-33.6ms")
    @Description("Tasks with wall time in [16777216, 33554432) ns")
    long wall17;

    @Label("Wall 33.6ms-67.1ms")
    @Description("Tasks with wall time in [33554432, 67108864) ns")
    long wall18;

    @Label("Wall 67.1ms-134ms")
    @Description("Tasks with wall time in [67108864, 134217728) ns")
    long wall19;

    @Label("Wall 134ms-268ms")
    @Description("Tasks with wall time in [134217728, 268435456) ns")
    long wall20;

    @Label("Wall 268ms-537ms")
    @Description("Tasks with wall time in [268435456, 536870912) ns")
    long wall21;

    @Label("Wall 537ms-1.07s")
    @Description("Tasks with wall time in [536870912, 1073741824) ns")
    long wall22;

    @Label("Wall 1.07s-2.15s")
    @Description("Tasks with wall time in [1073741824, 2147483648) ns")
    long wall23;

    @Label("Wall 2.15s-4.29s")
    @Description("Tasks with wall time in [2147483648, 4294967296) ns")
    long wall24;

    @Label("Wall 4.29s-8.59s")
    @Description("Tasks with wall time in [4294967296, 8589934592) ns")
    long wall25;

    @Label("Wall 8.59s-17.2s")
    @Description("Tasks with wall time in [8589934592, 17179869184) ns")
    long wall26;

    @Label("Wall 17.2s-34.4s")
    @Description("Tasks with wall time in [17179869184, 34359738368) ns")
    long wall27;

    @Label("Wall 34.4s-68.7s")
    @Description("Tasks with wall time in [34359738368, 68719476736) ns")
    long wall28;

    @Label("Wall 68.7s-137s")
    @Description("Tasks with wall time in [68719476736, 137438953472) ns")
    long wall29;

    @Label("Wall 137s-275s")
    @Description("Tasks with wall time in [137438953472, 274877906944) ns")
    long wall30;

    @Label("Wall >= 275s")
    @Description("Tasks with wall time in [274877906944, unbounded) ns")
    long wall31;

    @Label("CPU < 256ns")
    @Description("Tasks with cpu time in [0, 256) ns")
    long cpu0;

    @Label("CPU 256ns-512ns")
    @Description("Tasks with cpu time in [256, 512) ns")
    long cpu1;

    @Label("CPU 512ns-1.02us")
    @Description("Tasks with cpu time in [512, 1024) ns")
    long cpu2;

    @Label("CPU 1.02us-2.05us")
    @Description("Tasks with cpu time in [1024, 2048) ns")
    long cpu3;

    @Label("CPU 2.05us-4.1us")
    @Description("Tasks with cpu time in [2048, 4096) ns")
    long cpu4;

    @Label("CPU 4.1us-8.19us")
    @Description("Tasks with cpu time in [4096, 8192) ns")
    long cpu5;

    @Label("CPU 8.19us-16.4us")
    @Description("Tasks with cpu time in [8192, 16384) ns")
    long cpu6;

    @Label("CPU 16.4us-32.8us")
    @Description("Tasks with cpu time in [16384, 32768) ns")
    long cpu7;

    @Label("CPU 32.8us-65.5us")
    @Description("Tasks with cpu time in [32768, 65536) ns")
    long cpu8;

    @Label("CPU 65.5us-131us")
    @Description("Tasks with cpu time in [65536, 131072) ns")
    long cpu9;

    @Label("CPU 131us-262us")
    @Description("Tasks with cpu time in [131072, 262144) ns")
    long cpu10;

    @Label("CPU 262us-524us")
    @Description("Tasks with cpu time in [262144, 524288) ns")
    long cpu11;

    @Label("CPU 524us-1.05ms")
    @Description("Tasks with cpu time in [524288, 1048576) ns")
    long cpu12;

    @Label("CPU 1.05ms-2.1ms")
    @Description("Tasks with cpu time in [1048576, 2097152) ns")
    long cpu13;

    @Label("CPU 2.1ms-4.19ms")
    @Description("Tasks with cpu time in [2097152, 4194304) ns")
    long cpu14;

    @Label("CPU 4.19ms-8.39ms")
    @Description("Tasks with cpu time in [4194304, 8388608) ns")
    long cpu15;

    @Label("CPU 8.39ms-16.8ms")
    @Description("Tasks with cpu time in [8388608, 16777216) ns")
    long cpu16;

    @Label("CPU 16.8ms-33.6ms")
    @Description("Tasks with cpu time in [16777216, 33554432) ns")
    long cpu17;

    @Label("CPU 33.6ms-67.1ms")
    @Description("Tasks with cpu time in [33554432, 67108864) ns")
    long cpu18;

    @Label("CPU 67.1ms-134ms")
    @Description("Tasks with cpu time in [67108864, 134217728) ns")
    long cpu19;

    @Label("CPU 134ms-268ms")
    @Description("Tasks with cpu time in [134217728, 268435456) ns")
    long cpu20;

    @Label("CPU 268ms-537ms")
    @Description("Tasks with cpu time in [268435456, 536870912) ns")
    long cpu21;

    @Label("CPU 537ms-1.07s")
    @Description("Tasks with cpu time in [536870912, 1073741824) ns")
    long cpu22;

    @Label("CPU 1.07s-2.15s")
    @Description("Tasks with cpu time in [1073741824, 2147483648) ns")
    long cpu23;

    @Label("CPU 2.15s-4.29s")
    @Description("Tasks with cpu time in [2147483648, 4294967296) ns")
    long cpu24;

    @Label("CPU 4.29s-8.59s")
    @Description("Tasks with cpu time in [4294967296, 8589934592) ns")
    long cpu25;

    @Label("CPU 8.59s-17.2s")
    @Description("Tasks with cpu time in [8589934592, 17179869184) ns")
    long cpu26;

    @Label("CPU 17.2s-34.4s")
    @Description("Tasks with cpu time in [17179869184, 34359738368) ns")
    long cpu27;

    @Label("CPU 34.4s-68.7s")
    @Description("Tasks with cpu time in [34359738368, 68719476736) ns")
    long cpu28;

    @Label("CPU 68.7s-137s")
    @Description("Tasks with cpu time in [68719476736, 137438953472) ns")
    long cpu29;

    @Label("CPU 137s-275s")
    @Description("Tasks with cpu time in [137438953472, 274877906944) ns")
    long cpu30;

    @Label("CPU >= 275s")
    @Description("Tasks with cpu time in [274877906944, unbounded) ns")
    long cpu31;

    @Label("Wait < 256ns")
    @Description("Tasks with wait time in [0, 256) ns")
    long wait0;

    @Label("Wait 256ns-512ns")
    @Description("Tasks with wait time in [256, 512) ns")
    long wait1;

    @Label("Wait 512ns-1.02us")
    @Description("Tasks with wait time in [512, 1024) ns")
    long wait2;

    @Label("Wait 1.02us-2.05us")
    @Description("Tasks with wait time in [1024, 2048) ns")
    long wait3;

    @Label("Wait 2.05us-4.1us")
    @Description("Tasks with wait time in [2048, 4096) ns")
    long wait4;

    @Label("Wait 4.1us-8.19us")
    @Description("Tasks with wait time in [4096, 8192) ns")
    long wait5;

    @Label("Wait 8.19us-16.4us")
    @Description("Tasks with wait time in [8192, 16384) ns")
    long wait6;

    @Label("Wait 16.4us-32.8us")
    @Description("Tasks with wait time in [16384, 32768) ns")
    long wait7;

    @Label("Wait 32.8us-65.5us")
    @Description("Tasks with wait time in [32768, 65536) ns")
    long wait8;

    @Label("Wait 65.5us-131us")
    @Description("Tasks with wait time in [65536, 131072) ns")
    long wait9;

    @Label("Wait 131us-262us")
    @Description("Tasks with wait time in [131072, 262144) ns")
    long wait10;

    @Label("Wait 262us-524us")
    @Description("Tasks with wait time in [262144, 524288) ns")
    long wait11;

    @Label("Wait 524us-1.05ms")
    @Description("Tasks with wait time in [524288, 1048576) ns")
    long wait12;

    @Label("Wait 1.05ms-2.1ms")
    @Description("Tasks with wait time in [1048576, 2097152) ns")
    long wait13;

    @Label("Wait 2.1ms-4.19ms")
    @Description("Tasks with wait time in [2097152, 4194304) ns")
    long wait14;

    @Label("Wait 4.19ms-8.39ms")
    @Description("Tasks with wait time in [4194304, 8388608) ns")
    long wait15;

    @Label("Wait 8.39ms-16.8ms")
    @Description("Tasks with wait time in [8388608, 16777216) ns")
    long wait16;

    @Label("Wait 16.8ms-33.6ms")
    @Description("Tasks with wait time in [16777216, 33554432) ns")
    long wait17;

    @Label("Wait 33.6ms-67.1ms")
    @Description("Tasks with wait time in [33554432, 67108864) ns")
    long wait18;

    @Label("Wait 67.1ms-134ms")
    @Description("Tasks with wait time in [67108864, 134217728) ns")
    long wait19;

    @Label("Wait 134ms-268ms")
    @Description("Tasks with wait time in [134217728, 268435456) ns")
    long wait20;

    @Label("Wait 268ms-537ms")
    @Description("Tasks with wait time in [268435456, 536870912) ns")
    long wait21;

    @Label("Wait 537ms-1.07s")
    @Description("Tasks with wait time in [536870912, 1073741824) ns")
    long wait22;

    @Label("Wait 1.07s-2.15s")
    @Description("Tasks with wait time in [1073741824, 2147483648) ns")
    long wait23;

    @Label("Wait 2.15s-4.29s")
    @Description("Tasks with wait time in [2147483648, 4294967296) ns")
    long wait24;

    @Label("Wait 4.29s-8.59s")
    @Description("Tasks with wait time in [4294967296, 8589934592) ns")
    long wait25;

    @Label("Wait 8.59s-17.2s")
    @Description("Tasks with wait time in [8589934592, 17179869184) ns")
    long wait26;

    @Label("Wait 17.2s-34.4s")
    @Description("Tasks with wait time in [17179869184, 34359738368) ns")
    long wait27;

    @Label("Wait 34.4s-68.7s")
    @Description("Tasks with wait time in [34359738368, 68719476736) ns")
    long wait28;

    @Label("Wait 68.7s-137s")
    @Description("Tasks with wait time in [68719476736, 137438953472) ns")
    long wait29;

    @Label("Wait 137s-275s")
    @Description("Tasks with wait time in [137438953472, 274877906944) ns")
    long wait30;

    @Label("Wait >= 275s")
    @Description("Tasks with wait time in [274877906944, unbounded) ns")
    long wait31;

    /** Copies the wall, CPU and wait histograms, laid out back to back in {@code h} (32 buckets each). */
    void setBuckets(long[] h) {
        wall0 = h[0];
        wall1 = h[1];
        wall2 = h[2];
        wall3 = h[3];
        wall4 = h[4];
        wall5 = h[5];
        wall6 = h[6];
        wall7 = h[7];
        wall8 = h[8];
        wall9 = h[9];
        wall10 = h[10];
        wall11 = h[11];
        wall12 = h[12];
        wall13 = h[13];
        wall14 = h[14];
        wall15 = h[15];
        wall16 = h[16];
        wall17 = h[17];
        wall18 = h[18];
        wall19 = h[19];
        wall20 = h[20];
        wall21 = h[21];
        wall22 = h[22];
        wall23 = h[23];
        wall24 = h[24];
        wall25 = h[25];
        wall26 = h[26];
        wall27 = h[27];
        wall28 = h[28];
        wall29 = h[29];
        wall30 = h[30];
        wall31 = h[31];
        cpu0 = h[32];
        cpu1 = h[33];
        cpu2 = h[34];
        cpu3 = h[35];
        cpu4 = h[36];
        cpu5 = h[37];
        cpu6 = h[38];
        cpu7 = h[39];
        cpu8 = h[40];
        cpu9 = h[41];
        cpu10 = h[42];
        cpu11 = h[43];
        cpu12 = h[44];
        cpu13 = h[45];
        cpu14 = h[46];
        cpu15 = h[47];
        cpu16 = h[48];
        cpu17 = h[49];
        cpu18 = h[50];
        cpu19 = h[51];
        cpu20 = h[52];
        cpu21 = h[53];
        cpu22 = h[54];
        cpu23 = h[55];
        cpu24 = h[56];
        cpu25 = h[57];
        cpu26 = h[58];
        cpu27 = h[59];
        cpu28 = h[60];
        cpu29 = h[61];
        cpu30 = h[62];
        cpu31 = h[63];
        wait0 = h[64];
        wait1 = h[65];
        wait2 = h[66];
        wait3 = h[67];
        wait4 = h[68];
        wait5 = h[69];
        wait6 = h[70];
        wait7 = h[71];
        wait8 = h[72];
        wait9 = h[73];
        wait10 = h[74];
        wait11 = h[75];
        wait12 = h[76];
        wait13 = h[77];
        wait14 = h[78];
        wait15 = h[79];
        wait16 = h[80];
        wait17 = h[81];
        wait18 = h[82];
        wait19 = h[83];
        wait20 = h[84];
        wait21 = h[85];
        wait22 = h[86];
        wait23 = h[87];
        wait24 = h[88];
        wait25 = h[89];
        wait26 = h[90];
        wait27 = h[91];
        wait28 = h[92];
        wait29 = h[93];
        wait30 = h[94];
        wait31 = h[95];
    }
}
