/*
    This file is part of XPrivacyLua.

    XPrivacyLua is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    XPrivacyLua is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with XPrivacyLua.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2017-2019 Marcel Bokhorst (M66B)
 */

package eu.faircode.xlua;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.os.Trace;
import android.text.Html;
import android.text.format.DateUtils;
import android.util.Log;
import android.widget.Toast;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import eu.faircode.xlua.x.ui.widgets.XRadioView;
import androidx.recyclerview.widget.RecyclerView;

import eu.faircode.xlua.XTaskEngine;
import eu.faircode.xlua.api.hook.LuaHooksGroup;
import eu.faircode.xlua.api.hook.XLuaHook;

import eu.faircode.xlua.api.xstandard.interfaces.IDividerKind;
import eu.faircode.xlua.ui.GroupHelper;
import eu.faircode.xlua.ui.HookWarnings;
import eu.faircode.xlua.ui.dialogs.HookWarningDialog;
import eu.faircode.xlua.x.ui.dialogs.XDialog;
import eu.faircode.xlua.ui.interfaces.ILoader;
import eu.faircode.xlua.utilities.GroupIcons;
import eu.faircode.xlua.utilities.SettingUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.utils.TryRun;
import eu.faircode.xlua.x.runtime.XAndroidPrompt;
import eu.faircode.xlua.x.runtime.XPromptStore;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHook;
import eu.faircode.xlua.x.ui.dialogs.HookInfoDialog;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.hook.AssignmentPacket;
import eu.faircode.xlua.x.xlua.hook.AppXpPacket;


public class AdapterGroup extends RecyclerView.Adapter<RecyclerView.ViewHolder> implements IDividerKind {
    private static final String TAG = LibUtil.generateTag(AdapterGroup.class);
    private AppXpPacket app;
    private List<LuaHooksGroup> groups = new ArrayList<>();

    // ------------------------------------------------------------------------------------------
    // What the list shows
    //
    // A category ("Apps", "Device", "Devices", "Get", "Hardware", ...) is the header of the hook
    // groups that share it, and it is the ONLY thing on screen when the app is opened: every strip
    // closed, no hook group row in the way. A strip is tapped to let its rows through.
    // ------------------------------------------------------------------------------------------
    private static final int TYPE_STRIP = 0;
    private static final int TYPE_GROUP = 1;

    /** A category strip. Its id is also its title. */
    private static final class Strip {
        final String id;
        Strip(String id) { this.id = id; }
    }

    /** category ids that are open; empty means the list opens with every strip closed */
    private final java.util.Set<String> openCategories = new java.util.LinkedHashSet<>();

    /** the rows on screen, in order: a Strip, or a LuaHooksGroup row under an open one */
    private final List<Object> rows = new ArrayList<>();

    private ILoader fragmentLoader;

    /** Called after a group writes Runtime Selection state, so the app row above can redraw. */
    private Runnable onStateChanged;

    void setOnStateChanged(Runnable listener) { this.onStateChanged = listener; }

    private void notifyStateChanged() {
        try {
            if (onStateChanged != null)
                onStateChanged.run();
        } catch (Throwable e) {
            Log.w(TAG, "Failed to refresh the app row, Error=" + e);
        }
    }

    public static interface IFinished {
        void onFinish();
    }

    @Override
    public String getDividerID(int position) {
        Strip strip = stripAt(position);
        if (strip != null)
            return strip.id;

        LuaHooksGroup group = groupAt(position);
        return group == null ? "" : categoryOf(group);
    }

    @Override
    public String getLongID(int position) {
        LuaHooksGroup group = groupAt(position);
        return group == null ? "" : group.name;
    }

    @Override
    public boolean isSearching() { return false; }

    @Override
    public boolean hasChanged() { return false; }

    @Override
    public void resetHashChanged() { }

