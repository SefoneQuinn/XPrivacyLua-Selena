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
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatCheckBox;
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
import eu.faircode.xlua.utilities.SettingUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.utils.TryRun;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHook;
import eu.faircode.xlua.x.ui.dialogs.HookInfoDialog;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.hook.AssignmentPacket;
import eu.faircode.xlua.x.xlua.hook.AppXpPacket;


public class AdapterGroup extends RecyclerView.Adapter<AdapterGroup.ViewHolder> implements IDividerKind {
    private AppXpPacket app;
    private List<LuaHooksGroup> groups = new ArrayList<>();
    private ILoader fragmentLoader;

    public static interface IFinished {
        void onFinish();
    }

    @Override
    public String getDividerID(int position) { return groups.get(position).groupId; }

    @Override
    public String getLongID(int position) { return groups.get(position).name; }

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
        final ImageView ivException;
        final ImageView ivInstalled;
        final ImageView ivInfo;
        final TextView tvUsed;
        final TextView tvGroup;
        final AppCompatCheckBox cbAssigned;

        ViewHolder(View itemView) {
            super(itemView);

            this.itemView = itemView;
            ivException = itemView.findViewById(R.id.ivException);
            ivInstalled = itemView.findViewById(R.id.ivInstalled);
            ivInfo = itemView.findViewById(R.id.ivInfo);
            tvUsed = itemView.findViewById(R.id.tvUsed);
            tvGroup = itemView.findViewById(R.id.tvGroup);
            cbAssigned = itemView.findViewById(R.id.cbAssigned);
        }

        private void wire() {
            ivInfo.setOnClickListener(this);
            ivException.setOnClickListener(this);
            tvGroup.setOnClickListener(this);
            cbAssigned.setOnCheckedChangeListener(this);
        }

        private void unWire() {
            ivInfo.setOnClickListener(null);
            ivException.setOnClickListener(null);
            tvGroup.setOnClickListener(null);
            cbAssigned.setOnCheckedChangeListener(null);
        }

        @SuppressLint("NonConstantResourceId")
        @Override
        public void onClick(View view) {
            LuaHooksGroup group = groups.get(getAdapterPosition());
            switch (view.getId()) {
                case R.id.ivInfo:
                    String name = group.getCleanTitle();
                    String msg = HookInfoDialog.getMessage(view.getContext(), name);
                    if(DebugUtil.isDebug())
                        Log.d(LibUtil.generateTag(AdapterGroup.class), "INFO CLICK, Name=" + name + " Msg=" + msg);

                    //Trying to call it here
                    if(!Str.isEmpty(msg))
                        HookInfoDialog.create()
                                .setHookGroupName(name)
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
            final LuaHooksGroup group = groups.get(getAdapterPosition());
            switch (compoundButton.getId()) {
                case R.id.cbAssigned:
                    if(group.hasWarning && checked) {
                        String wMsg = HookWarnings.getWarningMessage(compoundButton.getContext(), group.name);
                        if(wMsg != null)
                            new HookWarningDialog()
                                    .setGroup(group)
                                    .setText(wMsg)
                                    .show(fragmentLoader.getManager(), compoundButton.getContext().getString(R.string.title_hook_warning));
                    }

                    app.setAssigned(compoundButton.getContext(), group.name, checked);
                    break;
            }
        }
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

    /** Cheap identity of "this app with this hook set and this assignment state". */
    private static String cacheKey(AppXpPacket app, List<XHook> hooks) {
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

        // identity of the selected-hook list, so a reload that rebuilds it always misses the cache
        // while plain scrolling (same instance) always hits it - and that costs O(1)
        return (app == null || app.packageName == null ? "?" : app.packageName)
                + "#" + System.identityHashCode(hooks)
                + "#" + (hooks == null ? 0 : hooks.size())
                + "#" + assignHash;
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
                }
            }

        if (app != null)
            for (AssignmentPacket assignment : app.assignments) {
                if (assignment.hookObj == null || Str.isEmpty(assignment.getHookId()))
                    continue;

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

    @SuppressLint("NotifyDataSetChanged")
    void set(final AppXpPacket app, final List<XHook> hooks, final Context context, final IFinished onFinished) {
        this.app = app;
        final String key = cacheKey(app, hooks);

        List<LuaHooksGroup> cached = GROUPS_CACHE.get(key);
        if (cached != null) {
            this.groups = cached;
            TryRun.silent(() -> {
                notifyDataSetChanged();
                if (onFinished != null)
                    onFinished.onFinish();
            });
            return;
        }

        // Cache miss: show the row immediately, do the work on a worker thread, apply when it lands.
        // Nothing here may block the frame that is binding this row.
        this.groups = Collections.emptyList();
        TryRun.silent(this::notifyDataSetChanged);

        final Context appContext = context.getApplicationContext();
        XTaskEngine.run("app-groups", () -> computeGroups(app, hooks, appContext), computed -> {
            if (computed == null)
                return;

            GROUPS_CACHE.put(key, computed);
            if (this.app != app)
                return;   // the row was rebound to another app while we were working

            this.groups = computed;
            TryRun.silent(() -> {
                notifyDataSetChanged();
                if (onFinished != null)
                    onFinished.onFinish();
            });
        });
    }

    @Override
    public long getItemId(int position) { return groups.get(position).id; }

    @Override
    public int getItemCount() { return groups.size(); }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) { return new ViewHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.group, parent, false)); }

    @Override
    public void onBindViewHolder(final ViewHolder holder, int position) {
        holder.unWire();
        LuaHooksGroup group = groups.get(position);

        Context context = holder.itemView.getContext();
        Resources resources = holder.itemView.getContext().getResources();

        holder.ivException.setVisibility(group.hasException() ? View.VISIBLE : View.GONE);
        holder.ivInstalled.setVisibility(group.hasInstalled() ? View.VISIBLE : View.GONE);
        holder.ivInstalled.setAlpha(group.allInstalled() ? 1.0f : 0.5f);
        holder.tvUsed.setVisibility(group.lastUsed() < 0 ? View.GONE : View.VISIBLE);
        holder.tvUsed.setText(DateUtils.formatDateTime(context, group.lastUsed(),
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_ALL));


        holder.tvGroup.setText(group.getCleanTitle());
        holder.cbAssigned.setChecked(group.hasAssigned());
        holder.cbAssigned.setButtonTintList(ColorStateList.valueOf(resources.getColor(
                group.allAssigned() ? R.color.colorAccent : android.R.color.darker_gray, null)));

        holder.wire();
    }
}
