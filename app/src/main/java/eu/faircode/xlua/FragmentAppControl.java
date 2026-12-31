package eu.faircode.xlua;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.loader.app.LoaderManager;
import androidx.loader.content.AsyncTaskLoader;
import androidx.loader.content.Loader;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import eu.faircode.xlua.api.xlua.XLuaCall;
import eu.faircode.xlua.logger.XLog;
import eu.faircode.xlua.ui.HookGroup;
import eu.faircode.xlua.ui.dialogs.NoGroupsDialog;
import eu.faircode.xlua.api.hook.XLuaHook;
import eu.faircode.xlua.x.runtime.XAndroidPrompt;
import eu.faircode.xlua.x.runtime.XPromptStore;
import eu.faircode.xlua.x.ui.widgets.XRadioView;
import eu.faircode.xlua.ui.interfaces.ILoader;
import eu.faircode.xlua.ui.ViewFloatingAction;
import eu.faircode.xlua.utilities.UiUtil;

public class FragmentAppControl extends ViewFloatingAction implements ILoader {
    private AdapterGroupHooks rvAdapter;
    private TextView tvGroupsCount;
    private XRadioView cbAllHooks, cbAllNotify;

    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        final View main = inflater.inflate(R.layout.hookrecyclerview, container, false);
        this.TAG_ViewFloatingAction = "XLua.FragmentAppControl";
        this.application = AppGeneric.from(getArguments(), getContext());
        super.bindTextViewsToAppId(main, R.id.ivAppControlAppIcon, R.id.tvAppControlPackageName, R.id.tvAppControlPackageFull, R.id.tvAppControlPackageUid);

        //init Refresh
        progressBar = main.findViewById(R.id.pbAppControl);
        int colorAccent = XUtil.resolveColor(requireContext(), R.attr.colorAccent);
        swipeRefresh = main.findViewById(R.id.swipeRefreshAppControl);
        swipeRefresh.setColorSchemeColors(colorAccent, colorAccent, colorAccent);
        swipeRefresh.setOnRefreshListener(new SwipeRefreshLayout.OnRefreshListener() {
            @Override
            public void onRefresh() { loadData(); }
        });
        // "Groups  ·  12", inside the pill that floats over the list
        tvGroupsCount = main.findViewById(R.id.tvGroupCountAppControl);

        //init RecyclerView
        super.initRecyclerView(main, R.id.rvAppControl, true);
        rvList.setVisibility(View.VISIBLE);
        rvList.setHasFixedSize(false);
        LinearLayoutManager llm = new LinearLayoutManager(getActivity()) {
            @Override
            public boolean onRequestChildFocus(RecyclerView parent, RecyclerView.State state, View child, View focused) { return true; }
        };

        llm.setAutoMeasureEnabled(true);
        rvList.setLayoutManager(llm);
        rvAdapter = new AdapterGroupHooks(this);
        rvList.setAdapter(rvAdapter);

        // Same shape as the app list: the rows scroll under the floating pill, the top fade softens
        // them as they go under it and the bottom fade clears the navigation bar. Both fades are built
        // from the theme at runtime (window background -> alpha 0), so day and night are both right
        // without a second drawable, and the pill itself takes ?attr/floatingPill.
        View fadeTop = main.findViewById(R.id.fadeTopAppControl);
        View fadeBottom = main.findViewById(R.id.fadeBottomAppControl);
        if (fadeTop != null)
            fadeTop.setBackground(XUtil.createFade(requireContext(), true, 0));
        if (fadeBottom != null)
            fadeBottom.setBackground(XUtil.createFade(requireContext(), false, 0));

        final float density = getResources().getDisplayMetrics().density;
        final int pillRow = Math.round(44 * density) + Math.round(16 * density);   // pill + its two margins
        rvList.setClipToPadding(false);
        rvList.setPadding(rvList.getPaddingLeft(), pillRow, rvList.getPaddingRight(), rvList.getPaddingBottom());
        swipeRefresh.setProgressViewOffset(false, pillRow, pillRow + Math.round(80 * density));

