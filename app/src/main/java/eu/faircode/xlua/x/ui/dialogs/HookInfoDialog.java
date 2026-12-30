/*
    The description behind the little "i" on a hook group row.

    Two things live here, and they are deliberately separate:

      getMessage(context, groupOrTitle)   turns a hook group into its description string. The
                                          descriptions are the description_hook_group_<name>
                                          resources (name = the group id lower cased, dots and
                                          anything else that is not a letter or a digit turned
                                          into "_": Hardware.Spoof.DRM -> hardware_spoof_drm).
                                          It accepts the pretty title as well, because the caller
                                          used to pass getCleanTitle() and that silently looked up
                                          a resource that could never exist.

      create()...show(manager, tag)       the dialog itself, a DialogFragment so it survives a
                                          rotation and is dismissed with the activity.

    Why this is not a stub any more: the class in the tree was a compile-only stand-in whose
    getMessage() returned null for everything, so tapping the "i" did nothing at all - no dialog,
    no message, nothing in the log. That is the bug this file fixes.
 */

package eu.faircode.xlua.x.ui.dialogs;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;

import eu.faircode.xlua.R;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.xlua.LibUtil;

public class HookInfoDialog extends DialogFragment {
    private static final String TAG = LibUtil.generateTag(HookInfoDialog.class);

    private static final String ARG_NAME = "hookGroupName";
    private static final String ARG_MESSAGE = "hookGroupMessage";

    private static final String PREFIX = "description_hook_group_";

    public static HookInfoDialog create() {
        HookInfoDialog dialog = new HookInfoDialog();
        dialog.setArguments(new Bundle());
        return dialog;
    }

    public HookInfoDialog setHookGroupName(String name) {
        arguments().putString(ARG_NAME, name);
        return this;
    }

    public HookInfoDialog setHookGroupMessage(String message) {
        arguments().putString(ARG_MESSAGE, message);
        return this;
    }

    private Bundle arguments() {
        Bundle args = getArguments();
        if (args == null) {
            args = new Bundle();
            setArguments(args);
        }
        return args;
    }

    @Override
    public void show(@NonNull FragmentManager manager, @Nullable String tag) {
        // A second tap while the sheet is up would otherwise throw IllegalStateException.
        if (isAdded())
            return;

        try {
            super.show(manager, tag);
        } catch (IllegalStateException e) {
            Log.w(TAG, "Failed to show the hook info dialog, Error=" + e);
        }
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        Context context = requireContext();
        Bundle args = getArguments();

        String name = args == null ? null : args.getString(ARG_NAME);
        String message = args == null ? null : args.getString(ARG_MESSAGE);
        if (Str.isEmpty(message))
            message = context.getString(R.string.hook_info_no_description);

        // The descriptions are long paragraphs, so the body scrolls instead of pushing the buttons
        // off the screen on a small display. Same text size and leading as a stock dialog message.
        TextView body = new TextView(context);
        body.setText(message);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        body.setLineSpacing(0, 1.15f);
        body.setPadding(dp(context, 24), dp(context, 8), dp(context, 24), dp(context, 4));
        body.setGravity(Gravity.START);
        body.setMovementMethod(new ScrollingMovementMethod());

        return XDialog.builder(context)
                .setTitle(Str.isEmpty(name) ? context.getString(R.string.title_hook_info) : name)
                .setView(body)
                .setPositiveButton(android.R.string.ok, null)
                .create();
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** The description of a hook group, or null when nobody has written one. */
    public static String getMessage(Context context, String groupOrTitle) {
        if (context == null || Str.isEmpty(groupOrTitle))
            return null;

        try {
            int id = context.getResources().getIdentifier(
                    PREFIX + key(groupOrTitle), "string", context.getPackageName());

            if (id <= 0)
                return null;

            String message = context.getResources().getString(id);
            return Str.isEmpty(message) ? null : message.trim();
        } catch (Throwable e) {
            Log.w(TAG, "Failed to resolve a description for " + groupOrTitle + ", Error=" + e);
            return null;
        }
    }

    /**
     * Hardware.Spoof.DRM -> hardware_spoof_drm, "Hardware Spoof DRM" -> hardware_spoof_drm. Letters
     * and digits stay, everything else becomes one underscore.
     */
    static String key(String name) {
        if (name == null)
            return "";

        String lowered = name.trim().toLowerCase();
        StringBuilder key = new StringBuilder(lowered.length());
        boolean lastUnderscore = false;
        for (int i = 0; i < lowered.length(); i++) {
            char c = lowered.charAt(i);
            boolean keep = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (keep) {
                key.append(c);
                lastUnderscore = false;
            } else if (!lastUnderscore) {
                key.append('_');
                lastUnderscore = true;
            }
        }

        while (key.length() > 0 && key.charAt(key.length() - 1) == '_')
            key.setLength(key.length() - 1);

        return key.toString();
    }

    /** Kept for the AlertDialog import to stay honest if a caller ever builds one by hand. */
    @SuppressWarnings("unused")
    private static AlertDialog rounded(Context context, String title, String message) {
        return XDialog.builder(context).setTitle(title).setMessage(message)
                .setPositiveButton(android.R.string.ok, null).create();
    }
}