    public class ViewHolder extends
            RecyclerView.ViewHolder
            implements CompoundButton.OnCheckedChangeListener,
            View.OnClickListener {
        final View itemView;
        final ImageView ivGroupIcon;
        final ImageView ivException;
        final ImageView ivInstalled;
        final ImageView ivInfo;
        final TextView tvUsed;
        final TextView tvGroup;
        final XRadioView cbAssigned;
        final XRadioView cbNotify;

        ViewHolder(View itemView) {
            super(itemView);

            this.itemView = itemView;
            ivGroupIcon = itemView.findViewById(R.id.ivGroupIcon);
            ivException = itemView.findViewById(R.id.ivException);
            ivInstalled = itemView.findViewById(R.id.ivInstalled);
            ivInfo = itemView.findViewById(R.id.ivInfo);
            tvUsed = itemView.findViewById(R.id.tvUsed);
            tvGroup = itemView.findViewById(R.id.tvGroup);
            cbAssigned = itemView.findViewById(R.id.cbAssigned);
            cbNotify = itemView.findViewById(R.id.cbNotify);
        }

        private void wire() {
            ivInfo.setOnClickListener(this);
            ivException.setOnClickListener(this);
            tvGroup.setOnClickListener(this);
            cbAssigned.watch(this);
            cbNotify.watch(this);
        }

        private void unWire() {
            ivInfo.setOnClickListener(null);
            ivException.setOnClickListener(null);
            tvGroup.setOnClickListener(null);
            cbAssigned.unwatch();
            cbNotify.unwatch();
        }

        @SuppressLint("NonConstantResourceId")
        @Override
        public void onClick(View view) {
            LuaHooksGroup group = groupAt(getAdapterPosition());
            if (group == null)
                return;
            switch (view.getId()) {
                case R.id.ivInfo:
                    // The description is a resource keyed on the GROUP ID (Hardware.Spoof.DRM ->
                    // description_hook_group_hardware_spoof_drm). This used to pass the pretty
                    // title, which no resource is named after, and the dialog it then asked for was
                    // a compile-only stub whose getMessage() always returned null - so the "i" did
                    // nothing at all. Both are fixed: the id is looked up, and the dialog is real.
                    String title = group.getCleanTitle();
                    String msg = HookInfoDialog.getMessage(view.getContext(), group.name);
                    if (Str.isEmpty(msg))
                        msg = HookInfoDialog.getMessage(view.getContext(), title);
                    if (Str.isEmpty(msg))
                        msg = view.getContext().getString(R.string.hook_info_no_description);

                    if(DebugUtil.isDebug())
                        Log.d(LibUtil.generateTag(AdapterGroup.class), "INFO CLICK, Group=" + group.name + " Title=" + title + " MsgLen=" + msg.length());

                    HookInfoDialog.create()
                            .setHookGroupName(title)
                            .setHookGroupMessage(msg)
                            .show(fragmentLoader.getManager(), "hook_info");
                    break;
                case R.id.ivException:
                    StringBuilder sb = new StringBuilder();
                    for (AssignmentPacket assignment : app.getAssignments(group.name))
                        if (assignment.hookObj.group.equals(group.name))
                            if (assignment.exception != null) {
                                sb.append("<b>");
                                sb.append(Html.escapeHtml(assignment.hookObj.getObjectId()));
                                sb.append("</b><br><br>");
                                for (String line : assignment.exception.split("\n")) {
                                    sb.append(Html.escapeHtml(line));
                                    sb.append("<br>");
                                }
                                sb.append("<br><br>");
                            }

                    LayoutInflater inflater = LayoutInflater.from(view.getContext());
                    View alert = inflater.inflate(R.layout.exception, null, false);
                    TextView tvException = alert.findViewById(R.id.tvException);
                    tvException.setText(Html.fromHtml(sb.toString()));

                    XDialog.builder(view.getContext())
                            .setView(alert)
                            .show();
                    break;

                case R.id.tvGroup:
                    cbAssigned.setChecked(!cbAssigned.isChecked());//Invoke the onCheck
                    break;

                //if they click on the Name then pop up
            }
        }

        @SuppressLint("NonConstantResourceId")
        @Override
        public void onCheckedChanged(CompoundButton compoundButton, boolean checked) {
            final LuaHooksGroup group = groupAt(getAdapterPosition());
            if (group == null)
                return;
            switch (compoundButton.getId()) {
                case R.id.cbNotify:
                    // Notify implies Hook: switching asking on assigns the group first, so the flag
                    // can never sit on a hook that is not even applied to this app.
                    if (checked) {
                        Log.i(TAG, "Runtime Selection Notify on, Group=" + group.name
                                + " Pkg=" + (app == null ? "?" : app.packageName));

                        // two things can silently stop a prompt: no overlay permission, or a group
                        // that Runtime Selection does not cover yet. Say so instead of doing nothing.
                        XAndroidPrompt.warnIfCannotPrompt(compoundButton.getContext());
                        if (!XAndroidPrompt.isSupportedGroup(group.name)) {
                            Log.i(TAG, "Runtime Selection does not cover " + group.name
                                    + " yet, covered: " + XAndroidPrompt.supportedGroups());
                            Toast.makeText(compoundButton.getContext(),
                                    "Runtime Selection covers " + XAndroidPrompt.supportedGroups() + " for now",
                                    Toast.LENGTH_SHORT).show();
                        }

                        // Order matters, and it used to be the other way round in effect: the flag
                        // was written while the assignment was still in flight, so a failed assign
                        // left Runtime Selection on for hooks that were never applied. Now the flag
                        // is written only after the store answered that the hooks are there.
                        if (group.hasAssigned()) {
                            setNotify(compoundButton.getContext(), group, true);
                        } else {
                            final Context context = compoundButton.getContext();
                            app.setAssigned(context, group.name, true, ok -> {
                                if (ok)
                                    setNotify(context, group, true);
                                else {
                                    Log.w(TAG, "Assignment refused, not arming Runtime Selection, Group=" + group.name);
                                    Toast.makeText(context, "Hooks could not be assigned, Runtime Selection stays off",
                                            Toast.LENGTH_SHORT).show();
                                    // the circle follows the store, so this repaints it off
                                    notifyStateChanged();
                                    TryRun.silent(() -> notifyDataSetChanged());
                                }
                            });
                        }
                    } else {
                        Log.i(TAG, "Runtime Selection Notify off, Group=" + group.name);
                        setNotify(compoundButton.getContext(), group, false);
                    }
                    break;
                case R.id.cbAssigned:
                    if (!checked)
                        setNotify(compoundButton.getContext(), group, false);
                    if(group.hasWarning && checked) {
                        // The first message a user sees when they enable a restriction. It carries the
                        // Runtime Selection warning now, because that is the part of the page that can
                        // still surprise them (it is in beta, and a circle is not a promise).
                        String wMsg = HookWarnings.getWarningMessage(compoundButton.getContext(), group.name);
                        if(wMsg != null)
                            new HookWarningDialog()
                                    .setGroup(group)
                                    .setText(wMsg + "\n\n" + compoundButton.getContext().getString(R.string.runtime_selection_beta_notice))
                                    .show(fragmentLoader.getManager(), compoundButton.getContext().getString(R.string.title_hook_warning));
                    }

                    app.setAssigned(compoundButton.getContext(), group.name, checked);
                    break;
            }
        }
    }

