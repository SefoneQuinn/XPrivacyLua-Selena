/*
    Runtime Selection - the single logic holder.

    One class owns the whole feature: it decides whether a hook should ask, asks, waits, applies the
    answer, remembers "this session" answers and persists "always" answers. Nothing else in the
    framework decides anything about Runtime Selection, so a future maintainer has one place to read.

    Two roles, one class:

      HOOK SIDE   runs inside the hooked app's process (and inside system_server for system hooks).
                  It can only see its own memory, so the authoritative flag and the prompt itself are
                  reached over this app's existing command bridge (XProxyContent.luaCall).
                  Entry point: handle(...) - returns true when the call may go through untouched.

      APP SIDE    runs inside XPrivacyLua itself: serves the bridge request, shows the prompt,
                  writes "always" answers into XPromptStore.
                  Entry points: serve(...) called from XPromptCommand.

    Philosophy kept from XPrivacyLua: the framework files are not rewritten. x/hook/HookCore gets a
    single additive branch that calls handle(...), so every existing Lua hook inherits the feature
    without a single hook script being touched.
 */

package eu.faircode.xlua.x.runtime;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import eu.faircode.xlua.BuildConfig;
import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.api.XProxyContent;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.xlua.LibUtil;

public final class XAndroidPrompt {
    private static final String TAG = LibUtil.generateTag(XAndroidPrompt.class);

    // ---- states, mirrored from XPromptStore so the hook side does not need to open prefs ----
    public static final int OFF = XPromptStore.OFF;
    public static final int ASK = XPromptStore.ASK;
    public static final int DENY_ALWAYS = XPromptStore.DENY_ALWAYS;
    public static final int ALLOW_ALWAYS = XPromptStore.ALLOW_ALWAYS;

    // ---- answer tiers ----
    public static final int TIER_ONCE = 0;
    public static final int TIER_SESSION = 1;
    public static final int TIER_ALWAYS = 2;

    // ---- bridge methods / keys (the wire format between the two roles) ----
    public static final String METHOD = "promptAsk";
    public static final String MODE_STATE = "state";
    public static final String MODE_ASK = "ask";
    /** manager -> system_server: apply a write to the side the hooks actually read */
    public static final String MODE_WRITE = "write";
    /** manager -> system_server: the user answered the card */
    public static final String MODE_ANSWER = "answer";

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_PACKAGE = "pkg";
    public static final String EXTRA_HOOK = "hook";
    public static final String EXTRA_GROUP = "group";
    public static final String EXTRA_UID = "uid";
    public static final String EXTRA_TIMEOUT = "timeout";
    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_KIND = "kind";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_HOOKS = "hooks";
    public static final String EXTRA_SCOPE = "scope";
    public static final String EXTRA_LIST = "list";
    public static final String EXTRA_ALLOW = "allow";
    public static final String EXTRA_DUMP = "dump";

    public static final String RESULT_OK = "ok";
    public static final String RESULT_STATE = "state";
    public static final String RESULT_ALLOW = "allow";
    public static final String RESULT_TIER = "tier";
    public static final String RESULT_APP_MODE = "appmode";
    public static final String RESULT_APP_LIST = "applist";
    public static final String RESULT_GROUP_STATE = "groupstate";

    /**
     * Scope. The hooks of XPrivacyLua are not a boolean each - "getDefaultSensor" and
     * "getSensorList" are not the same question - so Runtime Selection is switched on one group at a
     * time instead of for everything at once. Add a group name here to bring it in; nothing else
     * needs to change. Everything outside this list keeps spoofing silently, as it always has.
     *
     * Hardware.Spoof.DRM is a spoof group rather than a get group, so the two answers read the other
     * way round from the framework's point of view but the same way round to the user: Allow hands the
     * app a real MediaDrm for this session, Deny keeps the denial table in place. It is safe to arm as
     * one group because a "this session" answer is remembered per group (see handle), so the twelve
     * DRM hooks cost one card, not twelve.
     */
    public static final String[] SUPPORTED_GROUPS = { "Get.Sensors", "Get.Applications", "Apps.Spoof.List.Ex",
            "Hardware.Spoof.DRM" };

    /**
     * The groups that are not a yes/no question: for these the prompt is Allow All / Deny All /
     * Configure List, and the answer is kept per uid because it describes a list, not one call.
     */
    public static final String[] APP_LIST_GROUPS = { "Get.Applications", "Apps.Spoof.List.Ex" };

    /**
     * One key for the whole app list question. The app list is asked once and answered once, no
     * matter which collection the hook that tripped came from, so both groups share this key.
     */
    public static final String APP_LIST_KEY = "AppList";

    /** The key an app-list answer is stored under: one for every app-list group, the group itself otherwise. */
    public static String scopeKey(String group) {
        return isAppListGroup(group) ? APP_LIST_KEY : group;
    }

    // what the hook branch has to do with one call
    public static final int RUN_SCRIPT = 0;         // framework as usual: run the Lua script
    public static final int SKIP_SCRIPT = 1;        // hand over the real value untouched
    public static final int SKIP_AND_FILTER = 2;    // hand over the real value, minus the apps not chosen

    /** generous, the user is looking at a card */
    public static final long TIMEOUT_APP_MS = 10000L;
    /** never park a binder thread in system_server for long */
    public static final long TIMEOUT_SYSTEM_MS = 1000L;
    /**
     * How long the hook side trusts a cached answer. This is the delay between turning Runtime
     * Selection off for a hook and that hook going back to its own spoofed value, so it stays short:
     * two seconds, and only in-scope hooks ever pay for the refresh.
     */
    public static final long STATE_TTL_MS = 2000L;
    /** how long an answer is reused without asking again - covers a before/after pair and bursts */
    public static final long RECENT_WINDOW_MS = 750L;

    /** Session answers are per app process; this only stops an absurdly long lived process growing. */
    private static final int MAX_SESSION_ENTRIES = 1024;

    private static final String NO_HOOK = "?";

    // ------------------------------------------------------------------ hook side state
    private static final Map<String, Integer> STATE_CACHE = new ConcurrentHashMap<>();       // pkg|hook -> state
    private static final Map<String, Long> STATE_CACHE_STAMP = new ConcurrentHashMap<>();    // pkg|hook -> elapsed
    private static final Map<String, Boolean> SESSION = new ConcurrentHashMap<>();           // pkg|hook -> allowed
    /** key -> {allowed?1:0, elapsedRealtime} : a paired before/after must not ask twice */
    /**
     * True while this thread is inside one of our own bridge calls. The app being hooked hooks
     * Binder transactions and file calls too, so without this our own call comes back at us and the
     * stack dies - that is the StackOverflowError this guard exists for.
     */
    private static final ThreadLocal<Boolean> IN_BRIDGE = new ThreadLocal<>();

