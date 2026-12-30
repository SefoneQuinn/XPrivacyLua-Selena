/*
    Runtime Selection - the prompt surface.

    Two shapes, chosen by the group of the hook that asked:

      a yes/no hook (Get.Sensors, Hardware.Spoof.DRM)
          Allow / Always Allow / Deny / Always Deny, four buttons.

      the app list (Get.Applications / Apps.Spoof.List.Ex)
          Allow All / Deny All / Configure List.
          Allow All hands every app over, Deny All keeps the list hidden, and Configure List opens
          the third-party apps to choose from: system apps are always included, so only the user
          apps have to be picked. Pick with a tap or a long press, several at a time, then OK. The
          reset control at the top clears the selection so it can be made again.

    The chosen packages and the answer itself are stored per uid by XPromptStore, so an app asks
    once and not on every start. It asks again only when the runtime option of that hook is turned
    off and on again, which is the reset the user has.

    Plain framework widgets on purpose: this window uses a framework alert theme, so AppCompat
    widgets would fail to inflate here. The circles are plain radio circles, used as multi-select.
 */

package eu.faircode.xlua.x.runtime;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.api.XProxyContent;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.xlua.LibUtil;

public class XPromptActivity extends Activity {
    private static final String TAG = LibUtil.generateTag(XPromptActivity.class);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String token;
    private boolean resolved = false;

    // app list prompt state
    private int uid = -1;
    private String packageName;
    private String group;
    /** Which hook was answered. Needed by sendAnswer, so it cannot stay a local of bind(). */
    private String hookId;
    private final Set<String> selection = new LinkedHashSet<>();

    /** package -> label, kept for the life of the manager process: a label only has to be read once. */
    private static final java.util.Map<String, String> LABELS = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<AppEntry> thirdParty = new ArrayList<>();
    private AppListAdapter appListAdapter;

