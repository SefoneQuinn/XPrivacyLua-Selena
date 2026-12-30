package eu.faircode.xlua.x.ui.dialogs;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import androidx.appcompat.app.AlertDialog;

/**
 * Shared, rounded prompt helper.
 *
 * Every dialog in the app should be created through here so the visual language stays in one place.
 * Two ways in:
 *
 *   1. {@link #builder(Context)} / {@link #rounded(Context)} - a drop-in replacement for
 *      {@code new AlertDialog.Builder(ctx)} that mirrors the fluent API and rounds the window on
 *      {@code show()/create()}. Existing call sites only need the class name swapped.
 *
 *   2. {@link #round(AlertDialog)} - for dialogs that some other class already built, or for the
 *      hand-built ones inside the older dialog classes. Nothing else about the caller changes.
 *
 * The surface itself comes from the theme ({@code ?attr/dialogBackground}, a 24dp rounded shape
 * with a hairline stroke, inset 16dp/8dp), so light and dark stay in step without this class
 * knowing any colours.
 */
public final class XDialog {

    private XDialog() { }

    // ------------------------------------------------------------------ public entry points

    /** Rounded builder, same fluent API as {@link AlertDialog.Builder}. */
    public static Builder builder(Context context) {
        return new Builder(context);
    }

    /** Alias that reads better at call sites: "the rounded prompt". */
    public static Builder rounded(Context context) {
        return new Builder(context);
    }

    /**
     * Apply the shared rounded surface to an already created dialog.
     * Safe to call before or after {@code show()}: if the window does not exist yet the styling is
     * applied on show instead.
     */
    public static AlertDialog round(final AlertDialog dialog) {
        if (dialog == null)
            return null;

        final Context context = dialog.getContext();
        if (dialog.isShowing())
            apply(context, dialog);
        else
            dialog.setOnShowListener(ignored -> apply(context, dialog));

        return dialog;
    }

    /** Style a window directly, for dialogs that are not AppCompat AlertDialogs. */
    public static void roundWindow(Context context, Window window) {
        if (context == null || window == null)
            return;

        Drawable surface = resolve(context, eu.faircode.xlua.R.attr.dialogBackground);
        if (surface != null)
            window.setBackgroundDrawable(surface);

        // keep the rounded card away from the screen edges, and never let it hug the nav bar
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams lp = window.getAttributes();
        lp.dimAmount = 0.45f;
        window.setAttributes(lp);
    }

    private static void apply(Context context, AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window == null)
            return;

        // The rounded surface now comes from the theme itself (?attr/alertDialogTheme ->
        // XplDialogLight / XplDialogDark), so nothing here overrides it - that keeps one source of
        // truth for the shape and stops a light activity from stamping a light card onto a dark
        // dialog (or the other way round, which is what turned prompts black in white mode).
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams lp = window.getAttributes();
        lp.dimAmount = 0.45f;
        window.setAttributes(lp);

        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private static Drawable resolve(Context context, int attr) {
        TypedValue value = new TypedValue();
        if (!context.getTheme().resolveAttribute(attr, value, true))
            return null;
        if (value.resourceId != 0)
            return context.getResources().getDrawable(value.resourceId, context.getTheme());
        return null;
    }

    // ------------------------------------------------------------------ builder wrapper

    /**
     * A thin, compatible wrapper: the methods mirror {@link AlertDialog.Builder}, so migrating a
     * call site is a one-line change, and {@code create()/show()} round the result.
     */
    public static final class Builder {
        private final Context context;
        private final AlertDialog.Builder inner;

        Builder(Context context) {
            this.context = context;
            this.inner = new AlertDialog.Builder(context);
        }

        public Builder setTitle(int title) { inner.setTitle(title); return this; }
        public Builder setTitle(CharSequence title) { inner.setTitle(title); return this; }

        public Builder setMessage(int message) { inner.setMessage(message); return this; }
        public Builder setMessage(CharSequence message) { inner.setMessage(message); return this; }

        public Builder setIcon(int icon) { inner.setIcon(icon); return this; }
        public Builder setIcon(Drawable icon) { inner.setIcon(icon); return this; }

        public Builder setView(View view) { inner.setView(view); return this; }
        public Builder setView(int layout) { inner.setView(layout); return this; }

        public Builder setCancelable(boolean cancelable) { inner.setCancelable(cancelable); return this; }

        public Builder setPositiveButton(int text, DialogInterface.OnClickListener listener) {
            inner.setPositiveButton(text, listener); return this;
        }

        public Builder setPositiveButton(CharSequence text, DialogInterface.OnClickListener listener) {
            inner.setPositiveButton(text, listener); return this;
        }

        public Builder setNegativeButton(int text, DialogInterface.OnClickListener listener) {
            inner.setNegativeButton(text, listener); return this;
        }

        public Builder setNegativeButton(CharSequence text, DialogInterface.OnClickListener listener) {
            inner.setNegativeButton(text, listener); return this;
        }

        public Builder setNeutralButton(int text, DialogInterface.OnClickListener listener) {
            inner.setNeutralButton(text, listener); return this;
        }

        public Builder setNeutralButton(CharSequence text, DialogInterface.OnClickListener listener) {
            inner.setNeutralButton(text, listener); return this;
        }

        public Builder setOnDismissListener(DialogInterface.OnDismissListener listener) {
            inner.setOnDismissListener(listener); return this;
        }

        public Builder setOnCancelListener(DialogInterface.OnCancelListener listener) {
            inner.setOnCancelListener(listener); return this;
        }

        /** Build, rounded. */
        public AlertDialog create() {
            AlertDialog dialog = inner.create();
            return round(dialog);
        }

        /** Show, rounded. */
        public AlertDialog show() {
            AlertDialog dialog = create();
            dialog.show();
            return dialog;
        }

        /** The plain builder, for anything this wrapper does not cover yet. */
        public AlertDialog.Builder generic() {
            return inner;
        }

        public Context context() {
            return context;
        }
    }
}
