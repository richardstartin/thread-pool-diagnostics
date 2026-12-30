package threadpool.diagnostics.it;

import java.util.List;
import java.util.Locale;

import threadpool.diagnostics.analysis.PoolAnalysis;
import threadpool.diagnostics.analysis.Units;
import threadpool.diagnostics.cpu.CpuClock;
import threadpool.diagnostics.stats.PoolSnapshot;

/** Human-readable report. */
/** Renders analyses as text, for test output only: the agent itself reports through JFR. */
public final class TextReport {

    private TextReport() {}

    public static String render(String title, List<PoolAnalysis> analyses) {
        StringBuilder sb = new StringBuilder();
        sb.append("==== thread-pool-diagnostics: ").append(title).append(" ====\n");
        sb.append("cpus=").append(Runtime.getRuntime().availableProcessors())
                .append(", cpu clock: ").append(CpuClock.describe()).append('\n');
        if (analyses.isEmpty()) {
            sb.append("no ThreadPoolExecutor ran tracked tasks\n");
        }
        for (PoolAnalysis a : analyses) {
            render(sb, a);
        }
        return sb.toString();
    }

    static void render(StringBuilder sb, PoolAnalysis a) {
        sb.append('\n').append("pool ").append(a.pool()).append(" (").append(a.poolClass()).append(")\n");
        PoolSnapshot.Config c = a.config();
        if (c != null) {
            sb.append(String.format(Locale.ROOT, "  config   core=%d max=%d current=%d largest=%d active=%d queue=%s(%s, %d queued)%n",
                    c.corePoolSize(), c.maximumPoolSize(), c.poolSize(), c.largestPoolSize(), c.activeCount(),
                    simpleName(c.queueClass()), c.queueCapacity() < 0 ? "unbounded" : "capacity " + c.queueCapacity(),
                    c.queueSize()));
        }
        sb.append(String.format(Locale.ROOT, "  tasks    window=%.1fs arrived~%d (%s/s) completed~%d (%s/s, %d sampled) busy=%s%n",
                a.windowSeconds(), a.arrivals(), Units.decimal(a.arrivalRate()), a.completed(),
                Units.decimal(a.throughput()), a.samples(), Units.percent(a.busyFraction())));
        line(sb, "run", a.wall());
        line(sb, "cpu", a.cpu());
        line(sb, "wait", a.queueWait());
        sb.append(String.format(Locale.ROOT, "  queue    length at submit mean=%s max=%d; head-of-line blocked=%s%n",
                Units.decimal(a.meanQueueLength()), a.maxQueueLength(), Units.percent(a.headOfLineFraction())));
        if (!Double.isNaN(a.blockingRatio())) {
            sb.append(String.format(Locale.ROOT,
                    "  sizing   W/C=%s (off cpu %s, on cpu %s) ideal=%s threads, demand=%s threads, %s cores%n",
                    Units.decimal(a.blockingRatio()), Units.percent(a.blockingFraction()),
                    Units.percent(1 - a.blockingFraction()),
                    a.idealThreads(), Units.decimal(a.demandThreads()), Units.decimal(a.cpuDemandCores())));
        }
        sb.append("  => ").append(a.verdict()).append(": ").append(a.summary()).append('\n');
        if (a.recommendedThreads() != null) {
            sb.append(String.format(Locale.ROOT, "     recommended threads=%s cores=%s%n",
                    a.recommendedThreads(), a.recommendedCores()));
        }
        for (String f : a.findings()) {
            sb.append("   - ").append(f).append('\n');
        }
    }

    private static void line(StringBuilder sb, String label, PoolAnalysis.TimeStats t) {
        if (t.count() == 0) {
            sb.append(String.format(Locale.ROOT, "  %-8s n/a%n", label));
            return;
        }
        sb.append(String.format(Locale.ROOT, "  %-8s mean=%s p50=%s p90=%s p99=%s max=%s%n", label,
                Units.duration(t.mean()), Units.duration(t.p50()), Units.duration(t.p90()), Units.duration(t.p99()),
                Units.duration(t.max())));
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }
}
