/*
    Notify on use - one notification per hooked function, so it is easy to see what an app touched
    and whether anything it did came from us.

    This class is the asking side: it runs in the hooked app's own process, where the hook actually
    fires, classifies what the call produced and hands it to the manager.

    The categories:
        Restricted  the value went to nothing - null, 0, false, an empty text or an empty list
        Spoofed     the value is there, but it is ours
        Crash       the hook itself threw while handling the call
        Failed      the hook ran but could not do its job - permission denied, a swallowed error,
                    an open that failed. This is the one that used to be invisible: the interceptor
                    catches, logs, and returns "not intercepted", so nothing anywhere told the user
                    the value went out real.

    Two paths, and the difference between them is the whole point:

    Routine (Restricted, Spoofed) is a preference. It is sent only when notify on use is on, it is
    deduplicated to one report per app + hook per second, and it is dropped while the answer to "is
    this on?" is stale.

    Forced (Crash, Failed) is not a preference. A crash means the hook is broken, and a network
    failure means a value the user asked to be faked went out real; neither is allowed to be lost to
    a rate limiter or to a setting, so neither consults one. A crash is delivered on the calling
    thread with a short deadline, because the process may be about to die and a queued report dies
    with it - which is why crash notifications were the ones that went missing. The only limit left
    is a floor of one report per code per minute, so a hook that crashes in a loop cannot turn into a
    storm.

    No work is done on the calling thread for Routine: a hook must never be slowed down by its own
    notification.
 */

package eu.faircode.xlua.x.runtime;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.api.XProxyContent;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.xlua.LibUtil;

public final class XHookNotify {
    private static final String TAG = LibUtil.generateTag(XHookNotify.class);

    public static final String COMMAND = "notifyUse";

    public static final String CATEGORY_RESTRICTED = "Restricted";
    public static final String CATEGORY_SPOOFED = "Spoofed";
    public static final String CATEGORY_CRASH = "Crash";
    public static final String CATEGORY_FAILED = "Failed";

    private static final String EXTRA_PACKAGE = "packageName";
    private static final String EXTRA_UID = "uid";
    private static final String EXTRA_HOOK = "hook";
    private static final String EXTRA_CATEGORY = "category";
    private static final String EXTRA_FUNCTION = "function";
    private static final String EXTRA_DETAIL = "detail";
    private static final String EXTRA_CODE = "code";
    private static final String EXTRA_FORCED = "forced";

    /** How long the answer to "crash only?" is trusted before one normal call is let through to re-ask. */
    private static final long CRASH_ONLY_TTL_MS = 15000L;

    /** A crash is what the detail is for; past this the notification would be a wall of text. */
    private static final int DETAIL_MAX = 800;

    /** The same app + hook is reported at most once a second. */
    private static final long QUIET_MS = 1000L;

    /** How long "notify on use is off" is trusted, so a disabled setting costs no IPC at all. */
    private static final long DISABLED_TTL_MS = 15000L;

    /** When the bridge answers nothing at all, stop hammering it: one try every couple of seconds. */
    private static final long UNREACHABLE_MS = 2000L;

    /** A crash is delivered inline: the process may not be alive a moment later. */
    private static final long CRASH_DEADLINE_MS = 800L;

    /** A hook that crashes in a loop is still one piece of news per minute. */
    private static final long CRASH_FLOOR_MS = 60000L;

    /** Same for a failure, and per code, so a second, different failure is not hidden by the first. */
    private static final long FAILED_FLOOR_MS = 60000L;

