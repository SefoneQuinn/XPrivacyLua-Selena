/*
    The Copy code action behind a crash or a network failure notification.

    It is an activity rather than a broadcast receiver for one reason: from Android 10 the clipboard
    belongs to whichever app is in front, and a clipboard write from a background receiver is refused
    silently. So the action opens this, which copies immediately, says so, and gets out of the way -
    no layout, no title, translucent, finishes in the same frame.

    The write happens on window FOCUS, not in onCreate. That was the bug behind "tapping Copy does not
    copy": an activity is not in front the moment it is created, and a setPrimaryClip from a window
    that has no focus is dropped by the platform without throwing - the activity then said "copied"
    and finished, so nothing looked wrong except the empty clipboard. Now the copy is attempted when
    the window reports focus, retried a couple of times in case the first attempt still landed too
    early (a translucent activity over a notification shade), and reported honestly either way.

    The text it copies is the whole report: app, hook, code, detail and the time, which is what makes
    "here is the code" answerable without a screenshot.
 */

package eu.faircode.xlua;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import eu.faircode.xlua.x.Str;

public class XCopyCodeActivity extends Activity {
    private static final String TAG = "XLua.CopyCode";

    /** The whole report, ready to paste. */
    public static final String EXTRA_TEXT = "eu.faircode.xlua.extra.COPY_TEXT";

    /** How long we keep trying before admitting it did not work. */
    private static final long RETRY_MS = 250L;
    private static final int MAX_ATTEMPTS = 6;

    private String text;
    private boolean finishedCopying = false;
    private boolean copied = false;
    private int attempts = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable attempt = new Runnable() {
        @Override
        public void run() {
            if (finishedCopying)
                return;

            attempts++;
            if (copy()) {
                done(true);
                return;
            }

            if (attempts >= MAX_ATTEMPTS) {
                done(false);
                return;
            }

            handler.postDelayed(this, RETRY_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        text = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_TEXT);
        if (Str.isEmpty(text))
            text = "Selena: no report text was attached";

        // A window with nothing in it may never gain focus, and focus is the precondition for the
        // write. One transparent, non-drawing child is enough to make this an ordinary window.
        FrameLayout root = new FrameLayout(this);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setAlpha(0f);
        setContentView(root);

        root.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
            if (hasFocus)
                handler.removeCallbacks(attempt);
            if (hasFocus && !finishedCopying)
                handler.post(attempt);
        });

        // in case focus never arrives (some launchers keep the shade focused), try anyway
        handler.postDelayed(() -> { if (!finishedCopying) handler.post(attempt); }, RETRY_MS * 2);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // the ordinary path: resumed means in front, which is what the clipboard wants
        handler.postDelayed(() -> { if (!finishedCopying) handler.post(attempt); }, RETRY_MS);
    }

    /** @return true when the text is on the clipboard. */
    private boolean copy() {
        if (copied || finishedCopying)
            return copied;

        try {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null)
                throw new IllegalStateException("no clipboard service");

            clipboard.setPrimaryClip(ClipData.newPlainText("Selena hook report", text));

            // Read it back: a refused write is silent, so this is the only honest confirmation.
            ClipData check = clipboard.getPrimaryClip();
            String back = check == null || check.getItemCount() == 0 || check.getItemAt(0) == null
                    ? null : String.valueOf(check.getItemAt(0).coerceToText(this));

            if (back != null && back.contains(text.length() > 40 ? text.substring(0, 40) : text)) {
                copied = true;
                Log.i(TAG, "Report copied, Length=" + text.length());
                return true;
            }

            Log.w(TAG, "Clipboard did not keep the report, Attempt=" + attempts);
            return false;
        } catch (Throwable e) {
            Log.w(TAG, "Failed to copy the report, Attempt=" + attempts + " Error=" + e);
            return false;
        }
    }

    private void done(boolean ok) {
        if (finishedCopying)
            return;

        finishedCopying = true;
        handler.removeCallbacks(attempt);

        try {
            Toast.makeText(this, ok ? getString(R.string.copy_code_copied) : getString(R.string.copy_code_failed),
                    Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) { }

        finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
