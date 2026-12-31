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
import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.preference.PreferenceManager;
import android.text.Html;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.util.Pair;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.EditorInfo;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.snackbar.Snackbar;

import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.ActionBarDrawerToggle;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;
import androidx.appcompat.widget.SearchView;
import androidx.core.graphics.Insets;
import androidx.core.view.GravityCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.api.XResult;
import eu.faircode.xlua.api.hook.XLuaHook;
import eu.faircode.xlua.api.xlua.call.CleanHooksCommand;
import eu.faircode.xlua.api.xlua.provider.XLuaHookProvider;
import eu.faircode.xlua.logger.XLog;
import eu.faircode.xlua.x.ui.dialogs.XDialog;
import eu.faircode.xlua.utilities.PrefUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.PrefManager;
import eu.faircode.xlua.x.data.utils.ListUtil;
import eu.faircode.xlua.x.ui.FileDialogUtils;
import eu.faircode.xlua.x.ui.activities.HooksExActivity;
import eu.faircode.xlua.x.ui.activities.SettingsExActivity;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHook;
import eu.faircode.xlua.x.ui.core.UserClientAppContext;
import eu.faircode.xlua.x.ui.dialogs.BackupDialog;
import eu.faircode.xlua.x.ui.dialogs.CollectionsDialog;
import eu.faircode.xlua.x.ui.dialogs.ErrorDialog;
import eu.faircode.xlua.x.ui.dialogs.TaskProgressDialog;
import eu.faircode.xlua.x.ui.dialogs.utils.BackupDialogUtils;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.commands.call.DropTableCommand;
import eu.faircode.xlua.x.xlua.commands.call.GetBridgeVersionCommand;
import eu.faircode.xlua.x.xlua.commands.call.GetDatabaseStatusCommand;
import eu.faircode.xlua.x.xlua.commands.call.GetSettingExCommand;
import eu.faircode.xlua.x.xlua.commands.call.PutAssignmentCommand;
import eu.faircode.xlua.x.xlua.commands.call.PutHookExCommand;
import eu.faircode.xlua.x.xlua.commands.call.PutSettingExCommand;
import eu.faircode.xlua.x.xlua.database.A_CODE;
import eu.faircode.xlua.x.xlua.database.ActionFlag;
import eu.faircode.xlua.x.xlua.database.ActionPacket;
import eu.faircode.xlua.x.xlua.database.DatabasePathUtil;
import eu.faircode.xlua.x.xlua.hook.AssignmentPacket;
import eu.faircode.xlua.x.xlua.settings.data.SettingPacket;
import eu.faircode.xlua.x.xlua.settings.data.XBackup;
import eu.faircode.xlua.x.xlua.settings.data.XScript;

public class ActivityMain extends ActivityBase {
    private final static String TAG = LibUtil.generateTag(ActivityMain.class);
    /** The permission dialog is asked for once per run, not once per tap. */
    private boolean askedNotifications = false;


    private FragmentMain fragmentMain = null;
    private DrawerLayout drawerLayout = null;
    private ListView drawerList;
    private ActionBarDrawerToggle drawerToggle = null;

    private Menu menu = null;

    private AlertDialog firstRunDialog = null;

    public static final int LOADER_DATA = 1;
    public static final String EXTRA_SEARCH_PACKAGE = "package";

    public static final PrefManager manager = PrefManager.create(null, PrefManager.SETTINGS_MAIN);

    /** New UI (floating pills) vs classical UI (title bar). Classical keeps every other edit. */
    public static final String PREF_FLOATING_UI = "floating_ui";

    /** Background engine shared by this screen's list work (process-wide, see XTaskEngine.shared()). */
    public static XTaskEngine tasks() { return XTaskEngine.shared(); }

    private ArrayAdapterDrawer drawerArray = null;

    private final XBackup backup = new XBackup();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        manager.ensureIsOpen(this, PrefManager.SETTINGS_MAIN);
        // Check if service is running
        if (!XLuaHookProvider.isAvailable(this)) {
            Snackbar snackbar = Snackbar.make(findViewById(android.R.id.content), getString(R.string.msg_no_service), Snackbar.LENGTH_INDEFINITE);
            final Intent intent = getPackageManager().getLaunchIntentForPackage("de.robv.android.xposed.installer");
            if (intent != null && intent.resolveActivity(getPackageManager()) != null)
                snackbar.setAction(R.string.title_fix, view -> startActivity(intent));

            snackbar.show();
            return;
        }


        if(!invokeNeedsRebootCheck() || !invokeDatabaseCheck())
            return;

        // Set layout
        setContentView(R.layout.main);

        // Prepare action bar
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        // Show fragment
        FragmentManager fragmentManager = getSupportFragmentManager();
        FragmentTransaction fragmentTransaction = fragmentManager.beginTransaction();
        fragmentMain = new FragmentMain();
        fragmentTransaction.replace(R.id.content_frame, fragmentMain);
        fragmentTransaction.commit();

        // Get drawer layout
        drawerLayout = findViewById(R.id.drawer_layout);
        drawerLayout.setScrimColor(XUtil.resolveColor(this, R.attr.colorDrawerScrim));

        // Create drawer toggle
        drawerToggle = new ActionBarDrawerToggle(this, drawerLayout, R.string.app_name, R.string.app_name) {
            public void onDrawerClosed(View view) {
                super.onDrawerClosed(view);
                if (getSupportActionBar() != null)
                    getSupportActionBar().setTitle(getString(R.string.app_name_ui));
            }

            public void onDrawerOpened(View drawerView) {
                super.onDrawerOpened(drawerView);
                if (getSupportActionBar() != null)
                    getSupportActionBar().setTitle(getString(R.string.app_name_ui));
            }
        };
        drawerLayout.addDrawerListener(drawerToggle);

        // Get drawer list
        drawerList = findViewById(R.id.drawer_list);

