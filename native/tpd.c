/*
 * thread-pool-diagnostics native CPU clock.
 *
 * Only ThreadPoolExecutor worker threads are signalled. When a worker starts
 * running (ThreadPoolExecutor$Worker.run), Java calls register0() on that
 * thread, which arms a POSIX CPU timer (CLOCK_THREAD_CPUTIME_ID) that delivers
 * a real-time signal to that very thread (SIGEV_THREAD_ID) each time it has
 * consumed `interval` nanoseconds of CPU. The signal handler adds
 * interval * (1 + overrun) to a per-thread 64-bit gauge. The gauge lives in a
 * small native slot returned to Java once, as a direct ByteBuffer; from then
 * on Java reads the gauge with a plain memory load - no JNI transition, no
 * syscall. When the worker exits (ThreadPoolExecutor.processWorkerExit), Java
 * calls unregister0(buffer) on the same thread, which disarms the timer.
 *
 * The slot pointer travels in the timer's sigev_value, so the handler needs
 * neither TLS nor any lookup: it is a couple of instructions and is
 * async-signal-safe.
 *
 * All timer operations use raw syscalls so the library behaves identically on
 * glibc and musl and needs no librt.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/syscall.h>

#include <jni.h>

#ifndef SIGEV_THREAD_ID
#define SIGEV_THREAD_ID 4
#endif

#define TPD_MAGIC 0x746864706f6f6c31ULL /* "thdpool1" */
#define TPD_SLOT_JAVA_BYTES 24

/* Status codes reported to Java; keep in sync with CpuClock. */
#define TPD_OK 0
#define TPD_ERR_SIGNAL_IN_USE 1
#define TPD_ERR_SIGACTION 2
#define TPD_ERR_JAVA 3

/*
 * Layout shared with Java (threadpool.diagnostics.cpu.ThreadState):
 *   offset  0: int64 cpu_ns   - CPU time consumed by the thread, quantized to interval
 *   offset  8: int32 tid      - kernel thread id
 *   offset 12: int32 timer_id - kernel timer id, -1 once disarmed
 *   offset 16: int64 interval_ns
 */
typedef struct tpd_slot {
  volatile int64_t cpu_ns;
  int32_t tid;
  int32_t timer_id;
  int64_t interval_ns;
  uint64_t magic;
  struct tpd_slot *next_free;
} tpd_slot;

/* Mirror of the kernel's struct sigevent (64 bytes on LP64). */
struct tpd_ksigevent {
  union sigval value;
  int signo;
  int notify;
  int tid;
  int pad[11];
};

/* Mirror of the kernel's struct itimerspec (LP64). */
struct tpd_kitimerspec {
  struct timespec interval;
  struct timespec value;
};

static jclass g_cpu_clock;          /* global ref to threadpool.diagnostics.cpu.CpuClock */
static int g_signo;
static int64_t g_interval_ns;

/* Slots are never returned to the OS: a late signal can only ever touch a valid slot. */
static tpd_slot *volatile g_free_list;
static volatile int g_free_lock;

static void lock_free_list(void) {
  while (__atomic_exchange_n(&g_free_lock, 1, __ATOMIC_ACQUIRE)) {
    while (__atomic_load_n(&g_free_lock, __ATOMIC_RELAXED)) {
#if defined(__x86_64__)
      __asm__ __volatile__("pause");
#elif defined(__aarch64__)
      __asm__ __volatile__("yield");
#endif
    }
  }
}

static void unlock_free_list(void) { __atomic_store_n(&g_free_lock, 0, __ATOMIC_RELEASE); }

static tpd_slot *slot_alloc(void) {
  tpd_slot *s;
  lock_free_list();
  s = g_free_list;
  if (s != NULL) {
    g_free_list = s->next_free;
  }
  unlock_free_list();
  if (s == NULL) {
    s = (tpd_slot *)calloc(1, sizeof(tpd_slot));
    if (s == NULL) {
      return NULL;
    }
  }
  s->next_free = NULL;
  s->timer_id = -1;
  s->interval_ns = g_interval_ns;
  __atomic_store_n(&s->cpu_ns, 0, __ATOMIC_RELAXED);
  s->magic = TPD_MAGIC;
  return s;
}

