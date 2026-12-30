/*
    Notify on use - one notification per hooked function, so it is easy to see what an app touched
    and whether anything it did came from us.

    This class is the asking side: it runs in the hooked app's own process, where the hook actually
    fires, classifies what the call produced and hands it to the manager.

    The classification is the user's three words:
        Restricted  the value went to nothing - null, 0, false, an empty text or an empty list
        Spoofed     the value is there, but it is ours
        Crash       the hook itself threw while handling the call

    No work is done on the calling thread: a hook must never be slowed down by its own notification.
    One worker thread does the IPC, and a repeat of the same app + hook inside a second is dropped, so
    a hot method cannot turn into a notification storm.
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

    private static final String EXTRA_PACKAGE = "packageName";
    private static final String EXTRA_UID = "uid";
    private static final String EXTRA_HOOK = "hook";
    private static final String EXTRA_CATEGORY = "category";
    private static final String EXTRA_FUNCTION = "function";
    private static final String EXTRA_DETAIL = "detail";

    /** How long the answer to "crash only?" is trusted before one normal call is let through to re-ask. */
    private static final long CRASH_ONLY_TTL_MS = 15000L;

    /** A crash is what the detail is for; past this the notification would be a wall of text. */
    private static final int DETAIL_MAX = 800;

    /** The same app + hook is reported at most once a second. */
    private static final long QUIET_MS = 1000L;

    /** How long "the setting is off" is trusted, so a disabled setting costs no IPC at all. */
    private static final long DISABLED_TTL_MS = 15000L;

    /** When the bridge answers nothing at all, stop hammering it: one try every couple of seconds. */
    private static final long UNREACHABLE_MS = 2000L;

    private static final Map<String, Long> RECENT = new ConcurrentHashMap<>();
    private static volatile long disabledUntil = 0L;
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
            if (context == null || Str.isEmpty(packageName) || Str.isEmpty(hookId))
                return;

            // nothing was spoofed or restricted and nothing failed: there is nothing to notify about
            if (!modified && !threw)
                return;

            // the setting is off and was off a moment ago: nothing to do on this call at all
            if (SystemClock.elapsedRealtime() < disabledUntil)
                return;

            final String category = category(result, threw);

            // Crash only is on, and this is not a crash: the manager would drop it anyway, so it is
            // dropped here and costs no IPC. Once the answer is stale one normal call goes through to
            // pick up the setting again - that is how turning crash only back off takes effect.
            if (!threw && crashOnly && SystemClock.elapsedRealtime() < crashOnlyUntil)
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

            final Context app;
            try {
                Context candidate = context.getApplicationContext();
                app = candidate == null ? context : candidate;
            } catch (Throwable e) {
                return;
            }

            final Bundle extras = new Bundle();
            extras.putString(EXTRA_PACKAGE, packageName);
            extras.putInt(EXTRA_UID, uid);
            extras.putString(EXTRA_HOOK, hookId);
            extras.putString(EXTRA_CATEGORY, category);
            extras.putString(EXTRA_FUNCTION, function);
            if (!Str.isEmpty(detail))
                extras.putString(EXTRA_DETAIL, detail.length() > DETAIL_MAX ? detail.substring(0, DETAIL_MAX) : detail);

            WORKER.execute(() -> {
                try {
                    Bundle reply = XProxyContent.luaCall(app, COMMAND, extras);

                    // Only an explicit "off" silences the feature. A null reply means the bridge did
                    // not answer - an old build, nothing listening - and treating that as "off" is
                    // what made the whole feature look broken instead of saying so.
                    if (reply != null && reply.containsKey("enabled")) {
                        boolean enabled = reply.getBoolean("enabled", false);
                        disabledUntil = enabled ? 0L : SystemClock.elapsedRealtime() + DISABLED_TTL_MS;
                        nextAttempt = 0L;

                        crashOnly = reply.getBoolean("crashOnly", false);
                        crashOnlyUntil = SystemClock.elapsedRealtime() + CRASH_ONLY_TTL_MS;

                        if (DebugUtil.isDebug())
                            Log.d(TAG, Str.fm("Hook used, Pkg=%s Hook=%s Category=%s Enabled=%s",
                                    packageName, hookId, category, enabled));
                    } else {
                        long at = SystemClock.elapsedRealtime();
                        nextAttempt = at + UNREACHABLE_MS;

                        // said once a minute, not once per hook per retry
                        if (at >= nextUnreachableLog) {
                            nextUnreachableLog = at + 60_000L;
                            Log.w(TAG, "No answer for the hook use report; the manager bridge does not know "
                                    + COMMAND + " (Pkg=" + packageName + ")");
                        }
                    }
                } catch (Throwable e) {
                    // a notification must never be worth an exception in a hooked app
                    nextAttempt = SystemClock.elapsedRealtime() + UNREACHABLE_MS;
                    Log.w(TAG, "Failed to report the hook use, Pkg=" + packageName + " Error=" + e);
                }
            });
        } catch (Throwable e) {
            Log.w(TAG, "Failed to queue the hook use report, Error=" + e);
        }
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
