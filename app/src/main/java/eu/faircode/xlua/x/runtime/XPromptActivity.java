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
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.SystemClock;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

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
import eu.faircode.xlua.R;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.xlua.LibUtil;

public class XPromptActivity extends Activity {
    private static final String TAG = LibUtil.generateTag(XPromptActivity.class);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String token;
    private boolean resolved = false;

    /** The scrim and the card, so the sheet can slide and the backdrop can fade on their own. */
    private View scrim;
    private View card;

    /**
     * Requests that arrived while a card was up. The window is singleInstance, so a second app asking
     * used to land in onNewIntent and overwrite the card on screen - the first app's answer was never
     * sent and its call sat there until it timed out. They are queued here and shown one after the
     * other instead, which is also why "only one prompt ever appeared" could look like a latch.
     */
    private final java.util.ArrayDeque<Intent> queued = new java.util.ArrayDeque<>();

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
            // Answer deny, do not just close: the waiting call is parked on this token, and finishing
            // without answering left it blocked until its own timeout.
            Log.w(TAG, "Prompt window expired without an answer, denying, Token=" + token);
            answer(false, XAndroidPrompt.TIER_ONCE);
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
            // A card is already up: queue this one instead of replacing it. The card on screen belongs
            // to a call that is blocked on its own token, so overwriting it dropped that answer.
            Log.i(TAG, "Prompt arrived while a card is up, queued, Token=" + intent.getStringExtra(XAndroidPrompt.EXTRA_TOKEN));
            queued.add(intent);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to queue the new prompt, Error=" + e);
        }
    }

    /** Show the next queued request, or close the window when there is none. */
    private void next() {
        Intent intent = queued.poll();
        if (intent == null) {
            finish();
            return;
        }

        try {
            Log.i(TAG, "Showing the queued prompt, Token=" + intent.getStringExtra(XAndroidPrompt.EXTRA_TOKEN));
            setIntent(intent);
            bind(intent);
        } catch (Throwable e) {
            Log.e(TAG, "Failed to show the queued prompt, Error=" + e);
            next();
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
        handler.removeCallbacks(expire);
        handler.removeCallbacks(tick);
        setContentView(XAndroidPrompt.isAppListGroup(group)
                ? buildAppList()
                : build(packageName, group, hookId));
        animateIn();
        handler.postDelayed(expire, Math.max(1000L, timeout + 500L));
        startCountdown(Math.max(1000L, timeout));
    }

    // ================================================================ yes / no hooks

    // ================================================================ the card

    private static final int CARD_RADIUS_DP = 32;
    private static final int PILL_HEIGHT_DP = 52;
    private static final int PILL_RADIUS_DP = 26;

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private Typeface typeface(int weight) {
        // The mockup is a design reference, not a font to ship: these are the weights the platform
        // already has, so no font file is imported, the APK carries none, and the build script carries
        // no base64 blob. Black stands in for 800, medium for 700, plain for 400.
        if (weight >= 800)
            return Typeface.create("sans-serif-black", Typeface.NORMAL);
        if (weight >= 700)
            return Typeface.create("sans-serif-medium", Typeface.NORMAL);
        return Typeface.create("sans-serif", Typeface.NORMAL);
    }

    private int color(int res) {
        return ContextCompat.getColor(this, res);
    }

    /** The sheet: rounded at the top only, sitting on the bottom edge, on a dimmed backdrop. */
    private LinearLayout sheet() {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setGravity(Gravity.CENTER_HORIZONTAL);
        sheet.setPadding(dp(20), dp(24), dp(20), dp(28));

        sheet.setBackground(cardBackground(dp((float) CARD_RADIUS_DP)));

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.BOTTOM;
        sheet.setLayoutParams(params);
        return sheet;
    }

    /**
     * The card: filled, rounded at the top only, with a hairline along the TOP edge - which is what the
     * mockup asks for ("card top border, 1 dp, a hairline along the top edge").
     *
     * It used to be setStroke() on the whole rounded rect. A full perimeter of #6A4552 around a #2A1820
     * card reads as a lighter rim all the way round in dark mode; in light mode the same stroke is
     * #E4CDD4 on #FFFFFF and disappears, which is exactly why only the dark card looked ringed. Two
     * layers now: the edge colour, and the card colour inset by one hairline on the top and both sides
     * and flush at the bottom, so the only place the edge colour shows is along the top.
     */
    private Drawable cardBackground(float radius) {
        final int hairline = Math.max(1, dp(1));
        final float[] topRounded = new float[] { radius, radius, radius, radius, 0, 0, 0, 0 };

        GradientDrawable edge = new GradientDrawable();
        edge.setColor(color(R.color.promptCardEdge));
        edge.setCornerRadii(topRounded);

        GradientDrawable fill = new GradientDrawable();
        fill.setColor(color(R.color.promptCard));
        fill.setCornerRadii(topRounded);

        LayerDrawable layered = new LayerDrawable(new Drawable[] { edge, fill });
        layered.setLayerInset(1, hairline, hairline, hairline, 0);
        return layered;
    }

    /** Full screen, backdrop colour behind, the sheet on the bottom edge. */
    private FrameLayout frame(LinearLayout sheet) {
        FrameLayout frame = new FrameLayout(this);
        // The backdrop colour carries an alpha now, so the app behind stays visible through it; the
        // window itself no longer dims on top of that (XplPromptSheet sets backgroundDimEnabled false),
        // otherwise the two darkenings stacked and the app disappeared.
        frame.setBackgroundColor(color(R.color.promptBackdrop));
        frame.addView(sheet);
        scrim = frame;
        card = sheet;
        return frame;
    }

    /**
     * Up, then down. The card rises 72dp into place over 260ms while the backdrop fades in behind it;
     * on the way out both reverse in 180ms and the window closes when the card has left the screen,
     * instead of vanishing between frames the way a bare finish() did.
     */
    private void animateIn() {
        if (scrim == null || card == null)
            return;

        scrim.setAlpha(0f);
        card.setTranslationY(dp(72));
        card.setAlpha(0.92f);

        scrim.animate().alpha(1f).setDuration(200L).start();
        card.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(260L)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
    }

    private void animateOut(final Runnable end) {
        if (scrim == null || card == null) {
            end.run();
            return;
        }

        final float drop = card.getHeight() > 0 ? card.getHeight() + dp(32) : dp(280);
        scrim.animate().alpha(0f).setDuration(180L).start();
        card.animate()
                .translationY(drop)
                .setDuration(180L)
                .setInterpolator(new AccelerateInterpolator(1.4f))
                .withEndAction(() -> {
                    try {
                        end.run();
                    } catch (Throwable e) {
                        finish();
                    }
                })
                .start();
    }

    private void text(LinearLayout parent, String value, float size, int weight, int colorRes, float marginTop, float marginBottom) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTypeface(typeface(weight));
        view.setTextColor(color(colorRes));
        view.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = (int) dp(marginTop);
        params.bottomMargin = (int) dp(marginBottom);
        view.setLayoutParams(params);
        parent.addView(view);
    }

    /** 64dp circle, the glyph at 32dp inside it. */
    private void iconWell(LinearLayout parent, int drawable) {
        FrameLayout well = new FrameLayout(this);
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(color(R.color.promptWell));
        well.setBackground(background);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(64), dp(64));
        params.gravity = Gravity.CENTER_HORIZONTAL;
        well.setLayoutParams(params);

        ImageView glyph = new ImageView(this);
        glyph.setImageResource(drawable);
        FrameLayout.LayoutParams glyphParams = new FrameLayout.LayoutParams(dp(32), dp(32));
        glyphParams.gravity = Gravity.CENTER;
        glyph.setLayoutParams(glyphParams);
        well.addView(glyph);

        parent.addView(well);
    }

    /** A 52dp pill: filled with its own label colour, or outlined in the same colour. */
    private Button pill(String label, int fillRes, int textRes, int outlineRes) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTypeface(typeface(800));
        button.setTextColor(color(textRes == 0 ? fillRes : textRes));
        button.setPadding(0, 0, 0, 0);
        button.setStateListAnimator(null);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);

        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(PILL_RADIUS_DP));
        if (outlineRes != 0) {
            background.setColor(Color.TRANSPARENT);
            background.setStroke(Math.max(1, dp(1)), color(outlineRes));
            button.setTextColor(color(fillRes));
        } else {
            background.setColor(color(fillRes));
        }
        button.setBackground(background);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, dp(PILL_HEIGHT_DP), 1f);
        button.setLayoutParams(params);
        return button;
    }

    private LinearLayout pillRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(16);
        row.setLayoutParams(params);
        return row;
    }

    private View build(String packageName, String group, String hookId) {
        LinearLayout sheetView = sheet();

        // The card has to say which question it is. Every group used to be drawn as the sensors card,
        // so a DRM hook asked "Allow access to sensors?" and the answer read as if the two were
        // coupled - they were: same wording, same icon, two different groups.
        final int icon;
        final String title;
        final String body;
        if ("Hardware.Spoof.DRM".equalsIgnoreCase(group)) {
            icon = R.drawable.prompt_icon_drm;
            title = "Allow access to DRM?";
            body = "This app is asking for your device's DRM identity. Allow hands it the real MediaDrm for this session; deny keeps the spoofed one in place.";
        } else if (group != null && group.toLowerCase(java.util.Locale.US).contains("sensor")) {
            icon = R.drawable.prompt_icon_sensors;
            title = "Allow access to sensors?";
            body = "This app is asking for the list of sensors on your phone.";
        } else {
            icon = R.drawable.prompt_icon_sensors;
            title = Str.isEmpty(group) ? "Allow this app?" : "Allow " + group + "?";
            body = "This app is asking to use " + (Str.isEmpty(group) ? "a restricted capability" : group) + ".";
        }

        iconWell(sheetView, icon);
        text(sheetView, title, 21, 800, R.color.promptTitle, 14, 4);
        text(sheetView, labelOf(packageName), 14, 700, R.color.promptTitle, 0, 0);
        text(sheetView, Str.toStringOrNull(packageName), 12, 400, R.color.promptMuted, 0, 0);
        text(sheetView, body, 14, 400, R.color.promptBody, 14, 14);

        sheetView.addView(progressBar());
        countdownView(sheetView);

        LinearLayout first = pillRow();
        Button allow = pill("Allow", R.color.promptAccent, R.color.promptAccentText, 0);
        allow.setOnClickListener(v -> answer(true, XAndroidPrompt.TIER_ONCE));
        Button deny = pill("Deny", R.color.promptDeny, R.color.promptDenyText, 0);
        deny.setOnClickListener(v -> answer(false, XAndroidPrompt.TIER_ONCE));
        first.addView(allow);
        first.addView(spacer());
        first.addView(deny);
        sheetView.addView(first);

        LinearLayout second = pillRow();
        Button alwaysAllow = pill("Always allow", R.color.promptAccent, 0, R.color.promptAccent);
        alwaysAllow.setOnClickListener(v -> answer(true, XAndroidPrompt.TIER_ALWAYS));
        Button alwaysDeny = pill("Always deny", R.color.promptDeny, 0, R.color.promptDeny);
        alwaysDeny.setOnClickListener(v -> answer(false, XAndroidPrompt.TIER_ALWAYS));
        second.addView(alwaysAllow);
        second.addView(spacer());
        second.addView(alwaysDeny);
        sheetView.addView(second);

        if (DebugUtil.isDebug())
            Log.d(TAG, "Prompt built for hook=" + hookId + " group=" + group);

        return frame(sheetView);
    }

    private View spacer() {
        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(dp(10), 1));
        return gap;
    }

    // ================================================================ app list

    private View buildAppList() {
        LinearLayout sheetView = sheet();
        iconWell(sheetView, R.drawable.prompt_icon_apps);
        text(sheetView, "Allow access to your app list?", 21, 800, R.color.promptTitle, 14, 4);
        text(sheetView, labelOf(packageName), 14, 700, R.color.promptTitle, 0, 0);
        text(sheetView, Str.toStringOrNull(packageName), 12, 400, R.color.promptMuted, 0, 0);
        text(sheetView, "This app wants to see which apps are installed.", 14, 400, R.color.promptBody, 14, 14);

        sheetView.addView(progressBar());
        countdownView(sheetView);

        LinearLayout first = pillRow();
        Button allowAll = pill("Allow all", R.color.promptAccent, R.color.promptAccentText, 0);
        allowAll.setOnClickListener(v -> {
            store(XPromptStore.APP_ALLOW_ALL, null);
            answer(true, XAndroidPrompt.TIER_ONCE);
        });
        Button denyAll = pill("Deny all", R.color.promptDeny, R.color.promptDenyText, 0);
        denyAll.setOnClickListener(v -> {
            store(XPromptStore.APP_DENY_ALL, null);
            answer(false, XAndroidPrompt.TIER_ONCE);
        });
        first.addView(allowAll);
        first.addView(spacer());
        first.addView(denyAll);
        sheetView.addView(first);

        // Configure list gets its own full width row in the mockup
        LinearLayout second = pillRow();
        Button configure = pill("Configure list", R.color.promptTitle, 0, R.color.promptOutline);
        configure.setOnClickListener(v -> showConfigure());
        second.addView(configure);
        sheetView.addView(second);

        // whatever was stored last time is the starting point of a new configuration
        if (uid >= 0)
            selection.addAll(XPromptStore.getAppListFor(this, uid, packageName, XAndroidPrompt.scopeKey(group)));

        return frame(sheetView);
    }

    // ---------------------------------------------------------------- countdown

    private static final int PROGRESS_MAX = 1000;
    private long timeoutAt = 0L;
    private long timeoutTotal = 0L;
    private ProgressBar progressBar;
    private TextView countdown;

    private ProgressBar progressBar() {
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(PROGRESS_MAX);
        progressBar.setProgress(PROGRESS_MAX);
        progressBar.setProgressDrawable(ContextCompat.getDrawable(this, R.drawable.prompt_progress));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        progressBar.setLayoutParams(params);
        return progressBar;
    }

    private void countdownView(LinearLayout parent) {
        countdown = new TextView(this);
        countdown.setTextSize(12);
        countdown.setTypeface(typeface(400));
        countdown.setTextColor(color(R.color.promptMuted));
        countdown.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(6);
        params.bottomMargin = dp(16);
        countdown.setLayoutParams(params);
        parent.addView(countdown);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (resolved || timeoutAt <= 0L)
                return;

            long left = Math.max(0L, timeoutAt - SystemClock.elapsedRealtime());
            int seconds = (int) Math.ceil(left / 1000.0);

            if (progressBar != null)
                progressBar.setProgress((int) (PROGRESS_MAX * (timeoutTotal <= 0L ? 0d : (double) left / timeoutTotal)));
            if (countdown != null)
                countdown.setText("Denying in " + seconds + "s");

            if (left > 0L)
                handler.postDelayed(this, 100L);
        }
    };

    private void startCountdown(long timeoutMs) {
        timeoutTotal = Math.max(1L, timeoutMs);
        timeoutAt = SystemClock.elapsedRealtime() + timeoutTotal;
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    private String labelOf(String packageName) {
        if (Str.isEmpty(packageName))
            return "";

        String cached = LABELS.get(packageName);
        if (cached != null)
            return cached;

        String label = packageName;
        try {
            PackageManager manager = getPackageManager();
            label = String.valueOf(manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)));
            LABELS.put(packageName, label);
        } catch (Throwable ignored) { }

        return label;
    }

    private void store(int mode, List<String> packages) {
        if (uid < 0)
            return;

        XPromptStore.setAppModeFor(this, uid, packageName, XAndroidPrompt.scopeKey(group), mode);
        if (packages != null)
            XPromptStore.setAppListFor(this, uid, packageName, XAndroidPrompt.scopeKey(group), packages);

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

        // Slide the card away, then either show the next queued prompt or close the window.
        animateOut(this::next);
    }

    /**
     * Hand the answer to system_server, where the hooked call is parked. The app-list answer travels
     * with it: the card already stored the mode and the picked packages for this uid.
     */
    /**
     * Deny a request that was queued but never shown. Without this, closing the window with prompts
     * still waiting left each of those calls blocked until its own timeout expired.
     */
    private void denyQueued(Intent intent) {
        try {
            final String queuedToken = intent.getStringExtra(XAndroidPrompt.EXTRA_TOKEN);
            if (Str.isEmpty(queuedToken))
                return;

            Log.i(TAG, "Denying a queued prompt as the window closes, Token=" + queuedToken);

            final Bundle payload = new Bundle();
            payload.putString(XAndroidPrompt.EXTRA_MODE, XAndroidPrompt.MODE_ANSWER);
            payload.putString(XAndroidPrompt.EXTRA_TOKEN, queuedToken);
            payload.putString(XAndroidPrompt.EXTRA_PACKAGE, intent.getStringExtra(XAndroidPrompt.EXTRA_PACKAGE));
            payload.putString(XAndroidPrompt.EXTRA_UID, intent.getStringExtra(XAndroidPrompt.EXTRA_UID));
            payload.putBoolean(XAndroidPrompt.EXTRA_ALLOW, false);
            payload.putInt(XAndroidPrompt.RESULT_TIER, XAndroidPrompt.TIER_ONCE);
            payload.putString(XAndroidPrompt.EXTRA_HOOK, intent.getStringExtra(XAndroidPrompt.EXTRA_HOOK));
            payload.putString(XAndroidPrompt.EXTRA_GROUP, intent.getStringExtra(XAndroidPrompt.EXTRA_GROUP));

            new Thread(() -> {
                try {
                    XProxyContent.luaCall(getApplicationContext(), XAndroidPrompt.METHOD, payload);
                } catch (Throwable e) {
                    Log.e(TAG, "Failed to deny a queued prompt, Token=" + queuedToken + " Error=" + e);
                }
            }, "runtime-answer").start();
        } catch (Throwable e) {
            Log.e(TAG, "Failed to build a deny for a queued prompt, Error=" + e);
        }
    }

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
            payload.putInt(XAndroidPrompt.RESULT_APP_MODE, XPromptStore.getAppModeFor(this, uid, packageName, scope));
            payload.putString(XAndroidPrompt.RESULT_APP_LIST, join(XPromptStore.getAppListFor(this, uid, packageName, scope)));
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
        handler.removeCallbacks(tick);
        for (Intent waiting = queued.poll(); waiting != null; waiting = queued.poll())
            denyQueued(waiting);
        if (!resolved) {
            Log.w(TAG, "Prompt destroyed before an answer, treating as deny once, Token=" + token);
            answer(false, XAndroidPrompt.TIER_ONCE);
        }
        super.onDestroy();
    }
}