    private final Runnable expire = () -> {
        if (!resolved) {
            Log.w(TAG, "Prompt window expired without an answer, Token=" + token);
            resolved = true;
            finish();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        bind(getIntent());
    }

    /**
     * The window is singleInstance, so a request that arrives while a card is already up is delivered
     * here. Without this, that request was silently dropped and its app was never prompted - which is
     * what happened when one app was allowed and the next one asked within the same minute.
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        try {
            setIntent(intent);
            handler.removeCallbacks(expire);
            bind(intent);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to show the new prompt, Error=" + e);
            answer(false, XAndroidPrompt.TIER_ONCE);
        }
    }

    private void bind(Intent intent) {
        resolved = false;
        selection.clear();
        thirdParty.clear();

        token = intent.getStringExtra(XAndroidPrompt.EXTRA_TOKEN);
        packageName = intent.getStringExtra(XAndroidPrompt.EXTRA_PACKAGE);
        group = intent.getStringExtra(XAndroidPrompt.EXTRA_GROUP);
        hookId = intent.getStringExtra(XAndroidPrompt.EXTRA_HOOK);
        long timeout = 0L;
        try {
            timeout = Long.parseLong(String.valueOf(intent.getStringExtra(XAndroidPrompt.EXTRA_TIMEOUT)));
            uid = Integer.parseInt(String.valueOf(intent.getStringExtra(XAndroidPrompt.EXTRA_UID)));
        } catch (Throwable ignored) { }

        // The waiting call lives in system_server while this card runs in the manager process, so a
        // missing local entry is normal: the answer goes back over the command channel either way.
        XPromptQueue.Request request = XPromptQueue.get(token);
        if (request == null)
            Log.d(TAG, "Card opened for a request held by system_server, Token=" + token);

        if (DebugUtil.isDebug())
            Log.d(TAG, Str.fm("Prompt window opened, Token=%s Pkg=%s Group=%s Hook=%s Uid=%s Timeout=%sms",
                    token, packageName, group, hookId, uid, timeout));

        setTitle("Runtime Selection");
        setContentView(XAndroidPrompt.isAppListGroup(group)
                ? buildAppList()
                : build(packageName, group, hookId));
        handler.postDelayed(expire, Math.max(1000L, timeout + 500L));
    }

    // ================================================================ yes / no hooks

    private View build(String packageName, String group, String hookId) {
        int pad = (int) (18 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setGravity(Gravity.START);

        TextView title = new TextView(this);
        title.setText(Str.fm("%s is attempting to use %s", packageName, label(group)));
        title.setTextSize(17);
        title.setPadding(0, 0, 0, pad / 2);
        root.addView(title);

        TextView body = new TextView(this);
        body.setText("Allow hands the real value over for as long as this app keeps running.\n" +
                "Always Allow keeps doing that until the app is removed.\n" +
                "Deny keeps the fake value.");
        body.setTextSize(13);
        body.setPadding(0, 0, 0, pad);
        root.addView(body);

        root.addView(button("Allow (this session)", true, XAndroidPrompt.TIER_ONCE));
        root.addView(button("Always Allow", true, XAndroidPrompt.TIER_ALWAYS));

        TextView gap = new TextView(this);
        gap.setText(" ");
        root.addView(gap);

        root.addView(button("Deny (this session)", false, XAndroidPrompt.TIER_ONCE));
        root.addView(button("Always Deny", false, XAndroidPrompt.TIER_ALWAYS));

        if (DebugUtil.isDebug())
            Log.d(TAG, "Prompt built for hook=" + hookId);

        return root;
    }

    // ================================================================ app list

    private View buildAppList() {
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        int gap = (int) (8 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setGravity(Gravity.START);

        TextView title = new TextView(this);
        title.setText(Str.fm("%s is asking for the list of apps", packageName));
        title.setTextSize(17);
        title.setPadding(0, 0, 0, gap);
        root.addView(title);

        TextView body = new TextView(this);
        body.setText("Allow All hands over every app it asks for.\n" +
                "Deny All keeps the list hidden.\n" +
                "Configure List shows every system app, and only the user apps you pick.");
        body.setTextSize(13);
        body.setPadding(0, 0, 0, pad);
        root.addView(body);

        Button allowAll = button("Allow All", true, XAndroidPrompt.TIER_ONCE);
        allowAll.setOnClickListener(v -> {
            store(XPromptStore.APP_ALLOW_ALL, null);
            answer(true, XAndroidPrompt.TIER_ONCE);
        });
        root.addView(allowAll);

        Button denyAll = button("Deny All", false, XAndroidPrompt.TIER_ONCE);
        denyAll.setOnClickListener(v -> {
            store(XPromptStore.APP_DENY_ALL, null);
            answer(false, XAndroidPrompt.TIER_ONCE);
        });
        root.addView(denyAll);

        Button configure = button("Configure List", true, XAndroidPrompt.TIER_ONCE);
        configure.setOnClickListener(v -> showConfigure());
        root.addView(configure);

        // whatever was stored last time is the starting point of a new configuration
        if (uid >= 0)
            selection.addAll(XPromptStore.getAppList(this, uid, XAndroidPrompt.scopeKey(group)));

        return root;
    }

    private void store(int mode, List<String> packages) {
        if (uid < 0)
            return;

        XPromptStore.setAppMode(this, uid, XAndroidPrompt.scopeKey(group), mode);
        if (packages != null)
            XPromptStore.setAppList(this, uid, XAndroidPrompt.scopeKey(group), packages);

        Log.i(TAG, Str.fm("App list answer stored=%s packages=%s Uid=%s Group=%s",
                XPromptStore.appModeName(mode), packages == null ? "-" : packages.size(), uid, group));
    }

    private void showConfigure() {
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        int gap = (int) (6 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(Str.fm("Apps %s may see", packageName));
        title.setTextSize(16);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(title);

        ImageButton reset = new ImageButton(this);
        reset.setImageResource(android.R.drawable.ic_menu_revert);
        reset.setBackgroundResource(android.R.drawable.list_selector_background);
        reset.setContentDescription("Reset the list");
        reset.setOnClickListener(v -> {
            // start the selection again from nothing; the stored list is replaced on OK
            selection.clear();
            if (appListAdapter != null)
                appListAdapter.notifyDataSetChanged();
            Log.i(TAG, "App list reset, nothing selected");
        });
        header.addView(reset);
        root.addView(header);

        TextView note = new TextView(this);
        note.setText("Tap or hold to pick several. System apps are always included.");
        note.setTextSize(12);
        note.setPadding(0, gap, 0, gap);
        root.addView(note);

        ListView list = new ListView(this);
        appListAdapter = new AppListAdapter();
        list.setAdapter(appListAdapter);
        list.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(list);

        Button ok = button("OK", true, XAndroidPrompt.TIER_ONCE);
        ok.setOnClickListener(v -> {
            store(XPromptStore.APP_CONFIGURED, new ArrayList<>(selection));
            answer(true, XAndroidPrompt.TIER_ONCE);
        });
        root.addView(ok);

        setContentView(root);
        loadThirdPartyApps();
    }

    /**
     * The list only ever shows user apps; the system ones are included by the filter itself.
     *
     * Labels are the slow part - each one opens that app's resources - so they are loaded in
     * parallel and remembered across openings. The list is published first with the package names,
     * so rows are there immediately, and each batch of labels that lands repaints. The rows also
     * never sit blank waiting for a label: the package name stands in until its label arrives, which
     * is what made the sheet look like it was correcting itself one app at a time for minutes.
     */
    private void loadThirdPartyApps() {
        new Thread(() -> {
            final List<AppEntry> loaded = new ArrayList<>();
            try {
                PackageManager pm = getPackageManager();
                for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                    if (info == null || info.packageName == null)
                        continue;
                    if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0)
                        continue;

                    AppEntry entry = new AppEntry();
                    entry.packageName = info.packageName;
                    entry.label = LABELS.get(info.packageName);
                    loaded.add(entry);
                }
            } catch (Throwable e) {
                Log.e(TAG, "Failed to list the user apps, Error=" + e);
            }

            // publish now: names or package names, but on screen
            handler.post(() -> {
                thirdParty.clear();
                thirdParty.addAll(loaded);
                sortThirdParty();
                if (appListAdapter != null)
                    appListAdapter.notifyDataSetChanged();
                Log.i(TAG, "User apps listed=" + thirdParty.size());
            });

            // then fill in the labels, four at a time, and repaint as they land
            final PackageManager pm = getPackageManager();
            final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
            final java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger(0);
            for (final AppEntry entry : loaded) {
                if (!Str.isEmpty(entry.label))
                    continue;

                pending.incrementAndGet();
                try {
                    pool.submit(() -> {
                        try {
                            String label = String.valueOf(pm.getApplicationLabel(
                                    pm.getApplicationInfo(entry.packageName, 0)));
                            if (!Str.isEmpty(label)) {
                                LABELS.put(entry.packageName, label);
                                entry.label = label;
                            }
                        } catch (Throwable e) {
                            Log.w(TAG, "No label for " + entry.packageName + ", Error=" + e);
                        } finally {
                            if (pending.decrementAndGet() % 8 == 0)
                                handler.post(XPromptActivity.this::refreshThirdParty);
                        }
                    });
                } catch (Throwable e) {
                    Log.w(TAG, "Failed to queue the label of " + entry.packageName + ", Error=" + e);
                    pending.decrementAndGet();
                }
            }

            try {
                pool.shutdown();
            } catch (Throwable ignored) { }

            handler.postDelayed(XPromptActivity.this::refreshThirdParty, 400);
        }, "runtime-applist").start();
    }

    private void refreshThirdParty() {
        try {
            sortThirdParty();
            if (appListAdapter != null)
                appListAdapter.notifyDataSetChanged();
        } catch (Throwable e) {
            Log.w(TAG, "Failed to repaint the app list, Error=" + e);
        }
    }

    private void sortThirdParty() {
        final Collator collator = Collator.getInstance(Locale.getDefault());
        collator.setStrength(Collator.SECONDARY);
        Collections.sort(thirdParty, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                String left = Str.isEmpty(a.label) ? a.packageName : a.label;
                String right = Str.isEmpty(b.label) ? b.packageName : b.label;
                int byLabel = collator.compare(left, right);
                return byLabel != 0 ? byLabel : a.packageName.compareTo(b.packageName);
            }
        });
    }

    private static class AppEntry {
        String label;
        String packageName;
    }

    private class AppListAdapter extends BaseAdapter {
        @Override public int getCount() { return thirdParty.size(); }
        @Override public Object getItem(int position) { return thirdParty.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            int pad = (int) (10 * getResources().getDisplayMetrics().density);
            AppEntry entry = thirdParty.get(position);

            LinearLayout row;
            RadioButton circle;
            TextView label;
            TextView pkg;
            if (convertView instanceof LinearLayout && convertView.findViewById(android.R.id.button1) != null) {
                row = (LinearLayout) convertView;
                circle = row.findViewById(android.R.id.button1);
                label = row.findViewById(android.R.id.text1);
                pkg = row.findViewById(android.R.id.text2);
            } else {
                row = new LinearLayout(XPromptActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(pad, pad / 2, pad, pad / 2);

                circle = new RadioButton(XPromptActivity.this);
                circle.setId(android.R.id.button1);
                circle.setClickable(false);
                circle.setFocusable(false);
                circle.setPadding(0, 0, pad / 2, 0);
                // The default tint is the theme accent, which reads as a coloured dot rather than a
                // selection control. Dark grey on the light theme, white on the dark one, and the
                // dialog follows whichever mode the app is in when it opens.
                boolean dark = (getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
                circle.setButtonTintList(ColorStateList.valueOf(dark ? Color.WHITE : Color.DKGRAY));
                row.addView(circle);

                LinearLayout texts = new LinearLayout(XPromptActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                label = new TextView(XPromptActivity.this);
                label.setId(android.R.id.text1);
                label.setTextSize(15);
                texts.addView(label);

                pkg = new TextView(XPromptActivity.this);
                pkg.setId(android.R.id.text2);
                pkg.setTextSize(11);
                pkg.setAlpha(0.7f);
                texts.addView(pkg);

                row.addView(texts);
            }

            label.setText(TextUtils.isEmpty(entry.label) ? entry.packageName : entry.label);
            pkg.setText(entry.packageName);

            final boolean checked = selection.contains(entry.packageName);
            circle.setChecked(checked);
            row.setSelected(checked);

            final String name = entry.packageName;
            View.OnClickListener toggle = v -> {
                if (selection.contains(name))
                    selection.remove(name);
                else
                    selection.add(name);

                circle.setChecked(selection.contains(name));
                row.setSelected(selection.contains(name));
                Log.i(TAG, Str.fm("App list pick=%s selected=%s", name, selection.size()));
            };

            // tap or hold, both toggle: several can be picked in one pass
            row.setOnClickListener(toggle);
            row.setOnLongClickListener(v -> {
                toggle.onClick(v);
                return true;
            });

            return row;
        }
    }

    // ================================================================ shared

    /** "Get.Sensors" reads better as "Sensors", "Get.Applications" as "applications". */
    private static String label(String group) {
        if (Str.isEmpty(group))
            return "this";

        // An acronym, so the generic trimming below would render it "drm".
        if ("Hardware.Spoof.DRM".equals(group))
            return "DRM";

        String cleaned = group;
        int dot = cleaned.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < cleaned.length())
            cleaned = cleaned.substring(dot + 1);

        return cleaned.toLowerCase();
    }

    private Button button(String label, final boolean allow, final int tier) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        button.setOnClickListener(v -> answer(allow, tier));
        return button;
    }

    private void answer(boolean allow, int tier) {
        if (resolved)
            return;

        resolved = true;
        handler.removeCallbacks(expire);

        Log.i(TAG, Str.fm("Prompt tap allow=%s tier=%s Token=%s", allow, XAndroidPrompt.tierName(tier), token));

        // a card raised from this process (the self test) answers locally
        if (XPromptQueue.get(token) != null && !XPromptQueue.resolve(token, allow, tier))
            Log.w(TAG, "Answer arrived too late, Token=" + token);

        sendAnswer(allow, tier);
        finish();
    }

    /**
     * Hand the answer to system_server, where the hooked call is parked. The app-list answer travels
     * with it: the card already stored the mode and the picked packages for this uid.
     */
    private void sendAnswer(final boolean allow, final int tier) {
        final Bundle payload = new Bundle();
        payload.putString(XAndroidPrompt.EXTRA_MODE, XAndroidPrompt.MODE_ANSWER);
        payload.putString(XAndroidPrompt.EXTRA_TOKEN, token);
        payload.putString(XAndroidPrompt.EXTRA_PACKAGE, packageName);
        payload.putString(XAndroidPrompt.EXTRA_UID, String.valueOf(uid));
        payload.putBoolean(XAndroidPrompt.EXTRA_ALLOW, allow);
        payload.putInt(XAndroidPrompt.RESULT_TIER, tier);
        // What was answered, not just that something was: without these two the manager can release
        // the parked call but cannot store an "Always", which is why an Always used to behave like a
        // two second answer and ask again.
        payload.putString(XAndroidPrompt.EXTRA_HOOK, hookId);
        payload.putString(XAndroidPrompt.EXTRA_GROUP, group);

        if (XAndroidPrompt.isAppListGroup(group)) {
            final String scope = XAndroidPrompt.scopeKey(group);
            payload.putString(XAndroidPrompt.EXTRA_SCOPE, scope);
            payload.putInt(XAndroidPrompt.RESULT_APP_MODE, XPromptStore.getAppMode(this, uid, scope));
            payload.putString(XAndroidPrompt.RESULT_APP_LIST, join(XPromptStore.getAppList(this, uid, scope)));
        }

        new Thread(() -> {
            try {
                XProxyContent.luaCall(getApplicationContext(), XAndroidPrompt.METHOD, payload);
            } catch (Throwable e) {
                Log.e(TAG, "Failed to deliver the answer, Token=" + token + " Error=" + e);
            }
        }, "runtime-answer").start();
    }

    private static String join(List<String> packages) {
        StringBuilder sb = new StringBuilder();
        for (String entry : packages) {
            if (Str.isEmpty(entry))
                continue;
            if (sb.length() > 0)
                sb.append(',');
            sb.append(entry);
        }
        return sb.toString();
    }

    @Override
    public void onBackPressed() {
        // backing out is a deny, not a hang: the waiting call must always be released
        Log.i(TAG, "Prompt dismissed by back press, treating as deny once, Token=" + token);
        answer(false, XAndroidPrompt.TIER_ONCE);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(expire);
        if (!resolved) {
            Log.w(TAG, "Prompt destroyed before an answer, treating as deny once, Token=" + token);
            answer(false, XAndroidPrompt.TIER_ONCE);
        }
        super.onDestroy();
    }
}
