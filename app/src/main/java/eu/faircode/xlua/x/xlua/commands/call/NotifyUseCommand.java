/*
    Notify on use - the manager side.

    One command, one look per hooked call:

        Notification                 Selena (bullet) Hook Used
        Text                         the package that used the hook
        Description                  Restricted | Spoofed | Crash

    Two settings are read here, and they are independent:

        notify_on_use       Restricted and Spoofed - the routine, one line per hooked call
        notify_on_crash     kept for the switch the user asked for, but a crash no longer depends on
                            it: a hook that throws is broken, and that is reported either way

    Forced reports - Crash, and Failed (a network hook that could not fake the value: permission
    denied, an error it swallowed, a file it could not rewrite) - are posted without consulting
    either switch. They carry a code that is stable for the same failure, and a Copy code action that
    puts the whole report on the clipboard, because the point of them is that the user can hand the
    code back and be understood.

    Every one of them takes itself away after five minutes.

    This has to live on the *new* command bridge, next to ReportCommand. The hook side reaches the
    manager with XProxyContent.luaCall(context, "notifyUse", extras), which is served by the call
    service that also serves "report"; a handler registered on the older bridge is never reached from a
    hooked app, which is why the first version of this feature did nothing at all.

    It also must not check Binder.getCallingUid(): the call is handled on a worker thread inside the
    bridge, where the calling uid is the system, not the app that made the report.
 */

package eu.faircode.xlua.x.xlua.commands.call;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import eu.faircode.xlua.ActivityMain;
import eu.faircode.xlua.XCopyCodeActivity;
import eu.faircode.xlua.BuildConfig;
import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.XUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.runtime.XHookNotify;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.commands.CallCommandHandlerEx;
import eu.faircode.xlua.x.xlua.commands.packet.CallPacket;
import eu.faircode.xlua.x.xlua.database.sql.SQLDatabase;
import eu.faircode.xlua.x.xlua.identity.UserIdentity;
import eu.faircode.xlua.x.xlua.settings.data.SettingPacket;
import eu.faircode.xlua.x.xlua.settings.data.SettingsApi;

public class NotifyUseCommand extends CallCommandHandlerEx {
    public static final String COMMAND_NAME = XHookNotify.COMMAND;

    private static final String TAG = LibUtil.generateTag(NotifyUseCommand.class);

    /** Same channel as the other XPL notifications, so it obeys one set of user settings. */
    private static final String CHANNEL = "xlua";

    /** How long a look stays before it takes itself away. */
    private static final long LINGER_MS = 5L * 60L * 1000L;

    /** The setting is read at most this often, not once per hooked call. */
    private static final long SETTING_TTL_MS = 5000L;

    private static final String TITLE_HEADER = "Selena \u2022 Hook Used";
    private static final String TITLE_HEADER_CRASH = "Selena \u2022 Hook Crashed";
    private static final String TITLE_HEADER_FAILED = "Selena \u2022 Network hook failed";
    private static final String ACTION_COPY = "Copy code";

    /** A crash is worth longer than five minutes: it is the thing the user has to go and look at. */
    private static final long CRASH_LINGER_MS = 30L * 60L * 1000L;

    private static volatile boolean settingUseEnabled = false;
    private static volatile boolean settingCrashEnabled = false;
    private static volatile long settingStamp = 0L;

    private static final Set<String> SCHEDULED = ConcurrentHashMap.newKeySet();
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    public NotifyUseCommand() {
        name = COMMAND_NAME;
        requiresPermissionCheck = false;   // called from hooked apps, which hold no manager permission
        requiresSingleThread = false;
    }

    @Override
    public Bundle handle(CallPacket packet) throws Throwable {
        Bundle reply = new Bundle();

        try {
            if (packet == null || packet.extras == null)
                return reply;

            final String packageName = packet.getExtraString("packageName");
            final String hookId = packet.getExtraString("hook");
            final String category = packet.getExtraString("category");
            final String code = packet.getExtraString("code");
            final int uid = packet.getExtraInt("uid", -1);

            if (Str.isEmpty(packageName) || Str.isEmpty(hookId) || uid < 0)
                return reply;

            final boolean useEnabled = useEnabled(packet);
            final boolean crashEnabled = crashEnabled(packet);

            // The hook side is told which of the two is on, so a build with crash only on can drop
            // Restricted and Spoofed locally instead of paying for an IPC it knows the answer to.
            final boolean enabled = useEnabled || crashEnabled;
            reply.putBoolean("enabled", enabled);
            reply.putBoolean("useEnabled", useEnabled);
            reply.putBoolean("crashEnabled", crashEnabled);
            reply.putBoolean("crashOnly", !useEnabled && crashEnabled);

            // A crash or a failure is not a preference. The switches decide whether the routine line
            // per hooked call is wanted; they do not get to hide the one outcome that means the hook
            // did not do its job.
            final boolean forced = packet.getExtraBool("forced", false)
                    || XHookNotify.CATEGORY_CRASH.equals(category)
                    || XHookNotify.CATEGORY_FAILED.equals(category);

            if (!enabled && !forced)
                return reply;

            // Restricted and Spoofed belong to notify on use alone.
            if (!forced && !useEnabled)
                return reply;

            // The manager side runs inside SettingsProvider, on behalf of the app that reported the
            // use: without clearing the identity, every package query and the notification itself are
            // evaluated as that app. ReportCommand does the same thing for the usage notification.
            long ident = Binder.clearCallingIdentity();
            try {
                post(packet.getContext(), packet.getUserId(), packageName, uid, hookId, category,
                        code, packet.getExtraString("detail"), forced);
                reply.putBoolean("ok", true);
            } finally {
                Binder.restoreCallingIdentity(ident);
            }
        } catch (Throwable e) {
            Log.e(TAG, "Failed to handle a hook use, Error=" + e);
        }

        return reply;
    }

