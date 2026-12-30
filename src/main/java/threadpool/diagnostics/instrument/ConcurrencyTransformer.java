package threadpool.diagnostics.instrument;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Arrays;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import threadpool.diagnostics.agent.Log;

/**
 * Load-time weaving of {@code java.util.concurrent}:
 *
 * <ul>
 *   <li>{@code FutureTask} implements {@code TrackedTask} and gets three fields: the pool's statistics,
 *       the submission timestamp and the queue length at submission. These travel with the task from
 *       the submitting thread to the worker.
 *   <li>{@code FutureTask.tpd$callable()} returns its {@code callable} field, and
 *       {@code Executors$RunnableAdapter} implements {@code TrackedAdapter}, whose {@code tpd$task()}
 *       returns the wrapped Runnable: together they name the class of what a task actually runs.
 *   <li>{@code ThreadPoolExecutor} implements {@code TrackedExecutor} with a field for its statistics,
 *       and {@code execute(Runnable)} calls {@code Hooks.onExecute} on entry, before the task is queued.
 *   <li>{@code ThreadPoolExecutor$Worker} gets a field {@code tpd$worker} holding its
 *       {@code WorkerStats}. {@code Worker.run()} sets it on entry, on the worker thread, to
 *       {@code Hooks.onWorkerStart(this.thread, this.this$0)}, which arms the native CPU timer.
 *   <li>{@code ThreadPoolExecutor.runWorker(Worker w)}: the single {@code task.run()} becomes
 *       {@code Hooks.run(task, w.tpd$worker)}, which decides whether to measure the task.
 *   <li>{@code processWorkerExit(Worker w, boolean)} calls {@code Hooks.onWorkerExit(w.tpd$worker)} on
 *       entry, on the exiting worker, which disarms its timer.
 * </ul>
 *
 * <p>Only ClassWriter.COMPUTE_MAXS is used: the injected code has no branches, so the existing stack
 * map frames remain valid and no class loading is needed to compute frames.
 */
public final class ConcurrencyTransformer implements ClassFileTransformer {

    public static final String FUTURE_TASK_NAME = "java.util.concurrent.FutureTask";
    public static final String EXECUTOR_NAME = "java.util.concurrent.ThreadPoolExecutor";
    public static final String WORKER_NAME = "java.util.concurrent.ThreadPoolExecutor$Worker";
    public static final String ADAPTER_NAME = "java.util.concurrent.Executors$RunnableAdapter";

    static final String FUTURE_TASK = "java/util/concurrent/FutureTask";
    static final String EXECUTOR = "java/util/concurrent/ThreadPoolExecutor";
    static final String WORKER = "java/util/concurrent/ThreadPoolExecutor$Worker";
    static final String ADAPTER = "java/util/concurrent/Executors$RunnableAdapter";
    static final String TRACKED_ADAPTER = "threadpool/diagnostics/bootstrap/TrackedAdapter";
    static final String PROCESS_WORKER_EXIT_DESC = "(L" + WORKER + ";Z)V";
    static final String RUN_WORKER_DESC = "(L" + WORKER + ";)V";
    static final String WORKER_STATS = "threadpool/diagnostics/stats/WorkerStats";
    static final String WORKER_STATS_DESC = "L" + WORKER_STATS + ";";
    static final String WORKER_FIELD = "tpd$worker";
    static final String TRACKED_TASK = "threadpool/diagnostics/bootstrap/TrackedTask";
    static final String TRACKED_EXECUTOR = "threadpool/diagnostics/bootstrap/TrackedExecutor";
    static final String HOOKS = "threadpool/diagnostics/bootstrap/Hooks";

    static final String POOL_FIELD = "tpd$pool";
    static final String SUBMIT_FIELD = "tpd$submitNanos";
    static final String QUEUE_FIELD = "tpd$queueLength";
    static final String STATS_FIELD = "tpd$stats";

