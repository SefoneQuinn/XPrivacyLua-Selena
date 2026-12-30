package eu.faircode.xlua;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import eu.faircode.xlua.api.XResult;
import eu.faircode.xlua.AppGeneric;
import eu.faircode.xlua.api.hook.XLuaHook;
import eu.faircode.xlua.api.hook.assignment.LuaAssignment;
import eu.faircode.xlua.api.settings.LuaSettingExtended;
import eu.faircode.xlua.logger.XLog;
import eu.faircode.xlua.ui.HookGroup;
import eu.faircode.xlua.ui.interfaces.IHookTransaction;
import eu.faircode.xlua.x.runtime.XAndroidPrompt;
import eu.faircode.xlua.x.runtime.XPromptStore;
import eu.faircode.xlua.x.ui.widgets.XRadioView;
import eu.faircode.xlua.ui.interfaces.ILoader;
import eu.faircode.xlua.utilities.GroupIcons;
import eu.faircode.xlua.utilities.SettingUtil;
import eu.faircode.xlua.utilities.StringUtil;
import eu.faircode.xlua.utilities.UiUtil;
import eu.faircode.xlua.utilities.ViewUtil;

public class AdapterGroupHooks extends RecyclerView.Adapter<AdapterGroupHooks.ViewHolder> implements Filterable {
    private final LinkedHashMap<HookGroup, List<XLuaHook>> all = new LinkedHashMap<>();
    private LinkedHashMap<HookGroup, List<XLuaHook>> filtered_max = new LinkedHashMap<>();

    private List<HookGroup> filtered_groups = new ArrayList<>();
    private List<List<XLuaHook>> filtered_hooks = new ArrayList<>();

    private final HashMap<String, Boolean> expanded = new HashMap<>();

    private boolean dataChanged = false;
    private CharSequence query = null;
    private ILoader fragmentLoader;