        // The whole app in one tap, above the list: every hook, and every Runtime Selection flag.
        // The group bars below do the same thing for one group at a time.
        cbAllHooks = main.findViewById(R.id.cbAllHooks);
        cbAllNotify = main.findViewById(R.id.cbAllNotify);
        if (cbAllHooks != null)
            cbAllHooks.watch((button, checked) -> setAllHooks(checked));
        if (cbAllNotify != null)
            cbAllNotify.watch((button, checked) -> setAllRuntime(checked));
        rvAdapter.setStateListener(this::applyAllState);
        loadData();
        return main;
    }


    public void filter(String query) { if (rvAdapter != null) rvAdapter.getFilter().filter(query); }

    /** Hook, for the whole app: assign or unassign every group of it. */
    private void setAllHooks(boolean assign) {
        if (rvAdapter == null || getContext() == null)
            return;

        XLog.i("App Control: All Hooks assign=" + assign);
        List<HookGroup> groups = rvAdapter.groups();
        for (int i = 0; i < groups.size(); i++)
            groups.get(i).sendAll(getContext(), i, assign, null);

        if (getView() != null)
            getView().postDelayed(this::applyAllState, 400);
    }

    /** Runtime Selection, for the whole app: every hook asks, or none of them do. */
    private void setAllRuntime(boolean on) {
        final AppGeneric application = getApplication();
        if (application == null || getContext() == null || rvAdapter == null)
            return;

        XLog.i("App Control: All Runtime Selection on=" + on);

        List<HookGroup> groups = rvAdapter.groups();
        List<String> ids = new ArrayList<>();
        for (HookGroup group : groups) {
            if (on && !group.hasAssigned())
                group.sendAll(getContext(), 0, true, null);

            for (XLuaHook hook : group.getHooks())
                if (hook != null && hook.getObjectId() != null)
                    ids.add(hook.getObjectId());

            XPromptStore.setGroup(getContext(), application.getUid(), group.name,
                    on ? XAndroidPrompt.ASK : XPromptStore.OFF);
        }

        XPromptStore.setAllIds(getContext(), application.getUid(), ids,
                on ? XAndroidPrompt.ASK : XPromptStore.OFF);

        rvAdapter.notifyDataSetChanged();
        if (getView() != null)
            getView().postDelayed(this::applyAllState, 400);
    }

    /** Paints the two app level circles from the groups: on when something is, accent when all is. */
    private void applyAllState() {
        if (rvAdapter == null || getView() == null)
            return;

        List<HookGroup> groups = rvAdapter.groups();
        boolean anyAssigned = false, allAssigned = !groups.isEmpty();
        int asking = 0, hookCount = 0;

        AppGeneric application = getApplication();
        Context context = getContext();
        for (HookGroup group : groups) {
            if (group.hasAssigned()) anyAssigned = true;
            else allAssigned = false;

            int groupAsking = 0;
            boolean groupFlag = application != null && context != null &&
                    XPromptStore.getGroup(context, application.getUid(), group.name) != XPromptStore.OFF;

            if (application != null && context != null)
                for (XLuaHook hook : group.getHooks())
                    if (hook != null && XPromptStore.get(context, application.getUid(),
                            hook.getObjectId()) != XPromptStore.OFF)
                        groupAsking++;

            if (groupFlag && groupAsking == 0)
                groupAsking = group.hooksSize();

            asking += groupAsking;
            hookCount += group.hooksSize();
        }

        if (cbAllHooks != null)
            cbAllHooks.applyState(anyAssigned, allAssigned);
        if (cbAllNotify != null)
            cbAllNotify.applyState(asking > 0, hookCount > 0 && asking >= hookCount);
    }

    @Override
    public FragmentManager getManager() {  return getFragmentManager(); }

    @Override
    public Fragment getFragment() { return this; }

    @Override
    public AppGeneric getApplication() { return this.application; }

    @Override
    public void onResume() { super.onResume(); }

    @Override
    public void onPause() { super.onPause(); }

    @Override
    public void loadData() {
        XLog.i("Data loader started");
        LoaderManager manager = getActivity().getSupportLoaderManager();
        manager.restartLoader(ActivityMain.LOADER_DATA, new Bundle(), dataLoaderCallbacks).forceLoad();
    }

    LoaderManager.LoaderCallbacks<DataHolder> dataLoaderCallbacks = new LoaderManager.LoaderCallbacks<DataHolder>() {
        @NonNull @Override
        public Loader<DataHolder> onCreateLoader(int id, Bundle args) { return new DataLoader(getContext()).setApp(application); }

        @Override
        public void onLoadFinished(@NonNull Loader<DataHolder> loader, DataHolder data) {
            try {
                if (data.exception == null) {
                    UiUtil.initTheme(getActivity(), data.theme);
                    rvAdapter.set(data.groups);
                    tvGroupsCount.setText(new StringBuilder().append("\u00b7 ").append(data.groups.size()));
                    applyAllState();
                    if(data.groups == null || data.groups.isEmpty()) {
                        XLog.e("Groups for App Control is Zero or Null");
                        new NoGroupsDialog()
                                .show(Objects.requireNonNull(getFragmentManager()), getString(R.string.title_no_groups));
                    }

                    swipeRefresh.setRefreshing(false);
                    progressBar.setVisibility(View.GONE);
                } else {
                    XLog.e("Data loader Exception", data.exception, true);
                    Snackbar.make(Objects.requireNonNull(getView()), data.exception.toString(), Snackbar.LENGTH_LONG).show();
                }
            }catch (Exception e) { XLog.e("Failed to load Groups for App Control. ", e); }
        }

        @Override
        public void onLoaderReset(@NonNull Loader<DataHolder> loader) { }
    };

    private static class DataLoader extends AsyncTaskLoader<DataHolder> {
        private AppGeneric application;
        public DataLoader setApp(AppGeneric application) { this.application = application; return this; }
        DataLoader(Context context) { super(context); setUpdateThrottle(1000); }

        @Nullable
        @Override
        public DataHolder loadInBackground() {
            XLog.i("Data loader started");
            DataHolder data = new DataHolder();
            try {
                data.theme = XLuaCall.getTheme(getContext());
                data.show = UiUtil.getShow(getContext());
                XLog.i("show=" + data.show.name());
                data.groups = HookGroup.getGroups(getContext(), application);
                XLog.i("Groups returned =" + data.groups.size());
            } catch (Throwable ex) {
                data.exception = ex;
            }

            XLog.i("Data loader Finished. groups=" + data.groups.size());
            return data;
        }
    }
    
    private static class DataHolder {
        AdapterApp.enumShow show;
        String theme;
        List<HookGroup> groups;
        Throwable exception = null;
    }
}
