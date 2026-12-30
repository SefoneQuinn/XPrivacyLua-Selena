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
import android.graphics.Bitmap;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.preference.PreferenceManager;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import androidx.annotation.NonNull;
import eu.faircode.xlua.x.ui.widgets.XRadioView;
import androidx.constraintlayout.widget.Group;
import androidx.fragment.app.FragmentManager;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.x.ui.core.AppIconCache;
import eu.faircode.xlua.api.hook.XLuaHook;
import eu.faircode.xlua.api.hook.assignment.LuaAssignmentPacket;

import eu.faircode.xlua.logger.XLog;
import eu.faircode.xlua.ui.GroupHelper;
import eu.faircode.xlua.ui.interfaces.ILoader;
import eu.faircode.xlua.utilities.ViewUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.utils.ListUtil;
import eu.faircode.xlua.x.data.utils.TryRun;
import eu.faircode.xlua.x.ui.activities.SettingsExActivity;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHook;
import eu.faircode.xlua.x.ui.core.UserClientAppContext;
import eu.faircode.xlua.x.ui.dialogs.ConfirmDialog;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.commands.call.AssignHooksCommand;
import eu.faircode.xlua.x.xlua.commands.call.PutSettingExCommand;
import eu.faircode.xlua.x.xlua.database.A_CODE;
import eu.faircode.xlua.x.xlua.hook.AssignmentPacket;
import eu.faircode.xlua.x.xlua.hook.AppXpPacket;
import eu.faircode.xlua.x.runtime.XPromptStore;
import eu.faircode.xlua.x.runtime.XAndroidPrompt;
import eu.faircode.xlua.x.xlua.hook.AssignmentUtils;
import eu.faircode.xlua.x.xlua.hook.AssignmentsPacket;
import eu.faircode.xlua.x.xlua.hook.IAssignListener;
//import eu.faircode.xlua.GlideApp;

public class AdapterApp extends RecyclerView.Adapter<AdapterApp.ViewHolder> implements Filterable {
    private static final String TAG = LibUtil.generateTag(AdapterApp.class);

    private int iconSize;

    public enum enumShow {none, user, icon, all, hook, system }

    private ILoader fragmentLoader;
    private boolean warn = false;

    private enumShow show = enumShow.icon;
    private String group = null;
    private CharSequence query = null;
    private List<String> collection = new ArrayList<>();
    private boolean dataChanged = false;
    private List<XHook> hooks = new ArrayList<>();