    public class ViewHolder extends RecyclerView.ViewHolder
            implements
            CompoundButton.OnCheckedChangeListener,
            View.OnClickListener,
            IHookTransaction {

        final View view;
        final TextView tvGroupName, tvHooksCount, tvHooksSelectedCount;
        final XRadioView cbGroup, cbNotifyGroup;
        final View content;
        final ImageView ivGroupIcon;
        final View header;
        final RecyclerView rvHooks;
        final AdapterHook adapterHook;

        ViewHolder(View itemView) {
            super(itemView);

            this.view = itemView;
            this.tvGroupName = itemView.findViewById(R.id.tvHookGroupName);
            this.cbGroup = itemView.findViewById(R.id.cbHookGroup);
            this.cbNotifyGroup = itemView.findViewById(R.id.cbNotifyGroup);
            this.rvHooks = itemView.findViewById(R.id.rvHookGroup);
            this.content = itemView.findViewById(R.id.clGroupContent);
            this.ivGroupIcon = itemView.findViewById(R.id.ivGroupIcon);
            this.tvHooksCount = itemView.findViewById(R.id.tvHookGroupsHooksCount);
            this.tvHooksSelectedCount = itemView.findViewById(R.id.tvHookGroupsHooksCountSelected);

            this.header = itemView.findViewById(R.id.clGroupHeader);
            adapterHook = new AdapterHook(fragmentLoader);
            UiUtil.initRv(itemView.getContext(), rvHooks, adapterHook);
        }

        @SuppressLint("ClickableViewAccessibility")
        private void unWire() {
            if (this.header != null) {
                this.header.setOnClickListener(null);
                this.header.setClickable(false);
            }
            if (this.ivGroupIcon != null) this.ivGroupIcon.setOnClickListener(null);
            this.tvGroupName.setOnClickListener(null);
            this.cbGroup.setOnCheckedChangeListener(null);
            if (this.cbNotifyGroup != null) this.cbNotifyGroup.setOnCheckedChangeListener(null);
        }

        @SuppressLint("ClickableViewAccessibility")
        private void wire() {
            if (this.header != null) {
                // the whole bar opens and closes the group, the way the DPM policy bars do
                this.header.setClickable(true);
                this.header.setOnClickListener(this);
            }
            if (this.ivGroupIcon != null) this.ivGroupIcon.setOnClickListener(this);
            this.tvGroupName.setOnClickListener(this);
            this.cbGroup.setOnCheckedChangeListener(this);
            if (this.cbNotifyGroup != null) this.cbNotifyGroup.setOnCheckedChangeListener(this);
        }

        @SuppressLint("NonConstantResourceId")
        @Override
        public void onClick(final View view) {
            int id = view.getId();
            XLog.i("onClick id=" + id);
            try {
                final HookGroup group = filtered_groups.get(getAdapterPosition());
                final String name = group.name;
                switch (id) {
                    case R.id.itemViewGroupHooks:
                    case R.id.clGroupHeader:
                    case R.id.tvHookGroupName:
                    case R.id.ivGroupIcon:
                        ViewUtil.internalUpdateExpanded(expanded, name);
                        updateExpanded();
                        break;
                }
            }catch (Exception e) { XLog.e("onClick Failed: code=" + id, e, true); }
        }

        @SuppressLint({"NonConstantResourceId", "NotifyDataSetChanged"})
        @Override
        public void onCheckedChanged(final CompoundButton cButton, final boolean isChecked) {
            final HookGroup group = filtered_groups.get(getAdapterPosition());
            if (group == null)
                return;

            switch (cButton.getId()) {
                case R.id.cbHookGroup:
                    group.sendAll(cButton.getContext(), getAdapterPosition(), isChecked, this);
                    break;

                case R.id.cbNotifyGroup:
                    setGroupRuntime(cButton.getContext(), group, isChecked, getAdapterPosition());
                    break;
            }
        }

        /**
         * Runtime Selection for one whole group: every hook of it asks, or none of them do.
         *
         * Runtime implies Hook - the same rule the app row and the nested group rows follow - so
         * switching it on assigns the group first. Switching it off only stops the asking; the
         * assignment stays where the user left it.
         */
        private void setGroupRuntime(Context context, HookGroup group, boolean on, int position) {
            final AppGeneric application = fragmentLoader == null ? null : fragmentLoader.getApplication();
            if (application == null || context == null)
                return;

            try {
                if (on && !group.hasAssigned())
                    group.sendAll(context, position, true, this);

                List<String> ids = new ArrayList<>();
                for (XLuaHook hook : group.getHooks())
                    if (hook != null && StringUtil.isValidAndNotWhitespaces(hook.getObjectId()))
                        ids.add(hook.getObjectId());

                XPromptStore.setAllIds(context, application.getUid(), ids,
                        on ? XAndroidPrompt.ASK : XPromptStore.OFF);
                XPromptStore.setGroup(context, application.getUid(), group.name,
                        on ? XAndroidPrompt.ASK : XPromptStore.OFF);

                XLog.i("Runtime Selection group=" + group.name + " on=" + on + " hooks=" + ids.size());
                notifyItemChanged(position);
                notifyStateChanged();
            } catch (Throwable e) {
                XLog.e("Failed to set Runtime Selection for group=" + group.name, e, true);
            }
        }

        void updateExpanded() {
            HookGroup group = filtered_groups.get(getAdapterPosition());
            if (group == null)
                return;

            String name = group.name;
            boolean isExpanded = expanded.containsKey(name) && Boolean.TRUE.equals(expanded.get(name));

            if (content != null)
                content.setVisibility(isExpanded ? View.VISIBLE : View.GONE);

            // belt and braces: the list itself must never be on screen while the group is closed
            rvHooks.setVisibility(isExpanded ? View.VISIBLE : View.GONE);
        }

        @SuppressLint("NotifyDataSetChanged")
        @Override
        public void onGroupFinished(List<LuaAssignment> assignments, int position, boolean assign, XResult result) {
            try {
                if(position < 0) throw new Exception("Invalid Position: " + position);
                notifyItemChanged(position);
            }catch (Exception e) {
                XLog.e("Failed to Init Update for Hooks: position=" + position + " assign=" + assign + " assignments count=" + assignments.size(), e, true);
                notifyDataSetChanged();
            }
            notifyStateChanged();
        }
    }

    AdapterGroupHooks() { setHasStableIds(true); }
    AdapterGroupHooks(ILoader fragmentLoader) {  this(); this.fragmentLoader = fragmentLoader; }

