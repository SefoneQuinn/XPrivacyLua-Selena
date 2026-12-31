package eu.faircode.xlua.x.ui.fragments;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;

import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.R;
import eu.faircode.xlua.XUtil;
import eu.faircode.xlua.databinding.HooksExFragmentBinding;
import eu.faircode.xlua.databinding.HooksExItemBinding;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.utils.ListUtil;
import eu.faircode.xlua.x.data.utils.TryRun;
import eu.faircode.xlua.x.ui.adapters.hooks.HookAdapter;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.ResultRequest;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHook;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHookIO;
import eu.faircode.xlua.x.ui.core.CoreUiColors;
import eu.faircode.xlua.x.ui.core.CoreUiLog;
import eu.faircode.xlua.x.ui.core.DataEventKind;
import eu.faircode.xlua.x.ui.core.UserClientAppContext;
import eu.faircode.xlua.x.ui.core.FilterRequest;
import eu.faircode.xlua.x.ui.core.interfaces.IFragmentController;
import eu.faircode.xlua.x.ui.core.fragment.ListFragment;
import eu.faircode.xlua.x.ui.core.util.FileOpenUtils;
import eu.faircode.xlua.x.ui.core.util.ListFragmentUtils;
import eu.faircode.xlua.x.ui.core.view_registry.SettingSharedRegistry;
import eu.faircode.xlua.x.ui.core.view_registry.SharedRegistry;
import eu.faircode.xlua.x.ui.dialogs.ConfirmDialog;
import eu.faircode.xlua.x.ui.dialogs.HookEditDialog;
import eu.faircode.xlua.x.ui.dialogs.HooksDialog2;
import eu.faircode.xlua.x.ui.models.HooksExItemViewModel;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.commands.call.PutHookExCommand;


import me.zhanghai.android.fastscroll.FastScrollerBuilder;