    /** package -> hooks that apply to it; built off the UI thread by the task engine */
    private volatile Map<String, List<XHook>> hookIndex = null;
    private int hookIndexKey = 0;
    private final List<AppXpPacket> all = new ArrayList<>();
    private List<AppXpPacket> filtered = new ArrayList<>();
    private final Map<String, Boolean> expanded = new HashMap<>();

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public class ViewHolder extends RecyclerView.ViewHolder
            implements
            View.OnClickListener,
            View.OnLongClickListener,
            CompoundButton.OnCheckedChangeListener,
            IAssignListener {

        final View itemView;
        //ivProfile
        final ImageView ivExpander, ivIcon, ivPersistent, ivSettings;
        final TextView tvLabel,tvUid, tvPackage, tvAndroid;
        final XRadioView cbAssigned, cbForceStop, cbNotify;
        final RecyclerView rvGroup;
        final Group grpExpanded;
        final AdapterGroup adapter;

        ViewHolder(View itemView) {
            super(itemView);

            this.itemView = itemView;
            ivExpander = itemView.findViewById(R.id.ivExpander);
            ivIcon = itemView.findViewById(R.id.ivIcon);
            tvLabel = itemView.findViewById(R.id.tvLabel);
            tvUid = itemView.findViewById(R.id.tvUid);
            tvPackage = itemView.findViewById(R.id.tvPackage);
            ivPersistent = itemView.findViewById(R.id.ivPersistent);
            ivSettings = itemView.findViewById(R.id.ivSettings);
            tvAndroid = itemView.findViewById(R.id.tvAndroid);
            cbAssigned = itemView.findViewById(R.id.cbAssigned);
            cbForceStop = itemView.findViewById(R.id.cbForceStop);
            cbNotify = itemView.findViewById(R.id.cbNotify);

            //ivHooks = itemView.findViewById(R.id.ivGroupHooks);
            //ivConfigs = itemView.findViewById(R.id.ivConfigsButton);
            //ivSettingEx = itemView.findViewById(R.id.ivSettingsExButton);
            //ivProperties = itemView.findViewById(R.id.ivPropertiesButton);

            //ivProfile = itemView.findViewById(R.id.ivGroupProfile);

            rvGroup = itemView.findViewById(R.id.rvGroup);
            rvGroup.setHasFixedSize(true);
            LinearLayoutManager llm = new LinearLayoutManager(itemView.getContext());
            llm.setAutoMeasureEnabled(true);
            rvGroup.setLayoutManager(llm);
            adapter = new AdapterGroup(fragmentLoader);
            // a group row writes the same store the app row reads: keep the circle above in step
            adapter.setOnStateChanged(this::updateAssignedState);
            rvGroup.setAdapter(adapter);
            // No painted category dividers any more: the category strips are real rows of the
            // nested list now, so they carry the icon and the two circles and fold their groups.
            grpExpanded = itemView.findViewById(R.id.grpExpanded);

            //fragmentLoader.
        }

        private void wire() {
            itemView.setOnClickListener(this);
            itemView.setOnLongClickListener(this);
            ivSettings.setOnClickListener(this);
            ivSettings.setOnLongClickListener(this);
            cbAssigned.watch(this);
            cbForceStop.watch(this);
            cbNotify.watch(this);
            //ivHooks.setOnClickListener(this);
            //ivHooks.setOnLongClickListener(this);
            //ivConfigs.setOnClickListener(this);
            //ivConfigs.setOnLongClickListener(this);
            //ivSettingEx.setOnClickListener(this);
            //ivSettingEx.setOnLongClickListener(this);
            //ivProperties.setOnClickListener(this);
            //ivProperties.setOnLongClickListener(this);

            //ivProfile.setOnClickListener(this);
            //ivProfile.setOnLongClickListener(this);
        }

        private void unWire() {
            itemView.setOnClickListener(null);
            itemView.setOnLongClickListener(null);
            ivSettings.setOnClickListener(null);
            ivSettings.setOnLongClickListener(null);
            cbAssigned.unwatch();
            cbForceStop.unwatch();
            cbNotify.unwatch();
            //ivHooks.setOnClickListener(null);
            //ivHooks.setOnLongClickListener(null);
            //ivConfigs.setOnClickListener(null);
            //ivConfigs.setOnLongClickListener(null);
            //ivSettingEx.setOnClickListener(null);
            //ivSettingEx.setOnLongClickListener(null);
            //ivProperties.setOnClickListener(null);
            //ivProperties.setOnLongClickListener(null);

            //ivProfile.setOnClickListener(null);
            //ivProfile.setOnLongClickListener(null);
        }

        @SuppressLint("NonConstantResourceId")
        @Override
        public void onClick(View view) {
            try {
                AppXpPacket app = filtered.get(getAdapterPosition());
                String pkgName = app.packageName;
                switch (view.getId()) {
                    case R.id.itemView:
                        ViewUtil.internalUpdateExpanded(expanded, pkgName);
                        // animate: this is the tap. updateExpand() without an argument stays the
                        // bind path, which must never animate.
                        updateExpand(true);
                        break;
                    /*case R.id.ivGroupHooks:
                        Intent settingIntent = new Intent(view.getContext(), ActivityAppControl.class);
                        settingIntent.putExtra("packageName", app.packageName);
                        view.getContext().startActivity(settingIntent);
                        break;
                    case R.id.ivConfigsButton:
                        Intent configIntent = new Intent(view.getContext(), ActivityConfig.class);
                        configIntent.putExtra("packageName", app.packageName);
                        view.getContext().startActivity(configIntent);
                        break;
                    case R.id.ivSettingsExButton:

                        //public static String FIELD_ICON = "icon";
                        //public static String FIELD_USER_ID = "userId";
                        //public static String FIELD_APP_UID = "appUid";
                        //public static String FIELD_APP_NAME = "appName";
                        //public static String FIELD_APP_PACKAGE_NAME = "appPackageName";


                        //Intent settingExIntent = new Intent(view.getContext(), ActivitySettings.class);
                        //settingExIntent.putExtra("packageName", app.getPackageName());
                        //view.getContext().startActivity(settingExIntent);

                        Intent settingsExIntent = new Intent(view.getContext(), SettingsExActivity.class);
                        settingsExIntent.putExtra(UserClientAppContext.USER_CONTEXT_ARG, UserClientAppContext.create(app).toBundle());
                        view.getContext().startActivity(settingsExIntent);
                        break;
                    case R.id.ivPropertiesButton:
                        Intent propsIntent = new Intent(view.getContext(), ActivityProperties.class);
                        propsIntent.putExtra("packageName", app.packageName);
                        view.getContext().startActivity(propsIntent);
                        break;*/
                    case R.id.ivSettings:
                        Intent settingsExIntent = new Intent(view.getContext(), SettingsExActivity.class);
                        settingsExIntent.putExtra(UserClientAppContext.USER_CONTEXT_ARG, UserClientAppContext.create(app).toBundle());
                        view.getContext().startActivity(settingsExIntent);
                        /*PackageManager pm = view.getContext().getPackageManager();
                        Intent settings = pm.getLaunchIntentForPackage(XUtil.PRO_PACKAGE_NAME);
                        if (settings == null) {
                            Intent browse = new Intent(Intent.ACTION_VIEW);
                            browse.setData(Uri.parse("https://lua.xprivacy.eu/pro/"));
                            if (browse.resolveActivity(pm) == null)
                                Snackbar.make(view, view.getContext().getString(R.string.msg_no_browser), Snackbar.LENGTH_LONG).show();
                            else
                                view.getContext().startActivity(browse);
                        } else {
                            settings.putExtra("packageName", pkgName);
                            view.getContext().startActivity(settings);
                        }*/
                        break;
                }
            }catch (Exception e) {
                XLog.e("Error with AdapterApp onClick", e);
            }
        }

        @SuppressLint("NonConstantResourceId")
        @Override
        public boolean onLongClick(View view) {
            try {
                AppXpPacket app = filtered.get(getAdapterPosition());
                int id = view.getId();
                Log.i(TAG, "onLongClick=" + id + " full=" + view);
                switch (id) {
                    /*case R.id.ivGroupHooks:
                        Toast.makeText(view.getContext(), R.string.button_hooks_group_hint, Toast.LENGTH_SHORT).show();
                        break;
                    case R.id.ivConfigsButton:
                        Toast.makeText(view.getContext(), R.string.button_configs_hint, Toast.LENGTH_SHORT).show();
                        break;
                    case R.id.ivSettingsExButton:
                        Toast.makeText(view.getContext(), R.string.button_settings_ex_hint, Toast.LENGTH_SHORT).show();
                        break;
                    case R.id.ivPropertiesButton:
                        Toast.makeText(view.getContext(), R.string.button_props_hint, Toast.LENGTH_SHORT).show();
                        break;*/
                    default:
                        Intent launch = view.getContext().getPackageManager().getLaunchIntentForPackage(app.packageName);
                        if (launch != null) view.getContext().startActivity(launch);
                        else Toast.makeText(view.getContext(), R.string.error_no_activity, Toast.LENGTH_SHORT).show();
                        break;
                }

                return true;
            }catch (Exception e) {
                XLog.e("Error with AdapterApp onLongClick", e);
                return false;
            }
        }

        //private FragmentManager fragmentManager;

        @SuppressLint("NonConstantResourceId")
        @Override
        public void onCheckedChanged(final CompoundButton compoundButton, boolean checked) {
            try {
                if (internalUpdate)
                    return;

                Log.i(TAG, "Check changed");
                // the bound app is what the row is showing; getAdapterPosition() can already
                // point at a neighbour after an earlier notify, and notifying the wrong row is
                // what made an unrelated row pop its group list open
                final AppXpPacket app = rowApp();
                if (app == null)
                    return;
                final Context context = compoundButton.getContext();
                switch (compoundButton.getId()) {
                    case R.id.cbAssigned:
                        // One action, one tap, and the tap follows what is drawn: the circle is on when
                        // anything is assigned, so an off-looking circle arms everything, and an
                        // on-looking circle clears both - assignments and Runtime Selection.
                        //
                        // Counting ask flags here as well was the bug: one leftover flag (an "Always"
                        // answered once, or a hook id that is no longer in the list) made a circle that
                        // looked off take the clearing path, so the row fell straight back to off and
                        // the only way to arm the app was through the Runtime circle beside it.
                        final boolean assignedNow = !app.getAssignments(group).isEmpty();
                        final boolean clearing = assignedNow;
                        Log.i(TAG, "Hook circle tapped, Pkg=" + app.packageName + " Group=" + group
                                + " DrawnOn=" + assignedNow + " Asking=" + countAsking(context, app.uid)
                                + " Clearing=" + clearing);
                        if (!clearing && warn) {
                            ConfirmDialog.create()
                                    .setContext(context)
                                    .setMessage(context.getString(R.string.warning_bulk_check))
                                    .setDelay(10)
                                    .onConfirm(() -> {
                                        try {
                                            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
                                            prefs.edit().putBoolean("bulkWarn", false).apply();
                                            warn = false;
                                        }catch (Exception ignored) { }
                                        TryRun.onMain(() -> {
                                            updateAssignments(context, app, group, !clearing);
                                            if (clearing)
                                                clearNotify(context, app.packageName);
                                            updateAssignedState();
                                        });
                                    })
                                      .onCancel(() -> TryRun.onMain(this::updateAssignedState))
                                    .show(fragmentLoader.getManager(), context.getString(R.string.warning_bulk_check_title));
                        } else {
                            updateAssignments(context, app, group, !clearing);
                            if (clearing)
                                clearNotify(context, app.packageName);
                            updateAssignedState();
                        }
                        break;
                    case R.id.cbNotify:
                        // Notify implies Hook. On: assign everything first, then flag it to ask.
                        // Off: only the asking stops, the assignment stays as the user left it.
                        if (checked) {
                            Log.i(TAG, "Runtime Selection Notify on, Pkg=" + app.packageName);
                            XAndroidPrompt.warnIfCannotPrompt(context);
                            if (!hasSupportedGroup(app.packageName)) {
                                Log.i(TAG, "Runtime Selection does not cover any hook of " + app.packageName
                                        + " yet, covered: " + XAndroidPrompt.supportedGroups());
                                Toast.makeText(context, "Runtime Selection covers "
                                        + XAndroidPrompt.supportedGroups() + " for now", Toast.LENGTH_SHORT).show();
                            }
                            // Armed only after the store says the hooks are assigned. Before, the
                            // flag was written first and the assignment ran in the background, so a
                            // refused assignment left "Runtime Selection on" over hooks that were
                            // never applied - which is exactly what was reported.
                            updateAssignments(context, app, null, true, ok -> {
                                if (!ok) {
                                    Log.w(TAG, "Assignment refused, not arming Runtime Selection, Pkg=" + app.packageName);
                                    Toast.makeText(context, "Hooks could not be assigned, Runtime Selection stays off",
                                            Toast.LENGTH_SHORT).show();
                                    applyNotifyState(context);
                                    return;
                                }

                                armNotify(context, app);
                                applyNotifyState(context);
                                if (adapter != null && adapter.getItemCount() > 0)
                                    adapter.notifyDataSetChanged();
                            });
                        } else {
                            Log.i(TAG, "Runtime Selection Notify off, Pkg=" + app.packageName);
                            clearNotify(context, app.packageName);

                            // Off is immediate: the purge is one write, so repaint straight from the
                            // store. On is NOT repainted here - its answer only exists once the
                            // assignment has been accepted, and repainting from a store that has not
                            // been written yet is what made the circle appear to switch itself off.
                            updateAssignedState();
                            if (adapter != null && adapter.getItemCount() > 0)
                                adapter.notifyDataSetChanged();
                        }
                        break;
                    case R.id.cbForceStop:
                        app.forceStop = checked;
                        executor.submit(() -> {
                            final A_CODE result = PutSettingExCommand.putForceStop(compoundButton.getContext(), app.uid, app.packageName, app.forceStop);
                            new Handler(Looper.getMainLooper()).post(new Runnable() {
                                @SuppressLint("NotifyDataSetChanged")
                                @Override
                                public void run() {
                                    Toast.makeText(compoundButton.getContext(), result.name(), Toast.LENGTH_SHORT).show();
                                    //notifyDataSetChanged();
                                }
                            });
                        });
                        break;
                }
            }catch (Exception e) {
                Log.e(TAG, "Failed to update Check State of Application Hook Group! Error=" + e);
            }
        }

        @Override
        public void setAssigned(Context context, String groupName, boolean assign) {
            setAssigned(context, groupName, assign, null);
        }

        @Override
        public void setAssigned(Context context, String groupName, boolean assign, IAssignListener.Done done) {
            Log.i(TAG, "Group changed: " + groupName);
            AppXpPacket app = rowApp();
            if (app == null) {
                if (done != null)
                    done.done(false);
                return;
            }

            updateAssignments(context, app, groupName, assign, done);
            // in place: a full rebind here reloaded the icon and could pop the group list open
            updateAssignedState();
        }

        private void updateAssignments(final Context context, final AppXpPacket app, String groupName, final boolean assign) {
            updateAssignments(context, app, groupName, assign, null);
        }

        /** One assignment call, never throwing: the caller gets an answer either way. */
        private A_CODE assignHooks(Context context, AppXpPacket app, List<String> hookIds, boolean assign) {
            try {
                return AssignHooksCommand.call(context,
                        AssignmentsPacket.create(app.uid, app.packageName, hookIds, !assign, app.forceStop));
            } catch (Throwable e) {
                Log.e(TAG, "Assign failed, Pkg=" + app.packageName + ", Error=" + e);
                return A_CODE.FAILED;
            }
        }

        /**
         * Assign or unassign, and hand the answer to `done` on the main thread.
         *
         * The answer is the point: Runtime Selection may only be armed for hooks that really are
         * assigned, and the caller used to have no way to know, so it armed them anyway.
         */
        private void updateAssignments(final Context context, final AppXpPacket app, String groupName,
                                       final boolean assign, final IAssignListener.Done done) {
            final String pkgName = app.packageName;
            Log.i(TAG, pkgName + " " + groupName + "=" + assign);
            final ArrayList<String> hookIds = new ArrayList<>();
            for (XHook hook : hooks) {
                if (hook.isAvailable(pkgName, collection) && (groupName == null || groupName.equals(hook.group))) {
                    hookIds.add(hook.getObjectId());
                    if(assign)
                        app.addAssignment(AssignmentPacket.create(hook));
                    else
                        app.removeAssignment(AssignmentPacket.create(hook));
                }
            }

            // the local list is already updated, so the nested rows can rebuild now; ensureGroups()
            // only does work when the assignment signature actually changed
            ensureGroups();

            if (hookIds.isEmpty()) {
                // nothing to assign: say so instead of leaving the caller waiting forever
                if (done != null)
                    TryRun.onMain(() -> done.done(false));
                return;
            }

            executor.submit(() -> {
                final A_CODE code = assignHooks(context, app, hookIds, assign);

                if (DebugUtil.isDebug())
                    Log.d(TAG, "Assign " + pkgName + " count=" + hookIds.size() + " assign=" + assign + " code=" + code);

                // installed flags come back from the call: refresh the nested rows in place. The
                // parent row is deliberately NOT rebound - that is what made the icon flicker
                // through placeholder/real and the expanded list flash.
                TryRun.onMain(() -> {
                    if (boundApp == app) {
                        ensureGroups();
                        updateAssignedState();
                    }

                    if (done != null)
                        done.done(code == A_CODE.SUCCESS);
                });
            });
        }

        // what this row is currently bound to, and what its nested adapter already holds
        AppXpPacket boundApp = null;
        List<XHook> boundHooks = null;
        int boundHooksSize = -1;
        boolean systemBackground = false;
        /** set while we are the ones changing a checkbox, so the listener ignores it */
        private boolean internalUpdate = false;
        /** what this row last painted as its icon, so a rebind never flashes the placeholder */
        private String boundIconKey = null;
        private Bitmap boundIconBitmap = null;
        private AppXpPacket groupsApp = null;
        private int groupsHooksSize = -1;
        private int groupsAssignSig = 0;

        /**
         * Fill the group cache in the background while the row is still collapsed, so the first
         * expand shows the hooks immediately instead of the row growing a moment later.
         */
        void warmGroups() {
            final AppXpPacket app = boundApp;
            final List<XHook> forApp = boundHooks;
            if (app == null || forApp == null || forApp.isEmpty())
                return;

            try {
                if (AdapterGroup.isCached(app, forApp))
                    return;

                final Context appContext = itemView.getContext().getApplicationContext();
                XTaskEngine.run("app-groups-warm:" + app.packageName,
                        () -> AdapterGroup.computeAndCache(app, forApp, appContext), null);
            } catch (Throwable ignored) {
            }
        }

        /** The app this row is actually showing, wherever the adapter has moved it to. */
        AppXpPacket rowApp() {
            AppXpPacket app = boundApp;
            if (app != null)
                return app;

            try {
                int position = getAdapterPosition();
                if (position != RecyclerView.NO_POSITION && position >= 0 && position < filtered.size())
                    return filtered.get(position);
            } catch (Throwable ignored) {
            }

            return null;
        }

        /** Repaint just the assignment checkbox from the model - no rebind, no icon reload. */
        /** The hooks of this app, which is the only set the app level circles may touch. */
        private List<String> hookIdsFor(String pkgName) {
            List<String> ids = new ArrayList<>();
            try {
                for (XHook hook : (boundHooks == null ? Collections.<XHook>emptyList() : boundHooks)) {
                    if (hook.isAvailable(pkgName, collection))
                        ids.add(hook.getObjectId());
                }
            } catch (Throwable e) {
                Log.e(TAG, "Failed to list hooks of " + pkgName + ", Error=" + e);
            }
            return ids;
        }

        /** Only the hooks Runtime Selection covers: a flag on the rest could never do anything. */
        private List<String> supportedHookIds(String pkgName) {
            List<String> ids = new ArrayList<>();
            for (XHook hook : (boundHooks == null ? Collections.<XHook>emptyList() : boundHooks))
                if (XAndroidPrompt.isSupportedGroup(hook.group))
                    ids.add(hook.getObjectId());

            return ids;
        }

        /** Is there anything on this app that Runtime Selection can actually ask about? */
        private boolean hasSupportedGroup(String pkgName) {
            for (XHook hook : (boundHooks == null ? Collections.<XHook>emptyList() : boundHooks))
                if (XAndroidPrompt.isSupportedGroup(hook.group))
                    return true;

            return false;
        }

        /**
         * How many things this app asks about, counting only hooks it actually has.
         *
         * The plain count included every key the store held for the uid, so one leftover id - a hook
         * that no longer exists in the collection, or an answer written by an older build - kept the
         * circle lit after everything had been switched off.
         */
        private int countAsking(Context context, int uid) {
            return XPromptStore.countEnabled(context, uid, supportedHookIds(boundApp == null ? null : boundApp.packageName));
        }

        /**
         * Flag every hook Runtime Selection covers for this app, and every group it covers, as asking.
         *
         * One bulk write for the hooks and one call per GROUP (not per hook - the loop that wrote a
         * group flag once per hook in it was where most of the log flood came from).
         */
        void armNotify(Context context, AppXpPacket app) {
            List<String> ids = supportedHookIds(app.packageName);
            XPromptStore.setSelection(context, app.uid, ids, (java.util.Collection<String>) null, XAndroidPrompt.ASK);

            java.util.LinkedHashSet<String> groups = new java.util.LinkedHashSet<>();
            if (boundHooks != null)
                for (XHook hook : boundHooks)
                    if (hook != null && XAndroidPrompt.isSupportedGroup(hook.group))
                        groups.add(hook.group);

            for (String group : groups)
                XPromptStore.setGroup(context, app.uid, group, XAndroidPrompt.ASK);

            Log.i(TAG, "Runtime Selection armed: " + ids.size() + " hook(s), " + groups.size() + " group(s), Pkg=" + app.packageName);
        }

        /** Paint the app level Runtime Selection circle from the store - the only thing it mirrors. */
        private void applyNotifyState(Context context) {
            final AppXpPacket app = boundApp;
            if (app == null)
                return;

            int asking = countAsking(context, app.uid);
            cbNotify.applyState(asking > 0, asking > 0);
        }

        /**
         * Everything Runtime Selection holds for this app, gone in one write.
         *
         * It used to enumerate the hook ids the list happens to show, which left behind any flag for
         * an id that is no longer there - and one such flag was enough to make the app look
         * permanently "asking" and its Hook circle impossible to switch on.
         */
        private void clearNotify(Context context, String pkgName) {
            if (boundApp == null)
                return;

            XPromptStore.purgeUid(context, boundApp.uid);
        }

        void updateAssignedState() {
            final AppXpPacket app = boundApp;
            if (app == null)
                return;

            try {
                Collection<AssignmentPacket> assigned = app.getAssignments(group);
                final int hookCount = boundHooks == null ? 0 : boundHooks.size();
                final Context context = itemView.getContext();

                internalUpdate = true;
                cbAssigned.applyState(!assigned.isEmpty(),
                        hookCount > 0 && assigned.size() >= hookCount);

                // The circle follows the store, nothing else. It used to be tied to the assignments
                // of this row as well (asking > 0 && !assigned.isEmpty()), so a select-all was repainted
                // off the moment it had been written - the selection was there, the assignments were
                // not, and the tap looked like it had done nothing. Deselect hit the same rule from the
                // other side. Assignment is the Hook circle's business; this one is Runtime Selection.
                int asking = countAsking(context, app.uid);
                cbNotify.applyState(asking > 0, asking > 0);
            } catch (Throwable e) {
                Log.w(TAG, "Failed to update assigned state: " + e);
            } finally {
                internalUpdate = false;
            }
        }

        /**
         * The open/close transition. A new one per tap: a Transition cannot be reused while it is
         * still running, and building one is cheap compared with a layout pass.
         */
        private android.transition.AutoTransition expandTransition() {
            android.transition.AutoTransition transition = new android.transition.AutoTransition();
            transition.setDuration(220);
            transition.setInterpolator(new android.view.animation.DecelerateInterpolator());
            return transition;
        }

        void updateExpand() { updateExpand(false); }

        /**
         * Open or close this row.
         *
         * @param animate true only from a tap. A bind must never animate: a recycled row that is
         *                already open would fade itself in every time it scrolled back into view,
         *                and on a fast scroll that is exactly the flicker this page had. The
         *                transition is started on the list, not on the row, so the rows below slide
         *                instead of jumping, and the nested group list is filled after the height
         *                animation rather than in the middle of it.
         */
        void updateExpand(boolean animate) {
            AppXpPacket app = boundApp;
            if (app == null) {
                int position = getAdapterPosition();
                if (position == RecyclerView.NO_POSITION || position >= filtered.size())
                    return;

                app = filtered.get(position);
            }

            boolean isExpanded = (group == null && expanded.containsKey(app.packageName) && Boolean.TRUE.equals(expanded.get(app.packageName)));
            boolean wasExpanded = grpExpanded.getVisibility() == View.VISIBLE;

            ivExpander.setImageLevel(isExpanded ? 1 : 0);
            ivExpander.setVisibility(group == null ? View.VISIBLE : View.INVISIBLE);

            if (animate && isExpanded != wasExpanded && itemView.getParent() instanceof ViewGroup)
                android.transition.TransitionManager.beginDelayedTransition(
                        (ViewGroup) itemView.getParent(), expandTransition());

            grpExpanded.setVisibility(isExpanded ? View.VISIBLE : View.GONE);

            if (isExpanded) {
                if (animate)
                    itemView.post(this::ensureGroups);
                else
                    ensureGroups();
            }
        }

        /**
         * Populate the nested group adapter on demand. The groups themselves are computed on a
         * worker thread and cached (AdapterGroup), so a cache hit just binds; a miss binds an
         * empty list and fills in when the work lands. Never on the frame that scrolls.
         */
        void ensureGroups() {
            if (boundApp == null || boundHooks == null)
                return;

            // The assignment state is part of the identity: checking an app (or a group) changes
            // app.assignments, and without this the nested rows kept the old, grey state until a
            // restart because the app object and the hook count had not changed.
            final int assignSig = AdapterGroup.assignmentSignature(boundApp);
            if (groupsApp == boundApp && groupsHooksSize == boundHooks.size() && groupsAssignSig == assignSig)
                return;

            groupsApp = boundApp;
            groupsHooksSize = boundHooks.size();
            groupsAssignSig = assignSig;
            adapter.set(boundApp, boundHooks, itemView.getContext(), () -> {
                updateExpand();
                wire();
            });
        }

        /** Force the nested adapter to be rebuilt after an assignment round-trip. */
        void refreshGroups() {
            groupsApp = null;
            groupsHooksSize = -1;
            groupsAssignSig = 0;
            ensureGroups();
        }
    }

