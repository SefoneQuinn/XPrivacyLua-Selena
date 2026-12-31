/*
    Runtime Selection - one place for every answer the user gave.

    Everything is kept per **uid**, not per package name, because that is the lifetime the answer has:
    an app that is removed or reinstalled gets a new uid, so its old answers are not found any more,
    and the removal receiver purges the rest.

      per uid + hook    the flag that decides whether that hook asks at all
                        OFF / ASK / DENY_ALWAYS / ALLOW_ALWAYS
      per uid + group   the whole-group flag, used by the app list, and the answer for groups that are
                        not a yes/no question (mode + the configured packages)

    Keys are "p|<uid>|<hookId>", "g|<uid>|<group>", "a|<uid>|<scope>", "s|<uid>|<scope>". The '|'
    separator is not legal in a hook id, so the keys can be taken apart again.

    Two processes, one answer
    -------------------------
    The hooks read the copy that lives in system_server (that is where the bridge runs). The manager
    writes from its own process. So:
      - every write goes over the command channel, through ONE thread, in the order the user made it.
        Sending them from a thread each (as this did at first) let an older "on" arrive after a newer
        "off", which left the hooks asking while the list showed the option off;
      - every reply carries the whole store back, so the manager's view is the server's view and not a
        hopeful local copy;
      - a write that does not get through is retried and then logged loudly, instead of being dropped.

    A "once" answer is not stored here at all. It lives in the asking process (XAndroidPrompt.SESSION),
    so it lasts exactly as long as that app is running and no longer.
 */

package eu.faircode.xlua.x.runtime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.api.XProxyContent;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.utils.ListUtil;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHook;
import eu.faircode.xlua.x.xlua.LibUtil;

public final class XPromptStore {
    private static final String TAG = LibUtil.generateTag(XPromptStore.class);

    private static final String PREF_FILE = "runtime_selection3";
    private static final char SEP = '|';
    private static final String KEY_HOOK = "p" + SEP;
    private static final String KEY_GROUP = "g" + SEP;
    private static final String KEY_MODE = "a" + SEP;
    private static final String KEY_LIST = "s" + SEP;
    /**
     * Prefix for an answer stored against the app rather than the uid. The same app reaches the app
     * list from more than one path (its own process, and the system process) and the two do not always
     * report the same uid, so keying an answer by uid alone made the second path think nothing had been
     * configured and ask again. Every app-list answer is written under both keys now.
     */
    private static final String KEY_APP = "p:";

    public static final int OFF = 0;
    public static final int ASK = 1;
    public static final int DENY_ALWAYS = 2;
    public static final int ALLOW_ALWAYS = 3;

    // answers for the app list, per uid + group
    public static final int APP_NONE = 0;
    public static final int APP_ALLOW_ALL = 1;
    public static final int APP_DENY_ALL = 2;
    public static final int APP_CONFIGURED = 3;

    /** The manager's view of system_server's store, key -> value. Authoritative once loaded. */
    private static String processTag = null;

    private static final Map<String, String> SERVER = new HashMap<>();
    private static volatile boolean serverLoaded = false;

