/*
    One shared circle control, so no activity or adapter has to re-implement the "radio dialog" look.

    It is a plain AppCompatRadioButton underneath, which means:
      - every existing listener still works (CompoundButton.OnCheckedChangeListener),
      - it still behaves like a radio inside a RadioGroup,
      - and it drops into a layout with no attributes needed:
            <eu.faircode.xlua.ui.widgets.XRadioView
                android:id="@+id/cbSomething"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content" />

    What it adds on top of a stock radio button:
      watch(l) / setCheckedQuietly(b)   update the circle from code without firing the listener.
                                        That is what every adapter needs on bind, and doing it by
                                        hand (detach listener, set, re-attach) is where the row
                                        recycling bugs come from.
      applyState(checked, accent)       quiet set + accent/grey tint in one call.
      setMomentary(true)                act, then clear. For one-shot actions that must not leave a
                                        state behind.
      setTintAccent() / setTintGrey()   the two tints used across the list rows.
 */

package eu.faircode.xlua.x.ui.widgets;

import android.content.Context;
import android.content.res.ColorStateList;
import android.widget.CompoundButton;
import android.util.AttributeSet;
import android.util.Log;

import androidx.appcompat.widget.AppCompatRadioButton;

import eu.faircode.xlua.R;
import eu.faircode.xlua.x.xlua.LibUtil;

public class XRadioView extends AppCompatRadioButton {
    private static final String TAG = LibUtil.generateTag(XRadioView.class);

    private CompoundButton.OnCheckedChangeListener external;
    private boolean quiet = false;
    private boolean momentary = false;

    public XRadioView(Context context) {
        super(context);
        init();
    }

    public XRadioView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public XRadioView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        // Nothing here touches the text. The bare circles in the rows simply set none, but Force stop
        // and anything else that carries a label must keep it - clearing it here made that label
        // disappear from the row.
        setGravity(android.view.Gravity.CENTER_VERTICAL);
        setTintGrey();

        // A circle that carries a label also gets a colour taken from the theme, so the label can
        // never be drawn in the colour of the surface underneath it. Only where there is a label:
        // the bare circles are left exactly as they were.
        if (getText() != null && getText().length() > 0)
            applyLabelColor();
    }

    private void applyLabelColor() {
        try {
            android.content.res.TypedArray themed = getContext().obtainStyledAttributes(
                    new int[] { android.R.attr.textColorPrimary });
            ColorStateList list = themed.getColorStateList(0);
            themed.recycle();

            if (list != null)
                setTextColor(list);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to apply the label colour, Error=" + e);
        }
    }

    // ------------------------------------------------------------------ listener plumbing

    /**
     * Register the listener that should run only for real taps. Same signature as the framework one,
     * so existing code compiles unchanged - it just gains setCheckedQuietly().
     */
    @Override
    public void setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener listener) {
        this.external = listener;
        super.setOnCheckedChangeListener(listener == null ? null : (CompoundButton button, boolean checked) -> {
            if (quiet || external == null)
                return;

            if (momentary && checked)
                post(() -> setCheckedQuietly(false));

            external.onCheckedChanged(button, checked);
        });
    }

    /** Alias that reads better in adapters. */
    public void watch(CompoundButton.OnCheckedChangeListener listener) { setOnCheckedChangeListener(listener); }

    /** Adapter mirror of watch(). */
    public void unwatch() { setOnCheckedChangeListener(null); }

    /** Update the circle from code; the listener stays silent. */
    public void setCheckedQuietly(boolean checked) {
        quiet = true;
        try {
            setChecked(checked);
        } finally {
            quiet = false;
        }
    }

    /** Quiet set plus the tint that belongs to it, so callers cannot forget one of the two. */
    public void applyState(boolean checked, boolean accent) {
        setCheckedQuietly(checked);
        if (accent)
            setTintAccent();
        else
            setTintGrey();
    }

    /**
     * RadioButton.toggle() refuses to uncheck itself, because a radio inside a RadioGroup is meant to
     * be one-way. A free-standing circle in a list row is not: tapping it again has to clear it, or a
     * setting can never be taken back. RadioGroup still works, it just sets and clears through
     * setChecked(), which this does not touch.
     */
    @Override
    public void toggle() {
        setChecked(!isChecked());
    }

    // ------------------------------------------------------------------ look

    /** Act, then clear: for one-shot actions that must not leave a state behind. */
    public void setMomentary(boolean momentary) { this.momentary = momentary; }
    public boolean isMomentary() { return momentary; }

    public void setTintAccent() { setCircleTintColor(themeOn(getContext())); }
    public void setTintGrey() { setCircleTint(android.R.color.darker_gray); }

    /**
     * The colour a CHECKED circle takes, resolved from the theme the way the platform resolves it
     * for its own controls, instead of a colour picked in this class.
     *
     * Order: the theme's colorDotOn (the app decides it, see attrs.xml), then
     * colorControlActivated (what a native radio/checkbox uses when it is on), then the appcompat
     * colorAccent, then the framework colorAccent, then the app's own accent as a last resort. Gray is not an option here - gray already means "on, but not all of them" on the rows
     * and on the strips, so the two states can never be confused.
     */
    public static int themeOn(Context context) {
        if (context == null)
            return 0xFF5FA8D3;

        int[] attrs = new int[] {
                // the app's own "checked circle" colour first, set per theme in styles.xml - this is
                // the one place a dot's colour is decided, so the circles follow the theme instead of
                // whatever colourControlActivated happens to resolve to (which was the accent, a
                // light blue, in every theme - the "still static blue" report)
                R.attr.colorDotOn,
                android.R.attr.colorControlActivated,
                R.attr.colorAccent,
                android.R.attr.colorAccent };

        for (int attr : attrs) {
            try {
                android.util.TypedValue value = new android.util.TypedValue();
                if (!context.getTheme().resolveAttribute(attr, value, true))
                    continue;

                if (value.type >= android.util.TypedValue.TYPE_FIRST_COLOR_INT
                        && value.type <= android.util.TypedValue.TYPE_LAST_COLOR_INT)
                    return value.data;

                if (value.resourceId != 0)
                    return context.getResources().getColor(value.resourceId, context.getTheme());
            } catch (Throwable e) {
                Log.w(TAG, "Failed to resolve the theme colour for attr " + attr + ", Error=" + e);
            }
        }

        try {
            return context.getResources().getColor(R.color.colorAccent, context.getTheme());
        } catch (Throwable e) {
            return 0xFF5FA8D3;
        }
    }

    private void setCircleTint(int colorRes) {
        try {
            setCircleTintColor(getResources().getColor(colorRes, null));
        } catch (Throwable e) {
            Log.w(TAG, "Failed to tint the circle, Error=" + e);
        }
    }

    private void setCircleTintColor(int color) {
        try {
            setButtonTintList(ColorStateList.valueOf(color));
        } catch (Throwable e) {
            Log.w(TAG, "Failed to tint the circle, Error=" + e);
        }
    }
}