    AdapterApp(Context context, ILoader loader, boolean warn) {
        this(context);
        this.fragmentLoader = loader;
        this.warn = warn;
    }
    /** kept so the store can be refreshed from the list load without a view being involved */
    private final Context appContext;

    AdapterApp(Context context) {
        this.appContext = context == null ? null : context.getApplicationContext();
        TypedValue typedValue = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.listPreferredItemHeight, typedValue, true);
        int height = TypedValue.complexToDimensionPixelSize(typedValue.data, context.getResources().getDisplayMetrics());
        iconSize = Math.round(height * context.getResources().getDisplayMetrics().density + 0.5f);
        setHasStableIds(true);
    }

    //void setFragmentManager(FragmentManager manager) {
    //    if(manager != null) {
    //        this.
    //    }
    //}

    /** signature of the last applied data set, so an identical reload is a no-op */
    private int lastSetSignature = 0;

    /**
     * The usage timestamps of the app list, folded into one int.
     *
     * This is why "Last used ..." needed a restart: the reload that onResume does was thrown away as
     * "data unchanged", because the old signature only counted sizes - and a hook being used changes
     * nothing about the sizes. It changes these timestamps, so now it changes the signature, the
     * list is applied, DiffUtil sees used differ and the affected rows (and the group rows under
     * them) rebuild with the new time.
     */
    private static int usageSignature(List<AppXpPacket> apps, String group) {
        int hash = 17;
        if (apps != null)
            for (AppXpPacket app : apps) {
                if (app == null)
                    continue;

                hash = hash * 31 + (app.packageName == null ? 0 : app.packageName.hashCode());
                for (AssignmentPacket assignment : app.getAssignments(group))
                    if (assignment != null)
                        hash = hash * 31 + Long.hashCode(assignment.used);
            }

        return hash;
    }

    void set(List<String> collection, List<XHook> hooks, List<AppXpPacket> apps) {
        // the loader can fire again for the same data (compose/return to the screen); rebuilding
        // the whole list for it is what made the page flash and stutter
        final int signature = (hooks == null ? 0 : hooks.size() * 31)
                + (collection == null ? 0 : collection.size() * 17)
                + (apps == null ? 0 : apps.size() * 7)
                + (group == null ? 0 : group.hashCode())
                + (show == null ? 0 : show.ordinal())
                + usageSignature(apps, group);
        boolean firstLoad = lastSetSignature == 0;

        this.dataChanged = (this.hooks.size() != hooks.size());
        for (int i = 0; i < this.hooks.size() && !this.dataChanged; i++) {
            XHook hook = this.hooks.get(i);
            XHook other = hooks.get(i);
            if(hook == null || other == null || hook.getObjectId() == null || other.getObjectId() == null) {
                Log.e(TAG, "Invalid Hook! index=" + i + " set function for adapter ");
                continue;
            }

            if(BuildConfig.DEBUG)
                Log.i(TAG, "hook1=" + hook + "   hook2=" + other);

            if (!Str.areEqual(hook.group, other.group) || !hook.getObjectId().equals(other.getObjectId()))
                this.dataChanged = true;
        }

        if (!firstLoad && !this.dataChanged && signature == lastSetSignature) {
            Log.i(TAG, "Set skipped, data unchanged (apps=" + apps.size() + ")");
            return;
        }
        lastSetSignature = signature;

        Log.i(TAG, "Set collections=" + collection.size() +
                " hooks=" + hooks.size() +
                " apps=" + apps.size() +
                " changed=" + this.dataChanged);

        // first load only: take the store from system_server, so what the rows show is what the
        // hooks will read. Every later write hands the whole store back with its reply.
        try {
            XPromptStore.refresh(appContext);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to refresh the Runtime Selection view, Error=" + e);
        }

        // A reload that got this far is a real change (or a return to the page): let the group rows
        // rebuild from the fresh assignment timestamps instead of reusing the previous list.
        AdapterGroup.invalidateGroups();

        this.collection = collection;
        this.hooks = hooks;

        final Collator collator = Collator.getInstance(Locale.getDefault());
        collator.setStrength(Collator.SECONDARY); // Case insensitive, process accents etc

        for(AppXpPacket app : apps) {
            List<AssignmentPacket> allowed = new ArrayList<>();
            for(AssignmentPacket ass : new ArrayList<>(app.assignments)) {
                String idOne = ass.hookId;
                String idTwo = ass.hook;
                if(Str.isEmpty(idOne) && Str.isEmpty(idTwo)) {
                    if(ass.hookObj == null) {
                        continue;
                    } else {
                        allowed.add(ass);
                    }
                }

                boolean isBad = false;

                if(!Str.isEmpty(idOne) && idOne.length() > 6 && ListUtil.isValid(collection)) {
                    if(AssignmentUtils.BAD_ASSIGNMENTS.contains(idOne)) {
                        continue;
                    } else {
                        String lowered = Str.toLowerCase(idOne);
                        boolean found = false;
                        for (String c : collection) {
                            if(lowered.startsWith(c.toLowerCase() + ".")) {
                                found = true;
                                break;
                            }
                        }

                        if(!found) {
                            isBad = true;
                        }
                    }
                }

                if(!isBad) {
                    if(!Str.isEmpty(idTwo) && idTwo.length() > 6 && ListUtil.isValid(collection)) {
                        if(AssignmentUtils.BAD_ASSIGNMENTS.contains(idTwo)) {
                            continue;
                        } else {
                            String lowered = Str.toLowerCase(idTwo);
                            boolean found = false;
                            for (String c : collection) {
                                if(lowered.startsWith(c.toLowerCase() + ".")) {
                                    found = true;
                                    break;
                                }
                            }

                            if(!found) {
                                isBad = true;
                            }
                        }
                    }
                }

                if(!isBad) {
                    allowed.add(ass);
                    if(DebugUtil.isDebug())
                        Log.d(TAG, Str.fm("App [%s] Assignment ID1=[%s] ID2=[%s] ID3=[%s] ToString=%s",
                                app.packageName,
                                idOne,
                                idTwo,
                                Str.toObjectId(ass.hookObj),
                                Str.toStringOrNull(ass.hookObj)));
                }
            }

            app.assignments.clear();
            if(!allowed.isEmpty())
                app.assignments.addAll(allowed);
        }

        Collections.sort(apps, (app1, app2) -> collator.compare(app1.label, app2.label));

        all.clear();
        all.addAll(apps);
        rebuildHookIndex();
        getFilter().filter(query);
    }

    /**
     * Matching every hook against every app is far too much work for a bind, so it is done once per
     * load on a worker thread and reused until the hooks, the collection or the group change.
     */
    private void rebuildHookIndex() {
        final List<XHook> snapshot = new ArrayList<>(hooks);
        final List<String> col = new ArrayList<>(collection);
        final String grp = group;
        final List<AppXpPacket> apps = new ArrayList<>(all);

        final int key = (grp == null ? 0 : grp.hashCode() * 31) + snapshot.size() * 17 + apps.size();
        if (key == hookIndexKey && hookIndex != null)
            return;
        hookIndexKey = key;

        XTaskEngine engine = ActivityMain.tasks();
        if (engine == null) {
            hookIndex = buildHookIndex(snapshot, col, grp, apps);
            return;
        }

        engine.submit("adapter-hook-index", () -> buildHookIndex(snapshot, col, grp, apps), index -> {
            hookIndex = index;
            notifyDataSetChanged();
        });
    }

    private static Map<String, List<XHook>> buildHookIndex(
            List<XHook> hooks, List<String> collection, String group, List<AppXpPacket> apps) {
        Map<String, List<XHook>> index = new HashMap<>(Math.max(16, apps.size()));
        for (AppXpPacket app : apps) {
            if (app == null || app.packageName == null)
                continue;
            List<XHook> forApp = new ArrayList<>();
            for (XHook hook : hooks) {
                if (hook == null)
                    continue;
                if (group != null && !group.equals(hook.group))
                    continue;
                try {
                    if (hook.isAvailable(app.packageName, collection))
                        forApp.add(hook);
                } catch (Throwable ignored) {
                    // one malformed hook must not take the whole index down
                }
            }
            index.put(app.packageName, forApp);
        }
        return index;
    }

    void setShow(enumShow value) {
        if (show != value) {
            show = value;
            getFilter().filter(query);
        }
    }

    void setGroup(String name) {
        if (!Objects.equals(group, name)) {
            group = name;
            this.dataChanged = true;
            rebuildHookIndex();
            getFilter().filter(query);
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    void restrict(final Context context) {
        final List<LuaAssignmentPacket> actions = new ArrayList<>();
        boolean revert = false;
        for (AppXpPacket app : filtered) {
            for (XHook hook : hooks) {
                if (group == null || Str.areEqual(group, hook.group)) {
                    AssignmentPacket assignment = new AssignmentPacket(hook);
                    if (app.hasAssignment(assignment)) {
                        revert = true;
                        break;
                    }
                }
            }
        }

        Log.i(TAG, "revert=" + revert);

        for (AppXpPacket app : filtered) {
            ArrayList<String> hookIds = new ArrayList<>();

            for (XHook hook : hooks)
                if (hook.isAvailable(app.packageName, this.collection) &&
                        (group == null || group.equals(hook.group))) {
                    AssignmentPacket assignment = new AssignmentPacket(hook);
                    if (revert) {
                        if (app.hasAssignment(assignment)) {
                            hookIds.add(hook.getObjectId());
                            app.removeAssignment(assignment);
                        }
                    } else {
                        if (!app.hasAssignment(assignment)) {
                            hookIds.add(hook.getObjectId());
                            app.addAssignment(assignment);
                        }
                    }
                }

            if (!hookIds.isEmpty()) {
                Log.i(TAG, "Applying " + group + "=" + hookIds.size() + "=" + revert + " package=" + app.packageName);
                notifyDataSetChanged();
                //List<String> ids = ListUtil.forEachTo(hooks, XLuaHookBase::getObjectId);
                A_CODE result = AssignHooksCommand.call(context, AssignmentsPacket.create(app.uid, app.packageName, hookIds, revert, app.forceStop));
                if(DebugUtil.isDebug())
                    Log.d(TAG, "Result of Restriction: " + result.name() + " App=" + app.packageName + " Count=" + ListUtil.size(hookIds));

                /*LuaAssignmentPacket packet = new LuaAssignmentPacket();
                packet.setHookIds(hookIds);
                packet.setCategory(app.packageName);
                packet.setUser(app.uid);
                packet.setIsDelete(revert);
                packet.setKill(app.forceStop);
                actions.add(packet);*/
            }
        }


        /*
                            List<String> oldHookIds = new ArrayList<>();
                    List<AssignmentPacket> oldAssignments = GetAssignmentsCommand.get(context, true, uid, packageName);
                    for(AssignmentPacket assignmentPacket : oldAssignments)
                        if(!oldHookIds.contains(assignmentPacket.getHookId()))
                            oldHookIds.add(assignmentPacket.getHookId());

                    AssignHooksCommand.call(context, AssignmentsPacket.create(uid, packageName, hooks, true, false));
                }

                AssignHooksCommand.call(context, AssignmentsPacket.create(uid, packageName, hooks, false, false));
         */

        /*notifyDataSetChanged();
        executor.submit(new Runnable() {
            @Override
            public void run() {
                for (LuaAssignmentPacket packet : actions)
                    XLuaCall.assignHooks(context, packet);
            }
        });*/
    }

    @Override
    public Filter getFilter() {
        return new Filter() {
            private boolean expanded1 = false;

            @Override
            protected FilterResults performFiltering(CharSequence query) {
                AdapterApp.this.query = query;

                List<AppXpPacket> visible = new ArrayList<>();
                if (show == enumShow.all || !TextUtils.isEmpty(query))
                    visible.addAll(all);
                else
                    for (AppXpPacket app : all) {
                        if(show == enumShow.system) {
                            if(app.system)
                                visible.add(app);
                        }
                        else if(show == enumShow.hook) {
                            if(ListUtil.size(app.assignments) > 0)
                                visible.add(app);
                        } else {
                            if (app.uid > Process.FIRST_APPLICATION_UID && app.enabled && (show == enumShow.icon ? app.icon > 0 : !app.system)) {
                                visible.add(app);
                            }
                        }
                    }

                List<AppXpPacket> results = new ArrayList<>();

                if (TextUtils.isEmpty(query))
                    results.addAll(visible);
                else {
                    String q = query.toString().toLowerCase().trim();

                    boolean restricted = false;
                    boolean unrestricted = false;
                    boolean system = false;
                    boolean user = false;

                    while (true) {
                        if (q.startsWith("!")) {
                            restricted = true;
                            q = q.substring(1);
                            continue;
                        } else if (q.startsWith("?")) {
                            unrestricted = true;
                            q = q.substring(1);
                            continue;
                        } else if (q.startsWith("#")) {
                            system = true;
                            q = q.substring(1);
                            continue;
                        } else if (q.startsWith("@")) {
                            user = true;
                            q = q.substring(1);
                            continue;
                        }
                        break;
                    }

                    int uid;
                    try {
                        uid = Integer.parseInt(q);
                    } catch (NumberFormatException ignore) {
                        uid = -1;
                    }

                    for (AppXpPacket app : visible) {
                        if (restricted || unrestricted) {
                            int assignments = app.getAssignments(group).size();
                            if (restricted && assignments == 0)
                                continue;
                            if (unrestricted && assignments > 0)
                                continue;
                        }
                        if (system && !app.system)
                            continue;
                        if (user && app.system)
                            continue;
                        if (app.uid == uid ||
                                app.packageName.toLowerCase().contains(q) ||
                                (app.label != null && app.label.toLowerCase().contains(q)))
                            results.add(app);
                    }
                }

                if (results.size() == 1) {
                    String packageName = results.get(0).packageName;
                    if (!expanded.containsKey(packageName)) {
                        expanded1 = true;
                        expanded.put(packageName, true);
                    }
                }

                FilterResults filterResults = new FilterResults();
                filterResults.values = results;
                filterResults.count = results.size();
                return filterResults;
            }

            @Override
            protected void publishResults(CharSequence query, FilterResults result) {
                final List<AppXpPacket> apps = (result.values == null
                        ? new ArrayList<AppXpPacket>()
                        : (List<AppXpPacket>) result.values);
                Log.i(TAG, "Filtered apps count=" + apps.size());

                if (dataChanged) {
                    dataChanged = false;
                    filtered = apps;
                    notifyDataSetChanged();
                } else {
                    DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new AppDiffCallback(expanded1, filtered, apps));
                    filtered = apps;
                    diff.dispatchUpdatesTo(AdapterApp.this);
                }
            }
        };
    }

    private class AppDiffCallback extends DiffUtil.Callback {
        private final boolean refresh;
        private final List<AppXpPacket> prev;
        private final List<AppXpPacket> next;

        AppDiffCallback(boolean refresh, List<AppXpPacket> prev, List<AppXpPacket> next) {
            this.refresh = refresh;
            this.prev = prev;
            this.next = next;
        }

        @Override
        public int getOldListSize() { return prev.size(); }

        @Override
        public int getNewListSize() { return next.size(); }

        @Override
        public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
            AppXpPacket app1 = prev.get(oldItemPosition);
            AppXpPacket app2 = next.get(newItemPosition);
            return (!refresh && app1.packageName.equals(app2.packageName) && Objects.equals(app1.uid, app2.uid));
        }

        @Override
        public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
            AppXpPacket app1 = prev.get(oldItemPosition);
            AppXpPacket app2 = next.get(newItemPosition);

            if (!Objects.equals(app1.icon, app2.icon) ||
                    !app1.label.equals(app2.label) ||
                    app1.enabled != app2.enabled ||
                    app1.persistent != app2.persistent ||
                    app1.getAssignments(group).size() != app2.getAssignments(group).size())
                return false;

            for (AssignmentPacket a1 : app1.getAssignments(group)) {
                int i2 = app2.assignmentIndex(a1);
                if (i2 < 0) return false;

                AssignmentPacket a2 = app2.assignmentAt(i2);
                if (a1.installed != a2.installed ||
                        a1.used != a2.used ||
                        a1.restricted != a2.restricted)
                    return false;
            }

            return true;
        }
    }

    @Override
    public long getItemId(int position) {
        AppXpPacket assignment = filtered.get(position);
        return ((long) assignment.packageName.hashCode()) << 32 | assignment.uid;
    }

    @Override
    public int getItemCount() { return filtered.size(); }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) { return new ViewHolder(LayoutInflater.from(parent.getContext()).inflate(R.layout.app, parent, false)); }

    @Override
    public void onBindViewHolder(final ViewHolder holder, int position) {
        // a single malformed row must never take the list (or the app) down with it
        try {
            bind(holder, position);
        } catch (Throwable e) {
            Log.e(TAG, "bind failed at " + position + ": " + e);
        }
    }

    /** Same text is not re-set: TextView.setText() with an equal value still forces a layout pass. */
    private static void setText(TextView view, String text) {
        if (text == null)
            text = "";

        CharSequence current = view.getText();
        if (current == null || !text.contentEquals(current))
            view.setText(text);
    }

    private int systemColor = Integer.MIN_VALUE;
    private ColorStateList tintAccent = null;
    private ColorStateList tintGrey = null;

    private int systemColor(Context context) {
        if (systemColor == Integer.MIN_VALUE)
            systemColor = XUtil.resolveColor(context, R.attr.colorSystem);

        return systemColor;
    }

    private ColorStateList accentTint(Context context) {
        if (tintAccent == null)
            tintAccent = ColorStateList.valueOf(context.getResources().getColor(R.color.colorAccent, null));
        return tintAccent;
    }

    private ColorStateList greyTint(Context context) {
        if (tintGrey == null)
            tintGrey = ColorStateList.valueOf(context.getResources().getColor(android.R.color.darker_gray, null));
        return tintGrey;
    }

    /** Only used before the off-thread index exists; after that it is a map lookup. */
    private List<XHook> filterHooksFor(String packageName) {
        List<XHook> selected = new ArrayList<>();
        for (XHook hook : hooks)
            if (hook.isAvailable(packageName, collection) &&
                    (group == null || group.equals(hook.group)))
                selected.add(hook);

        return selected;
    }

    private void bind(final ViewHolder holder, int position) {
        if (position < 0 || position >= filtered.size())
            return;

        holder.unWire();
        AppXpPacket app = filtered.get(position);
        app.setListener(holder);

        Context context = holder.itemView.getContext();

        // App icon: straight from the cache, decoded off the UI thread on a miss. No ImageDecoder
        // and no per-bind Glide request, which is what produced the 'unimplemented' decoder spam.
        final String iconKey = AppIconCache.key(app.packageName, app.icon, iconSize);
        holder.ivIcon.setTag(iconKey);
        if (iconKey.equals(holder.boundIconKey) && holder.boundIconBitmap != null) {
            // same app, same slot: repaint what this row already had. No placeholder, no flicker.
            holder.ivIcon.setImageBitmap(holder.boundIconBitmap);
        } else {
            Bitmap cachedIcon = AppIconCache.get(iconKey);
            if (cachedIcon != null) {
                holder.boundIconKey = iconKey;
                holder.boundIconBitmap = cachedIcon;
                holder.ivIcon.setImageBitmap(cachedIcon);
            } else {
                holder.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon);
                if (app.icon > 0) {
                    final String pkg = app.packageName;
                    final int iconRes = app.icon;
                    final ImageView target = holder.ivIcon;
                    XTaskEngine.run("app-icon", () -> AppIconCache.load(context, pkg, iconRes, iconSize), bitmap -> {
                        if (bitmap == null || !iconKey.equals(target.getTag()))
                            return;

                        holder.boundIconKey = iconKey;
                        holder.boundIconBitmap = bitmap;
                        target.setImageBitmap(bitmap);
                    });
                }
            }
        }

        // Background: one resolved colour for system apps, one constant otherwise.
        if (app.system != holder.systemBackground) {
            holder.systemBackground = app.system;
            holder.itemView.setBackgroundColor(app.system ? systemColor(context) : 0);
        }

        setText(holder.tvLabel, app.label);
        setText(holder.tvUid, Integer.toString(app.uid));
        setText(holder.tvPackage, app.packageName);
        holder.ivPersistent.setVisibility(app.persistent ? View.VISIBLE : View.GONE);

        // normal path: straight out of the off-thread index, falling back to matching inline only
        // for the first frames, before the index is ready
        Map<String, List<XHook>> index = hookIndex;
        List<XHook> selectedHooks = (index == null ? null : index.get(app.packageName));
        if (selectedHooks == null)
            selectedHooks = filterHooksFor(app.packageName);

        // Assignment info - getAssignments() allocates and scans, so ask it once per bind
        Collection<AssignmentPacket> assigned = app.getAssignments(group);
        holder.cbAssigned.applyState(!assigned.isEmpty(),
                !selectedHooks.isEmpty() && assigned.size() == selectedHooks.size());

        holder.tvAndroid.setVisibility("android".equals(app.packageName) ? View.VISIBLE : View.GONE);
        holder.cbForceStop.setCheckedQuietly(app.forceStop);
        holder.cbForceStop.setEnabled(!app.persistent);

        // Runtime Selection, app level: the Notify circle beside the Hook circle. It mirrors the
        // hooks of this app - grey when none of them ask, accent when every one of them does.
        // One lookup for the whole row: the store keeps a per-package count, so a bind costs the
        // same whether the app has two hooks or four hundred.
        // on is on: an app whose Runtime covers a single group must still look armed
        holder.applyNotifyState(context);

        // Groups are built only when the row is expanded, and then off the main thread - see
        // ViewHolder.ensureGroups(). A collapsed row costs nothing.
        holder.boundApp = app;
        holder.boundHooks = selectedHooks;
        holder.updateExpand();

        // Warm the (collapsed) group list so expanding this row does not have to wait for it
        if (group == null)
            holder.warmGroups();

        // Attach the row's listeners. This must happen on every bind: unWire() above cleared them,
        // and bind() no longer gets the GroupAdapter callback that used to call this.
        holder.wire();
    }
}