    /**
     * uids this process has written Runtime Selection state for.
     *
     * The mirror in SERVER is filled by system_server and is the right source for an app nobody has
     * touched here, but it lags a write by one binder round trip. Counting it right after a tap is
     * what made the app level circle refuse to turn on (the write was not in the mirror yet) or to
     * turn off again (the removed flag was still in it). Once this process has written for a uid, the
     * local store is the truth and the mirror only fills in what the local store does not know.
     */
    private static final java.util.Set<Integer> LOCAL_AUTHORITY =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Integer>());

    /** One thread, so writes reach system_server in the order they were made. */
    private static final ExecutorService MIRROR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "runtime-mirror");
        thread.setDaemon(true);
        return thread;
    });

    /** uid -> number of flagged hooks. Dropped on every write, rebuilt on the next read. */
    private static volatile Map<Integer, Integer> counts = null;

    private XPromptStore() { }

    /**
     * The store's own copy, ONE FILE PER PROCESS.
     *
     * This file used to be shared by the main process and the ":vxp" provider process. Two processes
     * holding the same SharedPreferences file each keep their own in-memory copy and write the whole
     * file back on apply(), so whichever wrote last silently restored the other's older values. That
     * is what "half the circles switched on, the rest did not" was: the UI wrote 40 hooks, the
     * provider wrote its own view of the same file, and the two clobbered each other. A file per
     * process cannot lose a write it never had.
     *
     * The value the hooks read still comes from system_server (see LOCAL_AUTHORITY / SERVER), which
     * is the only copy every process talks to.
     */
    private static SharedPreferences prefs(Context context) {
        Context usable = context;
        try {
            Context app = context.getApplicationContext();
            if (app != null)
                usable = app;
        } catch (Throwable e) {
            Log.w(TAG, "No application context here, using the context as it is, Error=" + e);
        }

        String file = PREF_FILE + "_" + processTag();
        SharedPreferences own = usable.getSharedPreferences(file, Context.MODE_PRIVATE);
        if (own.getAll().isEmpty())
            migrateLegacy(usable, own);
        return own;
    }

    /** "main", "vxp", ... - enough to keep two processes out of each other's file. */
    private static String processTag() {
        if (processTag != null)
            return processTag;

        String name = null;
        try {
            name = android.app.Application.getProcessName();
        } catch (Throwable ignored) {
        }

        if (Str.isEmpty(name)) {
            try {
                java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.FileReader("/proc/self/cmdline"));
                String line = reader.readLine();
                reader.close();
                if (line != null) {
                    int end = line.indexOf(0);
                    name = end < 0 ? line : line.substring(0, end);
                }
            } catch (Throwable ignored) {
            }
        }

        if (Str.isEmpty(name)) {
            processTag = "main";
            return processTag;
        }

        int colon = name.lastIndexOf(':');
        String tag = colon < 0 ? "main" : name.substring(colon + 1);
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < tag.length(); i++) {
            char c = tag.charAt(i);
            safe.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ? c : '_');
        }

        processTag = safe.length() == 0 ? "main" : safe.toString();
        return processTag;
    }

    /**
     * One time: the pre-process-scoped file this build replaced. Copy it in, so nobody loses the
     * selection they already had, then leave the old file alone (another process may still read it).
     */
    private static void migrateLegacy(Context context, SharedPreferences target) {
        try {
            SharedPreferences legacy = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            Map<String, ?> all = legacy.getAll();
            if (all == null || all.isEmpty())
                return;

            SharedPreferences.Editor editor = target.edit();
            for (Map.Entry<String, ?> entry : all.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Integer)
                    editor.putInt(entry.getKey(), (Integer) value);
                else if (value instanceof String)
                    editor.putString(entry.getKey(), (String) value);
            }
            editor.apply();
            Log.i(TAG, "Migrated " + all.size() + " entr(ies) into the per-process store " + processTag());
        } catch (Throwable e) {
            Log.w(TAG, "Failed to migrate the legacy store, Error=" + e);
        }
    }

    /** system_server: the side the hooks read from, so it never mirrors or loads anything. */
    private static boolean isServerSide() {
        return android.os.Process.myUid() == android.os.Process.SYSTEM_UID;
    }

    // ------------------------------------------------------------------ talking to system_server

    private static Bundle payload(String kind, int uid, String hookId, String group, int state) {
        Bundle bundle = new Bundle();
        bundle.putString(XAndroidPrompt.EXTRA_MODE, XAndroidPrompt.MODE_WRITE);
        bundle.putString(XAndroidPrompt.EXTRA_KIND, kind);
        bundle.putString(XAndroidPrompt.EXTRA_UID, String.valueOf(uid));
        bundle.putString(XAndroidPrompt.EXTRA_HOOK, hookId);
        bundle.putString(XAndroidPrompt.EXTRA_GROUP, group);
        bundle.putInt(XAndroidPrompt.EXTRA_STATE, state);
        return bundle;
    }

    private static Context usable(Context context) {
        try {
            Context app = context.getApplicationContext();
            return app == null ? context : app;
        } catch (Throwable e) {
            return context;
        }
    }

    /**
     * Read the whole store from system_server. Called when the list loads and after the first write,
     * so what the list shows is what the hooks see instead of a second copy that can drift.
     */
    public static void refresh(Context context) {
        // Re-read allowed on every list load now: the dump merges (see applyDump) instead of
        // replacing, so it can pick up what the prompt process wrote without undoing this one's
        // writes. Before, one refresh per process was all there ever was.
        if (context == null || isServerSide())
            return;

        final Context app = usable(context);
        submit(() -> {
            Bundle request = payload("dump", -1, null, null, 0);
            Bundle reply = send(app, request, 1);
            if (reply != null)
                applyDump(app, reply);
        });
    }

    private static void submit(Runnable work) {
        try {
            MIRROR.execute(work);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to queue a store write, Error=" + e);
        }
    }

    private static Bundle send(Context app, Bundle request, int attempts) {
        String lastError = "none";
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                Bundle reply = XProxyContent.luaCall(app, XAndroidPrompt.METHOD, request);
                if (reply != null && reply.getBoolean(XAndroidPrompt.RESULT_OK, false))
                    return reply;

                lastError = reply == null ? "null reply" : "not ok";
            } catch (Throwable e) {
                lastError = String.valueOf(e);
            }

            if (attempt < attempts)
                try {
                    Thread.sleep(120L);
                } catch (InterruptedException ignored) { }
        }

        Log.e(TAG, "Runtime Selection write did not reach system_server after " + attempts
                + " attempt(s), kind=" + (request == null ? "?" : request.getString(XAndroidPrompt.EXTRA_KIND))
                + " last=" + lastError);
        return null;
    }

    private static void mirror(Context context, final Bundle payload) {
        if (context == null || isServerSide() || payload == null)
            return;

        final Context app = usable(context);
        submit(() -> {
            Bundle reply = send(app, payload, 3);
            if (reply != null)
                applyDump(app, reply);
        });
    }

    /** Is this key one this process wrote itself? Those are never dropped by a dump. */
    private static boolean localHas(Context context, String key) {
        try {
            return prefs(context).getAll().containsKey(key);
        } catch (Throwable e) {
            return false;
        }
    }

    /** Replace the manager's view with the store system_server just handed back. */
    static void applyDump(Context context, Bundle reply) {
        try {
            String[] entries = reply.getStringArray(XAndroidPrompt.EXTRA_DUMP);
            if (entries == null)
                return;

            // The dump no longer clears the map blindly: a key this process wrote and the server has
            // not answered with yet would vanish, and the circle would blink off on its own.
            java.util.Set<String> incoming = new java.util.HashSet<>();
            synchronized (SERVER) {
                for (String entry : entries) {
                    if (Str.isEmpty(entry))
                        continue;

                    int cut = entry.indexOf('=');
                    if (cut > 0)
                        incoming.add(entry.substring(0, cut));
                }

                SERVER.keySet().removeIf(key -> !incoming.contains(key) && !localHas(context, key));

                for (String entry : entries) {
                    if (Str.isEmpty(entry))
                        continue;

                    int cut = entry.indexOf('=');
                    if (cut <= 0)
                        continue;

                    SERVER.put(entry.substring(0, cut), entry.substring(cut + 1));
                }
                serverLoaded = true;
            }

            counts = null;
            if (DebugUtil.isDebug())
                Log.d(TAG, "Store view loaded from system_server, entries=" + entries.length);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to apply the store view, Error=" + e);
        }
    }

    // ------------------------------------------------------------------ reading, one way only

    /**
     * Read one key. THIS PROCESS'S OWN WRITE WINS; the system_server copy is only the fallback.
     *
     * It used to be the other way round: once a dump had arrived, every read came from that dump and
     * the local file was ignored. A write is answered by the server asynchronously (and the queue can
     * be behind), so the circle was repainted from the state that existed BEFORE the tap. That is the
     * "I tap it again and nothing happens" report, and the "the ones that were off turn on" report is
     * the same lag seen from the other side: an older dump arriving after a newer write.
     *
     * Reads are now answered by what this process wrote, immediately and always. The dump stays as
     * the view of everything other processes wrote.
     */
    private static String raw(Context context, String key) {
        try {
            Object value = prefs(context).getAll().get(key);
            if (value != null)
                return String.valueOf(value);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to read " + key + ", Error=" + e);
        }

        // A SELECTION (a hook flag or a group flag) is answered by this process's own file and by
        // nothing else. It is the only writer of selections, the file survives restarts, and the
        // write is atomic - so the file IS the state.
        //
        // The dump is deliberately not consulted for these. It lags by a round trip, so a stale entry
        // for a key we just cleared would come back and paint the circle on again: that is the
        // "I switch it off and it turns itself back on" report. An ANSWER (an "always" the prompt
        // process stored) can still come from the dump, because the prompt process is the one that
        // writes those.
        if (serverLoaded && isAnswerKey(key)) {
            synchronized (SERVER) {
                return SERVER.get(key);
            }
        }

        return null;
    }

    private static String modeKey(int uid, String group) { return KEY_MODE + uid + SEP + Str.toStringOrNull(group); }

    private static String modeKeyFor(String packageName, String group) { return KEY_MODE + KEY_APP + Str.toStringOrNull(packageName) + SEP + Str.toStringOrNull(group); }

    private static String listKey(int uid, String group) { return KEY_LIST + uid + SEP + Str.toStringOrNull(group); }

    private static String listKeyFor(String packageName, String group) { return KEY_LIST + KEY_APP + Str.toStringOrNull(packageName) + SEP + Str.toStringOrNull(group); }

    private static boolean isAnswerKey(String key) {
        return key != null && (key.startsWith(KEY_MODE) || key.startsWith(KEY_LIST));
    }

    private static int rawInt(Context context, String key, int fallback) {
        String value = raw(context, key);
        if (Str.isEmpty(value))
            return fallback;

        try {
            return Integer.parseInt(value);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    /** The whole store as "key=value", written by system_server so both sides show the same thing. */
    public static String[] dump(Context context) {
        if (context == null)
            return new String[0];

        try {
            Map<String, ?> all = prefs(context).getAll();
            if (all == null || all.isEmpty())
                return new String[0];

            List<String> entries = new ArrayList<>(all.size());
            for (Map.Entry<String, ?> entry : all.entrySet())
                entries.add(entry.getKey() + "=" + Str.toStringOrNull(entry.getValue()));

            return entries.toArray(new String[0]);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to dump the store, Error=" + e);
            return new String[0];
        }
    }

    // ------------------------------------------------------------------ per uid + hook

    public static int get(Context context, int uid, String hookId) {
        if (context == null || uid < 0 || Str.isEmpty(hookId))
            return OFF;

        return rawInt(context, KEY_HOOK + uid + SEP + Str.toStringOrNull(hookId), OFF);
    }

    public static void set(Context context, int uid, String hookId, int state) {
        if (context == null || uid < 0 || Str.isEmpty(hookId))
            return;

        try {
            LOCAL_AUTHORITY.add(uid);
            String key = KEY_HOOK + uid + SEP + Str.toStringOrNull(hookId);
            // OFF is the absence of a state, not a state. Storing it left a key behind for every hook
            // that had ever been switched off, and the app row counts keys to decide whether anything
            // is asking - so an app whose Runtime Selection was entirely off still showed armed.
            if (state == OFF)
                prefs(context).edit().remove(key).apply();
            else
                prefs(context).edit().putInt(key, state).apply();

            counts = null;
            mirror(context, payload("hook", uid, hookId, null, state));
            // Per hook at debug: a group switch writes dozens of these and the I level turned the
            // log into a flood (1100+ lines for two taps in the report this build is fixing).
            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("Runtime Selection state=%s Uid=%s Hook=%s", stateName(state), uid, hookId));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to write state, Uid=" + uid + " Hook=" + hookId + " Error=" + e);
        }
    }

    /** Flags every hook of that app. Returns how many were written. */
    public static int setAll(Context context, int uid, Collection<XHook> hooks, int state) {
        if (context == null || uid < 0 || !ListUtil.isValid(hooks))
            return 0;

        List<String> ids = new ArrayList<>();
        for (XHook hook : hooks)
            if (hook != null && !Str.isEmpty(hook.getObjectId()))
                ids.add(hook.getObjectId());

        return setAllIds(context, uid, ids, state);
    }

    public static int setAllIds(Context context, int uid, Collection<String> hookIds, int state) {
        if (context == null || uid < 0 || !ListUtil.isValid(hookIds))
            return 0;

        SharedPreferences.Editor editor = prefs(context).edit();
        List<String> ids = new ArrayList<>();
        int count = 0;
        for (String hookId : hookIds) {
            if (Str.isEmpty(hookId))
                continue;

            if (state == OFF)
                editor.remove(KEY_HOOK + uid + SEP + hookId);
            else
                editor.putInt(KEY_HOOK + uid + SEP + hookId, state);

            ids.add(hookId);
            count++;
        }

        try {
            editor.apply();
            counts = null;

            Bundle bulk = payload("all", uid, null, null, state);
            bulk.putStringArray(XAndroidPrompt.EXTRA_HOOKS, ids.toArray(new String[0]));
            mirror(context, bulk);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to write states, Uid=" + uid + " Error=" + e);
            return 0;
        }

        LOCAL_AUTHORITY.add(uid);
        Log.i(TAG, Str.fm("Runtime Selection state=%s for %s hook(s), Uid=%s", stateName(state), count, uid));
        return count;
    }

    /**
     * One selection, written once: every hook of a group (or of an app) plus that group's flag, in a
     * single prefs edit and a single mirror, instead of one provider round trip per hook.
     *
     * Two things follow from that, and both were broken before: the switch is all or nothing (the
     * "half of the circles turned on, tap again and the other half flips" report came from 40
     * separate writes of which some were lost), and a group switch no longer takes 40 round trips.
     */
    public static int setSelection(Context context, int uid, Collection<String> hookIds, String group, int state) {
        List<String> groups = new ArrayList<>();
        if (!Str.isEmpty(group))
            groups.add(group);
        return setSelection(context, uid, hookIds, groups, state);
    }

    /**
     * The same, for a set of groups: a category switch covers every group in it, and writing them
     * one call at a time is what let a category end up half switched.
     */
    public static int setSelection(Context context, int uid, Collection<String> hookIds,
                                   Collection<String> groups, int state) {
        if (context == null || uid < 0)
            return 0;

        List<String> ids = new ArrayList<>();
        if (hookIds != null)
            for (String hookId : hookIds)
                if (!Str.isEmpty(hookId))
                    ids.add(hookId);

        List<String> names = new ArrayList<>();
        if (groups != null)
            for (String name : groups)
                if (!Str.isEmpty(name))
                    names.add(name);

        if (ids.isEmpty() && names.isEmpty())
            return 0;

        try {
            LOCAL_AUTHORITY.add(uid);

            SharedPreferences.Editor editor = prefs(context).edit();
            for (String hookId : ids) {
                String key = KEY_HOOK + uid + SEP + hookId;
                if (state == OFF)
                    editor.remove(key);
                else
                    editor.putInt(key, state);
            }

            for (String name : names) {
                String key = KEY_GROUP + uid + SEP + name;
                if (state == OFF)
                    editor.remove(key);
                else
                    editor.putInt(key, state);
            }

            editor.apply();
            counts = null;

            if (!ids.isEmpty()) {
                Bundle bulk = payload("all", uid, null, null, state);
                bulk.putStringArray(XAndroidPrompt.EXTRA_HOOKS, ids.toArray(new String[0]));
                mirror(context, bulk);
            }

            for (String name : names)
                mirror(context, payload("group", uid, null, name, state));

            Log.i(TAG, Str.fm("Runtime Selection %s set for %s hook(s) + %s group(s), Uid=%s",
                    stateName(state), ids.size(), names.size(), uid));
            return ids.size();
        } catch (Throwable e) {
            Log.e(TAG, "Failed to write a selection, Uid=" + uid + " Groups=" + names.size() + " Error=" + e);
            return 0;
        }
    }

    /**
     * How many things this app asks about: hook flags plus the whole-group flags the Groups screen
     * writes. Group flags were not counted at all, so an app armed through a group looked unarmed and
     * the app level circle could neither be switched on nor off.
     *
     * Reads the local store first. The mirror is consulted only for a uid this process has not
     * written for - see LOCAL_AUTHORITY.
     */
    public static int countEnabled(Context context, int uid) {
        return countEnabled(context, uid, null);
    }

    /**
     * Same, but only hooks in `knownHookIds` are counted.
     *
     * This is what keeps the app level circle honest: a flag for a hook that the app no longer has
     * (an old id, a hook removed from the collection, a leftover from an older build) used to keep
     * the circle lit forever - "I switched everything off and the dot stays on". A group flag is
     * always counted, because a group flag is a real answer about a real group.
     */
    public static int countEnabled(Context context, int uid, Collection<String> knownHookIds) {
        if (context == null || uid < 0)
            return 0;

        java.util.Set<String> known = null;
        if (knownHookIds != null && !knownHookIds.isEmpty())
            known = new java.util.HashSet<>(knownHookIds);

        // Only this process's file: a selection is a thing this process wrote, atomically, and the
        // dump lags by a round trip. Counting the dump as well is what made the app level circle stay
        // lit after everything had been switched off, and made it blink back on after a purge.
        java.util.Set<String> on = new java.util.HashSet<>();

        try {
            for (Map.Entry<String, ?> entry : prefs(context).getAll().entrySet()) {
                String key = entry.getKey();
                if (!key.startsWith(KEY_HOOK) && !key.startsWith(KEY_GROUP))
                    continue;
                if (!belongsTo(key, uid))
                    continue;
                if (known != null && key.startsWith(KEY_HOOK) && !known.contains(key.substring((KEY_HOOK + uid + SEP).length())))
                    continue;

                Object raw = entry.getValue();
                if (raw == null || "0".equals(String.valueOf(raw).trim()))
                    continue;

                on.add(key);
            }
        } catch (Throwable e) {
            Log.w(TAG, "Failed to count local states, Uid=" + uid + " Error=" + e);
        }

        return on.size();
    }

    /** Is this key owned by uid? Keys look like "h|123|id" and "g|123|Group.Name". */
    private static boolean belongsTo(String key, int uid) {
        int cut = key.indexOf(SEP);
        if (cut < 0 || cut + 1 >= key.length())
            return false;

        String rest = key.substring(cut + 1);
        int bar = rest.indexOf(SEP);
        if (bar >= 0)
            rest = rest.substring(0, bar);

        try {
            return Integer.parseInt(rest) == uid;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** The whole-group flag the Groups screen sets: every hook of that group inherits it. */
    public static int getGroup(Context context, int uid, String group) {
        if (context == null || uid < 0 || Str.isEmpty(group))
            return OFF;

        return rawInt(context, KEY_GROUP + uid + SEP + Str.toStringOrNull(group), OFF);
    }

    public static void setGroup(Context context, int uid, String group, int state) {
        if (context == null || uid < 0 || Str.isEmpty(group))
            return;

        try {
            String key = KEY_GROUP + uid + SEP + Str.toStringOrNull(group);
            if (state == OFF)
                prefs(context).edit().remove(key).apply();
            else
                prefs(context).edit().putInt(key, state).apply();

            counts = null;
            mirror(context, payload("group", uid, null, group, state));
            LOCAL_AUTHORITY.add(uid);
            Log.i(TAG, Str.fm("Runtime Selection group state=%s Uid=%s Group=%s", stateName(state), uid, group));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to write group state, Uid=" + uid + " Group=" + group + " Error=" + e);
        }
    }

    // ------------------------------------------------------------------ per uid + group (app list)

    public static int getAppMode(Context context, int uid, String group) {
        if (context == null || Str.isEmpty(group))
            return APP_NONE;

        return rawInt(context, modeKey(uid, group), APP_NONE);
    }

    /**
     * The app-list answer for this app, uid first and package second.
     *
     * @see #KEY_APP for why the package key exists
     */
    public static int getAppModeFor(Context context, int uid, String packageName, String group) {
        if (context == null || Str.isEmpty(group))
            return APP_NONE;

        int mode = rawInt(context, modeKey(uid, group), APP_NONE);
        if (mode != APP_NONE || Str.isEmpty(packageName))
            return mode;

        return rawInt(context, modeKeyFor(packageName, group), APP_NONE);
    }

    /** Writes the answer for this uid and for the app as a whole. */
    public static void setAppModeFor(Context context, int uid, String packageName, String group, int mode) {
        if (context != null && !Str.isEmpty(group) && !Str.isEmpty(packageName))
            try {
                prefs(context).edit().putInt(modeKeyFor(packageName, group), mode).apply();
            } catch (Throwable e) {
                Log.e(TAG, "Failed to write the app list mode for the package, Error=" + e);
            }

        setAppMode(context, uid, group, mode);
    }

    public static void setAppMode(Context context, int uid, String group, int mode) {
        if (context == null || Str.isEmpty(group))
            return;

        try {
            prefs(context).edit().putInt(modeKey(uid, group), mode).apply();

            Bundle bundle = payload("appmode", uid, null, null, mode);
            bundle.putString(XAndroidPrompt.EXTRA_SCOPE, group);
            mirror(context, bundle);

            Log.i(TAG, Str.fm("App list mode=%s Uid=%s Group=%s", appModeName(mode), uid, group));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to write app list mode, Uid=" + uid + " Error=" + e);
        }
    }

    public static List<String> getAppList(Context context, int uid, String group) {
        if (context == null || Str.isEmpty(group))
            return new ArrayList<>();

        return parseList(raw(context, listKey(uid, group)));
    }

    /** The chosen packages for this app, uid first and package second. @see #KEY_APP */
    public static List<String> getAppListFor(Context context, int uid, String packageName, String group) {
        if (context == null || Str.isEmpty(group))
            return new ArrayList<>();

        String csv = raw(context, listKey(uid, group));
        if (Str.isEmpty(csv) && !Str.isEmpty(packageName))
            csv = raw(context, listKeyFor(packageName, group));

        return parseList(csv);
    }

    private static List<String> parseList(String csv) {
        List<String> packages = new ArrayList<>();
        if (Str.isEmpty(csv))
            return packages;

        for (String entry : csv.split(",")) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty())
                packages.add(trimmed);
        }

        return packages;
    }

    /** Writes the chosen packages for this uid and for the app as a whole. */
    public static void setAppListFor(Context context, int uid, String packageName, String group, Collection<String> packages) {
        if (context != null && !Str.isEmpty(group) && !Str.isEmpty(packageName)) {
            StringBuilder sb = new StringBuilder();
            if (packages != null)
                for (String entry : packages) {
                    if (Str.isEmpty(entry))
                        continue;
                    if (sb.length() > 0)
                        sb.append(',');
                    sb.append(entry);
                }
            try {
                prefs(context).edit().putString(listKeyFor(packageName, group), sb.toString()).apply();
            } catch (Throwable e) {
                Log.e(TAG, "Failed to write the app list for the package, Error=" + e);
            }
        }

        setAppList(context, uid, group, packages);
    }

    public static void setAppList(Context context, int uid, String group, Collection<String> packages) {
        if (context == null || Str.isEmpty(group))
            return;

        StringBuilder sb = new StringBuilder();
        if (packages != null)
            for (String entry : packages) {
                if (Str.isEmpty(entry))
                    continue;
                if (sb.length() > 0)
                    sb.append(',');
                sb.append(entry);
            }

        try {
            prefs(context).edit().putString(listKey(uid, group), sb.toString()).apply();

            Bundle bundle = payload("applist", uid, null, null, 0);
            bundle.putString(XAndroidPrompt.EXTRA_SCOPE, group);
            bundle.putString(XAndroidPrompt.EXTRA_LIST, sb.toString());
            mirror(context, bundle);

            Log.i(TAG, Str.fm("App list stored, %s package(s), Uid=%s Group=%s", packages == null ? 0 : packages.size(), uid, group));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to write app list, Uid=" + uid + " Error=" + e);
        }
    }

    public static void clearAppList(Context context, int uid, String group) {
        if (context == null || Str.isEmpty(group))
            return;

        try {
            prefs(context).edit()
                    .remove(modeKey(uid, group))
                    .remove(listKey(uid, group))
                    .apply();

            Bundle bundle = payload("clearapp", uid, null, null, 0);
            bundle.putString(XAndroidPrompt.EXTRA_SCOPE, group);
            mirror(context, bundle);

            Log.i(TAG, "App list answer cleared, Uid=" + uid + " Group=" + group);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to clear app list, Uid=" + uid + " Error=" + e);
        }
    }

    // ------------------------------------------------------------------ housekeeping

    /**
     * Clear every GROUP flag of a category, including groups the caller does not know about.
     *
     * A category switch used to clear only the groups the adapter happened to hold, so a leftover
     * flag for one group in it kept the category circle lit - "I switch the category off and it comes
     * back on by itself".
     */
    public static int clearGroupPrefix(Context context, int uid, String prefix) {
        if (context == null || uid < 0 || Str.isEmpty(prefix))
            return 0;

        try {
            SharedPreferences prefs = prefs(context);
            String head = KEY_GROUP + uid + SEP;
            List<String> removed = new ArrayList<>();

            SharedPreferences.Editor editor = prefs.edit();
            for (String key : new ArrayList<>(prefs.getAll().keySet())) {
                if (!key.startsWith(head))
                    continue;

                String name = key.substring(head.length());
                if (name.equals(prefix) || name.startsWith(prefix + ".")) {
                    editor.remove(key);
                    removed.add(name);
                }
            }
            editor.apply();

            for (String name : removed) {
                synchronized (SERVER) {
                    SERVER.remove(head + name);
                }
                mirror(context, payload("group", uid, null, name, OFF));
            }

            if (!removed.isEmpty())
                Log.i(TAG, "Runtime Selection cleared " + removed.size() + " group flag(s) of " + prefix + ", Uid=" + uid);

            return removed.size();
        } catch (Throwable e) {
            Log.e(TAG, "Failed to clear the groups of " + prefix + ", Error=" + e);
            return 0;
        }
    }

    /** Everything that belongs to one uid. Called when an app is removed. */
    public static int purgeUid(Context context, int uid) {
        if (context == null || uid < 0)
            return 0;

        try {
            SharedPreferences prefs = prefs(context);
            Map<String, ?> all = prefs.getAll();

            // No early return on an empty local file. The server copy is where the arming usually
            // lives after a restart (the list is painted from the dump), so bailing out here meant
            // "purge" did nothing at all - and the app level circle stayed lit with nothing behind it.
            SharedPreferences.Editor editor = prefs.edit();
            int removed = 0;
            if (all == null)
                all = new HashMap<>();
            for (String key : all.keySet()) {
                int cut = key.indexOf(SEP);
                if (cut < 0)
                    continue;

                int owner;
                try {
                    owner = Integer.parseInt(key.substring(cut + 1).split("\\|")[0]);
                } catch (Throwable ignored) {
                    continue;
                }

                if (owner == uid) {
                    editor.remove(key);
                    removed++;
                }
            }

            editor.apply();
            counts = null;

            // Drop the server side of the same uid as well, so the next dump cannot hand the old
            // flags back and paint the circle on again.
            synchronized (SERVER) {
                SERVER.keySet().removeIf(key -> belongsTo(key, uid));
            }

            mirror(context, payload("purge", uid, null, null, 0));

            LOCAL_AUTHORITY.add(uid);
            Log.i(TAG, "Runtime Selection purged " + removed + " entr(ies) for Uid=" + uid);
            return removed;
        } catch (Throwable e) {
            Log.e(TAG, "Failed to purge Uid=" + uid + ", Error=" + e);
            return 0;
        }
    }

    public static void logDump(Context context) {
        try {
            Map<String, ?> all = prefs(context).getAll();
            Log.i(TAG, "Runtime Selection store entries=" + (all == null ? 0 : all.size()));
            if (DebugUtil.isDebug() && all != null)
                for (Map.Entry<String, ?> entry : all.entrySet())
                    Log.d(TAG, "  " + entry.getKey() + " = " + Str.toStringOrNull(entry.getValue()));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to dump store, Error=" + e);
        }
    }

    public static void clear(Context context) {
        if (context == null)
            return;

        try {
            prefs(context).edit().clear().apply();
            counts = null;
            synchronized (SERVER) {
                SERVER.clear();
            }
            Log.i(TAG, "Runtime Selection store cleared");
        } catch (Throwable e) {
            Log.e(TAG, "Failed to clear store, Error=" + e);
        }
    }

    public static String stateName(int state) {
        switch (state) {
            case ASK: return "ASK";
            case DENY_ALWAYS: return "DENY_ALWAYS";
            case ALLOW_ALWAYS: return "ALLOW_ALWAYS";
            default: return "OFF";
        }
    }

    public static String appModeName(int mode) {
        switch (mode) {
            case APP_ALLOW_ALL: return "ALLOW_ALL";
            case APP_DENY_ALL: return "DENY_ALL";
            case APP_CONFIGURED: return "CONFIGURED";
            default: return "NONE";
        }
    }
}