    private static boolean useEnabled(CallPacket packet) {
        refresh(packet);
        return settingUseEnabled;
    }

    private static boolean crashEnabled(CallPacket packet) {
        refresh(packet);
        return settingCrashEnabled;
    }

    private static void refresh(CallPacket packet) {
        long now = System.currentTimeMillis();
        if (now - settingStamp < SETTING_TTL_MS)
            return;

        try {
            SQLDatabase db = packet.getDatabase();
            settingUseEnabled = read(db, packet.getUserId(), GetSettingExCommand.SETTING_NOTIFY_ON_USE);
            settingCrashEnabled = read(db, packet.getUserId(), GetSettingExCommand.SETTING_NOTIFY_ON_CRASH);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to read the notify settings, Error=" + e);
            settingUseEnabled = false;
            settingCrashEnabled = false;
        }

        settingStamp = now;
    }

    /** Read only on purpose: getSettingOrDefault() inserts the row when it is missing, and this runs on
     *  every hooked call in the app - a settings write on that path is not something a notification
     *  feature gets to do. */
    private static boolean read(SQLDatabase db, int userId, String name) {
        String value = "false";
        if (db != null) {
            SettingPacket setting = SettingsApi.getSetting(db, userId, SettingPacket.GLOBAL_CATEGORY, name);
            if (setting != null && !Str.isEmpty(setting.value))
                value = setting.value;
        }

        return Str.toBool(value);
    }