    private static final Map<String, Long> RECENT = new ConcurrentHashMap<>();
    private static volatile long useDisabledUntil = 0L;
    private static volatile boolean useEnabled = false;
    private static volatile boolean crashEnabled = false;
    private static volatile boolean crashOnly = false;
    private static volatile long crashOnlyUntil = 0L;
    private static volatile long nextAttempt = 0L;
    private static volatile long nextUnreachableLog = 0L;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "hook-notify");
        thread.setDaemon(true);
        return thread;
    });

    private XHookNotify() { }

    /**
     * Called from the hook branch, both for a normal return and for a failed one.
     *
     * @param result   what the call produced after the hook ran, null included
     * @param modified the script returned true, i.e. it actually spoofed or restricted this call.
     *                 A before hook that decides to do nothing, and an after hook that hands the real
     *                 value straight back, are both "used but not applied" - the user does not want a
     *                 notification for those, and inferring the outcome from the value alone labelled
     *                 every no-op as Restricted.
     * @param threw    the hook threw while handling this call
     */
    public static void report(Context context, String packageName, int uid, String hookId, String function,
                              Object result, boolean modified, boolean threw) {
        report(context, packageName, uid, hookId, function, result, modified, threw, null);
    }

    /**
     * @param detail what went wrong, for a crash. It is the only thing that makes a crash notification
     *               worth reading, and the logger keeps the full stack beside it.
     */
    public static void report(Context context, String packageName, int uid, String hookId, String function,
                              Object result, boolean modified, boolean threw, String detail) {
        try {
            if (threw) {
                // a crash is not a preference: it goes out whatever the switches say
                sendForced(context, packageName, uid, hookId, function, CATEGORY_CRASH,
                        errorCode(area(hookId), null, hookId + "/" + function), detail, true);
                return;
            }

            if (!modified)
                return;

            if (context == null || Str.isEmpty(packageName) || Str.isEmpty(hookId))
                return;

            if (SystemClock.elapsedRealtime() < useDisabledUntil)
                return;

            final String category = category(result, false);

            // Crash only is on, and this is not a crash: the manager would drop it anyway, so it is
            // dropped here and costs no IPC. Once the answer is stale one normal call goes through to
            // pick up the setting again - that is how turning crash only back off takes effect.
            if (crashOnly && SystemClock.elapsedRealtime() < crashOnlyUntil)
                return;

            final String key = packageName + "|" + hookId;

            long now = SystemClock.elapsedRealtime();
            if (now < nextAttempt)
                return;

            Long last = RECENT.get(key);
            if (last != null && now - last < QUIET_MS)
                return;

            RECENT.put(key, now);
            if (RECENT.size() > 2048)
                RECENT.clear();

            final Context app = application(context);
            if (app == null)
                return;

            send(app, extras(packageName, uid, hookId, function, category, null, detail, false), false, 0L);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to queue the hook use report, Error=" + e);
        }
    }

    /**
     * A crash, with the throwable in hand so the code it produces is stable: the same broken hook
     * always reports the same code, which is what makes "did it happen again?" answerable.
     *
     * Delivered on the calling thread with a deadline. The report used to be queued on a daemon
     * worker, and when the hooked app died right after the throw - the case a crash notification
     * matters most - the queue died with it.
     */
    public static void reportCrash(Context context, String packageName, int uid, String hookId,
                                   String function, Throwable e) {
        sendForced(context, packageName, uid, hookId, function, CATEGORY_CRASH,
                errorCode(area(hookId), e, hookId + "/" + function), describe(e), true);
    }

    /**
     * A hook that could not do its job: permission denied, an exception it swallowed, a fake it could
     * not build. The value went out real, so this is news the user asked for whether or not notify on
     * use is on.
     *
     * @param where  what was being done, e.g. "NetworkInterfaceInterceptor.getifaddrs"
     * @param code   from errorCode(), so the log, the notification and the user all name it the same
     */
    public static void reportFailure(Context context, String packageName, int uid, String hookId,
                                     String where, String code, String detail) {
        sendForced(context, packageName, uid, hookId, where, CATEGORY_FAILED, code, detail, false);
    }

    private static void sendForced(Context context, String packageName, int uid, String hookId, String function,
                                   String category, String code, String detail, boolean blocking) {
        try {
            if (context == null || Str.isEmpty(packageName) || Str.isEmpty(hookId))
                return;

            long now = SystemClock.elapsedRealtime();
            final String key = category + "|" + packageName + "|" + hookId + "|" + code;
            long floor = CATEGORY_CRASH.equals(category) ? CRASH_FLOOR_MS : FAILED_FLOOR_MS;

            synchronized (RECENT) {
                Long last = RECENT.get(key);
                if (last != null && now - last < floor) {
                    // still reported once; a loop of the same failure is one piece of news
                    if (DebugUtil.isDebug())
                        Log.d(TAG, "Hook report held back by the floor, key=" + key);

                    return;
                }

                RECENT.put(key, now);
                if (RECENT.size() > 2048)
                    RECENT.clear();
            }

            Context app = application(context);
            if (app == null)
                return;

            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("Forced hook report, Pkg=%s Hook=%s Category=%s Code=%s Blocking=%s",
                        packageName, hookId, category, code, blocking));

            send(app, extras(packageName, uid, hookId, function, category, code, detail, true),
                    blocking, blocking ? CRASH_DEADLINE_MS : 0L);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to send the forced hook report, Error=" + e);
        }
    }

    private static Bundle extras(String packageName, int uid, String hookId, String function, String category,
                                 String code, String detail, boolean forced) {
        Bundle extras = new Bundle();
        extras.putString(EXTRA_PACKAGE, packageName);
        extras.putInt(EXTRA_UID, uid);
        extras.putString(EXTRA_HOOK, hookId);
        extras.putString(EXTRA_CATEGORY, category);
        extras.putString(EXTRA_FUNCTION, function);
        extras.putBoolean(EXTRA_FORCED, forced);
        if (!Str.isEmpty(code))
            extras.putString(EXTRA_CODE, code);

        if (!Str.isEmpty(detail))
            extras.putString(EXTRA_DETAIL, detail.length() > DETAIL_MAX ? detail.substring(0, DETAIL_MAX) : detail);

        return extras;
    }

    private static Context application(Context context) {
        try {
            Context candidate = context.getApplicationContext();
            return candidate == null ? context : candidate;
        } catch (Throwable e) {
            return null;
        }
    }

    private static void send(final Context app, final Bundle extras, boolean blocking, long deadlineMs) {
        if (!blocking) {
            WORKER.execute(() -> deliver(app, extras));
            return;
        }

        // Inline, with a deadline: this is the path a dying process takes.
        final Thread thread = new Thread(() -> deliver(app, extras), "hook-notify-crash");
        thread.setDaemon(true);
        try {
            thread.start();
            thread.join(deadlineMs);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to deliver the report inline, Error=" + e);
        }
    }

    private static void deliver(Context app, Bundle extras) {
        try {
            Bundle reply = XProxyContent.luaCall(app, COMMAND, extras);
            apply(reply, extras);
        } catch (Throwable e) {
            // a notification must never be worth an exception in a hooked app
            nextAttempt = SystemClock.elapsedRealtime() + UNREACHABLE_MS;
            Log.w(TAG, "Failed to report the hook use, Error=" + e);
        }
    }

    private static void apply(Bundle reply, Bundle extras) {
        // Only an explicit answer updates what is cached. A null reply means the bridge did not
        // answer - an old build, nothing listening - and treating that as "off" is what made the
        // whole feature look broken instead of saying so.
        if (reply == null || !reply.containsKey("enabled")) {
            long at = SystemClock.elapsedRealtime();
            nextAttempt = at + UNREACHABLE_MS;

            if (at >= nextUnreachableLog) {
                nextUnreachableLog = at + 60_000L;
                Log.w(TAG, "No answer for the hook use report; the manager bridge does not know " + COMMAND);
            }

            return;
        }

        boolean all = reply.getBoolean("enabled", false);
        boolean use = reply.containsKey("useEnabled") ? reply.getBoolean("useEnabled", all) : all;
        boolean crash = reply.containsKey("crashEnabled") ? reply.getBoolean("crashEnabled", all) : false;

        useEnabled = use;
        crashEnabled = crash;
        nextAttempt = 0L;

        // Only "notify on use" being off silences the routine path. Crash and Failed do not read this.
        useDisabledUntil = use ? 0L : SystemClock.elapsedRealtime() + DISABLED_TTL_MS;

        crashOnly = !use && crash;
        crashOnlyUntil = SystemClock.elapsedRealtime() + CRASH_ONLY_TTL_MS;

        if (DebugUtil.isDebug())
            Log.d(TAG, Str.fm("Hook report answered, Use=%s Crash=%s Category=%s Hook=%s",
                    use, crash, extras.getString(EXTRA_CATEGORY), extras.getString(EXTRA_HOOK)));
    }

    /**
     * A short, stable identifier for a failure: the same where + exception always produce the same
     * code, so a user can say "XL-NET-4A1F came back" and it means one thing.
     */
    public static String errorCode(String area, Throwable e) {
        return errorCode(area, e, null);
    }

    public static String errorCode(String area, Throwable e, String seedExtra) {
        try {
            String seed = String.valueOf(area)
                    + "|" + (e == null ? "" : e.getClass().getName())
                    + "|" + (seedExtra == null ? "" : seedExtra);

            int hash = 0x811C9DC5;                       // FNV-1a, so a small change moves the code
            for (int i = 0; i < seed.length(); i++) {
                hash ^= seed.charAt(i);
                hash *= 0x01000193;
            }

            return "XL-" + area + "-" + String.format("%04X", hash & 0xFFFF);
        } catch (Throwable ignored) {
            return "XL-UNK-0000";
        }
    }

    /** NET for the network family, HOOK for everything else. */
    public static String area(String whereOrHook) {
        String text = whereOrHook == null ? "" : whereOrHook.toLowerCase(java.util.Locale.ROOT);
        return text.contains("network") || text.contains("wifi") || text.contains("dhcp")
                || text.contains("linkproperties") || text.contains("procnet") || text.contains("inet")
                || text.contains("route") || text.contains("ipv6")
                ? "NET" : "HOOK";
    }

    /**
     * A failure in the words that identify it: what was thrown and what it said, plus the first few
     * frames, because "NullPointerException" alone never told anyone which line to look at.
     */
    public static String describe(Throwable throwable) {
        if (throwable == null)
            return null;

        try {
            StringBuilder sb = new StringBuilder();
            sb.append(throwable.getClass().getSimpleName());
            String message = throwable.getMessage();
            if (!Str.isEmpty(message))
                sb.append(": ").append(message);

            StackTraceElement[] trace = throwable.getStackTrace();
            if (trace != null) {
                int frames = Math.min(3, trace.length);
                for (int i = 0; i < frames; i++) {
                    StackTraceElement frame = trace[i];
                    if (frame != null)
                        sb.append("\n  at ").append(frame.toString());
                }
            }

            String text = sb.toString();
            return text.length() > DETAIL_MAX ? text.substring(0, DETAIL_MAX) : text;
        } catch (Throwable e) {
            return String.valueOf(throwable);
        }
    }

    /** The user's three words, from what the call actually produced. */
    public static String category(Object result, boolean threw) {
        if (threw)
            return CATEGORY_CRASH;

        if (result == null)
            return CATEGORY_RESTRICTED;

        if (result instanceof Boolean)
            return ((Boolean) result) ? CATEGORY_SPOOFED : CATEGORY_RESTRICTED;

        if (result instanceof Number) {
            try {
                return ((Number) result).doubleValue() == 0d ? CATEGORY_RESTRICTED : CATEGORY_SPOOFED;
            } catch (Throwable ignored) {
                return CATEGORY_SPOOFED;
            }
        }

        if (result instanceof CharSequence)
            return ((CharSequence) result).length() == 0 ? CATEGORY_RESTRICTED : CATEGORY_SPOOFED;

        if (result instanceof Collection)
            return ((Collection<?>) result).isEmpty() ? CATEGORY_RESTRICTED : CATEGORY_SPOOFED;

        if (result instanceof Object[])
            return ((Object[]) result).length == 0 ? CATEGORY_RESTRICTED : CATEGORY_SPOOFED;

        return CATEGORY_SPOOFED;
    }
}