    private volatile boolean futureTaskInstrumented;
    private volatile boolean executorInstrumented;
    private volatile boolean workerInstrumented;
    private volatile boolean adapterInstrumented;

    public boolean adapterInstrumented() {
        return adapterInstrumented;
    }

    public boolean futureTaskInstrumented() {
        return futureTaskInstrumented;
    }

    public boolean executorInstrumented() {
        return executorInstrumented;
    }

    public boolean workerInstrumented() {
        return workerInstrumented;
    }

    @Override
    public byte[] transform(Module module, ClassLoader loader, String className, Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (loader != null || classBeingRedefined != null || className == null) {
            return null;
        }
        try {
            if (FUTURE_TASK.equals(className)) {
                byte[] bytes = transformFutureTask(classfileBuffer);
                futureTaskInstrumented = true;
                return bytes;
            }
            if (EXECUTOR.equals(className)) {
                byte[] bytes = transformExecutor(classfileBuffer);
                executorInstrumented = true;
                return bytes;
            }
            if (ADAPTER.equals(className)) {
                byte[] bytes = transformAdapter(classfileBuffer);
                adapterInstrumented = true;
                return bytes;
            }
            if (WORKER.equals(className)) {
                byte[] bytes = transformWorker(classfileBuffer);
                workerInstrumented = true;
                return bytes;
            }
        } catch (Throwable t) {
            Log.warn("failed to instrument " + className + ", thread pools will not be tracked", t);
        }
        return null;
    }

    static byte[] transformFutureTask(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        FutureTaskVisitor visitor = new FutureTaskVisitor(writer);
        reader.accept(visitor, 0);
        if (!visitor.hasCallable) {
            throw new IllegalStateException("FutureTask has no callable field");
        }
        return writer.toByteArray();
    }

    static byte[] transformAdapter(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        AdapterVisitor visitor = new AdapterVisitor(writer);
        reader.accept(visitor, 0);
        if (!visitor.hasTask) {
            throw new IllegalStateException("Executors$RunnableAdapter has no task field");
        }
        return writer.toByteArray();
    }

    static byte[] transformExecutor(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        ExecutorVisitor visitor = new ExecutorVisitor(writer);
        reader.accept(visitor, 0);
        if (!visitor.hookedExecute) {
            throw new IllegalStateException("ThreadPoolExecutor.execute(Runnable) not found");
        }
        if (!visitor.hookedWorkerExit) {
            throw new IllegalStateException("ThreadPoolExecutor.processWorkerExit(Worker, boolean) not found");
        }
        if (visitor.replacedRuns != 1) {
            throw new IllegalStateException("expected exactly one Runnable.run() in ThreadPoolExecutor.runWorker,"
                    + " found " + visitor.replacedRuns);
        }
        return writer.toByteArray();
    }

    static byte[] transformWorker(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        WorkerVisitor visitor = new WorkerVisitor(writer);
        reader.accept(visitor, 0);
        if (!visitor.hookedRun) {
            throw new IllegalStateException("ThreadPoolExecutor$Worker.run() not found");
        }
        if (!visitor.hasThread || !visitor.hasOuter) {
            throw new IllegalStateException("ThreadPoolExecutor$Worker has no thread or this$0 field");
        }
        return writer.toByteArray();
    }

    private static final class WorkerVisitor extends ClassVisitor {
        boolean hookedRun;
        boolean hasThread;
        boolean hasOuter;

        WorkerVisitor(ClassVisitor cv) {
            super(Opcodes.ASM9, cv);
        }

