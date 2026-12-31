package eu.faircode.xlua.x.ui.activities;

import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.Window;

import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBar;
import androidx.core.view.WindowCompat;

import eu.faircode.xlua.R;
import eu.faircode.xlua.x.ui.dialogs.HelpDialog;
import eu.faircode.xlua.x.ui.fragments.HooksExFragment;
import eu.faircode.xlua.x.ui.fragments.SettingExFragment;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;

import androidx.annotation.NonNull;

import eu.faircode.xlua.FragmentSettings;
import eu.faircode.xlua.R;
import eu.faircode.xlua.x.ui.core.acitivty.ListBaseActivity;
import eu.faircode.xlua.x.ui.dialogs.HelpDialog;
import eu.faircode.xlua.x.ui.fragments.SettingExFragment;
import eu.faircode.xlua.x.xlua.database.DatabasePathUtil;

public class HooksExActivity extends ListBaseActivity {
    public static final String SHARED_TAG = "x_hooks_x";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // The hook list is the page, exactly like the app list: no decor title bar, the rows start
        // at the top of the screen, and the whole thing is drawn edge to edge. The floating pill in
        // the fragment carries the name, the count, back and search instead.
        try {
            ActionBar actionBar = getSupportActionBar();
            if (actionBar != null)
                actionBar.hide();
        } catch (Throwable ignored) { }

        final Window window = getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, false);

        // Both bars clear, so the list fade reaches the very top and the very bottom of the window
        // instead of stopping at a coloured strip. The fragment insets its own pill and its own
        // fades from these.
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }

        setContentView(R.layout.hooks_ex_activity);
        super.startFragmentTransaction(HooksExFragment.class, R.id.content_frame_hooks_ex, true);
    }

    @Override
    protected void onPostCreate(Bundle savedInstanceState) { super.onPostCreate(savedInstanceState); }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) { super.onConfigurationChanged(newConfig); }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.settingsmenu, menu);
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        bindMenuSearch(menu.findItem(R.id.menu_search_settings));

        MenuItem help = menu.findItem(R.id.menu_help_settings);
        try {
            MenuItem sort = menu.findItem(R.id.menu_show_settings);
            sort.setVisible(false);
        }catch (Exception e) { }

        if(help != null) {
            help.setOnMenuItemClickListener(new MenuItem.OnMenuItemClickListener() {
                @Override
                public boolean onMenuItemClick(@NonNull MenuItem menuItem) {
                    HelpDialog.create()
                            .setIsSetting(false)
                            .show(getSupportFragmentManager(), getString(R.string.title_help));
                    return true;
                }
            });
        }


        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) { return super.onOptionsItemSelected(item); }

    @Override
    protected String getSharedTagId() {
        return SHARED_TAG;
    }
}