    /** The groups currently on screen, in order - the app level circles act on exactly these. */
    List<HookGroup> groups() {
        return filtered_groups == null ? new ArrayList<HookGroup>() : new ArrayList<>(filtered_groups);
    }

    /** Told whenever a group changes, so the two app level circles can follow. */
    interface StateListener { void onGroupStateChanged(); }

    private StateListener stateListener;

    void setStateListener(StateListener listener) { this.stateListener = listener; }

    private void notifyStateChanged() {
        try {
            if (stateListener != null)
                stateListener.onGroupStateChanged();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public long getItemId(int position) { return filtered_groups.get(position).name.hashCode(); }

    @Override
    public int getItemCount() { return filtered_max.size(); }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) { return new ViewHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.hookgroup, parent, false)); }

    public void set(List<HookGroup> groups) {
        this.dataChanged = true;
        all.clear();
        for(HookGroup g : groups) {
            all.put(g, g.getHooks());
            // Every group starts collapsed - on a fresh load AND on every reload of this screen.
            // Leaving earlier expansions in place meant the hooks were hanging under their bars the
            // moment the list was re-fetched, which is what made the last build look unchanged.
            expanded.put(g.name, false);
        }
        XLog.i("Groups size=" + this.all.size());
        getFilter().filter(query);
    }

    @Override
    public Filter getFilter() {
        return new Filter() {
            private boolean expanded1 = false;
            @Override
            protected FilterResults performFiltering(CharSequence query) {
                AdapterGroupHooks.this.query = query;

                LinkedHashMap<HookGroup, List<XLuaHook>> visible = new LinkedHashMap<>(all);
                LinkedHashMap<HookGroup, List<XLuaHook>> results = new LinkedHashMap<>();

                if (!StringUtil.isValidAndNotWhitespaces(query)) results.putAll(visible);
                else {
                    String q = query.toString().toLowerCase().trim();
                    if(q.equals("!")) {
                        results.putAll(visible);
                    }else {
                        boolean filterSubHooks = q.startsWith("!");
                        if(filterSubHooks)  q = q.substring(1);
                        XLog.i("Filtering query=" + q + "\nSubHooks=" + filterSubHooks);

                        for(Map.Entry<HookGroup, List<XLuaHook>> e : visible.entrySet()) {
                            HookGroup group = e.getKey();
                            if(SettingUtil.cleanSettingName(group.name).toLowerCase().contains(q) ||
                                    group.name.toLowerCase().contains(q) ||
                                    group.title.toLowerCase().contains(q) ||
                                    filterSubHooks) {
                                List<XLuaHook> hooks = new ArrayList<>();
                                if(filterSubHooks) {
                                    for(XLuaHook h : group.getHooks()) {
                                        if(h.getObjectId().toLowerCase().contains(q))
                                            hooks.add(h);
                                        else {
                                            for(LuaSettingExtended s : h.getManagedSettings()) {
                                                if(s.getName().toLowerCase().contains(q) || SettingUtil.cleanSettingName(s.getName()).toLowerCase().contains(q)) {
                                                    hooks.add(h);
                                                    break;
                                                }
                                            }
                                        }
                                    }
                                }else {
                                    hooks = group.getHooks();
                                }

                                if(!hooks.isEmpty())
                                    results.put(group, hooks);
                            }
                        }
                    }
                }

                FilterResults filterResults = new FilterResults();
                filterResults.values = results;
                filterResults.count = results.size();
                return filterResults;
            }

            @SuppressLint("NotifyDataSetChanged")
            @Override
            protected void publishResults(CharSequence query, FilterResults result) {
                try {
                    final LinkedHashMap<HookGroup, List<XLuaHook>> groups =
                            (result == null ? new LinkedHashMap<HookGroup, List<XLuaHook>>() : (LinkedHashMap<HookGroup, List<XLuaHook>>)result.values);

                    if(dataChanged) {
                        dataChanged = false;
                        filtered_max = groups;
                        filtered_groups = new ArrayList<>(groups.keySet());
                        filtered_hooks = new ArrayList<>(groups.values());
                        XLog.i("FM=" + filtered_max.size() + " FG=" + filtered_groups.size() + " FH=" + filtered_hooks.size());
                        notifyDataSetChanged();
                    }else {
                        DiffUtil.DiffResult diff =
                                DiffUtil.calculateDiff(new GroupHooksDiffCallback(expanded1,
                                        filtered_max,
                                        groups));
                        filtered_max = groups;
                        filtered_groups = new ArrayList<>(groups.keySet());
                        filtered_hooks = new ArrayList<>(groups.values());
                        XLog.i("FM=" + filtered_max.size() + " FG=" + filtered_groups.size() + " FH=" + filtered_hooks.size());
                        diff.dispatchUpdatesTo(AdapterGroupHooks.this);
                    }
                }catch (Exception e) {
                    XLog.e("Failed to Publish Results for Adapter Settings", e);
                }
            }
        };
    }

    private static class GroupHooksDiffCallback extends DiffUtil.Callback {
        private final boolean refresh;
        private final List<HookGroup> prevGroups;
        private final List<List<XLuaHook>> prevHooks;
        private final List<HookGroup> nextGroups;
        private final List<List<XLuaHook>> nextHooks;

        GroupHooksDiffCallback(boolean refresh, LinkedHashMap<HookGroup, List<XLuaHook>> prev, LinkedHashMap<HookGroup, List<XLuaHook>> next) {
            this.refresh = refresh;
            this.prevGroups = new ArrayList<>(prev.keySet());
            this.prevHooks = new ArrayList<>(prev.values());
            this.nextGroups = new ArrayList<>(next.keySet());
            this.nextHooks = new ArrayList<>(next.values());
        }

        @Override
        public int getOldListSize() { return prevGroups.size(); }

        @Override
        public int getNewListSize() { return nextGroups.size(); }

        @Override
        public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
            HookGroup g1 = prevGroups.get(oldItemPosition);
            HookGroup g2 = nextGroups.get(newItemPosition);
            return !refresh && g1.name.equalsIgnoreCase(g2.name);
        }

        @Override
        public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
            List<XLuaHook> h1 = prevHooks.get(oldItemPosition);
            List<XLuaHook> h2 = nextHooks.get(newItemPosition);
            if(h1.size() == h2.size()) {
                for(XLuaHook h : h1)
                    if(!h2.contains(h))
                        return false;
            }else return false;
            return true;
        }
    }

    @Override
    public void onBindViewHolder(final ViewHolder holder, int position) {
        holder.unWire();
        HookGroup group = filtered_groups.get(position);
        List<XLuaHook> hooks = filtered_hooks.get(position);
        holder.tvGroupName.setText(SettingUtil.cleanSettingName(group.title));
        GroupIcons.apply(holder.ivGroupIcon, group.name);
        GroupIcons.applyCard(holder.itemView.findViewById(R.id.clGroupHeader));
        GroupIcons.applyCard(holder.content);
        holder.adapterHook.set(group, hooks);
        holder.tvHooksCount.setText(new StringBuilder().append("[").append(group.hooksSize()).append("]"));
        holder.tvHooksSelectedCount.setText(new StringBuilder().append(group.getAssigned()));
        holder.tvHooksSelectedCount.setVisibility(group.hasAssigned() ? View.VISIBLE : View.GONE);
        // two circles per bar: Hook (assigned) and Runtime Selection (asks) for this group only
        holder.cbGroup.applyState(group.hasAssigned(), group.allAssigned());

        int asking = 0;
        final AppGeneric application = fragmentLoader == null ? null : fragmentLoader.getApplication();
        if (application != null) {
            boolean groupFlag = XPromptStore.getGroup(holder.itemView.getContext(),
                    application.getUid(), group.name) != XPromptStore.OFF;

            for (XLuaHook hook : group.getHooks())
                if (hook != null && XPromptStore.get(holder.itemView.getContext(),
                        application.getUid(), hook.getObjectId()) != XPromptStore.OFF)
                    asking++;

            // a whole-group answer is stored as one flag, so it counts as every hook of the group
            if (groupFlag && asking == 0)
                asking = group.hooksSize();
        }

        final int hookCount = group.hooksSize();
        holder.cbNotifyGroup.applyState(asking > 0, hookCount > 0 && asking >= hookCount);
        XLog.i("group=" + group.name + " assignments=" + group.getAssigned());
        holder.updateExpanded();
        holder.wire();
    }
}