static void slot_free(tpd_slot *s) {
  lock_free_list();
  s->next_free = g_free_list;
  g_free_list = s;
  unlock_free_list();
}

static void on_cpu_tick(int signo, siginfo_t *si, void *ucontext) {
  tpd_slot *s;
  int overrun;
  (void)signo;
  (void)ucontext;
  if (si == NULL || si->si_code != SI_TIMER) {
    return;
  }
  s = (tpd_slot *)si->si_value.sival_ptr;
  if (s == NULL || s->magic != TPD_MAGIC) {
    return;
  }
  /* The kernel coalesces expirations that happen within one tick into one signal. */
  overrun = si->si_overrun;
  if (overrun < 0) {
    overrun = 0;
  }
  __atomic_fetch_add(&s->cpu_ns, s->interval_ns * (int64_t)(1 + overrun), __ATOMIC_RELAXED);
}

static void set_signal_blocked(int blocked) {
  sigset_t set;
  sigemptyset(&set);
  sigaddset(&set, g_signo);
  /* sigprocmask is per-thread on Linux and avoids versioned libpthread symbols. */
  sigprocmask(blocked ? SIG_BLOCK : SIG_UNBLOCK, &set, NULL);
}

static tpd_slot *arm_current_thread(void) {
  struct tpd_ksigevent sev;
  struct tpd_kitimerspec its;
  int timer_id = -1;
  tpd_slot *s = slot_alloc();
  if (s == NULL) {
    return NULL;
  }
  s->tid = (int32_t)syscall(SYS_gettid);

  memset(&sev, 0, sizeof(sev));
  sev.value.sival_ptr = s;
  sev.signo = g_signo;
  sev.notify = SIGEV_THREAD_ID;
  sev.tid = s->tid;
  if (syscall(SYS_timer_create, CLOCK_THREAD_CPUTIME_ID, &sev, &timer_id) != 0) {
    slot_free(s);
    return NULL;
  }
  s->timer_id = timer_id;

  its.interval.tv_sec = (time_t)(g_interval_ns / 1000000000LL);
  its.interval.tv_nsec = (long)(g_interval_ns % 1000000000LL);
  its.value = its.interval;
  set_signal_blocked(0);
  if (syscall(SYS_timer_settime, timer_id, 0, &its, NULL) != 0) {
    syscall(SYS_timer_delete, timer_id);
    slot_free(s);
    return NULL;
  }
  return s;
}

/* Must run on the slot's own thread; a slot is disarmed at most once. */
static void disarm(tpd_slot *s) {
  if (s->timer_id < 0) {
    return;
  }
  /* Block first: a queued tick stays pending and dies with the thread. */
  set_signal_blocked(1);
  syscall(SYS_timer_delete, s->timer_id);
  s->timer_id = -1;
  slot_free(s);
}

/*
 * CpuClock.register0(): arms the calling thread's CPU timer and returns a direct
 * buffer over its slot, or null if the timer could not be created.
 */
static jobject JNICALL native_register(JNIEnv *env, jclass cls) {
  jobject buffer;
  tpd_slot *s;
  (void)cls;
  s = arm_current_thread();
  if (s == NULL) {
    return NULL;
  }
  buffer = (*env)->NewDirectByteBuffer(env, s, TPD_SLOT_JAVA_BYTES);
  if (buffer == NULL) {
    (*env)->ExceptionClear(env);
    disarm(s);
    return NULL;
  }
  return buffer;
}

/*
 * CpuClock.unregister0(buffer): disarms the calling thread's CPU timer. Ignored
 * unless the buffer is a live slot owned by the calling thread.
 */
static void JNICALL native_unregister(JNIEnv *env, jclass cls, jobject buffer) {
  tpd_slot *s;
  (void)cls;
  if (buffer == NULL) {
    return;
  }
  s = (tpd_slot *)(*env)->GetDirectBufferAddress(env, buffer);
  if (s == NULL || s->magic != TPD_MAGIC || s->timer_id < 0 || s->tid != (int32_t)syscall(SYS_gettid)) {
    return;
  }
  disarm(s);
}

