/*
    Notify on use - the manager side.

    One command, one look per hooked call:

        Notification                 Selena (bullet) Hook Used
        Text                         the package that used the hook
        Description                  Restricted | Spoofed | Crash

    Two settings are read here, and they are independent:

        notify_on_use       Restricted, Spoofed and Crash
        notify_on_crash     Crash only - a hook that threw, nothing else

    Notify on crash exists on its own because a crash is the one outcome that means the hook is
    broken. Turning it on must not turn on a notification for every call an app makes, and turning
    it off must not take the crash news away from notify on use.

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
            final int uid = packet.getExtraInt("uid", -1);

            if (Str.isEmpty(packageName) || Str.isEmpty(hookId) || uid < 0)
                return reply;

            final boolean useEnabled = useEnabled(packet);
            final boolean crashEnabled = crashEnabled(packet);

            // The hook side is told which of the two is on, so a build with crash only on can drop
            // Restricted and Spoofed locally instead of paying for an IPC it knows the answer to.
            final boolean enabled = useEnabled || crashEnabled;
            reply.putBoolean("enabled", enabled);
            reply.putBoolean("crashOnly", !useEnabled && crashEnabled);

            if (!enabled)
                return reply;

            // A crash belongs to both switches; Restricted and Spoofed belong to notify on use alone.
            final boolean crash = XHookNotify.CATEGORY_CRASH.equals(category);
            if (!crash && !useEnabled)
                return reply;

            // The manager side runs inside SettingsProvider, on behalf of the app that reported the
            // use: without clearing the identity, every package query and the notification itself are
            // evaluated as that app. ReportCommand does the same thing for the usage notification.
            long ident = Binder.clearCallingIdentity();
            try {
                post(packet.getContext(), packet.getUserId(), packageName, uid, hookId, category,
                        packet.getExtraString("detail"));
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
                             String detail) {
        try {
            final Context ctx = XUtil.createContextForUser(context, userId);
            final PackageManager pm = ctx.getPackageManager();

            final boolean crash = XHookNotify.CATEGORY_CRASH.equals(category);
            final String header = crash ? TITLE_HEADER_CRASH : TITLE_HEADER;

            Notification.Builder builder = new Notification.Builder(ctx);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                builder.setChannelId(CHANNEL);

            builder.setSmallIcon(crash ? android.R.drawable.stat_notify_error : android.R.drawable.ic_dialog_info);

            // One look per app + hook: the title is the app, the description is the outcome, and the
            // line above both says what this is. For a crash the description is what broke, because
            // "Crash" alone leaves the user with nothing to act on.
            builder.setContentTitle(packageName);
            builder.setContentText(crash && !Str.isEmpty(detail) ? firstLine(detail) : (category == null ? "" : category));
            builder.setSubText(header);
            builder.setTicker(header);

            try {
                builder.setStyle(new Notification.BigTextStyle().bigText(
                        crash && !Str.isEmpty(detail)
                                ? hookId + "\n\n" + detail
                                : (category == null ? "" : category) + "  \u00b7  " + hookId));
            } catch (Throwable ignored) { }

            builder.setPriority(crash ? Notification.PRIORITY_HIGH : Notification.PRIORITY_DEFAULT);
            builder.setCategory(crash ? Notification.CATEGORY_ERROR : Notification.CATEGORY_STATUS);
            builder.setVisibility(Notification.VISIBILITY_SECRET);
            builder.setOnlyAlertOnce(true);
            builder.setAutoCancel(true);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                builder.setTimeoutAfter(crash ? CRASH_LINGER_MS : LINGER_MS);

            try {
                Intent main = pm.getLaunchIntentForPackage(BuildConfig.APPLICATION_ID);
                if (main != null) {
                    int flags = (Build.VERSION.SDK_INT > Build.VERSION_CODES.R ? 0x04000000 : 0);
                    main.putExtra(ActivityMain.EXTRA_SEARCH_PACKAGE, packageName);
                    @SuppressLint("WrongConstant") PendingIntent pi =
                            PendingIntent.getActivity(ctx, uid, main, flags);
                    builder.setContentIntent(pi);
                }
            } catch (Throwable e) {
                Log.w(TAG, "Failed to set the content intent, Error=" + e);
            }

            // A crash gets its own tag: it must not be replaced by the next Restricted look at the
            // same hook, which is exactly what a shared tag would do.
            final String tag = (crash ? "xlua_crash_" : "xlua_used_") + hookId;
            XUtil.notifyAsUser(ctx, tag, uid, builder.build(), userId);
            scheduleLinger(ctx, tag, uid, userId, crash ? CRASH_LINGER_MS : LINGER_MS);

            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("Notified use, Pkg=%s Hook=%s Category=%s Crash=%s", packageName, hookId, category, crash));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to post the hook use notification, Error=" + e);
        }
    }

    /** The line that says what broke, for a notification that has room for one line. */
    private static String firstLine(String text) {
        if (Str.isEmpty(text))
            return "";

        int end = text.indexOf('\n');
        String line = end < 0 ? text : text.substring(0, end);
        return line.length() > 160 ? line.substring(0, 160) : line;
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
