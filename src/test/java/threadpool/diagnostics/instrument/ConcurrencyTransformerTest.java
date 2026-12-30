package threadpool.diagnostics.instrument;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;

/** Transforms the running JDK's classes and inspects the result (the agent itself is tested end to end elsewhere). */
class ConcurrencyTransformerTest {

    @Test
    void futureTask() throws IOException {
        byte[] out = ConcurrencyTransformer.transformFutureTask(jdkClass("java/util/concurrent/FutureTask"));
        Summary s = summarize(out);
        assertTrue(s.interfaces.contains(ConcurrencyTransformer.TRACKED_TASK));
        assertTrue(s.fields.containsAll(List.of("tpd$pool:Ljava/lang/Object;", "tpd$submitNanos:J", "tpd$queueLength:I")));
        assertTrue(s.methods.containsAll(List.of("tpd$onSubmit(Ljava/lang/Object;JI)V", "tpd$pool()Ljava/lang/Object;",
                "tpd$submitNanos()J", "tpd$queueLength()I", "tpd$callable()Ljava/lang/Object;")));
        assertEquals(List.of("java/util/concurrent/Callable.call"), s.callsInRun, "FutureTask.run() is not modified");
        verify(out);
    }

    @Test
    void threadPoolExecutor() throws IOException {
        byte[] out = ConcurrencyTransformer.transformExecutor(jdkClass("java/util/concurrent/ThreadPoolExecutor"));
        Summary s = summarize(out);
        assertTrue(s.interfaces.contains(ConcurrencyTransformer.TRACKED_EXECUTOR));
        assertTrue(s.fields.contains("tpd$stats:Ljava/lang/Object;"));
        assertTrue(s.volatileStats);
        assertEquals(ConcurrencyTransformer.HOOKS + ".onExecute", s.firstCallInExecute);
        assertEquals(ConcurrencyTransformer.HOOKS + ".onWorkerExit", s.firstCallIn.get("processWorkerExit"));
        assertEquals(List.of(ConcurrencyTransformer.HOOKS + ".run"), s.runCallsIn.get("runWorker"),
                "the task's run() in runWorker goes through Hooks.run");
        verify(out);
    }

    @Test
    void worker() throws IOException {
        byte[] out = ConcurrencyTransformer.transformWorker(jdkClass("java/util/concurrent/ThreadPoolExecutor$Worker"));
        Summary s = summarize(out);
        assertEquals(ConcurrencyTransformer.HOOKS + ".onWorkerStart", s.firstCallIn.get("run"));
        assertTrue(s.fields.contains("tpd$worker:" + ConcurrencyTransformer.WORKER_STATS_DESC));
        verify(out);
    }

    @Test
    void runnableAdapter() throws IOException {
        byte[] out = ConcurrencyTransformer.transformAdapter(jdkClass("java/util/concurrent/Executors$RunnableAdapter"));
        Summary s = summarize(out);
        assertTrue(s.interfaces.contains(ConcurrencyTransformer.TRACKED_ADAPTER));
        assertTrue(s.methods.contains("tpd$task()Ljava/lang/Object;"));
        verify(out);
    }

    @Test
    void addInterface() {
        assertArrayEquals(new String[] {"a", "b"}, ConcurrencyTransformer.addInterface(new String[] {"a"}, "b"));
        assertArrayEquals(new String[] {"b"}, ConcurrencyTransformer.addInterface(null, "b"));
    }

    private static void verify(byte[] bytes) {
        // structural verification without loading referenced classes
        CheckClassAdapter.verify(new ClassReader(bytes), false, new java.io.PrintWriter(System.err));
    }

    private static byte[] jdkClass(String name) throws IOException {
        try (InputStream in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
            return in.readAllBytes();
        }
    }

    static final class Summary {
        final List<String> interfaces = new ArrayList<>();
        final List<String> fields = new ArrayList<>();
        final List<String> methods = new ArrayList<>();
        final List<String> callsInRun = new ArrayList<>();
        String firstCallInExecute;
        final java.util.Map<String, String> firstCallIn = new java.util.HashMap<>();
        boolean volatileStats;
        /** Calls to a method named run, or to Hooks, per method. */
        final java.util.Map<String, List<String>> runCallsIn = new java.util.HashMap<>();
    }

    private static Summary summarize(byte[] bytes) {
        Summary s = new Summary();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visit(int v, int a, String n, String sig, String sup, String[] itfs) {
                s.interfaces.addAll(List.of(itfs));
            }

            @Override
            public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
                s.fields.add(name + ":" + desc);
                if (name.equals("tpd$stats")) {
                    s.volatileStats = Modifier.isVolatile(access);
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exc) {
                s.methods.add(name + desc);
                boolean run = name.equals("run") && desc.equals("()V");
                boolean execute = name.equals("execute") && desc.equals("(Ljava/lang/Runnable;)V");
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int op, String owner, String mname, String mdesc, boolean itf) {
                        s.firstCallIn.putIfAbsent(name, owner + "." + mname);
                        if (mname.equals("run") || owner.equals(ConcurrencyTransformer.HOOKS)) {
                            s.runCallsIn.computeIfAbsent(name, k -> new ArrayList<>()).add(owner + "." + mname);
                        }
                        if (run && (owner.equals(ConcurrencyTransformer.HOOKS) || mname.equals("call"))) {
                            s.callsInRun.add(owner + "." + mname);
                        }
                        if (execute && s.firstCallInExecute == null) {
                            s.firstCallInExecute = owner + "." + mname;
                        }
                    }
                };
            }
        }, 0);
        return s;
    }
}