        @Override
        public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature,
                Object value) {
            hasThread |= "thread".equals(name) && "Ljava/lang/Thread;".equals(descriptor);
            hasOuter |= "this$0".equals(name) && ("L" + EXECUTOR + ";").equals(descriptor);
            return super.visitField(access, name, descriptor, signature, value);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
            if (!"run".equals(name) || !"()V".equals(descriptor)) {
                return mv;
            }
            hookedRun = true;
            return new MethodVisitor(Opcodes.ASM9, mv) {
                @Override
                public void visitCode() {
                    super.visitCode();
                    // this.tpd$worker = Hooks.onWorkerStart(this.thread, this.this$0)
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                    super.visitFieldInsn(Opcodes.GETFIELD, WORKER, "thread", "Ljava/lang/Thread;");
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                    super.visitFieldInsn(Opcodes.GETFIELD, WORKER, "this$0", "L" + EXECUTOR + ";");
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS, "onWorkerStart",
                            "(Ljava/lang/Thread;L" + EXECUTOR + ";)" + WORKER_STATS_DESC, false);
                    super.visitFieldInsn(Opcodes.PUTFIELD, WORKER, WORKER_FIELD, WORKER_STATS_DESC);
                }
            };
        }

        @Override
        public void visitEnd() {
            // package-private so ThreadPoolExecutor can read it; written only by the worker thread
            cv.visitField(Opcodes.ACC_TRANSIENT | Opcodes.ACC_SYNTHETIC, WORKER_FIELD, WORKER_STATS_DESC, null, null)
                    .visitEnd();
            super.visitEnd();
        }
    }

    static String[] addInterface(String[] interfaces, String added) {
        String[] result = interfaces == null ? new String[1] : Arrays.copyOf(interfaces, interfaces.length + 1);
        result[result.length - 1] = added;
        return result;
    }

    private static final class AdapterVisitor extends ClassVisitor {
        boolean hasTask;

        AdapterVisitor(ClassVisitor cv) {
            super(Opcodes.ASM9, cv);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                String[] interfaces) {
            super.visit(version, access, name, signature, superName, addInterface(interfaces, TRACKED_ADAPTER));
        }

        @Override
        public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature,
                Object value) {
            hasTask |= "task".equals(name) && "Ljava/lang/Runnable;".equals(descriptor);
            return super.visitField(access, name, descriptor, signature, value);
        }

        @Override
        public void visitEnd() {
            getter(cv, ADAPTER, "tpd$task", "task", "Ljava/lang/Runnable;", "Ljava/lang/Object;", Opcodes.ARETURN);
            super.visitEnd();
        }
    }

    private static final class FutureTaskVisitor extends ClassVisitor {
        boolean hasCallable;

        FutureTaskVisitor(ClassVisitor cv) {
            super(Opcodes.ASM9, cv);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                String[] interfaces) {
            super.visit(version, access, name, signature, superName, addInterface(interfaces, TRACKED_TASK));
        }

        @Override
        public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature,
                Object value) {
            hasCallable |= "callable".equals(name) && "Ljava/util/concurrent/Callable;".equals(descriptor);
            return super.visitField(access, name, descriptor, signature, value);
        }

        @Override
        public void visitEnd() {
            int fieldAccess = Opcodes.ACC_PRIVATE | Opcodes.ACC_TRANSIENT | Opcodes.ACC_SYNTHETIC;
            cv.visitField(fieldAccess, POOL_FIELD, "Ljava/lang/Object;", null, null).visitEnd();
            cv.visitField(fieldAccess, SUBMIT_FIELD, "J", null, null).visitEnd();
            cv.visitField(fieldAccess, QUEUE_FIELD, "I", null, null).visitEnd();

            MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC,
                    "tpd$onSubmit", "(Ljava/lang/Object;JI)V", null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitFieldInsn(Opcodes.PUTFIELD, FUTURE_TASK, POOL_FIELD, "Ljava/lang/Object;");
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.LLOAD, 2);
            mv.visitFieldInsn(Opcodes.PUTFIELD, FUTURE_TASK, SUBMIT_FIELD, "J");
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ILOAD, 4);
            mv.visitFieldInsn(Opcodes.PUTFIELD, FUTURE_TASK, QUEUE_FIELD, "I");
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();

            getter(cv, FUTURE_TASK, "tpd$pool", POOL_FIELD, "Ljava/lang/Object;", Opcodes.ARETURN);
            getter(cv, FUTURE_TASK, "tpd$submitNanos", SUBMIT_FIELD, "J", Opcodes.LRETURN);
            getter(cv, FUTURE_TASK, "tpd$queueLength", QUEUE_FIELD, "I", Opcodes.IRETURN);
            getter(cv, FUTURE_TASK, "tpd$callable", "callable", "Ljava/util/concurrent/Callable;", "Ljava/lang/Object;",
                    Opcodes.ARETURN);
            super.visitEnd();
        }
    }

    private static final class ExecutorVisitor extends ClassVisitor {
        boolean hookedExecute;
        boolean hookedWorkerExit;
        int replacedRuns;

        ExecutorVisitor(ClassVisitor cv) {
            super(Opcodes.ASM9, cv);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                String[] interfaces) {
            super.visit(version, access, name, signature, superName, addInterface(interfaces, TRACKED_EXECUTOR));
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
            if ("processWorkerExit".equals(name) && PROCESS_WORKER_EXIT_DESC.equals(descriptor)) {
                hookedWorkerExit = true;
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        // Hooks.onWorkerExit(w.tpd$worker)
                        super.visitVarInsn(Opcodes.ALOAD, 1);
                        super.visitFieldInsn(Opcodes.GETFIELD, WORKER, WORKER_FIELD, WORKER_STATS_DESC);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS, "onWorkerExit",
                                "(" + WORKER_STATS_DESC + ")V", false);
                    }
                };
            }
            if ("runWorker".equals(name) && RUN_WORKER_DESC.equals(descriptor)) {
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String mname, String mdesc, boolean itf) {
                        if (opcode == Opcodes.INVOKEINTERFACE && "java/lang/Runnable".equals(owner)
                                && "run".equals(mname) && "()V".equals(mdesc)) {
                            // stack: task -> task, w.tpd$worker -> Hooks.run(task, w.tpd$worker)
                            super.visitVarInsn(Opcodes.ALOAD, 1);
                            super.visitFieldInsn(Opcodes.GETFIELD, WORKER, WORKER_FIELD, WORKER_STATS_DESC);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS, "run",
                                    "(Ljava/lang/Runnable;" + WORKER_STATS_DESC + ")V", false);
                            replacedRuns++;
                        } else {
                            super.visitMethodInsn(opcode, owner, mname, mdesc, itf);
                        }
                    }
                };
            }
            if (!"execute".equals(name) || !"(Ljava/lang/Runnable;)V".equals(descriptor)) {
                return mv;
            }
            hookedExecute = true;
            return new MethodVisitor(Opcodes.ASM9, mv) {
                @Override
                public void visitCode() {
                    super.visitCode();
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                    super.visitVarInsn(Opcodes.ALOAD, 1);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS, "onExecute",
                            "(Ljava/lang/Object;Ljava/lang/Object;)V", false);
                }
            };
        }

        @Override
        public void visitEnd() {
            cv.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_VOLATILE | Opcodes.ACC_TRANSIENT | Opcodes.ACC_SYNTHETIC,
                    STATS_FIELD, "Ljava/lang/Object;", null, null).visitEnd();
            getter(cv, EXECUTOR, "tpd$stats", STATS_FIELD, "Ljava/lang/Object;", Opcodes.ARETURN);

            MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC,
                    "tpd$setStats", "(Ljava/lang/Object;)V", null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitFieldInsn(Opcodes.PUTFIELD, EXECUTOR, STATS_FIELD, "Ljava/lang/Object;");
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            super.visitEnd();
        }
    }

    private static void getter(ClassVisitor cv, String owner, String method, String field, String type, int ret) {
        getter(cv, owner, method, field, type, type, ret);
    }

    /** A getter returning field {@code field} of type {@code fieldType} as {@code returnType}. */
    private static void getter(ClassVisitor cv, String owner, String method, String field, String fieldType,
            String returnType, int ret) {
        MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC,
                method, "()" + returnType, null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, field, fieldType);
        mv.visitInsn(ret);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }
}