        // Handle drawer list click
        drawerList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                DrawerItem item = (DrawerItem) parent.getAdapter().getItem(position);
                //Log.i(TAG, "Drawer selected " + item.getTitle());
                item.onClick();
                if (!item.isCheckable())
                    drawerLayout.closeDrawer(drawerList);
            }
        });

        // A notification setting switched on before the manifest carried POST_NOTIFICATIONS would
        // still be silently dead: ask once here, and let the answer stand for the whole run.
        if (GetSettingExCommand.notifyOnNewApps(this) || isNotifyOnUse(this))
            ensureNotificationPermission();

        boolean notifyNew = GetSettingExCommand.notifyOnNewApps(this);
        boolean restrictNew = GetSettingExCommand.restrictNewApps(this);
        boolean isVerbose = GetSettingExCommand.getVerboseLogs(this);
        boolean isDark = GetSettingExCommand.SETTING_THEME_DEFAULT.equalsIgnoreCase(GetSettingExCommand.getTheme(this, Process.myUid()));
        if(DebugUtil.isDebug())
            Log.d(TAG, Str.fm("Notify New=%s Restrict New=%s IsDark=%s", notifyNew, restrictNew, isDark));

        final boolean forceEnglish = getIsForceEnglish();

        drawerArray = new ArrayAdapterDrawer(ActivityMain.this, R.layout.draweritem);

        if (!XposedUtil.isVirtualXposed())
            drawerArray.add(new DrawerItem(this, R.string.menu_notify_new, notifyNew, new DrawerItem.IListener() {
                @Override
                public void onClick(DrawerItem item) {
                    if (item.isChecked())
                        ensureNotificationPermission();

                    handleCodeToSnack(PutSettingExCommand.putNotifyNewApps(ActivityMain.this, item.isChecked()), getString(R.string.result_prefix_notify) + "=" + item.isChecked());
                    drawerArray.notifyDataSetChanged();
                }
            }));

        //Remove this for now, how can something like this be implemented ?
        /*if (!XposedUtil.isVirtualXposed())
            drawerArray.add(new DrawerItem(this, R.string.menu_restrict_new, restrictNew, new DrawerItem.IListener() {
                @Override
                public void onClick(DrawerItem item) {
                    handleCodeToSnack(PutSettingExCommand.putRestrictNewApps(ActivityMain.this, item.isChecked()), getString(R.string.result_prefix_restrict) + "=" + item.isChecked());
                    drawerArray.notifyDataSetChanged();
                }
            }));*/


        // Notify on use: one line per hooked function, Restricted / Spoofed / Crash
        drawerArray.add(new DrawerItem(this, R.string.menu_notify_use, isNotifyOnUse(this), new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                if (item.isChecked())
                    ensureNotificationPermission();

                handleCodeToSnack(PutSettingExCommand.putNotifyOnUse(ActivityMain.this, item.isChecked()),
                        getString(R.string.result_prefix_notify) + "=" + item.isChecked());
                drawerArray.notifyDataSetChanged();
            }
        }));

        // Notify on crash: the Crash part of the line above, on its own. A crash is the one outcome
        // that means the hook itself is broken, so it has to be reportable without turning on a
        // notification for every call an app makes. Both switches can be on; the crash is not lost
        // when this one is off, because notify on use already covers it.
        if (!XposedUtil.isVirtualXposed())
            drawerArray.add(new DrawerItem(this, R.string.menu_notify_crash, isNotifyOnCrash(this), new DrawerItem.IListener() {
                @Override
                public void onClick(DrawerItem item) {
                    if (item.isChecked())
                        ensureNotificationPermission();

                    handleCodeToSnack(PutSettingExCommand.putNotifyOnCrash(ActivityMain.this, item.isChecked()),
                            getString(R.string.result_prefix_notify) + "=" + item.isChecked());
                    drawerArray.notifyDataSetChanged();
                }
            }));

        drawerArray.add(new DrawerItem(this, R.string.menu_floating_ui, isFloatingUi(), new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                manager.putBoolean(PREF_FLOATING_UI, item.isChecked());
                drawerArray.notifyDataSetChanged();
                promptRestart();
            }
        }));

        // The readme and FAQ entries only ever opened someone else's repository, so they are gone;
        // the in-app help (the ? in the toolbar) is what is left to explain the app.

        // Donations are not accepted. The entry stays so the answer can be read, and the link is kept
        // here, switched off and empty: re-enabling it is filling DONATE_URL and flipping the flag,
        // not putting the drawer back together. See handleDonate().
        drawerArray.add(new DrawerItem(this, R.string.menu_donate, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                handleDonate();
            }
        }));

        drawerArray.add(new DrawerItem(this, R.string.menu_whats_new_button, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                whatsNew();
            }
        }));


        drawerArray.add(new DrawerItem(this, R.string.menu_collections, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                new CollectionsDialog()
                        .set(ActivityMain.this)
                        .setOnDialogCloseListener(() -> { if(fragmentMain != null) fragmentMain.loadData(); })
                        .show(getSupportFragmentManager(), getString(R.string.menu_collections));
            }
        }));

        if (!XposedUtil.isVirtualXposed())
            drawerArray.add(new DrawerItem(this,R.string.menu_dark, isDark, new DrawerItem.IListener() {
                @Override
                public void onClick(DrawerItem item) {
                    String oldTheme = GetSettingExCommand.getTheme(ActivityMain.this, Process.myUid());
                    String newTheme = item.isChecked() ? "dark" : "light";

                    A_CODE code = PutSettingExCommand.putTheme(ActivityMain.this, newTheme);
                    drawerArray.notifyDataSetChanged();
                    handleCodeToSnack(code, getString(R.string.result_prefix_theme) + "=" + newTheme);

                    if(A_CODE.isSuccessful(code)) {
                        if(!oldTheme.equals(newTheme)) {
                            setTheme(GetSettingExCommand.SETTING_THEME_DEFAULT.equalsIgnoreCase(newTheme) ? R.style.AppThemeDark : R.style.AppThemeLight);
                            recreate();
                        }
                    }
                }
            }));

        drawerArray.add(new DrawerItem(this, R.string.menu_debug_logs, isVerbose, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                boolean isChecked = item.isChecked();
                DebugUtil.setForceDebug(isChecked);
                handleCodeToSnack(PutSettingExCommand.putVerboseLogging(ActivityMain.this, isChecked),  getString(R.string.result_prefix_debug) + "=" + isChecked);
                drawerArray.notifyDataSetChanged();
            }
        }));

        drawerArray.add(new DrawerItem(this, R.string.menu_force_english, forceEnglish, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                boolean oldFlag = getIsForceEnglish();
                boolean newFlag = item.isChecked();
                setForceEnglish(newFlag);
                drawerArray.notifyDataSetChanged();//fix context issues
                if(oldFlag != forceEnglish) {
                    recreate();
                }
            }
        }));


        drawerArray.add(new DrawerItem(this, R.string.menu_settings, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                menuSettings();
            }
        }));

        drawerArray.add(new DrawerItem(this, R.string.menu_hooks, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                menuHooks();
            }
        }));


        // Add after other drawer items
        drawerArray.add(new DrawerItem(this, R.string.menu_import_settings, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                BackupDialogUtils.startBackupFilePicker(ActivityMain.this);


                // Create and show the dialog


            }
        }));

        drawerArray.add(new DrawerItem(this, R.string.menu_export_settings, new DrawerItem.IListener() {
            @Override
            public void onClick(DrawerItem item) {
                final Context context = ActivityMain.this;
                backup.reset();
                //ConfUtils.startConfigSavePicker(this, checked.name);
                BackupDialog.create()
                        .setBackup(backup, false)  // Not from file
                        .setDefinitions(context)
                        .setSettings(context)
                        .setAssignments(context)
                        .setAllHooks(context)
                        .setOnOperationExportedOrApplied((v, wasImported) -> {
                            if(v != null) {
                                backup.copyFrom(v);
                                if(DebugUtil.isDebug())
                                    Log.d(TAG, "Was Imported: " + wasImported + " Name=" + backup.getName());

                                if(!wasImported)
                                    BackupDialogUtils.startSavePicker(ActivityMain.this, backup.getName());
                            }
                        })
                        .show(getSupportFragmentManager(), getString(R.string.title_backup));
            }
        }));


        drawerList.setAdapter(drawerArray);
        // Header: floating pills or the classical title bar
        setupHeaderMode();
        //whatsNew
        initCore();
    }

    private boolean invokeNeedsRebootCheck() {
        String result = GetBridgeVersionCommand.get(ActivityMain.this);
        DatabasePathUtil.deleteAndroidDirectories();
        //DatabasePathUtil.ensureDataDirectoryIsDeleted(true);
        if(Str.isEmpty(result) || result.equalsIgnoreCase(GetBridgeVersionCommand.DEFAULT)) {
            ErrorDialog.create()
                    .setErrorTitle(getString(R.string.title_error_service_version))
                    .setErrorMessage(Str.combineEx(
                            Str.combine("Bridge Version=", Str.toStringOrNull(result)),
                            Str.NEW_LINE,
                            Str.combine("Application Version=", BuildConfig.VERSION_NAME),
                            Str.repeatString(Str.NEW_LINE, 2),
                            getString(R.string.msg_error_service_bridge)))
                    .show(getSupportFragmentManager(), getString(R.string.title_error_generic));
            return false;
        } else {
            if(!BuildConfig.VERSION_NAME.equalsIgnoreCase(result)) {
                ErrorDialog.create()
                        .setErrorTitle(getString(R.string.title_error_service_version))
                        .setErrorMessage(Str.fm(getString(R.string.msg_error_mismatch_bridge_version), result, BuildConfig.VERSION_NAME))
                        .show(getSupportFragmentManager(), getString(R.string.title_error_generic));
                return false;
            }
        }

        return true;
    }

    private boolean invokeDatabaseCheck() {
        Pair<Integer, String> result = GetDatabaseStatusCommand.get(ActivityMain.this);
        if(result != null) {
            if(result.first == GetDatabaseStatusCommand.CODE_ERROR) {
                ErrorDialog.create()
                        .setErrorTitle(getString(R.string.title_error_database_service))
                        .setErrorMessage(result.second)
                        .show(getSupportFragmentManager(), getString(R.string.title_error_generic));
                return false;
            }
        }

        return true;
    }


    public void handleCodeToSnack(A_CODE code, String extraIfSucceeded) {
        Snackbar.make(findViewById(android.R.id.content),
                A_CODE.isSuccessful(code) ?
                        Str.combine(getString(R.string.msg_task_finished_command), TextUtils.isEmpty(extraIfSucceeded) ? "" :  " >> " + extraIfSucceeded) :
                        Str.combine(getString(R.string.msg_task_failure), " >> " + code.name(), false) , Snackbar.LENGTH_LONG).show();
    }

    public static String ensureLuaScript(String name, Map<String, String> map) {
        if(Str.isEmpty(name))
            return Str.EMPTY;

        String trimmed = Str.trimEx(Str.trimEx(name.trim(), true, false, true, false, "@"),
                true, false, false, true, ".lua");

        if(map == null)
            return trimmed;

        if(name.startsWith("@") || name.endsWith(".lua")) {
            String code = map.get(trimmed);
            if(Str.isEmpty(code))
                return Str.EMPTY;

            return code;
        }

        return trimmed;
    }





    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (data == null || resultCode != Activity.RESULT_OK)
            return;
        Uri uri = data.getData();
        if (uri == null)
            return;

        if (requestCode == BackupDialogUtils.REQUEST_OPEN_BACKUP) {
            XBackup backup = BackupDialogUtils.readBackupFromUri(this, uri);
            if (backup != null) {
                BackupDialog.create()
                        .setBackup(backup, true)  // From file
                        .setOnOperationExportedOrApplied((v, wasImported) -> {
                            if (DebugUtil.isDebug())
                                Log.d(TAG, "Backup import completed");

                            // Refresh UI after import
                            //if (fragmentMain != null)
                            //    fragmentMain.loadData();
                            if(v != null && wasImported) {
                                if(ListUtil.isValid(v.getSettings())) {
                                    if(v.dropOld)
                                        DropTableCommand.drop(this, SettingPacket.TABLE_NAME, "xlua");

                                    for(SettingPacket packet : v.getSettings()) {
                                        if(packet.value != null) {
                                            packet.setActionPacket(ActionPacket.create(ActionFlag.PUSH, false));
                                            PutSettingExCommand.call(this, packet);
                                        }
                                    }
                                }

                                if(ListUtil.isValid(v.getDefinitions())) {
                                    if(v.dropOld)
                                        DropTableCommand.drop(this, XLuaHook.TABLE_NAME, "xlua");

                                    Map<String, String> luaScripts = new HashMap<>();
                                    if(ListUtil.isValid(v.getScripts())) {
                                        for(XScript script : v.getScripts()) {
                                            String name = ensureLuaScript(script.getName(), null);
                                            String code = script.getCode();
                                            if(Str.isEmpty(code) || Str.isEmpty(name))
                                                continue;

                                            luaScripts.put(name, code);
                                        }
                                    }

                                    if(DebugUtil.isDebug())
                                        Log.d(TAG, "Lua Scripts Loaded=" + ListUtil.size(luaScripts));

                                    //Resolve the Script
                                    for(XHook hook : v.getDefinitions()) {
                                        if(hook != null && !Str.isEmpty(hook.getObjectId())) {
                                            //This is our resolver for Lua Scripts ?? how ? double check this pls
                                            String luaScript = hook.luaScript;
                                            String resolved = Str.ensureIsNotNullOrDefault(ensureLuaScript(luaScript, luaScripts), Str.EMPTY);
                                            //hook.setScript(resolved);
                                            hook.luaScript = luaScript;
                                            //ToDo: Make this more advance, perhaps checks ?
                                            PutHookExCommand.putEx(this, hook, false);
                                        }
                                    }
                                }

                                if(ListUtil.isValid(v.getAssignments())) {
                                    if(v.dropOld)
                                        DropTableCommand.drop(this, AssignmentPacket.TABLE_NAME, "xlua");

                                    for(AssignmentPacket assignmentPacket : v.getAssignments()) {
                                        if(!Str.isEmpty(assignmentPacket.getCategory()) && !Str.isEmpty(assignmentPacket.getHookId())) {
                                            assignmentPacket.setActionPacket(ActionPacket.create(ActionFlag.PUSH, false));
                                            PutAssignmentCommand.put(this, assignmentPacket);
                                            if(DebugUtil.isDebug())
                                                Log.d(TAG, "Pushed Assignment=" + Str.ensureNoDoubleNewLines(Str.toStringOrNull(assignmentPacket)));
                                        }
                                    }
                                }
                            }

                            Snackbar.make(findViewById(android.R.id.content),
                                    getString(R.string.msg_settings_imported),
                                    Snackbar.LENGTH_LONG).show();
                        })
                        .show(getSupportFragmentManager(), getString(R.string.title_backup));
            } else {
                Snackbar.make(findViewById(android.R.id.content),
                        R.string.msg_error_reading_backup,
                        Snackbar.LENGTH_LONG).show();
            }
        }
        else if (requestCode == BackupDialogUtils.REQUEST_SAVE_BACKUP) {
            try {
                String json = backup.toJSON();
                if (DebugUtil.isDebug())
                    Log.d(TAG, "Save backup request received, Name=" + backup.getName() + " Json=" + Str.ensureNoDoubleNewLines(json));

                if(Str.isEmpty(json))
                    throw new Exception("XLua Backup JSON is null or Empty!");

                FileDialogUtils.takePersistablePermissions(ActivityMain.this, uri);
                boolean success = FileDialogUtils.writeFileContent(ActivityMain.this, uri, json);
                Snackbar.make(findViewById(android.R.id.content),
                        success ? getString(R.string.msg_backup_exported) : getString(R.string.msg_backup_exported_failed),
                        Snackbar.LENGTH_LONG).show();
            }catch (Exception e) {
                Log.e(TAG, "Error Saving XLua Backup! Error=" + e + " Name=" + backup.getName());
            }
        }
    }

    @Override
    protected void onPostCreate(Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        if (drawerToggle != null)
            drawerToggle.syncState();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (this.menu != null)
            updateMenu(this.menu);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (drawerToggle != null)
            drawerToggle.onConfigurationChanged(newConfig);
    }

    @Override
    public void onBackPressed() {
        if (drawerLayout != null && drawerLayout.isDrawerOpen(drawerList))
            drawerLayout.closeDrawer(drawerList);
        else
            finish();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuInflater inflater = getMenuInflater();
        inflater.inflate(R.menu.main, menu);
        this.menu = menu;
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem menuSearch = menu.findItem(R.id.menu_search);
        final SearchView searchView = (SearchView) menuSearch.getActionView();
        if(searchView == null)
            return false;

        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                if (fragmentMain != null) {
                    fragmentMain.filter(query);
                    searchView.clearFocus();
                }
                return true;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                if (fragmentMain != null) fragmentMain.filter(newText);
                return true;
            }
        });

        menuSearch.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
            @Override
            public boolean onMenuItemActionExpand(MenuItem menuItem) { return true; }

            @Override
            public boolean onMenuItemActionCollapse(MenuItem menuItem) {
                // Search uid once
                Intent intent = getIntent();
                intent.removeExtra(EXTRA_SEARCH_PACKAGE);
                setIntent(intent);
                return true;
            }
        });

        updateMenu(menu);
        return super.onPrepareOptionsMenu(menu);
    }

    @SuppressLint("NonConstantResourceId")
    @Override
    protected void onDestroy() {
        // drop anything still in flight for this screen; the shared engine keeps running
        XTaskEngine.shared().invalidate();
        drawerArray = null;
        super.onDestroy();
    }

    /**
     * Re-laying the window out in place left the list mangled until a restart, so switching the
     * header asks the user to restart instead - and does it for them when they say yes.
     */
    private void promptRestart() {
        XDialog.builder(this)
                .setTitle(R.string.menu_floating_ui)
                .setMessage(R.string.restart_required)
                .setPositiveButton(R.string.restart_now, (dialog, which) -> {
                    if (drawerLayout != null)
                        drawerLayout.closeDrawers();
                    recreate();
                })
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> {
                    // revert the mark so the menu keeps telling the truth
                    manager.putBoolean(PREF_FLOATING_UI, !isFloatingUi());
                    drawerArray.notifyDataSetChanged();
                })
                .show();
    }

    // ---------------------------------------------------------------- header mode

    private static final int REQ_NOTIFICATIONS = 0x4E4F;

    /**
     * Android 13 and later drop a notification that was never permitted, and say nothing about it -
     * which reads as "the feature does not work". Ask when a notification setting is switched on, and
     * once at start-up for a setting that was already on before the manifest carried the permission.
     */
    private void ensureNotificationPermission() {
        try {
            if (Build.VERSION.SDK_INT < 33)
                return;

            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED)
                return;

            if (askedNotifications)
                return;

            askedNotifications = true;
            requestPermissions(new String[] { "android.permission.POST_NOTIFICATIONS" }, REQ_NOTIFICATIONS);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to ask for the notification permission, Error=" + e);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        try {
            if (requestCode != REQ_NOTIFICATIONS)
                return;

            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted)
                Toast.makeText(this, R.string.msg_notifications_denied, Toast.LENGTH_LONG).show();
        } catch (Throwable e) {
            Log.w(TAG, "Failed to read the notification permission answer, Error=" + e);
        }
    }

    /** Donations are declined: no link is stored and this stays false. */
    private static final boolean DONATE_LINK_ENABLED = false;
    private static final String DONATE_URL = "";

    /**
     * One tap on Donate. If a maintainer ever wants the link back, DONATE_URL + DONATE_LINK_ENABLED
     * are the only two things to change; anything else - no link, no browser, a dead activity - falls
     * through to the answer instead of throwing at the user.
     */
    private void handleDonate() {
        try {
            if (DONATE_LINK_ENABLED && !Str.isEmpty(DONATE_URL)) {
                Intent browse = new Intent(Intent.ACTION_VIEW, Uri.parse(DONATE_URL));
                if (browse.resolveActivity(getPackageManager()) != null) {
                    startActivity(browse);
                    return;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "Failed to open the donation link, Error=" + e);
        }

        try {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.menu_donate)
                    .setMessage(R.string.msg_donation_declined)
                    .setPositiveButton(R.string.option_ok, null)
                    .show();
        } catch (Throwable e) {
            Log.w(TAG, "Failed to show the donation answer, Error=" + e);
        }
    }

    public static boolean isNotifyOnUse(Context context) {
        try {
            return GetSettingExCommand.notifyOnUse(context);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to read the notify on use setting, Error=" + e);
            return false;
        }
    }

    public static boolean isNotifyOnCrash(Context context) {
        try {
            return GetSettingExCommand.notifyOnCrash(context);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to read the notify on crash setting, Error=" + e);
            return false;
        }
    }

    public static boolean isFloatingUi() {
        return PrefManager.getBoolean(manager, PREF_FLOATING_UI, true);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /**
     * Both headers are ordinary views inside main.xml, and the decor action bar stays hidden the
     * whole time. That is why flipping the mode is instant: nothing has to be re-created, no decor
     * rebuild, and no leftover strip between the status bar and the title bar.
     */
    private void setupHeaderMode() {
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null)
            actionBar.hide();

        View btMenu = findViewById(R.id.btFloatMenu);
        if (btMenu != null)
            btMenu.setOnClickListener(v -> openDrawer());

        View btBarMenu = findViewById(R.id.btBarMenu);
        if (btBarMenu != null)
            btBarMenu.setOnClickListener(v -> openDrawer());

        View btMore = findViewById(R.id.btFloatMore);
        if (btMore != null)
            btMore.setOnClickListener(this::showFloatingMenu);

        View btBarMore = findViewById(R.id.btBarMore);
        if (btBarMore != null)
            btBarMore.setOnClickListener(this::showFloatingMenu);

        View btSearch = findViewById(R.id.btFloatSearch);
        if (btSearch != null)
            btSearch.setOnClickListener(v -> toggleInlineSearch());

        View btBarSearch = findViewById(R.id.btBarSearch);
        if (btBarSearch != null)
            btBarSearch.setOnClickListener(v -> toggleInlineSearch());

        final View drawer = findViewById(R.id.drawer_list);
        if (drawer != null)
            ViewCompat.setOnApplyWindowInsetsListener(drawer, (v, insets) -> {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
                v.setPadding(v.getPaddingLeft(), bars.top, v.getPaddingRight(), bars.bottom);
                return insets;
            });

        // the whole window is drawn edge to edge in both modes; each header insets itself
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

        // the status bar belongs to this screen: make it clear so the list fade runs into it.
        // Other activities keep the theme's colourPrimary status bar.
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29)
            getWindow().setStatusBarContrastEnforced(false);

        // Same for the navigation bar. It used to keep the theme's opaque colour, which is why the
        // bottom fade appeared to stop ON TOP of it: the strip below the fade was the bar itself.
        // Clear bar (and no contrast scrim) lets the list and its fade run to the bottom edge, with
        // the keys floating over the gradient.
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29)
            getWindow().setNavigationBarContrastEnforced(false);

        captureInsets();
        applyHeaderMode();
    }

    @Override
    protected void onResume() {
        super.onResume();

        // Idempotent: recompute the header from the stored inset (never from what is on screen),
        // then ask for a fresh dispatch. This re-seats the pills after a reset, a rotation or a
        // return from another activity instead of leaving whatever the last window left behind.
        applyHeaderMode();
        View container = findViewById(R.id.main_container);
        if (container != null)
            ViewCompat.requestApplyInsets(container);
    }

    private void openDrawer() {
        if (drawerLayout != null)
            drawerLayout.openDrawer(GravityCompat.START);
    }

    private void applyHeaderMode() {
        final boolean floating = isFloatingUi();

        View pills = findViewById(R.id.llPills);
        if (pills != null)
            pills.setVisibility(floating ? View.VISIBLE : View.GONE);

        View bar = findViewById(R.id.llBar);
        if (bar != null)
            bar.setVisibility(floating ? View.GONE : View.VISIBLE);

        applyHeaderInsets();
        applyContentPadding();

        View content = findViewById(R.id.content_frame);
        if (content != null)
            ViewCompat.requestApplyInsets(content);

        View container = findViewById(R.id.main_container);
        if (container != null)
            ViewCompat.requestApplyInsets(container);

        invalidateOptionsMenu();
    }

    /** status bar height in px, captured from the insets so a mode switch can re-apply it at once */
    private int statusInset = 0;

    /**
     * The geometry that was actually applied to the header, published for the fragment so it does
     * not have to re-derive it. Both screens reading the same numbers is what keeps the list from
     * being offset twice - a mode/inset disagreement is exactly how a "big empty band at the top"
     * happens after a reset.
     */
    private static volatile int headerTopInset = -1;
    private static volatile boolean headerFloating = true;

    /** status bar height the header was actually laid out with (-1 = not applied yet) */
    public static int getHeaderTopInset() {
        return headerTopInset;
    }

    /** UI type the header was actually laid out with */
    public static boolean getHeaderFloating() {
        return headerFloating;
    }

    /**
     * How much space the header really needs above itself.
     *
     * Two things are measured instead of assumed:
     *  - if the window content already starts below the status bar, that offset is subtracted, so
     *    the strip is never reserved twice (the "big band at the top" case);
     *  - the result is capped at 56 dp, so no framework value can ever push the pills an inch down.
     */
    private int measureStatusInset(View container, Insets bars) {
        int reported = bars == null ? statusInset : bars.top;

        int alreadyOffset = 0;
        if (container != null) {
            try {
                int[] loc = new int[2];
                container.getLocationOnScreen(loc);
                alreadyOffset = loc[1];
            } catch (Throwable ignored) {
            }
        }

        int inset = reported - Math.max(0, alreadyOffset);
        if (inset < 0)
            inset = 0;

        final int max = dp(this, 56);
        if (inset > max)
            inset = max;

        if (inset != reported)
            Log.i(TAG, "Header inset adjusted: reported=" + reported + " offset=" + alreadyOffset + " used=" + inset);

        return inset;
    }

    /** Only used when there is no measurement yet: keep the value sane, never invent one. */
    private int sanitStatusInset(int inset) {
        if (inset < 0)
            return 0;

        final int max = dp(this, 56);
        return Math.min(inset, max);
    }

    /**
     * Both headers grow by the status bar height, so what they paint also covers the status bar:
     * in the classical UI the bar's grey-purple runs up into it, in the new UI the pills stay
     * below it and the list fade shows through behind it.
     */
    private void applyHeaderInsets() {
        final int padH = dp(this, 8);
        final int inset = sanitStatusInset(statusInset);
        final int height = inset + dp(this, 52);
        headerTopInset = inset;
        headerFloating = isFloatingUi();
        Log.i(TAG, "Header: floating=" + headerFloating + " inset=" + inset + " height=" + height
                + " (pills=" + dp(this, 52) + ")");

        View pills = findViewById(R.id.llPills);
        if (pills != null) {
            ViewGroup.LayoutParams lp = pills.getLayoutParams();
            lp.height = height;
            pills.setLayoutParams(lp);
            pills.setPadding(padH, inset, padH, 0);
        }

        View bar = findViewById(R.id.llBar);
        if (bar != null) {
            ViewGroup.LayoutParams lp = bar.getLayoutParams();
            lp.height = height;
            bar.setLayoutParams(lp);
            bar.setPadding(dp(this, 4), inset, dp(this, 4), 0);
        }

        // classical: light icons over the grey-purple bar. new UI: dark icons over the light fade,
        // light icons when the app runs in the dark theme.
        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null)
            controller.setAppearanceLightStatusBars(isFloatingUi() && !dark);
    }

    /**
     * New UI: the list runs to the very top of the screen and scrolls underneath the pills, so the
     * fade starts inside the status bar. Classical: the list starts below the opaque bar.
     */
    private void applyContentPadding() {
        View content = findViewById(R.id.content_frame);
        if (content != null)
            content.setPadding(0, isFloatingUi() ? 0 : sanitStatusInset(statusInset) + dp(this, 52), 0, 0);
    }

    private void captureInsets() {
        View container = findViewById(R.id.main_container);
        if (container == null)
            return;

        ViewCompat.setOnApplyWindowInsetsListener(container, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            statusInset = measureStatusInset(container, bars);
            Log.i(TAG, "Insets: top=" + bars.top + " bottom=" + bars.bottom + " left=" + bars.left
                    + " right=" + bars.right + " -> headerInset=" + statusInset);

            View overlay = findViewById(R.id.llTopOverlay);
            if (overlay != null)
                overlay.setPadding(bars.left, 0, bars.right, 0);

            applyHeaderInsets();
            applyContentPadding();
            // not consumed: the lists still need the real bar insets
            return insets;
        });
        ViewCompat.requestApplyInsets(container);
    }

    /**
     * The floating header has no action bar, so the actions live in a popup. PopupMenu cannot
     * show nested submenus, so the "show" filter is flattened into a single checkable group.
     */
    private void showFloatingMenu(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu m = popup.getMenu();

        m.add(Menu.NONE, R.id.menu_show_user, 0, R.string.menu_show_user).setCheckable(true);
        m.add(Menu.NONE, R.id.menu_show_icon, 1, R.string.menu_show_icon).setCheckable(true);
        m.add(Menu.NONE, R.id.menu_show_all, 2, R.string.menu_show_all).setCheckable(true);
        m.add(Menu.NONE, R.id.menu_show_hook, 3, R.string.menu_show_hook).setCheckable(true);
        m.add(Menu.NONE, R.id.menu_show_system, 4, R.string.menu_show_system).setCheckable(true);
        m.add(Menu.NONE, R.id.menu_search, 5, R.string.menu_search);
        m.add(Menu.NONE, R.id.menu_help, 6, R.string.menu_help);

        syncShowChecks(m);
        popup.setOnMenuItemClickListener(item -> {
            boolean handled = onOptionsItemSelected(item);
            syncShowChecks(m);
            return handled;
        });
        popup.show();
    }

    private void syncShowChecks(Menu menu) {
        AdapterApp.enumShow show = (fragmentMain == null ? AdapterApp.enumShow.none : fragmentMain.getShow());
        int current;
        switch (show) {
            case user:   current = R.id.menu_show_user;   break;
            case icon:   current = R.id.menu_show_icon;   break;
            case all:    current = R.id.menu_show_all;    break;
            case hook:   current = R.id.menu_show_hook;   break;
            case system: current = R.id.menu_show_system; break;
            default:     current = 0;                     break;
        }

        int[] ids = {R.id.menu_show_user, R.id.menu_show_icon, R.id.menu_show_all,
                R.id.menu_show_hook, R.id.menu_show_system};
        for (int id : ids) {
            MenuItem item = menu.findItem(id);
            if (item != null)
                item.setChecked(id == current);
        }
    }

    /**
     * Search without a dialog: the app name in the header becomes the input field, typing filters
     * the list live, and tapping the magnifier again puts the name back.
     */
    private boolean searching = false;

    private void toggleInlineSearch() {
        searching = !searching;

        View icon = findViewById(R.id.ivFloatIcon);
        View title = findViewById(R.id.tvFloatTitle);
        final EditText floatField = findViewById(R.id.etFloatTitle);
        View barIcon = findViewById(R.id.ivBarIcon);
        View barTitle = findViewById(R.id.tvBarTitle);
        final EditText barField = findViewById(R.id.etBarTitle);

        int hide = searching ? View.GONE : View.VISIBLE;
        int show = searching ? View.VISIBLE : View.GONE;
        if (icon != null) icon.setVisibility(hide);
        if (title != null) title.setVisibility(hide);
        if (barIcon != null) barIcon.setVisibility(hide);
        if (barTitle != null) barTitle.setVisibility(hide);
        if (floatField != null) floatField.setVisibility(show);
        if (barField != null) barField.setVisibility(show);

        final EditText field = isFloatingUi() ? floatField : barField;
        if (field == null)
            return;

        if (!searching) {
            hideKeyboard(field);
            field.setText("");
            if (fragmentMain != null)
                fragmentMain.filter("");
            return;
        }

        field.setText("");
        field.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                toggleInlineSearch();
                return true;
            }
            return false;
        });

        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable editable) {
                if (fragmentMain != null)
                    fragmentMain.filter(editable == null ? "" : editable.toString());
            }
        });

        field.requestFocus();
        field.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null)
                imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
        }, 80);
    }

    private void hideKeyboard(View field) {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null)
            imm.hideSoftInputFromWindow(field.getWindowToken(), 0);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (drawerToggle != null && drawerToggle.onOptionsItemSelected(item))
            return true;

        manager.ensureIsOpen(ActivityMain.this, PrefManager.SETTINGS_MAIN);
        switch (item.getItemId()) {
            case R.id.menu_show:
                AdapterApp.enumShow show = (fragmentMain == null ? AdapterApp.enumShow.none : fragmentMain.getShow());
                this.menu.findItem(R.id.menu_show_user).setEnabled(show != AdapterApp.enumShow.none);
                this.menu.findItem(R.id.menu_show_icon).setEnabled(show != AdapterApp.enumShow.none);
                this.menu.findItem(R.id.menu_show_all).setEnabled(show != AdapterApp.enumShow.none);
                this.menu.findItem(R.id.menu_show_hook).setEnabled(show != AdapterApp.enumShow.none);
                this.menu.findItem(R.id.menu_show_system).setEnabled(show != AdapterApp.enumShow.none);
                switch (show) {
                    case user:
                        this.menu.findItem(R.id.menu_show_user).setChecked(true);
                        break;
                    case icon:
                        this.menu.findItem(R.id.menu_show_icon).setChecked(true);
                        break;
                    case all:
                        this.menu.findItem(R.id.menu_show_all).setChecked(true);
                        break;
                    case hook:
                        this.menu.findItem(R.id.menu_show_hook).setChecked(true);
                        break;
                    case system:
                        this.menu.findItem(R.id.menu_show_system).setChecked(true);
                        break;
                }
                return true;
            case R.id.menu_show_system:
            case R.id.menu_show_hook:
            case R.id.menu_show_user:
            case R.id.menu_show_icon:
            case R.id.menu_show_all:
                item.setChecked(!item.isChecked());
                final AdapterApp.enumShow set;
                switch (item.getItemId()) {
                    case R.id.menu_show_user:
                        set = AdapterApp.enumShow.user;
                        manager.putString(PrefManager.SETTING_APPS_SHOW, "show_user");
                        break;
                    case R.id.menu_show_all:
                        set = AdapterApp.enumShow.all;
                        manager.putString(PrefManager.SETTING_APPS_SHOW, "show_all");
                        break;
                    case R.id.menu_show_hook:
                        set = AdapterApp.enumShow.hook;
                        manager.putString(PrefManager.SETTING_APPS_SHOW, "show_hook");
                        break;
                    case R.id.menu_show_system:
                        set = AdapterApp.enumShow.system;
                        manager.putString(PrefManager.SETTING_APPS_SHOW, "show_system");
                        break;
                    default:
                        set = AdapterApp.enumShow.icon;
                        manager.putString(PrefManager.SETTING_APPS_SHOW, "show_icon");
                        break;
                }

                fragmentMain.setShow(set);
                return true;
            case R.id.menu_search:
                toggleInlineSearch();
                return true;
            case R.id.menu_help:
                menuHelp();
                return true;

            default:
                return super.onOptionsItemSelected(item);
        }
    }


    private void menuHooks() {
        Intent settingIntent = new Intent(this, HooksExActivity.class);
        settingIntent.putExtra(UserClientAppContext.FIELD_APP_PACKAGE_NAME,  UserClientAppContext.GLOBAL_NAME_SPACE);
        startActivity(settingIntent);
    }
    private void menuHelp() {
        startActivity(new Intent(this, ActivityHelp.class));
    }
    private void menuProps() { startActivity(new Intent(this, ActivityProperties.class)); }
    private void menuDBs() { startActivity(new Intent(this, ActivityDatabase.class)); }
    private void menuCPU() { startActivity(new Intent(this, ActivityCpu.class)); }
    private void menuConfig() { startActivity(new Intent(this, ActivityConfig.class)); }
    private void menuSettings() {
        Intent settingIntent = new Intent(this, SettingsExActivity.class);
        settingIntent.putExtra(UserClientAppContext.FIELD_APP_PACKAGE_NAME,  UserClientAppContext.GLOBAL_NAME_SPACE);
        startActivity(settingIntent);
    }


    public void updateMenu(Menu menu) {
        MenuItem menuSearch = menu.findItem(R.id.menu_search);
        final SearchView searchView = (SearchView) menuSearch.getActionView();
        if (searchView != null) {
            String pkg = getIntent().getStringExtra(EXTRA_SEARCH_PACKAGE);
            if (pkg != null) {
                menuSearch.expandActionView();
                searchView.setQuery(pkg, true);
            }
        }
    }

    public void whatsNew() {
        try {
            LayoutInflater inflater = LayoutInflater.from(this);
            View view = inflater.inflate(R.layout.thankyou, null, false);
            TextView tvLicence = view.findViewById(R.id.tvThankYouObbed);
            tvLicence.setMovementMethod(LinkMovementMethod.getInstance());
            //int year = Calendar.getInstance().get(Calendar.YEAR);
            //tvLicence.setText(
            //        Html.fromHtml(getString(R.string.whats_new, year)));

            //int year = Calendar.getInstance().get(Calendar.YEAR);
            tvLicence.setText(Html.fromHtml(getString(R.string.whats_new)));

            firstRunDialog = XDialog.builder(this)
                    .setView(view)
                    .setCancelable(false)
                    .setPositiveButton(R.string.option_thanks, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            Toast.makeText(getApplicationContext(), "ObedCode Says good luck", Toast.LENGTH_SHORT).show();
                        }
                    }).create();
            firstRunDialog.show();
        } catch (Exception ignored) { }
    }

    public void initCore() {
        String lastHash = PrefUtil.getString(this, PrefUtil.PREF_LAST_RUN);
        String curHash = String.valueOf(BuildConfig.VERSION_NAME.hashCode());
        if(lastHash == null || lastHash.equals(curHash)) {
            try {
                XResult res = CleanHooksCommand.invokeEx(this);
                if(res.succeeded()) {
                    PrefUtil.setString(this, PrefUtil.PREF_LAST_RUN, curHash);
                    for(int i = 0; i < 6; i++)
                        CleanHooksCommand.invokeEx(this);
                }
            }catch (Exception e) {
                XLog.e("Failed to Clean PEX Hooks", e, true);
            }
        }

        checkFirstRun();
    }

    public void checkFirstRun() {
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        boolean firstRun = prefs.getBoolean("firstrun", true);
        if (firstRun && firstRunDialog == null) {
            final XUtil.DialogObserver observer = new XUtil.DialogObserver();

            LayoutInflater inflater = LayoutInflater.from(this);
            View view = inflater.inflate(R.layout.license, null, false);
            TextView tvLicence = view.findViewById(R.id.tvLicense);
            tvLicence.setMovementMethod(LinkMovementMethod.getInstance());

            int year = Calendar.getInstance().get(Calendar.YEAR);
            tvLicence.setText(Html.fromHtml(getString(R.string.title_license, year)));

            firstRunDialog = XDialog.builder(this)
                    .setView(view)
                    .setCancelable(false)
                    .setPositiveButton(R.string.title_accept, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            prefs.edit().putBoolean("firstrun", false).apply();
                        }
                    })
                    .setNegativeButton(R.string.title_deny, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            System.exit(0);
                        }
                    })
                    .setOnDismissListener(new DialogInterface.OnDismissListener() {
                        @Override
                        public void onDismiss(DialogInterface dialogInterface) {
                            firstRunDialog = null;
                            observer.stopObserving();
                        }
                    })
                    .create();
            firstRunDialog.show();

            observer.startObserving(this, firstRunDialog);
        }

        if(!PrefUtil.getBoolean(this, "welcome", false, true)) {
            PrefUtil.setBoolean(this, "welcome", true);
            whatsNew();
        }
    }

    private static class DrawerItem {
        private final int id;
        private final String title;
        private final boolean checkable;
        private boolean checked;
        private final IListener listener;

        DrawerItem(Context context, int title, IListener listener) {
            this.id = title;
            this.title = context.getString(title);
            this.checkable = false;
            this.checked = false;
            this.listener = listener;
        }

        DrawerItem(Context context, int title, boolean checked, IListener listener) {
            this.id = title;
            this.title = context.getString(title);
            this.checkable = true;
            this.checked = checked;
            this.listener = listener;
        }

        public int getId() {
            return this.id;
        }

        public String getTitle() {
            return this.title;
        }

        boolean isCheckable() {
            return this.checkable;
        }

        boolean isChecked() {
            return this.checked;
        }

        void onClick() {
            if (this.checkable)
                this.checked = !this.checked;
            if (this.listener != null)
                this.listener.onClick(this);
        }

        interface IListener {
            void onClick(DrawerItem item);
        }
    }

    private static class ArrayAdapterDrawer extends ArrayAdapter<DrawerItem> {
        private final int resource;

        ArrayAdapterDrawer(@NonNull Context context, int resource) {
            super(context, resource);
            this.resource = resource;
        }

        @Override
        @NonNull
        public View getView(int position, View convertView, @NonNull ViewGroup parent) {
            View row;
            if (null == convertView)
                row = LayoutInflater.from(getContext()).inflate(this.resource, null);
            else
                row = convertView;

            DrawerItem item = getItem(position);

            TextView tv = row.findViewById(R.id.tvItem);
            CheckBox cb = row.findViewById(R.id.cbItem);
            tv.setText(item.getTitle());
            cb.setVisibility(item.isCheckable() ? View.VISIBLE : View.GONE);
            cb.setChecked(item.isChecked());

            return row;
        }
    }
}