    /**
     * Writes the ask flag for every hook of one group, and for the group itself, in ONE write.
     *
     * It used to be a per hook loop: 40 provider round trips for a group switch, each one able to
     * fail on its own, which is how a switch could end up with half of its circles on. One atomic
     * write cannot half apply.
     */
    private void setNotify(Context context, LuaHooksGroup group, boolean notify) {
        setNotify(context, group, notify, true);
    }

    private void setNotify(Context context, LuaHooksGroup group, boolean notify, boolean repaint) {
        if (app == null || context == null || group == null)
            return;

        Context appContext = context.getApplicationContext();
        ArrayList<String> ids = new ArrayList<>();
        for (XHook hook : group.hooks) {
            if (hook == null || Str.isEmpty(hook.getObjectId()))
                continue;

            ids.add(hook.getObjectId());
        }

        // Hooks and the group flag together: the group flag is written for every group Runtime
        // Selection covers, not only the app list. A group wide "Always" lands there, so turning the
        // circle off has to clear it too, or the hooks would keep handing the real value over with
        // the option showing as off.
        int count = XPromptStore.setSelection(appContext, app.uid, ids, group.name,
                notify ? XAndroidPrompt.ASK : XPromptStore.OFF);

        // The app list is one question about one thing, so it also has a stored answer per uid, and
        // turning the option off is the reset the user has: the next call asks again instead of
        // reusing what was picked last time.
        if (XAndroidPrompt.isAppListGroup(group.name) && !notify)
            XPromptStore.clearAppList(appContext, app.uid, XAndroidPrompt.scopeKey(group.name));

        Log.i(TAG, "Runtime Selection notify=" + notify + " for " + count + " hook(s), Group="
                + group.name + " Pkg=" + app.packageName + " Store=" + XPromptStore.getGroup(appContext, app.uid, group.name));

        // The app row above draws its own circle from the same store, so it has to be told: without
        // this it kept the state it was bound with and stayed blue after a group was switched off.
        notifyStateChanged();
        if (repaint)
            TryRun.silent(() -> notifyDataSetChanged());
    }

    AdapterGroup() { setHasStableIds(true); }
    AdapterGroup(ILoader loader) { this(); this.fragmentLoader = loader; }

    // ------------------------------------------------------------------------------------------
    // Group computation is cached and off the main thread.
    //
    // This used to run in full for every row on every bind: a map build, a groups x assignments
    // nested loop, a Resource.getIdentifier() per group (milliseconds each), a HookWarnings lookup
    // per group, a Collator sort, and then a notifyDataSetChanged on the nested adapter. The list
    // stuttered even when scrolled slowly because of it.
    // ------------------------------------------------------------------------------------------

    private static final Map<String, GroupMeta> GROUP_META = new HashMap<>();
    private static final android.util.LruCache<String, List<LuaHooksGroup>> GROUPS_CACHE =
            new android.util.LruCache<>(48);

    private static final class GroupMeta {
        final int id;
        final String title;
        final boolean hasWarning;