    private static final Map<String, long[]> RECENT = new ConcurrentHashMap<>();
    /** key -> token of the prompt already on screen for this hook, so hot methods cannot stack cards */
    private static final Map<String, String> IN_FLIGHT = new ConcurrentHashMap<>();
    /**
     * The same idea on the manager side, where a second hook can arrive from a different process
     * than the first (the sensor question reaches us from the app process and, for some calls, from
     * system_server). Keyed by app + group, so whichever arrives second waits on the card already on
     * screen instead of putting a twin beside it.
     */
    private static final Map<String, String> ASK_IN_FLIGHT = new ConcurrentHashMap<>();

    /**
     * One app-list answer per hooked app, for the whole life of this process.
     *
     * The app list is reached over more than one path - the app's own process for some calls and the
     * system process for others - and each path used to keep its own answer, keyed by the uid it
     * happened to carry. Whichever path did not ask first found nothing, decided nothing had been
     * configured, and put a second card on screen for a question already answered. The answer is filed
     * against the package name here, so the first path to ask decides and every later path reuses it
     * until this process dies.
     */
    private static final Map<String, int[]> APP_MODE_BY_APP = new ConcurrentHashMap<>();     // pkg -> {mode}
    private static final Map<String, List<String>> APP_LIST_BY_APP = new ConcurrentHashMap<>(); // pkg -> packages

    // app list answers travel with the state / ask reply, so the asking process needs no extra call
    private static final Map<String, Integer> APP_MODE = new ConcurrentHashMap<>();          // uid|group -> mode
    private static final Map<String, Long> APP_MODE_STAMP = new ConcurrentHashMap<>();      // uid|group -> elapsed
    private static final Map<String, List<String>> APP_LIST = new ConcurrentHashMap<>();    // uid|group -> packages
    private static final Map<String, Integer> GROUP_STATE = new ConcurrentHashMap<>();      // pkg|group -> state
    private static final Map<String, Long> GROUP_STATE_STAMP = new ConcurrentHashMap<>();   // pkg|group -> elapsed

    private XAndroidPrompt() { }

    public static String logName() {
        return "RuntimeSelection";
    }

    // ==================================================================== HOOK SIDE

    /**
     * Called from the one branch in x/hook/HookCore, for every before and after of every hook.
     *
     * @return true  - Runtime Selection owns this call and the user allowed it: skip the Lua script so
     *                 the real value reaches the caller untouched (and do not report it as restricted,
     *                 because it was not).
     *         false - behave exactly as the framework does today: run the script and spoof.
     */
    public static boolean handle(Context context, int uid, String packageName, String group, String hookId, String function) {
        final long started = SystemClock.elapsedRealtime();
        try {
            if (context == null || Str.isEmpty(packageName) || Str.isEmpty(hookId))
                return false;

            // Cheapest test first, and the only one that runs for most hooks: no IPC, no bridge, no
            // logging on the hot path. Hooks outside the supported groups cost one array scan.
            if (!isSupportedGroup(group))
                return false;

            // Our own bridge call must not come back through the hooks it triggers.
            if (Boolean.TRUE.equals(IN_BRIDGE.get()))
                return false;

            // Never prompt for ourselves: the manager is hooked like any other app and a prompt
            // opened from inside a prompt would deadlock the bridge.
            if (isSelf(context, packageName)) {
                if (DebugUtil.isDebug())
                    Log.d(TAG, "Runtime Selection skipped for the manager itself, Pkg=" + packageName);
                return false;
            }

            final String key = key(packageName, hookId);

            if (DebugUtil.isDebug())
                Log.i(TAG, Str.fm("In scope, Pkg=%s Group=%s Hook=%s Func=%s", packageName, group, hookId, function));

            // A paired before/after, or a burst on a hot method, must reuse the answer it just got
            // instead of throwing a second card at the user.
            long[] recent = RECENT.get(key);
            if (recent != null && SystemClock.elapsedRealtime() - recent[1] < RECENT_WINDOW_MS) {
                if (DebugUtil.isDebug())
                    Log.d(TAG, Str.fm("Reusing recent answer=%s, Pkg=%s Hook=%s Func=%s",
                            recent[0] == 1, packageName, hookId, function));
                return recent[0] == 1;
            }

            // A group wide answer has to beat the per hook flag it was given for: the circle arms every
            // hook of the group in one go, so one Always answers for all of them, exactly as a "this
            // session" answer already does through sessionGroupKey.
            int state = Math.max(
                    state(context, uid, packageName, group, hookId),
                    groupState(context, uid, packageName, group, hookId));
            if (state == OFF) {
                // the option was turned off: any answer given earlier in this session goes with it,
                // so turning it back on asks again instead of silently reusing the old answer
                SESSION.remove(key);
                SESSION.remove(sessionGroupKey(packageName, group));
                if (DebugUtil.isDebug())
                    Log.d(TAG, Str.fm("Runtime Selection off, Pkg=%s Hook=%s Func=%s", packageName, hookId, function));
                return false;
            }

            if (state == ALLOW_ALWAYS) {
                if (DebugUtil.isDebug())
                    Log.d(TAG, Str.fm("Standing answer allow, Pkg=%s Hook=%s Func=%s", packageName, hookId, function));
                return true;
            }

            if (state == DENY_ALWAYS) {
                if (DebugUtil.isDebug())
                    Log.d(TAG, Str.fm("Standing answer deny, Pkg=%s Hook=%s Func=%s", packageName, hookId, function));
                return false;
            }

            // A "once" answer is remembered for the rest of this app's session - the map lives in the
            // hooked app's own process, so it is gone the moment that app is gone. It also answers
            // for the whole group it was given for, because the group circle is what armed all of
            // those hooks in one go: one Allow must not turn into ten prompts.
            Boolean groupSession = SESSION.get(sessionGroupKey(packageName, group));
            if (groupSession != null) {
                if (DebugUtil.isDebug())
                    Log.d(TAG, Str.fm("Session answer for the group=%s, Pkg=%s Hook=%s Func=%s",
                            groupSession, packageName, hookId, function));
                return groupSession;
            }

            Boolean session = SESSION.get(key);
            if (session != null) {
                if (DebugUtil.isDebug())
                    Log.d(TAG, Str.fm("Session answer=%s, Pkg=%s Hook=%s Func=%s",
                            session, packageName, hookId, function));
                return session;
            }

            final long timeout = timeoutFor(uid);
            final String flight = flightKey(packageName, group, key);
            final String existing = IN_FLIGHT.get(flight);
            if (existing != null) {
                // the card for this hook is already up: wait on that answer instead of stacking one
                Log.i(TAG, Str.fm("Prompt already on screen, waiting on it, Pkg=%s Hook=%s Token=%s",
                        packageName, hookId, existing));
                XPromptQueue.Request shared = XPromptQueue.await(existing, timeout);
                if (shared == null) {
                    Log.w(TAG, Str.fm("Shared prompt gave no answer, restricted, Pkg=%s Hook=%s", packageName, hookId));
                    return false;
                }

                // The card that was up belongs to another hook of the same group (the sensors case):
                // this hook gets the same answer, filed under its own key and its group session, so
                // neither it nor its siblings ask again for this app session.
                remember(key, shared.allow);
                if (SESSION.size() < MAX_SESSION_ENTRIES) {
                    SESSION.put(key, shared.allow);
                    SESSION.put(sessionGroupKey(packageName, group), shared.allow);
                }

                Log.i(TAG, Str.fm("Answer shared with the group allow=%s, Pkg=%s Group=%s Hook=%s",
                        shared.allow, packageName, group, hookId));
                return shared.allow;
            }

            XPromptQueue.Request request = askRemote(context, uid, packageName, group, hookId, flight, timeout);
            if (request == null) {
                // no answer: stay restricted, which is exactly what the framework would have done
                Log.w(TAG, Str.fm("No answer within %sms, falling back to restricted, Pkg=%s Hook=%s Func=%s",
                        timeout, packageName, hookId, function));
                return false;
            }

            // Accepting once is a decision for this app session, not for one call: store it for the
            // hook and for its group. Only "Always" outlives the session, and that one is stored per
            // uid in XPromptStore instead.
            if (request.tier != TIER_ALWAYS && SESSION.size() < MAX_SESSION_ENTRIES) {
                SESSION.put(key, request.allow);
                SESSION.put(sessionGroupKey(packageName, group), request.allow);
            }

            if (request.tier == TIER_ALWAYS) {
                // the manager wrote it into the store as well; keeping both caches in step here means
                // the rest of the group answers from memory instead of another bridge round trip
                final int always = request.allow ? ALLOW_ALWAYS : DENY_ALWAYS;
                STATE_CACHE.put(key, always);
                STATE_CACHE_STAMP.put(key, SystemClock.elapsedRealtime());
                if (!Str.isEmpty(group)) {
                    final String groupCacheKey = Str.toStringOrNull(packageName) + "|" + group;
                    GROUP_STATE.put(groupCacheKey, always);
                    GROUP_STATE_STAMP.put(groupCacheKey, SystemClock.elapsedRealtime());
                }
            }

            remember(key, request.allow);

            Log.i(TAG, Str.fm("Decision allow=%s tier=%s Pkg=%s Hook=%s Func=%s Took=%sms",
                    request.allow, tierName(request.tier), packageName, hookId, function,
                    SystemClock.elapsedRealtime() - started));

            return request.allow;
        } catch (Throwable e) {
            // a broken prompt must never break the hooked call itself
            Log.e(TAG, "Runtime Selection failed, Pkg=" + packageName + " Hook=" + hookId + " Error=" + e);
            return false;
        }
    }