public class HooksExFragment
        extends
        ListFragment<XHook, HooksExFragmentBinding, HooksExItemBinding>
        implements
        CompoundButton.OnCheckedChangeListener {

    private static final String TAG = LibUtil.generateTag(HooksExFragment.class);
    public static HooksExFragment newInstance(UserClientAppContext context) { return ListFragmentUtils.newInstance(HooksExFragment.class, context); }

    private final SettingSharedRegistry sharedRegistry = new SettingSharedRegistry();

    @Override
    public SharedRegistry getSharedRegistry() { return sharedRegistry; }
    @Override
    public Fragment getAsFragment() {
        return this;
    }


    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.createViewModel(HooksExItemViewModel.class, true);
        super.onCreate(savedInstanceState);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        super.ensureHasUserContext();
        super.setAdapter(new HookAdapter(requireContext(), null, this, getUserContext().bindShared(sharedRegistry)));

        super.initFloatingActions(
                binding.flSettingsButtonOne,
                binding.flSettingsButtonTwo,
                binding.flSettingsButtonThree);

        super.setProgressBar(binding.pbHookz);
        super.initSwipeRefreshLayout(binding.swipeRefreshHookz, CoreUiColors.getSwipeRefreshColor(requireContext()));
        super.initRecyclerView(binding.rvHookz);

        new FastScrollerBuilder(binding.rvHookz).useMd2Style().build();

        // The app list's shape: the rows scroll under the pill and dissolve into a fade at each edge.
        // Both fades come from the theme's window background at runtime, so day and night are right.
        View fadeTop = binding.fadeTopHooks;
        View fadeBottom = binding.fadeBottomHooks;
        if (fadeTop != null)
            fadeTop.setBackground(XUtil.createFade(requireContext(), true, 0));
        if (fadeBottom != null)
            fadeBottom.setBackground(XUtil.createFade(requireContext(), false, 0));

        final float density = getResources().getDisplayMetrics().density;
        final int pillTop = Math.round(10 * density);
        final int pillHeight = Math.round(44 * density);
        final int gap = Math.round(8 * density);
        final int bottomFade = Math.round(28 * density);

        binding.rvHookz.setClipToPadding(false);

        // The page is drawn edge to edge now (the activity hid the title bar and made both system
        // bars transparent), so every offset below is derived from the real insets rather than from
        // a constant: the pill sits under the status bar, the rows scroll under the pill, and the
        // bottom fade runs UNDER the navigation bar instead of stopping on top of it.
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());

            final int listTop = bars.top + pillTop + pillHeight + gap;
            final int listBottom = bars.bottom + Math.round(8 * density);

            binding.rvHookz.setPadding(bars.left, listTop, bars.right, listBottom);
            binding.swipeRefreshHookz.setProgressViewOffset(false, listTop, listTop + Math.round(80 * density));

            // the top fade covers the status bar and the pill, so a row dissolves before it reaches
            // the top edge of the screen, exactly as it does on the app list
            ViewGroup.LayoutParams topParams = binding.fadeTopHooks.getLayoutParams();
            topParams.height = listTop;
            binding.fadeTopHooks.setLayoutParams(topParams);

            // the bottom fade keeps its 28dp of gradient and continues to the very bottom of the
            // window, underneath the navigation bar
            ViewGroup.LayoutParams bottomParams = binding.fadeBottomHooks.getLayoutParams();
            bottomParams.height = bottomFade + bars.bottom;
            binding.fadeBottomHooks.setLayoutParams(bottomParams);

            ViewGroup.MarginLayoutParams pill = (ViewGroup.MarginLayoutParams) binding.pillHooks.getLayoutParams();
            pill.topMargin = bars.top + pillTop;
            binding.pillHooks.setLayoutParams(pill);

            // the pencil and its two options stay above the navigation bar
            ViewGroup.MarginLayoutParams fab = (ViewGroup.MarginLayoutParams) binding.flSettingsButtonOne.getLayoutParams();
            fab.bottomMargin = bars.bottom + Math.round(20 * density);
            binding.flSettingsButtonOne.setLayoutParams(fab);

            return insets;
        });

        // the activity applied its window flags before this view existed; ask for a fresh dispatch
        binding.getRoot().post(() -> ViewCompat.requestApplyInsets(binding.getRoot()));

        super.startObserver();
        wire();
    }

    @Override
    protected void dataEvent(DataEventKind kind, List<XHook> xHooks) {
        setHookCount(xHooks);
    }

    @Override
    public void onDataChanged(List<XHook> xHooks) {
        super.onDataChanged(xHooks);
        setHookCount(xHooks);
    }

    /** "Hooks  ·  210", inside the pill that floats over the list. */
    private void setHookCount(List<XHook> xHooks) {
        try {
            if (binding == null || binding.tvHooksCount == null)
                return;

            binding.tvHooksCount.setText("\u00b7 " + (xHooks == null ? 0 : xHooks.size()));
        } catch (Throwable e) {
            Log.w(TAG, "Failed to set the hook count, Error=" + e);
        }
    }

    @Override
    public void wire() {
        super.wire();
        binding.flSettingsButtonOne.setOnClickListener(this);
        binding.flSettingsButtonTwo.setOnClickListener(this);
        binding.flSettingsButtonThree.setOnClickListener(this);

        wirePill();
    }

    /**
     * The pill is this screen's title bar now. Back leaves the screen, the magnifier swaps the name
     * and count for a search field, and the field feeds the same query path the action bar item used
     * to feed (IFragmentController.updatedSortedList), so filtering behaves exactly as before.
     */
    private void wirePill() {
        final ImageButton back = binding.btHooksBack;
        if (back != null)
            back.setOnClickListener(v -> {
                try {
                    requireActivity().onBackPressed();
                } catch (Throwable e) {
                    Log.w(TAG, "Failed to go back, Error=" + e);
                }
            });

        final ImageButton help = binding.btHooksHelp;
        if (help != null)
            help.setOnClickListener(v -> {
                // The decor bar and its "?" went with the title bar, so the pill carries the help too.
                try {
                    eu.faircode.xlua.x.ui.dialogs.HelpDialog.create()
                            .setIsSetting(false)
                            .show(getFragmentMan(), getString(R.string.title_help));
                } catch (Throwable e) {
                    Log.w(TAG, "Failed to open the help dialog, Error=" + e);
                }
            });

        final EditText search = binding.etHooksSearch;
        final ImageButton magnifier = binding.btHooksSearch;

        if (magnifier != null)
            magnifier.setOnClickListener(v -> {
                if (search == null)
                    return;

                final boolean opening = search.getVisibility() != View.VISIBLE;
                search.setVisibility(opening ? View.VISIBLE : View.GONE);
                binding.tvHooksPillTitle.setVisibility(opening ? View.GONE : View.VISIBLE);
                binding.tvHooksCount.setVisibility(opening ? View.GONE : View.VISIBLE);

                if (opening) {
                    search.requestFocus();
                    try {
                        InputMethodManager imm = (InputMethodManager) requireContext()
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null)
                            imm.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT);
                    } catch (Throwable ignored) { }
                } else {
                    // closing the field clears the filter, so the list is whole again
                    search.setText("");
                    query("");
                    try {
                        InputMethodManager imm = (InputMethodManager) requireContext()
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null)
                            imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
                    } catch (Throwable ignored) { }
                }
            });

        if (search != null) {
            search.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(android.text.Editable e) { query(e == null ? "" : e.toString()); }
            });

            search.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    query(search.getText() == null ? "" : search.getText().toString());
                    try {
                        InputMethodManager imm = (InputMethodManager) requireContext()
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null)
                            imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
                    } catch (Throwable ignored) { }
                    return true;
                }

                return false;
            });
        }
    }

    /** One place for the filter, so the pill and the old menu path cannot drift apart. */
    private void query(String text) {
        try {
            if (this instanceof IFragmentController)
                ((IFragmentController) this).updatedSortedList(FilterRequest.create(text));
        } catch (Throwable e) {
            Log.w(TAG, "Failed to filter the hooks, Error=" + e);
        }
    }


    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (data == null || resultCode != Activity.RESULT_OK) return;
        Uri uri = data.getData();
        if (uri == null) return;
        switch (requestCode) {
            case ConfUtils.REQUEST_OPEN_CONFIG:
                TryRun.onMain(() -> {
                    List<XHook> hooks = FileOpenUtils.readJsonElementsFromUri(requireContext(), uri, "hooks", XHook.class);
                    if(!ListUtil.isValid(hooks)) {
                        Log.e(TAG, "Failed to Read Hooks Count=" + ListUtil.size(hooks));
                        return;
                    }

                    final HookAdapter adapter = (HookAdapter)getAdapter().getAsListAdapterOrNull();
                    if(adapter == null) {
                        Log.e(TAG, "Adapter is null!");
                        return;
                    }

                    HooksDialog2.create()
                            .set(hooks, requireContext())
                            .setEvent((e, d) -> {
                                if(DebugUtil.isDebug()) Log.d(TAG, "Enabled=" + e.size() + " Disabled=" + d.size());
                                if(ListUtil.isValid(e)) {
                                    List<XHook> fromList = adapter.getCurrentList();
                                    Map<String, XHook> items = new HashMap<>();
                                    if(ListUtil.isValid(fromList)) {
                                        for(XHook hook : fromList) {
                                            if(hook.isValid())
                                                items.put(hook.getObjectId(), hook);
                                        }
                                    }

                                    if(DebugUtil.isDebug())
                                        Log.d(TAG, Str.fm("Applying Total of [%s] to a List of Existing Hooks of Count [%s], Disabled [%s]",
                                                e.size(),
                                                fromList.size(),
                                                d.size()));

                                    int successful = 0;
                                    int failed = 0;
                                    for(XHook imported : e) {
                                        if(imported.isValid()) {
                                            ResultRequest res = PutHookExCommand.putEx(getContext(), imported, false);
                                            if(res.successful()) {
                                                successful++;
                                                items.put(res.hook.getObjectId(), res.hook);
                                            }
                                            else {
                                                failed++;
                                                if(DebugUtil.isDebug())
                                                    Log.d(TAG, Str.fm("Failed to Import Hook [%s] Error=%s",
                                                            imported.getObjectId(),
                                                            res.exception));
                                            }
                                        }
                                    }

                                    if(DebugUtil.isDebug())
                                        Log.d(TAG, Str.fm("Applying total of [%s] Hooks from Enabled [%s] Disabled [%s] Successful [%s] Failed [%s]",
                                                items.size(),
                                                e.size(),
                                                d.size(),
                                                successful,
                                                failed));


                                    adapter.submitList(new ArrayList<>(items.values()));
                                    Snackbar.make(requireView(), Str.fm(getString(R.string.msg_imported_hooks_success), successful), Snackbar.LENGTH_LONG).show();
                                }
                            })
                            .show(getFragmentMan(), requireContext().getString(R.string.menu_filter_hooks));
                });
                break;
            case ConfUtils.REQUEST_SAVE_CONFIG:
                TryRun.onMain(() -> {
                    XHook hook =  sharedRegistry.pop(XHook.class);
                    ConfUtils.takePersistablePermissions(requireContext(), uri);
                    boolean success = FileOpenUtils.writeJsonElementToUri(requireContext(), uri, hook);
                    Snackbar.make(requireView(), success ?
                            getString(R.string.msg_export_hook_success) :
                            getString(R.string.msg_export_hook_error), Snackbar.LENGTH_LONG).show();
                });
                break;
        }
    }

    @SuppressLint("NonConstantResourceId")
    @Override
    public void onCheckedChanged(CompoundButton compoundButton, boolean checked) {
        int id = compoundButton.getId();
    }

    @SuppressLint("NonConstantResourceId")
    @Override
    public void onClick(View v) {
        final int id = CoreUiLog.getViewIdOnClick(v, TAG);
        final Context context = v.getContext();
        switch (id) {
            case R.id.flSettingsButtonOne:
                recyclerViewWrapper.getFloatingActionButtonContext().invokeFloatingActions();
                break;
            case R.id.flSettingsButtonTwo:
                ConfUtils.startConfigFilePicker(this);
                break;
            case R.id.flSettingsButtonThree:
                TryRun.onMain(() -> {
                    HookAdapter adapter = (HookAdapter)getAdapter().getAsListAdapterOrNull();
                    if(adapter != null) {
                        HookEditDialog.create()
                                .setEditListener((hook) -> {
                                    if(hook != null && hook.isValid() && !Str.isEmpty(hook.group)) {
                                        ResultRequest res = PutHookExCommand.putEx(context, hook, false);
                                        if(res.successful())
                                            adapter.onHookEdited(null, res.hook, false);

                                        Log.d(TAG, "Hook Sent Status " + res.successful() + " Hook=" + hook.getObjectId());
                                        Snackbar.make(requireView(), res.successful() ?
                                                getString(R.string.msg_create_hook_success) :
                                                getString(R.string.msg_create_hook_error), Snackbar.LENGTH_LONG).show();
                                    }
                                }).show(getFragmentMan(), context.getString(R.string.title_hook_edit));
                    }
                });
                break;
        }
    }

    @SuppressLint("NonConstantResourceId")
    @Override
    public boolean onLongClick(View v) {
        int id = CoreUiLog.getViewIdOnLongClick(v, TAG);
        return false;
    }

    public Context tryGetContext() {
        try {
            return requireContext();
        }catch (Exception ignored) {
            return getContext();
        }
    }
}