        GroupMeta(int id, String title, boolean hasWarning) {
            this.id = id;
            this.title = title;
            this.hasWarning = hasWarning;
        }
    }

    /**
     * Identity of the app's current assignment state. Rows compare this against the state their
     * nested adapter was built from, so checking an app updates the group rows underneath it
     * instead of leaving them grey until a restart.
     */
    static int assignmentSignature(AppXpPacket app) {
        int assignHash = 0;
        if (app != null)
            for (AssignmentPacket a : app.assignments) {
                if (a == null)
                    continue;

                String id = a.getHookId();
                assignHash = assignHash * 31 + (id == null ? 0 : id.hashCode());
                // a.used is a long: fold it in as a hash instead of widening (int) the accumulator,
                // which javac rejects as a lossy conversion
                assignHash = assignHash * 31 + (a.installed >= 0 ? 1 : 0) + (a.exception != null ? 7 : 0)
                        + (a.restricted ? 13 : 0) + Long.hashCode(a.used);
            }

        return assignHash;
    }

    /** Cheap identity of "this app with this hook set and this assignment state". */
    private static String cacheKey(AppXpPacket app, List<XHook> hooks) {
        // identity of the selected-hook list, so a reload that rebuilds it always misses the cache
        // while plain scrolling (same instance) always hits it - and that costs O(1)
        return (app == null || app.packageName == null ? "?" : app.packageName)
                + "#" + System.identityHashCode(hooks)
                + "#" + (hooks == null ? 0 : hooks.size())
                + "#" + assignmentSignature(app);
    }

    /**
     * Drop the computed group lists. A reload whose timestamps changed misses the cache anyway
     * (the key carries them), but evicting here also covers the case where the app list itself was
     * reloaded and the rows are rebuilt from a different object with the same signature - the
     * "Last used" line must never be the reason a page needs a restart.
     */
    static void invalidateGroups() {
        GROUPS_CACHE.evictAll();
    }

    /** Title / warning / resource id for a hook group - resolved once per session, never per bind. */
    private static GroupMeta metaFor(Context context, String groupName) {
        GroupMeta meta = GROUP_META.get(groupName);
        if (meta != null)
            return meta;

        Resources resources = context.getResources();
        String name = groupName.toLowerCase().replaceAll("[^a-z]", "_");
        int id = resources.getIdentifier("group_" + name, "string", context.getPackageName());
        meta = new GroupMeta(id, (id > 0 ? resources.getString(id) : groupName),
                HookWarnings.hasWarning(context, groupName));
        GROUP_META.put(groupName, meta);
        return meta;
    }

    /** No UI, no context lookups beyond the cached metadata: safe on a worker thread. */
    private static List<LuaHooksGroup> computeGroups(AppXpPacket app, List<XHook> hooks, Context context) {
        Map<String, LuaHooksGroup> map = new HashMap<>();
        // hook id -> hook, so an assignment that arrives without its hook attached can still be
        // attributed to the right group instead of being silently skipped
        Map<String, XHook> byId = new HashMap<>();
        if (hooks != null)
            for (XHook hook : hooks) {
                if (!Str.isEmpty(hook.group)
                        && !hook.group.toLowerCase().startsWith("intercept.")
                        && (hook.enabled == null || Boolean.TRUE.equals(hook.enabled))) {
                    LuaHooksGroup group = map.get(hook.group);
                    if (group == null) {
                        group = new LuaHooksGroup();
                        map.put(hook.group, group);

                        GroupMeta meta = metaFor(context, hook.group);
                        group.id = meta.id;
                        group.name = hook.group;
                        group.title = meta.title;
                        group.groupId = GroupHelper.getGroupId(group.name);
                        group.hasWarning = meta.hasWarning;
                    }

                    group.hooks.add(hook);

                    try {
                        String id = hook.getObjectId();
                        if (!Str.isEmpty(id))
                            byId.put(id, hook);
                    } catch (Throwable ignored) {
                    }
                }
            }

        if (app != null)
            for (AssignmentPacket assignment : app.assignments) {
                if (Str.isEmpty(assignment.getHookId()))
                    continue;

                if (assignment.hookObj == null) {
                    // fall back to the hook with this id from the list the row was built from:
                    // counting these as assigned is what makes the group row turn coloured
                    XHook known = byId.get(assignment.getHookId());
                    if (known != null && !Str.isEmpty(known.group)) {
                        LuaHooksGroup knownGroup = map.get(known.group);
                        if (knownGroup != null) {
                            if (assignment.installed >= 0)
                                knownGroup.installed++;
                            if (known.optional)
                                knownGroup.optional++;
                            if (assignment.restricted)
                                knownGroup.used = Math.max(knownGroup.used, assignment.used);
                            knownGroup.assigned++;
                        }
                    }
                    continue;
                }

                String groupName = assignment.hookObj.group;
                if (Str.isEmpty(groupName) || groupName.toLowerCase().startsWith("intercept."))
                    continue;
                if (!(assignment.hookObj.enabled == null || Boolean.TRUE.equals(assignment.hookObj.enabled)))
                    continue;

                // direct lookup - the old code looped every group for every assignment
                LuaHooksGroup group = map.get(groupName);
                if (group == null)
                    continue;

                if (assignment.exception != null)
                    group.exception = true;
                if (assignment.installed >= 0)
                    group.installed++;
                if (assignment.hookObj.optional)
                    group.optional++;
                if (assignment.restricted)
                    group.used = Math.max(group.used, assignment.used);

                group.assigned++;
            }

        List<LuaHooksGroup> list = new ArrayList<>(map.values());
        final Collator collator = Collator.getInstance(Locale.getDefault());
        collator.setStrength(Collator.SECONDARY); // Case insensitive, process accents etc
        Collections.sort(list, (group1, group2) -> collator.compare(group1.groupId, group2.groupId));
        return list;
    }