    /**
     * The branch the hook points use. It is decide() and not handle() because the app-list group has
     * three answers, not two: the third one keeps the call but hands back a filtered list, and the
     * caller has to know that before it decides whether to run the script.
     *
     * handle() stays exactly as it was, so nothing that already works changes shape.
     */
    public static int decide(Context context, int uid, String packageName, String group, String hookId, String function) {
        if (isAppListGroup(group))
            return appListDecision(context, uid, packageName, group, hookId, function);

        return handle(context, uid, packageName, group, hookId, function) ? SKIP_SCRIPT : RUN_SCRIPT;
    }

    /**
     * Allow All  - the app sees every app it asks for: skip the script, list untouched.
     * Deny All   - what the framework does today: run the script, the list comes back empty.
     * Configured - skip the script, then hand back every system app plus the chosen user apps only.
     * No answer yet - ask once, store the answer per uid, then behave as above.
     */
    private static int appListDecision(Context context, int uid, String packageName, String group, String hookId, String function) {
        final long started = SystemClock.elapsedRealtime();
        try {
            if (context == null || Str.isEmpty(packageName) || Str.isEmpty(hookId))
                return RUN_SCRIPT;

            if (Boolean.TRUE.equals(IN_BRIDGE.get()))
                return RUN_SCRIPT;

            if (isSelf(context, packageName))
                return RUN_SCRIPT;

            final String key = key(packageName, hookId);

            // The app list is armed per group as well, so turning Runtime on once for the whole group
            // is enough - the user asked for exactly that instead of one hook at a time.
            int state = Math.max(
                    state(context, uid, packageName, group, hookId),
                    groupState(context, uid, packageName, group, hookId));

            if (state == OFF)
                return RUN_SCRIPT;

            if (state == ALLOW_ALWAYS)
                return SKIP_SCRIPT;

            if (state == DENY_ALWAYS)
                return RUN_SCRIPT;

            int mode = appMode(context, uid, packageName, group, hookId);
            if (mode == XPromptStore.APP_NONE) {
                // Nothing stored for this uid yet: ask. The answer is written by the prompt itself,
                // so a timeout leaves it unset and this stays a deny, which is the default.
                long[] answer = askAppList(context, uid, packageName, group, hookId, timeoutFor(uid));
                mode = (int) answer[0];
                remember(key, answer[1] == 1L);
            }

            int decision;
            switch (mode) {
                case XPromptStore.APP_ALLOW_ALL: decision = SKIP_SCRIPT; break;
                case XPromptStore.APP_CONFIGURED: decision = SKIP_AND_FILTER; break;
                default: decision = RUN_SCRIPT; break;
            }

            if (DebugUtil.isDebug())
                Log.i(TAG, Str.fm("App list decision=%s mode=%s Pkg=%s Hook=%s Func=%s Took=%sms",
                        decision, XPromptStore.appModeName(mode), packageName, hookId, function,
                        SystemClock.elapsedRealtime() - started));

            return decision;
        } catch (Throwable e) {
            Log.e(TAG, "App list decision failed, Pkg=" + packageName + " Hook=" + hookId + " Error=" + e);
            return RUN_SCRIPT;
        }
    }