static JNINativeMethod g_natives[] = {
  {(char *)"register0", (char *)"()Ljava/nio/ByteBuffer;", (void *)&native_register},
  {(char *)"unregister0", (char *)"(Ljava/nio/ByteBuffer;)V", (void *)&native_unregister},
};

static jint report(JNIEnv *env, jint status, const char *message) {
  jmethodID cb = (*env)->GetStaticMethodID(env, g_cpu_clock, "nativeInitialized", "(IIJLjava/lang/String;)V");
  if (cb != NULL) {
    jstring msg = (*env)->NewStringUTF(env, message);
    (*env)->CallStaticVoidMethod(env, g_cpu_clock, cb, status, (jint)g_signo, (jlong)g_interval_ns, msg);
  }
  if ((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionClear(env);
  }
  return JNI_VERSION_1_8;
}

static int install_handler(void) {
  struct sigaction old;
  struct sigaction sa;
  if (sigaction(g_signo, NULL, &old) != 0) {
    return TPD_ERR_SIGACTION;
  }
  if ((old.sa_flags & SA_SIGINFO) ? old.sa_sigaction != NULL
                                  : (old.sa_handler != SIG_DFL && old.sa_handler != SIG_IGN)) {
    return TPD_ERR_SIGNAL_IN_USE;
  }
  memset(&sa, 0, sizeof(sa));
  sa.sa_sigaction = on_cpu_tick;
  sa.sa_flags = SA_SIGINFO | SA_RESTART;
  sigemptyset(&sa.sa_mask);
  if (sigaction(g_signo, &sa, NULL) != 0) {
    return TPD_ERR_SIGACTION;
  }
  return TPD_OK;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
  JNIEnv *env = NULL;
  jclass cls;
  jmethodID config;
  int rc;
  (void)reserved;

  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_8) != JNI_OK) {
    return JNI_VERSION_1_8;
  }
  cls = (*env)->FindClass(env, "threadpool/diagnostics/cpu/CpuClock");
  if (cls == NULL) {
    (*env)->ExceptionClear(env);
    return JNI_VERSION_1_8;
  }
  g_cpu_clock = (jclass)(*env)->NewGlobalRef(env, cls);
  if ((*env)->RegisterNatives(env, g_cpu_clock, g_natives, (jint)(sizeof(g_natives) / sizeof(g_natives[0]))) != JNI_OK) {
    (*env)->ExceptionClear(env);
    return report(env, TPD_ERR_JAVA, "failed to bind CpuClock.register0/unregister0");
  }
  config = (*env)->GetStaticMethodID(env, g_cpu_clock, "nativeSignalOffset", "()I");
  g_signo = SIGRTMIN + (config != NULL ? (*env)->CallStaticIntMethod(env, g_cpu_clock, config) : 5);
  config = (*env)->GetStaticMethodID(env, g_cpu_clock, "nativeIntervalNanos", "()J");
  g_interval_ns = config != NULL ? (*env)->CallStaticLongMethod(env, g_cpu_clock, config) : 1000000LL;
  if ((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionClear(env);
    return report(env, TPD_ERR_JAVA, "failed to read configuration");
  }
  if (g_signo < SIGRTMIN || g_signo > SIGRTMAX) {
    return report(env, TPD_ERR_SIGACTION, "signal offset outside SIGRTMIN..SIGRTMAX");
  }
  if (g_interval_ns < 10000LL) {
    g_interval_ns = 10000LL;
  }

  rc = install_handler();
  if (rc == TPD_ERR_SIGNAL_IN_USE) {
    return report(env, rc, "signal already has a handler; choose another with cpuSignal=<offset from SIGRTMIN>");
  } else if (rc != TPD_OK) {
    return report(env, rc, strerror(errno));
  }

  return report(env, TPD_OK, "ok");
}