    /** Is this app/hook set already computed? Used to decide whether warming is worth it. */
    static boolean isCached(AppXpPacket app, List<XHook> hooks) {
        try {
            return GROUPS_CACHE.get(cacheKey(app, hooks)) != null;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * Compute and cache without touching any adapter. Called from the worker pool while the row is
     * still collapsed, so expanding it later is instant instead of showing an empty area for a few
     * frames while the groups are being built.
     */
    static List<LuaHooksGroup> computeAndCache(AppXpPacket app, List<XHook> hooks, Context context) {
        List<LuaHooksGroup> computed = computeGroups(app, hooks, context);
        if (computed != null) {
            try {
                GROUPS_CACHE.put(cacheKey(app, hooks), computed);
            } catch (Throwable ignored) {
            }
        }
        return computed;
    }

    @SuppressLint("NotifyDataSetChanged")
    void set(final AppXpPacket app, final List<XHook> hooks, final Context context, final IFinished onFinished) {
        // a row that is reused for another app starts closed again, like the first time it was opened
        if (this.app != app)
            openCategories.clear();

        this.app = app;
        final String key = cacheKey(app, hooks);

        List<LuaHooksGroup> cached = GROUPS_CACHE.get(key);
        if (cached != null) {
            setGroups(cached);
            TryRun.silent(() -> {
                notifyDataSetChanged();
                if (onFinished != null)
                    onFinished.onFinish();
            });
            return;
        }

        // Cache miss: do the work on a worker thread and apply it when it lands. Nothing here may
        // block the frame that is binding this row.
        //
        // An already populated list is NOT blanked first: an assignment change misses this cache by
        // design (the assignments are part of the key), and clearing the list made the expanded hook
        // list vanish for a frame and then reappear with its ticks.
        if (this.groups == null || this.groups.isEmpty()) {
            setGroups(Collections.emptyList());
            TryRun.silent(this::notifyDataSetChanged);
        }

        final Context appContext = context.getApplicationContext();
        XTaskEngine.run("app-groups", () -> computeGroups(app, hooks, appContext), computed -> {
            if (computed == null)
                return;

            GROUPS_CACHE.put(key, computed);
            if (this.app != app)
                return;   // the row was rebound to another app while we were working

            setGroups(computed);
            TryRun.silent(() -> {
                notifyDataSetChanged();
                if (onFinished != null)
                    onFinished.onFinish();
            });
        });
    }

    // ------------------------------------------------------------------ rows: strips and groups

    /** Installs a computed group list and rebuilds the rows the list actually shows. */
    private void setGroups(List<LuaHooksGroup> list) {
        this.groups = list == null ? Collections.emptyList() : list;
        rebuildRows();
    }

    /**
     * Rebuilds the visible rows. A closed strip contributes its own row and nothing else - that is
     * what "only the strips are visible" means - and an open one contributes its groups under it.
     */
    private void rebuildRows() {
        rows.clear();
        String last = null;
        for (LuaHooksGroup group : groups) {
            if (group == null)
                continue;

            String category = categoryOf(group);
            if (!category.equals(last)) {
                rows.add(new Strip(category));
                last = category;
            }

            if (openCategories.contains(category))
                rows.add(group);
        }
    }

    /** The category a hook group is filed under - the same id the old painted dividers used. */
    private static String categoryOf(LuaHooksGroup group) {
        if (group == null)
            return "Other";

        String category = group.groupId;
        if (Str.isEmpty(category))
            category = GroupHelper.getGroupId(group.name);

        return Str.isEmpty(category) ? "Other" : category;
    }

    /** The group at a row position, or null when that row is a strip. */
    private LuaHooksGroup groupAt(int position) {
        if (position < 0 || position >= rows.size())
            return null;

        Object row = rows.get(position);
        return row instanceof LuaHooksGroup ? (LuaHooksGroup) row : null;
    }

    /** The strip at a row position, or null when that row is a group. */
    private Strip stripAt(int position) {
        if (position < 0 || position >= rows.size())
            return null;

        Object row = rows.get(position);
        return row instanceof Strip ? (Strip) row : null;
    }

    /** Every group of one category, open or not: the strip circles act on exactly these. */
    private List<LuaHooksGroup> groupsOf(String category) {
        List<LuaHooksGroup> found = new ArrayList<>();
        for (LuaHooksGroup group : groups)
            if (group != null && categoryOf(group).equals(category))
                found.add(group);

        return found;
    }

    @Override
    public long getItemId(int position) {
        Strip strip = stripAt(position);
        if (strip != null)
            return ("strip:" + strip.id).hashCode();

        LuaHooksGroup group = groupAt(position);
        return group == null ? RecyclerView.NO_ID : group.id;
    }

    @Override
    public int getItemViewType(int position) { return stripAt(position) != null ? TYPE_STRIP : TYPE_GROUP; }

    @Override
    public int getItemCount() { return rows.size(); }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_STRIP)
            return new HeaderHolder(inflater.inflate(R.layout.group_header, parent, false));

        return new ViewHolder(inflater.inflate(R.layout.group, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (holder instanceof HeaderHolder)
            bindStrip((HeaderHolder) holder, position);
        else if (holder instanceof ViewHolder)
            bindGroup((ViewHolder) holder, position);
    }

    // ------------------------------------------------------------------ the strip

    /** One category strip: the family icon, the category name, and its two circles. */
    public class HeaderHolder extends RecyclerView.ViewHolder
            implements View.OnClickListener, CompoundButton.OnCheckedChangeListener {
        final View bar;
        final ImageView ivIcon;
        final TextView tvName;
        final XRadioView cbHooks, cbRuntime;

        HeaderHolder(View itemView) {
            super(itemView);

            this.bar = itemView.findViewById(R.id.clGroupHeaderBar);
            this.ivIcon = itemView.findViewById(R.id.ivGroupHeaderIcon);
            this.tvName = itemView.findViewById(R.id.tvGroupHeaderName);
            this.cbHooks = itemView.findViewById(R.id.cbGroupHeaderHooks);
            this.cbRuntime = itemView.findViewById(R.id.cbGroupHeaderRuntime);

            if (this.bar != null) {
                this.bar.setClickable(true);
                this.bar.setOnClickListener(this);
            }
            if (this.cbHooks != null) this.cbHooks.watch(this);
            if (this.cbRuntime != null) this.cbRuntime.watch(this);
        }

        @SuppressLint("NonConstantResourceId")
        @Override
        public void onClick(View view) {
            Strip strip = stripAt(getAdapterPosition());
            if (strip == null)
                return;

            // the strip is the fold control: closed strips, one tap to look inside
            if (openCategories.contains(strip.id))
                openCategories.remove(strip.id);
            else
                openCategories.add(strip.id);

            rebuildRows();
            TryRun.silent(() -> notifyDataSetChanged());
        }

        @SuppressLint("NonConstantResourceId")
        @Override
        public void onCheckedChanged(CompoundButton button, boolean checked) {
            Strip strip = stripAt(getAdapterPosition());
            if (strip == null)
                return;

            switch (button.getId()) {
                case R.id.cbGroupHeaderHooks:
                    setCategoryAssigned(button.getContext(), strip.id, checked);
                    break;
                case R.id.cbGroupHeaderRuntime:
                    setCategoryRuntime(button.getContext(), strip.id, checked);
                    break;
            }
        }
    }

    private void bindStrip(final HeaderHolder holder, int position) {
        Strip strip = stripAt(position);
        if (strip == null)
            return;

        Context context = holder.itemView.getContext();
        List<LuaHooksGroup> members = groupsOf(strip.id);

        holder.tvName.setText(strip.id);
        // the icon belongs here, on the header of the group, and nowhere else
        GroupIcons.apply(holder.ivIcon, strip.id);
        applyStripCard(holder.bar, context);

        boolean anyAssigned = false;
        boolean allAssigned = !members.isEmpty();
        boolean anyRuntime = false;
        for (LuaHooksGroup group : members) {
            if (group.hasAssigned())
                anyAssigned = true;
            else
                allAssigned = false;

            if (anyRuntime || app == null)
                continue;

            if (XPromptStore.getGroup(context, app.uid, group.name) != XPromptStore.OFF) {
                anyRuntime = true;
                continue;
            }

            for (XHook hook : group.hooks)
                if (hook != null && XPromptStore.get(context, app.uid, hook.getObjectId()) != XPromptStore.OFF) {
                    anyRuntime = true;
                    break;
                }
        }

        holder.cbHooks.applyState(anyAssigned, allAssigned);
        holder.cbRuntime.applyState(anyRuntime, anyRuntime);
    }

    /** The rounded bar a strip is drawn on: accent tinted, so it reads as a header. */
    private void applyStripCard(View view, Context context) {
        if (view == null || context == null)
            return;

        try {
            boolean night = (context.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            float density = context.getResources().getDisplayMetrics().density;

            // The strip is a lift off the surface the list is drawn on, not a coloured block:
            // whitish over a dark surface, a shade darker over a light one. No accent, no border.
            int surface = surfaceColor(context, night);
            int fill = night ? blend(0xFFFFFFFF, surface, 0.08f) : blend(0xFF000000, surface, 0.06f);

            android.graphics.drawable.GradientDrawable card = new android.graphics.drawable.GradientDrawable();
            card.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            card.setCornerRadius(18 * density);
            card.setColor(fill);
            view.setBackground(card);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to draw the category strip, Error=" + e);
        }
    }

    /** The colour the list is drawn on, read from the theme; the fallbacks are the app's own. */
    private static int surfaceColor(Context context, boolean night) {
        try {
            android.util.TypedValue value = new android.util.TypedValue();
            if (context.getTheme().resolveAttribute(android.R.attr.colorBackground, value, true)) {
                if (value.type >= android.util.TypedValue.TYPE_FIRST_COLOR_INT
                        && value.type <= android.util.TypedValue.TYPE_LAST_COLOR_INT)
                    return value.data;

                if (value.resourceId != 0)
                    return context.getResources().getColor(value.resourceId, context.getTheme());
            }
        } catch (Throwable e) {
            Log.w(TAG, "Failed to resolve the surface colour, Error=" + e);
        }

        return night ? 0xFF303030 : 0xFFFAFAFA;
    }

    /** Puts a share of accent over the surface colour, theme independent. */
    private static int blend(int accent, int base, float amount) {
        int a = Math.max(0, Math.min(100, Math.round(amount * 100)));
        int red = (android.graphics.Color.red(base) * (100 - a) + android.graphics.Color.red(accent) * a) / 100;
        int green = (android.graphics.Color.green(base) * (100 - a) + android.graphics.Color.green(accent) * a) / 100;
        int blue = (android.graphics.Color.blue(base) * (100 - a) + android.graphics.Color.blue(accent) * a) / 100;
        return android.graphics.Color.rgb(red, green, blue);
    }

    /** Hook circle of a strip: assign or unassign every group of that category, nothing else. */
    /**
     * The category Hook circle. Assignment goes through the app row (it is the one that owns the
     * assign call), and switching it off also clears Runtime Selection for the category in one write -
     * a hook that is no longer applied cannot be asking questions.
     */
    private void setCategoryAssigned(Context context, String category, boolean assign) {
        if (app == null || context == null)
            return;

        final List<LuaHooksGroup> members = groupsOf(category);
        if (!assign) {
            final List<String> ids = new ArrayList<>();
            final List<String> names = new ArrayList<>();
            for (LuaHooksGroup group : members) {
                if (group == null)
                    continue;

                names.add(group.name);
                for (XHook hook : group.hooks)
                    if (hook != null && !Str.isEmpty(hook.getObjectId()))
                        ids.add(hook.getObjectId());
            }

            XPromptStore.clearGroupPrefix(context.getApplicationContext(), app.uid, category);
            XPromptStore.setSelection(context.getApplicationContext(), app.uid, ids, names, XPromptStore.OFF);
        }

        for (LuaHooksGroup group : members)
            if (group != null)
                app.setAssigned(context, group.name, assign);

        Log.i(TAG, "Hook=" + assign + " for category " + category
                + ", App=" + (app == null ? "?" : app.packageName));
        notifyStateChanged();
        TryRun.silent(() -> notifyDataSetChanged());
    }

    /** Runtime circle of a strip: every hook of every group of that category, or none of them. */
    /**
     * One category, one write.
     *
     * It used to write each group of the category in turn - a write per group, each one repainting
     * the list - and on the way out it only cleared the groups the adapter happened to know, so a
     * leftover flag in the category kept its circle on. Now: assign what is not assigned yet, wait
     * for the store's answer, then write every hook id and every group flag of the category in ONE
     * edit, plus a sweep that clears group flags of that category even when the adapter never saw
     * them.
     */
    private void setCategoryRuntime(Context context, String category, boolean on) {
        if (app == null || context == null)
            return;

        final List<LuaHooksGroup> members = groupsOf(category);
        final List<String> ids = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final List<LuaHooksGroup> toAssign = new ArrayList<>();

        for (LuaHooksGroup group : members) {
            if (group == null)
                continue;

            names.add(group.name);
            for (XHook hook : group.hooks)
                if (hook != null && !Str.isEmpty(hook.getObjectId()))
                    ids.add(hook.getObjectId());

            if (on && !group.hasAssigned())
                toAssign.add(group);
        }

        if (!on) {
            // off: clear the known flags, sweep any flag of this category the list does not know,
            // and clear the hooks. All of it before the repaint, so nothing can blink back on.
            XPromptStore.clearGroupPrefix(context.getApplicationContext(), app.uid, category);
            XPromptStore.setSelection(context.getApplicationContext(), app.uid, ids, (Collection<String>) null, XPromptStore.OFF);
            notifyStateChanged();
            TryRun.silent(() -> notifyDataSetChanged());
            Log.i(TAG, "Runtime Selection OFF for category " + category + ", " + ids.size() + " hook(s), "
                    + names.size() + " group(s), App=" + app.packageName);
            return;
        }

        Runnable arm = () -> {
            XPromptStore.setSelection(context.getApplicationContext(), app.uid, ids, names, XAndroidPrompt.ASK);
            notifyStateChanged();
            TryRun.silent(() -> notifyDataSetChanged());
            Log.i(TAG, "Runtime Selection ON for category " + category + ", " + ids.size() + " hook(s), "
                    + names.size() + " group(s), App=" + app.packageName);
        };

        if (toAssign.isEmpty()) {
            arm.run();
            return;
        }

        // arm only after every group of the category answered that its hooks are assigned
        final int[] pending = { toAssign.size() };
        final boolean[] refused = { false };
        for (LuaHooksGroup group : toAssign)
            app.setAssigned(context, group.name, true, ok -> {
                if (!ok)
                    refused[0] = true;

                if (--pending[0] > 0)
                    return;

                if (refused[0]) {
                    Log.w(TAG, "Assignment refused, not arming category " + category);
                    Toast.makeText(context, "Hooks could not be assigned, Runtime Selection stays off",
                            Toast.LENGTH_SHORT).show();
                    notifyStateChanged();
                    TryRun.silent(() -> notifyDataSetChanged());
                } else {
                    arm.run();
                }
            });
    }

    // ------------------------------------------------------------------ the group rows

    private void bindGroup(final ViewHolder holder, int position) {
        holder.unWire();
        LuaHooksGroup group = groupAt(position);
        if (group == null)
            return;

        Context context = holder.itemView.getContext();
        Resources resources = holder.itemView.getContext().getResources();

        holder.ivException.setVisibility(group.hasException() ? View.VISIBLE : View.GONE);
        holder.ivInstalled.setVisibility(group.hasInstalled() ? View.VISIBLE : View.GONE);
        holder.ivInstalled.setAlpha(group.allInstalled() ? 1.0f : 0.5f);
        holder.tvUsed.setVisibility(group.lastUsed() < 0 ? View.GONE : View.VISIBLE);
        // second line under the name, the way the mockup has it
        holder.tvUsed.setText(context.getString(R.string.group_last_used,
                DateUtils.formatDateTime(context, group.lastUsed(),
                        DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_ALL)));


        holder.tvGroup.setText(group.getCleanTitle());

        // The icon belongs to the category strip above, not to the hook group rows: the rows are
        // what the strip lets through, so they are indented under it and carry no icon.
        GroupIcons.apply(holder.ivGroupIcon, group.name);
        holder.ivGroupIcon.setVisibility(View.GONE);

        int indent = (int) (22 * resources.getDisplayMetrics().density);
        holder.itemView.setPaddingRelative(indent, holder.itemView.getPaddingTop(),
                holder.itemView.getPaddingEnd(), holder.itemView.getPaddingBottom());

        holder.cbAssigned.applyState(group.hasAssigned(), group.allAssigned());

        // Notify, per hook group: the group flag or any of its hooks. Nothing else - tying this to
        // group.hasAssigned() made a select-all look like it had failed, because the repaint right
        // after the write saw a group that was not assigned. Hook and Runtime Selection are two
        // separate circles; each one reports its own state.
        int asking = 0;
        if (app != null) {
            if (XPromptStore.getGroup(context, app.uid, group.name) != XPromptStore.OFF)
                asking = 1;
            else
                for (XHook hook : group.hooks)
                    if (hook != null && XPromptStore.get(context, app.uid, hook.getObjectId()) != XPromptStore.OFF)
                        asking++;
        }

        // same rule as the app row: coloured whenever it is on
        holder.cbNotify.applyState(asking > 0, asking > 0);

        holder.wire();
    }
}