    /**
     * Group flag for this app + group, from the short lived cache, else from the manager. Only the
     * groups that are in scope ever reach here.
     */
    private static int groupState(Context context, int uid, String packageName, String group, String hookId) {
        final String cacheKey = Str.toStringOrNull(packageName) + "|" + Str.toStringOrNull(group);
        Long stamp = GROUP_STATE_STAMP.get(cacheKey);
        Integer cached = GROUP_STATE.get(cacheKey);
        if (cached != null && stamp != null && SystemClock.elapsedRealtime() - stamp < STATE_TTL_MS)
            return cached;

        int state;
        if (isSelf(context, packageName)) {
            state = XPromptStore.getGroup(context, uid, group);
        } else {
            Bundle result = call(context, MODE_STATE, uid, packageName, group, hookId, 0L);
            Integer fromReply = result == null ? null : result.getInt(RESULT_GROUP_STATE, OFF);
            state = fromReply == null ? OFF : fromReply;
        }

        GROUP_STATE.put(cacheKey, state);
        GROUP_STATE_STAMP.put(cacheKey, SystemClock.elapsedRealtime());
        return state;
    }

    /** { mode, allow ? 1 : 0 } */
    private static long[] askAppList(Context context, int uid, String packageName, String group, String hookId, long timeoutMs) {
        // one prompt for the whole group: two hooks of it firing at once must not stack two cards
        final String key = key(packageName, APP_LIST_KEY);
        Bundle result;
        try {
            IN_FLIGHT.put(key, key);
            result = call(context, MODE_ASK, uid, packageName, group, hookId, timeoutMs);
        } finally {
            IN_FLIGHT.remove(key);
        }

        if (result == null || !result.getBoolean(RESULT_OK, false)) {
            Log.w(TAG, "App list prompt was not answered, staying on deny, Pkg=" + packageName + " Group=" + group);
            return new long[] { XPromptStore.APP_DENY_ALL, 0L };
        }

        int mode = result.getInt(RESULT_APP_MODE, XPromptStore.APP_DENY_ALL);
        cacheAppList(uid, scopeKey(group), mode, result.getString(RESULT_APP_LIST, null), packageName);
        Log.i(TAG, Str.fm("App list answered=%s Pkg=%s Group=%s", XPromptStore.appModeName(mode), packageName, group));
        return new long[] { mode, mode == XPromptStore.APP_DENY_ALL ? 0L : 1L };
    }

    /** Mode for this uid + group, from the short lived cache, else from the manager. */
    public static int appMode(Context context, int uid, String packageName, String group, String hookId) {
        final String key = uid + "|" + Str.toStringOrNull(scopeKey(group));

        // answered already in this process: reuse it, whatever path is asking now
        int[] answered = isAppListGroup(group) ? APP_MODE_BY_APP.get(Str.toStringOrNull(packageName)) : null;
        if (answered != null) {
            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("App list reusing the answer already given for this app, mode=%s Pkg=%s Group=%s",
                        XPromptStore.appModeName(answered[0]), packageName, group));
            return answered[0];
        }
        Long stamp = APP_MODE_STAMP.get(key);
        Integer cached = APP_MODE.get(key);
        if (cached != null && stamp != null && SystemClock.elapsedRealtime() - stamp < STATE_TTL_MS)
            return cached;

        if (isSelf(context, packageName)) {
            int mode = XPromptStore.getAppModeFor(context, uid, packageName, scopeKey(group));
            cacheAppList(uid, scopeKey(group), mode,
                    toCsv(XPromptStore.getAppListFor(context, uid, packageName, scopeKey(group))), packageName);
            return mode;
        }