    @SuppressLint("MissingPermission")
    private static void post(Context context, int userId, String packageName, int uid, String hookId, String category,
                             String code, String detail, boolean forced) {
        try {
            final Context ctx = XUtil.createContextForUser(context, userId);
            final PackageManager pm = ctx.getPackageManager();

            final boolean crash = XHookNotify.CATEGORY_CRASH.equals(category);
            final boolean failed = XHookNotify.CATEGORY_FAILED.equals(category);
            final boolean urgent = crash || failed;
            final String header = crash ? TITLE_HEADER_CRASH : (failed ? TITLE_HEADER_FAILED : TITLE_HEADER);

            Notification.Builder builder = new Notification.Builder(ctx);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                builder.setChannelId(CHANNEL);

            builder.setSmallIcon(urgent ? android.R.drawable.stat_notify_error : android.R.drawable.ic_dialog_info);

            // One look per app + hook: the title is the app, the description is the outcome, and the
            // line above both says what this is. For a crash the description is what broke, because
            // "Crash" alone leaves the user with nothing to act on.
            // The code comes first where there is one: it is the part the user repeats back, and the
            // part that says whether this is the same failure as last time.
            final String summary = !Str.isEmpty(code)
                    ? code + (Str.isEmpty(detail) ? "" : "  \u00b7  " + firstLine(detail))
                    : (category == null ? "" : category);

            builder.setContentTitle(packageName);
            builder.setContentText(urgent && !Str.isEmpty(detail) ? summary : (category == null ? "" : category));
            builder.setSubText(header);
            builder.setTicker(header);

            try {
                builder.setStyle(new Notification.BigTextStyle().bigText(
                        urgent
                                ? (Str.isEmpty(code) ? "" : code + "\n") + hookId
                                        + (Str.isEmpty(detail) ? "" : "\n\n" + detail)
                                : (category == null ? "" : category) + "  \u00b7  " + hookId));
            } catch (Throwable ignored) { }

            builder.setPriority(urgent ? Notification.PRIORITY_HIGH : Notification.PRIORITY_DEFAULT);
            builder.setCategory(urgent ? Notification.CATEGORY_ERROR : Notification.CATEGORY_STATUS);
            builder.setVisibility(Notification.VISIBILITY_SECRET);
            builder.setOnlyAlertOnce(true);
            builder.setAutoCancel(true);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                builder.setTimeoutAfter(urgent ? CRASH_LINGER_MS : LINGER_MS);

            try {
                Intent main = pm.getLaunchIntentForPackage(BuildConfig.APPLICATION_ID);
                if (main != null) {
                    main.putExtra(ActivityMain.EXTRA_SEARCH_PACKAGE, packageName);
                    PendingIntent pi = PendingIntent.getActivity(ctx, uid, main, pendingIntentFlags());
                    builder.setContentIntent(pi);
                }
            } catch (Throwable e) {
                Log.w(TAG, "Failed to set the content intent, Error=" + e);
            }

            // One tap, and the whole report is on the clipboard: the user chose that over a dialog.
            if (urgent) {
                try {
                    Intent copy = new Intent(ctx, XCopyCodeActivity.class);
                    copy.putExtra(XCopyCodeActivity.EXTRA_TEXT, copyText(packageName, uid, hookId, category, code, detail));
                    copy.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    PendingIntent copyIntent = PendingIntent.getActivity(ctx, uid + 1, copy, pendingIntentFlags());
                    builder.addAction(android.R.drawable.ic_menu_save, ACTION_COPY, copyIntent);
                } catch (Throwable e) {
                    Log.w(TAG, "Failed to add the copy action, Error=" + e);
                }
            }

            // A crash gets its own tag: it must not be replaced by the next Restricted look at the
            // same hook, which is exactly what a shared tag would do.
            final String tag = crash
                    ? "xlua_crash_" + hookId
                    : (failed ? "xlua_fail_" + code + "_" + hookId : "xlua_used_" + hookId);

            XUtil.notifyAsUser(ctx, tag, uid, builder.build(), userId);
            scheduleLinger(ctx, tag, uid, userId, urgent ? CRASH_LINGER_MS : LINGER_MS);

            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("Notified use, Pkg=%s Hook=%s Category=%s Code=%s Forced=%s",
                        packageName, hookId, category, code, forced));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to post the hook use notification, Error=" + e);
        }
    }

    /** FLAG_IMMUTABLE is not optional any more: targetSdk 34 throws without it, and the throw was
     *  swallowed here, so the notification shipped with no tap at all. */
    private static int pendingIntentFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }

    /** What the Copy code action puts on the clipboard: everything needed to reproduce the report. */
    private static String copyText(String packageName, int uid, String hookId, String category,
                                   String code, String detail) {
        StringBuilder sb = new StringBuilder();
        sb.append("Selena ").append(category == null ? "hook report" : category).append('\n');
        sb.append("App: ").append(packageName).append(" (").append(uid).append(")\n");
        sb.append("Hook: ").append(hookId).append('\n');
        if (!Str.isEmpty(code))
            sb.append("Code: ").append(code).append('\n');

        if (!Str.isEmpty(detail))
            sb.append("Detail: ").append(detail).append('\n');

        sb.append("At: ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date()));
        return sb.toString();
    }

    /**
     * The line that says what broke, for a notification that has room for one line.
     *
     * It joins the first two non-empty lines rather than taking only the first: a Lua hook reports
     * "LuaError: script: 38 vm error:" on line one and the actual exception on line two, so taking
     * line one alone told the user nothing they could act on.
     */
    private static String firstLine(String text) {
        if (Str.isEmpty(text))
            return "";

        StringBuilder sb = new StringBuilder();
        int taken = 0;
        for (String raw : text.split("\n")) {
            String line = raw == null ? "" : raw.trim();
            if (line.length() == 0)
                continue;

            if (sb.length() > 0)
                sb.append(' ');
            sb.append(line);

            if (++taken >= 2)
                break;
        }

        String joined = sb.toString();
        return joined.length() > 160 ? joined.substring(0, 160) : joined;
    }

    /** Five minutes, then gone - belt and braces beside setTimeoutAfter, for the Roms that ignore it. */
    private static void scheduleLinger(final Context ctx, final String tag, final int id, final int userId, final long lingerMs) {
        if (!SCHEDULED.add(tag + "|" + id))
            return;

        try {
            HANDLER.postDelayed(() -> {
                try {
                    XUtil.cancelAsUser(ctx, tag, id, userId);
                } catch (Throwable e) {
                    Log.w(TAG, "Failed to cancel " + tag + ", Error=" + e);
                } finally {
                    SCHEDULED.remove(tag + "|" + id);
                }
            }, lingerMs);
        } catch (Throwable e) {
            SCHEDULED.remove(tag + "|" + id);
            Log.w(TAG, "Failed to schedule the cancel of " + tag + ", Error=" + e);
        }
    }
}
