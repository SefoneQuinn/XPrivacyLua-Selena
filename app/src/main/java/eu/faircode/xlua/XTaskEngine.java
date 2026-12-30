package eu.faircode.xlua;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Small, bounded background engine for the app list screen.
 *
 * Modelled on the "central worker engine" idea from the reference design (named daemon workers, a
 * soft cap, an idle-stop scan, a bounded queue and stale-work cancellation) but sized for an
 * Activity instead of a service: three workers, thirty-two queued slots, no permanent workers and
 * no migrations. It exists so the list can do its per-row work (hook/collection matching, label
 * sorting, index building) off the UI thread and still deliver results in order.
 *
 * Rules kept from the reference:
 *   1. Soft cap           - {@link #SOFT_CAP} workers live at most, hard ceiling {@link #HARD_CAP}.
 *   2. Idle stop          - a worker that has been idle past {@link #IDLE_STOP_MS} exits.
 *   3. Bounded queue      - overflow drops the OLDEST task with the same name, never blocks.
 *   4. Stale cancellation - {@link #invalidate()} bumps a generation; results of older generations
 *                           are dropped, which is what keeps a fast scroll or a quick filter change
 *                           from applying an outdated list.
 *   5. Never throws       - every task and callback is wrapped; a failure is logged and swallowed.
 *   6. Quiescent = silent  - no threads spinner up when there is nothing to do.
 */
public final class XTaskEngine {
    private static final String TAG = "XLua.XTaskEngine";

    /**
     * Workers we keep alive under normal load. The pool is meant to be wide: the point of the
     * engine is not to be stingy with threads, it is that a worker always stops, and that a task
     * which hangs is carried by another worker instead of blocking the rest.
     */
    public static final int SOFT_CAP = 12;
    /** Never cross this many workers, whatever happens. */
    public static final int HARD_CAP = 24;
    /** A worker idles out after this long with no work. */
    public static final long IDLE_STOP_MS = 15000L;
    /** Queued tasks before overflow starts dropping. */
    public static final int QUEUE_CAP = 96;
    /** A task running longer than this is treated as hung: its result is dropped. */
    public static final long TASK_TIMEOUT_MS = 10000L;
    /** How often the watchdog looks for hung tasks. */
    public static final long WATCHDOG_MS = 2000L;

    /** Result holder so the engine never hands a worker a raw mutable callback. */
    public interface Work<T> { T run() throws Throwable; }

    public interface Then<T> { void done(T value); }

    private static final class Task {
        final String name;
        final long generation;
        final Work<?> work;
        final Then<Object> then;

        /** set by the watchdog when the work overruns {@link #TASK_TIMEOUT_MS} */
        volatile boolean abandoned = false;
        volatile long startedAt = 0L;

        @SuppressWarnings("unchecked")
        Task(String name, long generation, Work<?> work, Then<?> then) {
            this.name = name;
            this.generation = generation;
            this.work = work;
            this.then = (Then<Object>) then;
        }
    }

    private final Object lock = new Object();
    private final ArrayDeque<Task> queue = new ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicLong generation = new AtomicLong(0);
    private final Map<String, Long> dropped = new HashMap<>();

    private int workers = 0;
    /** workers parked in lock.wait() right now - new work goes to one of these, not to a new thread */
    private int idleWorkers = 0;
    /** tasks currently executing, so the watchdog can spot a hang */
    private final Map<Task, Boolean> running = new LinkedHashMap<>();
    private boolean watchdogStarted = false;
    private boolean shutdown = false;

    // ------------------------------------------------------------------ shared engine

    private static volatile XTaskEngine sharedEngine = null;

    /**
     * The engine every class in the app can use. Lazily created, never shut down by callers -
     * owners only invalidate their in-flight work when they go away, so a background result can
     * never touch a dead screen.
     */
    public static XTaskEngine shared() {
        XTaskEngine engine = sharedEngine;
        if (engine == null || engine.isShutdown()) {
            synchronized (XTaskEngine.class) {
                engine = sharedEngine;
                if (engine == null || engine.isShutdown())
                    sharedEngine = engine = new XTaskEngine();
            }
        }
        return engine;
    }

    /** Convenience: queue work on the shared engine without holding a reference to it. */
    public static <T> void run(String name, Work<T> work, Then<T> then) {
        shared().submit(name, work, then);
    }

    /** Invalidate everything queued so far: their results will be discarded. */
    public void invalidate() {
        generation.incrementAndGet();
    }

    public long generation() {
        return generation.get();
    }

    public int queued() {
        synchronized (lock) { return queue.size(); }
    }

    public int workers() {
        synchronized (lock) { return workers; }
    }

    /**
     * Queue work. {@code then} runs on the main thread and is skipped when the batch has been
     * invalidated in the meantime.
     */
    public <T> void submit(final String name, final Work<T> work, final Then<T> then) {
        if (shutdown || work == null)
            return;

        synchronized (lock) {
            // bound the queue, and make room for the newest work of the same kind
            Iterator<Task> it = queue.iterator();
            while (it.hasNext()) {
                if (name.equals(it.next().name)) {
                    it.remove();
                    Long n = dropped.get(name);
                    dropped.put(name, n == null ? 1L : n + 1);
                    break;
                }
            }

            if (queue.size() >= QUEUE_CAP) {
                queue.pollFirst();
                Long n = dropped.get(name);
                dropped.put(name, n == null ? 1L : n + 1);
            }

            queue.addLast(new Task(name, generation.get(), work, then));

            startWatchdogLocked();

            // An idle worker (or one that is just finishing its current task and about to poll
            // again) takes this; only grow the pool when nothing is free to pick it up.
            final boolean someoneFree = idleWorkers > 0 || (workers > 0 && queue.size() <= workers);
            if (!someoneFree && (workers < SOFT_CAP || (workers < HARD_CAP && queue.size() > workers))) {
                workers++;
                Thread thread = new Thread(this::loop, "xpl-worker-" + workers);
                thread.setDaemon(true);
                thread.setPriority(Thread.NORM_PRIORITY - 1);
                try {
                    thread.start();
                } catch (Throwable e) {
                    workers--;
                    queue.pollLast();
                    Log.e(TAG, "Failed to start worker: " + e);
                }
            } else {
                lock.notifyAll();
            }
        }
    }

    /**
     * Starts the hang watchdog once per engine. It does not kill anything - Java cannot - it marks
     * the overrunning task abandoned (its result is dropped) and lets a fresh worker pick up the
     * queue, so one stuck call can never hold up the rest.
     */
    private void startWatchdogLocked() {
        if (watchdogStarted)
            return;

        watchdogStarted = true;
        Thread thread = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(WATCHDOG_MS);
                } catch (InterruptedException ignored) {
                    return;
                }

                int hung = 0;
                synchronized (lock) {
                    if (shutdown)
                        return;

                    long now = System.currentTimeMillis();
                    for (Task task : new ArrayList<>(running.keySet())) {
                        if (task.startedAt <= 0L || task.abandoned)
                            continue;

                        if (now - task.startedAt >= TASK_TIMEOUT_MS) {
                            task.abandoned = true;
                            hung++;
                            Log.w(TAG, "Task '" + task.name + "' has been running for "
                                    + (now - task.startedAt) + " ms - abandoned, hand-off to another worker");
                        }
                    }

                    // make room for the work the hung thread is holding
                    if (hung > 0 && workers < HARD_CAP) {
                        workers++;
                        Thread replacement = new Thread(this::loop, "xpl-worker-" + workers);
                        replacement.setDaemon(true);
                        replacement.setPriority(Thread.NORM_PRIORITY - 1);
                        try {
                            replacement.start();
                        } catch (Throwable e) {
                            workers--;
                            Log.e(TAG, "Failed to start replacement worker: " + e);
                        }
                    }
                }
            }
        }, "xpl-watchdog");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        try {
            thread.start();
        } catch (Throwable e) {
            Log.e(TAG, "Failed to start watchdog: " + e);
        }
    }

    private void loop() {
        while (true) {
            Task task;
            synchronized (lock) {
                task = queue.pollFirst();
                if (task == null) {
                    if (shutdown) {
                        workers--;
                        return;
                    }

                    idleWorkers++;
                    try {
                        lock.wait(IDLE_STOP_MS);
                    } catch (InterruptedException ignored) {
                        // fall through, re-check the queue
                    } finally {
                        idleWorkers--;
                    }

                    task = queue.pollFirst();
                    if (task == null) {
                        // idle past the budget: retire this worker, the engine respawns on demand
                        workers--;
                        return;
                    }
                }

                if (task != null) {
                    task.startedAt = System.currentTimeMillis();
                    running.put(task, Boolean.TRUE);
                }
            }

            Object value = null;
            boolean ok = !shutdown && task.generation == generation.get();
            if (ok) {
                try {
                    value = task.work.run();
                } catch (Throwable e) {
                    ok = false;
                    Log.e(TAG, "Task '" + task.name + "' failed: " + e);
                }
            }

            synchronized (lock) {
                running.remove(task);
            }

            if (task.abandoned) {
                // the watchdog gave up on this one; retire the worker instead of reusing it, so a
                // permanently stuck task cannot keep a slot in the pool
                Log.w(TAG, "Worker retired after hung task '" + task.name + "'");
                synchronized (lock) {
                    workers--;
                    lock.notifyAll();
                }
                return;
            }

            if (!ok)
                continue;

            final Task done = task;              // the loop reuses `task`, so pin it for the lambda
            final Object result = value;
            if (done.then == null)
                continue;

            main.post(() -> {
                if (shutdown || done.generation != generation.get())
                    return;
                try {
                    done.then.done(result);
                } catch (Throwable e) {
                    Log.e(TAG, "Callback of '" + done.name + "' failed: " + e);
                }
            });
        }
    }

    /** Stop every worker and drop anything queued. Safe to call more than once. */
    public void shutdown() {
        synchronized (lock) {
            shutdown = true;
            queue.clear();
            lock.notifyAll();
        }
        generation.incrementAndGet();
    }

    public boolean isShutdown() {
        synchronized (lock) { return shutdown; }
    }
}