        // the state reply carries the app-list answer too, so this is not a second round trip
        state(context, uid, packageName, group, hookId);
        cached = APP_MODE.get(key);
        return cached == null ? XPromptStore.APP_NONE : cached;
    }

    /** The chosen packages for this app, from the answer this process already has. */
    public static List<String> appList(String packageName, int uid, String group) {
        List<String> byApp = APP_LIST_BY_APP.get(Str.toStringOrNull(packageName));
        if (byApp != null)
            return byApp;

        List<String> packages = APP_LIST.get(uid + "|" + Str.toStringOrNull(group));
        return packages == null ? new ArrayList<String>() : packages;
    }

    private static void cacheAppList(int uid, String group, int mode, String csv) {
        cacheAppList(uid, group, mode, csv, null);
    }

    /** Same, and filed against the app as well, which is what stops the second path asking. */
    private static void cacheAppList(int uid, String group, int mode, String csv, String packageName) {
        final String key = uid + "|" + Str.toStringOrNull(group);
        APP_MODE.put(key, mode);
        APP_MODE_STAMP.put(key, SystemClock.elapsedRealtime());

        List<String> packages = new ArrayList<>();
        if (!Str.isEmpty(csv))
            for (String entry : csv.split(",")) {
                String trimmed = entry.trim();
                if (!trimmed.isEmpty())
                    packages.add(trimmed);
            }

        APP_LIST.put(key, packages);

        if (!Str.isEmpty(packageName) && mode != XPromptStore.APP_NONE) {
            APP_MODE_BY_APP.put(packageName, new int[] { mode });
            APP_LIST_BY_APP.put(packageName, packages);
        }
    }

    private static String toCsv(List<String> packages) {
        StringBuilder sb = new StringBuilder();
        if (packages != null)
            for (String entry : packages) {
                if (Str.isEmpty(entry))
                    continue;
                if (sb.length() > 0)
                    sb.append(',');
                sb.append(entry);
            }
        return sb.toString();
    }

    /**
     * Configured answer, applied to whatever the call actually returned. System apps always stay -
     * that is what the user asked for - and a third-party app stays only when it was chosen.
     * Anything that is not a list is handed back untouched.
     */
    public static Object filterAppList(Object result, int uid, String group) {
        return filterAppList(result, null, uid, group);
    }

    /** Same, reading the answer filed against the app. */
    public static Object filterAppList(Object result, String packageName, int uid, String group) {
        final String scope = scopeKey(group);
        try {
            if (!(result instanceof List))
                return result;

            List<?> list = (List<?>) result;
            List<String> selected = appList(packageName, uid, scope);
            List<Object> kept = new ArrayList<>(list.size());

            for (Object item : list) {
                String entry = packageNameOf(item);
                if (entry == null || isSystemApp(item) || selected.contains(entry))
                    kept.add(item);
            }

            Log.i(TAG, Str.fm("App list filtered, kept=%s of %s, Selected=%s, Uid=%s",
                    kept.size(), list.size(), selected.size(), uid));

            return kept;
        } catch (Throwable e) {
            Log.e(TAG, "Failed to filter the app list, Error=" + e);
            return result;
        }
    }

    private static String packageNameOf(Object item) {
        if (item instanceof ApplicationInfo)
            return ((ApplicationInfo) item).packageName;
        if (item instanceof PackageInfo)
            return ((PackageInfo) item).packageName;
        return null;
    }

    private static boolean isSystemApp(Object item) {
        ApplicationInfo info = null;
        if (item instanceof ApplicationInfo)
            info = (ApplicationInfo) item;
        else if (item instanceof PackageInfo)
            info = ((PackageInfo) item).applicationInfo;

        // cannot tell: keep it, this must never hide more than the user asked for
        if (info == null)
            return true;

        return (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    public static boolean isAppListGroup(String group) {
        if (Str.isEmpty(group))
            return false;

        for (String appListGroup : APP_LIST_GROUPS)
            if (appListGroup.equalsIgnoreCase(group))
                return true;

        return false;
    }

    /** Session answers are grouped per app + group, beside the per hook ones. */
    private static String sessionGroupKey(String packageName, String group) {
        return "g|" + Str.toStringOrNull(packageName) + "|" + Str.toStringOrNull(group);
    }

    private static void remember(String key, boolean allow) {
        RECENT.put(key, new long[] { allow ? 1L : 0L, SystemClock.elapsedRealtime() });
    }

    /** State of one hook for one app, cached briefly because this runs on every hooked call. */
    public static int state(Context context, int uid, String packageName, String group, String hookId) {
        final String key = key(packageName, hookId);
        Long stamp = STATE_CACHE_STAMP.get(key);
        if (stamp != null) {
            long age = SystemClock.elapsedRealtime() - stamp;
            Integer cached = STATE_CACHE.get(key);
            if (cached != null && age < STATE_TTL_MS)
                return cached;
        }

        int state = OFF;
        if (isSelf(context, packageName)) {
            // same process: read the store directly, no bridge round trip
            state = XPromptStore.get(context, uid, hookId);
        } else {
            Bundle result = call(context, MODE_STATE, uid, packageName, group, hookId, 0L);
            if (result != null) {
                state = result.getInt(RESULT_STATE, OFF);
                if (isSupportedGroup(group)) {
                    String groupCacheKey = Str.toStringOrNull(packageName) + "|" + Str.toStringOrNull(group);
                    GROUP_STATE.put(groupCacheKey, result.getInt(RESULT_GROUP_STATE, OFF));
                    GROUP_STATE_STAMP.put(groupCacheKey, SystemClock.elapsedRealtime());
                }
                if (isAppListGroup(group))
                    cacheAppList(uid, scopeKey(group),
                            result.getInt(RESULT_APP_MODE, XPromptStore.APP_NONE),
                            result.getString(RESULT_APP_LIST, null), packageName);
            }
            else
                Log.w(TAG, "State query returned nothing, treating as off, Pkg=" + packageName + " Hook=" + hookId);
        }

        STATE_CACHE.put(key, state);
        STATE_CACHE_STAMP.put(key, SystemClock.elapsedRealtime());
        return state;
    }

    private static XPromptQueue.Request askRemote(Context context, int uid, String packageName,
                                                 String group, String hookId, String flight, long timeoutMs) {
        final String key = key(packageName, hookId);
        Bundle result;
        try {
            // flagged as in flight before the card can appear, so a second thread - or a second hook
            // of the same group - waits on this card instead of stacking another one
            IN_FLIGHT.put(flight, key);
            result = call(context, MODE_ASK, uid, packageName, group, hookId, timeoutMs);
        } finally {
            IN_FLIGHT.remove(flight);
        }

        if (result == null)
            return null;

        if (!result.getBoolean(RESULT_OK, false)) {
            Log.w(TAG, "Prompt was not answered, Pkg=" + packageName + " Hook=" + hookId);
            return null;
        }

        // build a small Request out of the answer so the caller has one shape to deal with
        XPromptQueue.Request request = XPromptQueue.create(packageName, hookId);
        request.allow = result.getBoolean(RESULT_ALLOW, false);
        request.tier = result.getInt(RESULT_TIER, TIER_ONCE);
        XPromptQueue.abandon(request.token, "answer delivered inline");
        return request;
    }

    private static Bundle call(Context context, String mode, int uid, String packageName, String group, String hookId, long timeoutMs) {
        IN_BRIDGE.set(Boolean.TRUE);
        try {
            Bundle extras = new Bundle();
            extras.putString(EXTRA_MODE, mode);
            extras.putString(EXTRA_PACKAGE, packageName);
            extras.putString(EXTRA_HOOK, hookId);
            extras.putString(EXTRA_GROUP, group);
            extras.putString(EXTRA_UID, String.valueOf(uid));
            extras.putString(EXTRA_TIMEOUT, String.valueOf(timeoutMs));

            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("Bridge %s Pkg=%s Hook=%s Uid=%s Timeout=%sms",
                        mode, packageName, hookId, uid, timeoutMs));

            Bundle result = XProxyContent.luaCall(context, METHOD, extras);
            if (result == null && DebugUtil.isDebug())
                Log.d(TAG, "Bridge returned null for mode=" + mode);

            return result;
        } catch (Throwable e) {
            Log.e(TAG, "Bridge call failed, mode=" + mode + " Pkg=" + packageName + " Error=" + e);
            return null;
        } finally {
            IN_BRIDGE.set(Boolean.FALSE);
        }
    }

    /** Is this hook group in scope? See SUPPORTED_GROUPS. */
    public static boolean isSupportedGroup(String group) {
        if (Str.isEmpty(group))
            return false;

        for (String supported : SUPPORTED_GROUPS)
            if (supported.equalsIgnoreCase(group))
                return true;

        return false;
    }

    public static String supportedGroups() {
        StringBuilder sb = new StringBuilder();
        for (String supported : SUPPORTED_GROUPS) {
            if (sb.length() > 0)
                sb.append(", ");
            sb.append(supported);
        }
        return sb.toString();
    }

    /** Tells the user what is actually blocking the prompt, instead of silently doing nothing. */
    public static void warnIfCannotPrompt(Context context) {
        if (context == null || canPrompt(context))
            return;

        toast(context, "Runtime Selection needs 'Display over other apps' to show its prompt");
    }

    private static boolean isSelf(Context context, String packageName) {
        try {
            return context != null && BuildConfig.APPLICATION_ID != null
                    && BuildConfig.APPLICATION_ID.equals(packageName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long timeoutFor(int uid) {
        // system_server and other system uids must never be parked for long
        return uid > 0 && uid < 10000 ? TIMEOUT_SYSTEM_MS : TIMEOUT_APP_MS;
    }

    /** Parse helpers - kept local so this class depends on as little as possible. */
    private static int toInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static long toLong(String value, long fallback) {
        try {
            return Long.parseLong(value.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String key(String packageName, String hookId) {
        return (Str.isEmpty(packageName) ? NO_HOOK : packageName) + "|" + (Str.isEmpty(hookId) ? NO_HOOK : hookId);
    }

    /**
     * The key a card that is already on screen is filed under.
     *
     * It is the GROUP, not the hook: an app that reads the sensor list and then the thermal sensor
     * two statements later is asking one question, and SensorManager.getSensorList and
     * SensorManager.getDefaultSensor used to put two cards on screen for it - "get sensors" then
     * "thermal sensors", as the report put it. One card per app and group means the second call
     * waits on the first answer and inherits it. The answer is still REMEMBERED per hook, so the
     * fine grained state, the circles and the store are unchanged.
     *
     * An app list group keeps its own key: that question is per app, not per group, and it already
     * answers for every one of its hooks through scopeKey().
     */
    private static String flightKey(String packageName, String group, String key) {
        if (Str.isEmpty(group) || isAppListGroup(group))
            return key;

        return "G|" + Str.toStringOrNull(packageName) + "|" + group;
    }

    public static String tierName(int tier) {
        switch (tier) {
            case TIER_SESSION: return "SESSION";
            case TIER_ALWAYS: return "ALWAYS";
            default: return "ONCE";
        }
    }

    /** Forget the "this session" answers; used by the UI action of the same name. */
    public static void resetSession() {
        int size = SESSION.size();
        SESSION.clear();
        RECENT.clear();
        IN_FLIGHT.clear();
        STATE_CACHE.clear();
        STATE_CACHE_STAMP.clear();
        Log.i(TAG, "Session answers cleared, count=" + size);
    }

    public static int sessionCount() {
        return SESSION.size();
    }

    // ==================================================================== APP SIDE

    /**
     * Entry point for every request that carries more than the seven strings of serve(). The old
     * serve(...) is untouched and still handles state and ask exactly as before.
     */
    public static Bundle serve(Context context, Bundle request) {
        if (request == null)
            return null;

        final String mode = request.getString(EXTRA_MODE);
        if (MODE_WRITE.equalsIgnoreCase(mode))
            return applyWrite(context, request);

        if (MODE_ANSWER.equalsIgnoreCase(mode))
            return applyAnswer(context, request);

        return serve(context,
                mode,
                request.getString(EXTRA_PACKAGE),
                request.getString(EXTRA_GROUP),
                request.getString(EXTRA_HOOK),
                request.getString(EXTRA_UID),
                request.getString(EXTRA_TIMEOUT));
    }

    /** The manager's copy of a write, applied to the store the hooks read. */
    private static Bundle applyWrite(Context context, Bundle request) {
        Bundle reply = new Bundle();
        reply.putBoolean(RESULT_OK, false);

        try {
            final String kind = request.getString(EXTRA_KIND);
            final String packageName = request.getString(EXTRA_PACKAGE);
            final String hookId = request.getString(EXTRA_HOOK);
            final String group = request.getString(EXTRA_GROUP);
            final String scope = request.getString(EXTRA_SCOPE);
            final int state = request.getInt(EXTRA_STATE, OFF);

            if (Str.isEmpty(kind)) {
                Log.w(TAG, "Write without a kind");
                return reply;
            }

            switch (kind) {
                case "hook":
                    XPromptStore.set(context, toInt(request.getString(EXTRA_UID), -1), hookId, state);
                    break;
                case "all": {
                    String[] hooks = request.getStringArray(EXTRA_HOOKS);
                    List<String> ids = new ArrayList<>();
                    if (hooks != null)
                        for (String id : hooks)
                            if (!Str.isEmpty(id))
                                ids.add(id);
                    XPromptStore.setAllIds(context, toInt(request.getString(EXTRA_UID), -1), ids, state);
                    break;
                }
                case "group":
                    XPromptStore.setGroup(context, toInt(request.getString(EXTRA_UID), -1), group, state);
                    break;
                case "appmode":
                    XPromptStore.setAppModeFor(context, toInt(request.getString(EXTRA_UID), -1),
                            request.getString(EXTRA_PACKAGE), scope, state);
                    break;
                case "applist": {
                    List<String> packages = new ArrayList<>();
                    String csv = request.getString(EXTRA_LIST);
                    if (!Str.isEmpty(csv))
                        for (String entry : csv.split(",")) {
                            String trimmed = entry.trim();
                            if (!trimmed.isEmpty())
                                packages.add(trimmed);
                        }
                    XPromptStore.setAppListFor(context, toInt(request.getString(EXTRA_UID), -1),
                            request.getString(EXTRA_PACKAGE), scope, packages);
                    break;
                }
                case "dump":
                    // nothing to apply: the reply carries the store, which is the whole point
                    break;
                case "purge":
                    XPromptStore.purgeUid(context, toInt(request.getString(EXTRA_UID), -1));
                    break;
                case "clearapp":
                    XPromptStore.clearAppList(context, toInt(request.getString(EXTRA_UID), -1), scope);
                    break;
                default:
                    Log.w(TAG, "Unknown write kind=" + kind);
                    return reply;
            }

            reply.putBoolean(RESULT_OK, true);

            // The whole store goes back with every reply: the manager then shows what the hooks will
            // actually read, instead of a second copy that can drift out of step.
            reply.putStringArray(EXTRA_DUMP, XPromptStore.dump(context));

            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("Write applied, Kind=%s Hook=%s Group=%s Scope=%s State=%s",

                        kind, hookId, group, scope, XPromptStore.stateName(state)));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to apply a write, Error=" + e);
        }

        return reply;
    }

    /** The card was answered: release the waiting call, and keep an app-list answer if there is one. */
    private static Bundle applyAnswer(Context context, Bundle request) {
        Bundle reply = new Bundle();
        reply.putBoolean(RESULT_OK, false);

        try {
            final String token = request.getString(EXTRA_TOKEN);
            final boolean allow = request.getBoolean(EXTRA_ALLOW, false);
            final int tier = request.getInt(RESULT_TIER, TIER_ONCE);

            final int uid = toInt(request.getString(EXTRA_UID), -1);
            final String scope = request.getString(EXTRA_SCOPE);
            final int appMode = request.getInt(RESULT_APP_MODE, -1);
            final String hookId = request.getString(EXTRA_HOOK);
            final String group = request.getString(EXTRA_GROUP);

            final String appPackage = request.getString(EXTRA_PACKAGE);

            if (appMode >= 0 && !Str.isEmpty(scope)) {
                XPromptStore.setAppModeFor(context, uid, appPackage, scope, appMode);

                String csv = request.getString(RESULT_APP_LIST);
                List<String> packages = new ArrayList<>();
                if (!Str.isEmpty(csv))
                    for (String entry : csv.split(",")) {
                        String trimmed = entry.trim();
                        if (!trimmed.isEmpty())
                            packages.add(trimmed);
                    }
                XPromptStore.setAppListFor(context, uid, appPackage, scope, packages);
                cacheAppList(uid, scope, appMode, csv, appPackage);
            }

            // "This session" is remembered by the asking process itself and dies with it. "Always" has
            // to outlive that process, so it is written into the store here. It is written for the whole
            // group as well as the hook: the group circle is what armed every hook of it, so one Always
            // must not turn into one card per hook. Writing the group flag is what makes that true, and
            // turning the circle off clears it again (AdapterGroup.setNotify).
            if (tier == TIER_ALWAYS && !isAppListGroup(group)) {
                final int always = allow ? ALLOW_ALWAYS : DENY_ALWAYS;
                if (!Str.isEmpty(hookId))
                    XPromptStore.set(context, uid, hookId, always);
                if (!Str.isEmpty(group))
                    XPromptStore.setGroup(context, uid, group, always);
                Log.i(TAG, Str.fm("Always answer stored, Allow=%s Hook=%s Group=%s Uid=%s",
                        allow, hookId, group, uid));
            }

            boolean released = XPromptQueue.resolve(token, allow, tier);
            reply.putBoolean(RESULT_OK, released);

            Log.i(TAG, Str.fm("Answer from the card, Token=%s Allow=%s Tier=%s AppMode=%s Released=%s",
                    token, allow, tierName(tier), XPromptStore.appModeName(appMode), released));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to apply an answer, Error=" + e);
        }

        return reply;
    }

    /**
     * Serves one bridge request. Called on a binder thread of this app, so blocking here is fine -
     * that is exactly how the asking process is held until the user decides.
     */
    public static Bundle serve(Context context, String mode, String packageName, String group, String hookId,
                               String uidText, String timeoutText) {
        Bundle reply = new Bundle();
        reply.putBoolean(RESULT_OK, false);

        final String requestMode = Str.isEmpty(mode) ? MODE_STATE : mode;
        final int uid = toInt(uidText, -1);
        final long timeout = toLong(timeoutText, TIMEOUT_APP_MS);

        if (Str.isEmpty(packageName) || Str.isEmpty(hookId)) {
            Log.w(TAG, "Bridge request without a package or hook, mode=" + requestMode);
            return reply;
        }

        if (MODE_STATE.equalsIgnoreCase(requestMode)) {
            int state = XPromptStore.get(context, uid, hookId);
            reply.putInt(RESULT_STATE, state);

            // the group flag and the app-list answer ride along, so a call costs one round trip and not two
            if (isSupportedGroup(group))
                reply.putInt(RESULT_GROUP_STATE, XPromptStore.getGroup(context, uid, group));

            if (isAppListGroup(group)) {
                String scope = scopeKey(group);
                reply.putInt(RESULT_APP_MODE, XPromptStore.getAppModeFor(context, uid, packageName, scope));
                reply.putString(RESULT_APP_LIST, toCsv(XPromptStore.getAppListFor(context, uid, packageName, scope)));
            }

            reply.putBoolean(RESULT_OK, true);
            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("State served=%s Pkg=%s Hook=%s",
                        XPromptStore.stateName(state), packageName, hookId));
            return reply;
        }

        return ask(context, uid, packageName, group, hookId, timeout);
    }

    private static Bundle ask(Context context, int uid, String packageName, String group, String hookId, long timeoutMs) {
        Bundle reply = new Bundle();
        reply.putBoolean(RESULT_OK, false);

        final long timeout = Math.max(500L, Math.min(timeoutMs, TIMEOUT_APP_MS));

        // One card per app + group: if this group's question is already on screen, wait on that
        // answer and hand it back in the same shape, instead of stacking a second card.
        final String askKey = flightKey(packageName, group, key(packageName, hookId));
        final String running = ASK_IN_FLIGHT.get(askKey);
        if (running != null) {
            XPromptQueue.Request shared = XPromptQueue.await(running, timeout);
            if (shared != null) {
                Log.i(TAG, Str.fm("Answer shared with a waiting group ask, Pkg=%s Group=%s Hook=%s Allow=%s",
                        packageName, group, hookId, shared.allow));
                return fill(reply, context, uid, packageName, group, hookId, shared);
            }

            Log.w(TAG, Str.fm("Shared group prompt gave no answer, Pkg=%s Group=%s Hook=%s",
                    packageName, group, hookId));
            return reply;
        }

        XPromptQueue.Request request = XPromptQueue.create(packageName, hookId);

        // the trail a log needs to show where a card stopped, if it stops again
        Log.i(TAG, Str.fm("Asking, Pkg=%s Group=%s Hook=%s Uid=%s Timeout=%sms Overlay=%s Pid=%s",
                packageName, group, hookId, uid, timeout, canPrompt(context), android.os.Process.myPid()));

        ASK_IN_FLIGHT.put(askKey, request.token);
        try {
            return askAndWait(context, uid, packageName, group, hookId, timeout, request, reply);
        } finally {
            ASK_IN_FLIGHT.remove(askKey);
        }
    }

    /** Everything after the card has been created: launch it, wait, and shape the reply. */
    private static Bundle askAndWait(Context context, int uid, String packageName, String group,
                                     String hookId, long timeout, XPromptQueue.Request request, Bundle reply) {
        if (!canPrompt(context)) {
            // Without the overlay permission the card cannot come up over another app, so fail fast
            // instead of holding the caller for ten seconds.
            XPromptQueue.abandon(request.token, "no overlay permission");
            Log.e(TAG, "Prompt skipped, XPrivacyLua may not draw over other apps " +
                    "(grant 'Display over other apps'), Pkg=" + packageName + " Hook=" + hookId);
            toast(context, "Runtime Selection: grant 'Display over other apps'");
            return reply;
        }

        if (!launch(context, request, uid, group, timeout)) {
            XPromptQueue.abandon(request.token, "activity did not start");
            return reply;
        }

        XPromptQueue.Request answered = XPromptQueue.await(request.token, timeout);
        if (answered == null) {
            Log.w(TAG, Str.fm("Prompt unanswered, denying, Pkg=%s Hook=%s", packageName, hookId));
            return reply;
        }

        return fill(reply, context, uid, packageName, group, hookId, answered);
    }

    /**
     * Turns one answer into the reply every caller expects.
     *
     * An "Always" is stored for the GROUP as well as for the hook that happened to trip the card.
     * The card was a question about the group - "allow access to sensors?" - so answering it must
     * release every hook of that group, not just SensorManager.getSensorList. Without this the app
     * was asked the same group question again for its next sensor call, which is the other half of
     * "they both must be filed under one prompt".
     */
    private static Bundle fill(Bundle reply, Context context, int uid, String packageName, String group,
                               String hookId, XPromptQueue.Request answered) {
        if (answered.tier == TIER_ALWAYS) {
            int state = answered.allow ? ALLOW_ALWAYS : DENY_ALWAYS;
            XPromptStore.set(context, uid, hookId, state);
            if (!Str.isEmpty(group))
                XPromptStore.setGroup(context, uid, group, state);
            Log.i(TAG, Str.fm("Standing answer stored=%s Pkg=%s Hook=%s Group=%s",
                    XPromptStore.stateName(state), packageName, hookId, group));
        } else if (answered.tier == TIER_SESSION) {
            Log.i(TAG, Str.fm("Session answer kept on the asking side, Pkg=%s Hook=%s", packageName, hookId));
        }

        reply.putBoolean(RESULT_OK, true);
        reply.putBoolean(RESULT_ALLOW, answered.allow);
        reply.putInt(RESULT_TIER, answered.tier);

        // for the list groups the answer is what the prompt stored, not the allow flag
        if (isAppListGroup(group)) {
            String scope = scopeKey(group);
            reply.putInt(RESULT_APP_MODE, XPromptStore.getAppModeFor(context, uid, packageName, scope));
            reply.putString(RESULT_APP_LIST, toCsv(XPromptStore.getAppListFor(context, uid, packageName, scope)));
        }

        return reply;
    }

    public static boolean canPrompt(Context context) {
        // This runs inside system_server, whose context has no package of its own, so the app-op
        // check cannot answer for it - and system_server is allowed to put a window up regardless.
        if (android.os.Process.myUid() == android.os.Process.SYSTEM_UID)
            return true;

        try {
            return Settings.canDrawOverlays(context);
        } catch (Throwable e) {
            // a check that cannot answer must not be the reason no card appears; try to show it and
            // let the launch fail loudly if the permission really is missing
            Log.e(TAG, "Failed to check the overlay permission, trying anyway, Error=" + e);
            return true;
        }
    }

    private static boolean launch(Context context, XPromptQueue.Request request, int uid, String group, long timeoutMs) {
        try {
            // Named explicitly, not from the context: this runs inside system_server, whose package
            // is "android", so new Intent(context, XPromptActivity.class) would point at the wrong app.
            Intent intent = new Intent();
            intent.setClassName(BuildConfig.APPLICATION_ID, XPromptActivity.class.getName());
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            intent.putExtra(EXTRA_TOKEN, request.token);
            intent.putExtra(EXTRA_PACKAGE, request.packageName);
            intent.putExtra(EXTRA_HOOK, request.hookId);
            intent.putExtra(EXTRA_GROUP, group);
            intent.putExtra(EXTRA_UID, String.valueOf(uid));
            intent.putExtra(EXTRA_TIMEOUT, String.valueOf(timeoutMs));

            context.startActivity(intent);
            Log.i(TAG, Str.fm("Prompt shown, Pkg=%s Group=%s Hook=%s Timeout=%sms",
                    request.packageName, group, request.hookId, timeoutMs));
            return true;
        } catch (Throwable e) {
            Log.e(TAG, "Failed to show the prompt, Pkg=" + request.packageName + " Error=" + e);
            return false;
        }
    }

    /** Toast that survives being called from a binder thread. */
    private static void toast(final Context context, final String text) {
        if (context == null)
            return;

        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    Toast.makeText(context.getApplicationContext(), text, Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) { }
            });
        } catch (Throwable e) {
            Log.w(TAG, "Failed to post the toast, Error=" + e);
        }
    }

    /**
     * Fires a prompt for testing, without waiting for a hooked app to trip one. The answer is logged
     * and toasted; nothing is stored.
     */
    public static void selfTest(final Context context) {
        if (context == null)
            return;

        final Context app = context.getApplicationContext();
        final XPromptQueue.Request request = XPromptQueue.create(app.getPackageName(), "selftest");

        Log.i(TAG, Str.fm("Self test prompt, Token=%s Overlay=%s Supported=%s",
                request.token, canPrompt(app), supportedGroups()));

        launch(app, request, android.os.Process.myUid(), SUPPORTED_GROUPS[0], TIMEOUT_APP_MS);
        toast(app, "Test prompt fired");

        new Thread(() -> {
            XPromptQueue.Request answered = XPromptQueue.await(request.token, TIMEOUT_APP_MS);
            String text = answered == null
                    ? "Test prompt: no answer, that is a deny"
                    : "Test prompt: allow=" + answered.allow + " tier=" + tierName(answered.tier);

            Log.i(TAG, text);
            toast(app, text);
        }, "runtime-selftest").start();
    }

    /** Small helper so the UI can say what a state means. */
    public static String describe(int state) {
        switch (state) {
            case ASK: return "ask";
            case DENY_ALWAYS: return "deny always";
            case ALLOW_ALWAYS: return "allow always";
            default: return "off";
        }
    }
}
