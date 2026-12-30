/*
    This file is part of XPrivacyLua / Selena.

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
 */

package eu.faircode.xlua.utilities;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.util.Log;
import android.util.TypedValue;
import android.widget.ImageView;

import androidx.annotation.DrawableRes;

import eu.faircode.xlua.R;
import eu.faircode.xlua.x.Str;

/**
 * Group header icons, one per hook group family.
 *
 * The supplied artwork is a single white shape per icon. Rather than shipping a second black set,
 * the drawable is used as a mask and tinted from the theme: textColorPrimary is white in the dark
 * theme and near black in the light one, so every icon flips with the theme and stays legible on
 * both backgrounds. Nothing here needs a per-theme drawable and a new icon only needs one file.
 */
public final class GroupIcons {
    private static final String TAG = "XLua.GroupIcons";

    private static boolean reportedThemeColour = false;

    private GroupIcons() { }

    /** Ordered longest-prefix-first so "Devices" wins over "Device" and "Apps" over "App". */
    private static final String[][] MAP = {
            { "identification", "id." },
            { "devices", "devices" },
            { "device", "device" },
            { "application", "apps", "app." },
            { "network", "intercept", "send", "ad.", "ad_", "log" },
            { "hardware", "hardware" },
            { "spoof", "spoof" },
            { "storage", "storage", "settings", "record" },
            { "usage", "use", "usage" },
            { "test", "test", "determine" },
            { "hide", "hide" },
            { "read", "read" },
            { "get", "get" },
            { "user", "user" },
    };

    private static final int[] DRAWABLES = {
            R.drawable.ic_identification_group,
            R.drawable.ic_devices_group,
            R.drawable.ic_device_group,
            R.drawable.ic_application_group,
            R.drawable.ic_network_group,
            R.drawable.ic_hardware_group,
            R.drawable.ic_spoof_group,
            R.drawable.ic_storage_group,
            R.drawable.ic_usage_group,
            R.drawable.ic_test_group,
            R.drawable.ic_hide_group,
            R.drawable.ic_read_group,
            R.drawable.ic_get_group,
            R.drawable.ic_user_group,
    };

    /**
     * The icon for a hook group. Group names are "Family.Something.Something" or a human title such
     * as "Get applications", so the first segment and then the whole name are both tried.
     */
    @DrawableRes
    public static int iconFor(String groupName) {
        if (Str.isEmpty(groupName))
            return R.drawable.ic_device_group;

        String name = groupName.toLowerCase().trim();
        String first = name;
        int dot = name.indexOf('.');
        if (dot > 0)
            first = name.substring(0, dot);

        for (int i = 0; i < MAP.length; i++) {
            for (String key : MAP[i]) {
                String k = key.endsWith(".") ? key.substring(0, key.length() - 1) : key;
                if (first.equals(k) || first.startsWith(k) || name.startsWith(k + ".") || name.startsWith(k + " "))
                    return DRAWABLES[i];
            }
        }

        // human titles ("Get applications", "Application hook group") - match anywhere in the text
        for (int i = 0; i < MAP.length; i++)
            for (String key : MAP[i]) {
                String k = key.endsWith(".") ? key.substring(0, key.length() - 1) : key;
                if (k.length() > 2 && name.contains(k))
                    return DRAWABLES[i];
            }

        return R.drawable.ic_device_group;
    }

    /**
     * The colour the icons take in the current theme. This is the one place to change if the icons
     * ever need a different treatment: everything else calls apply().
     */
    public static int tint(Context context) {
        if (context == null)
            return Color.WHITE;

        try {
            TypedValue value = new TypedValue();
            if (context.getTheme().resolveAttribute(android.R.attr.textColorPrimary, value, true)) {
                if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT)
                    return value.data;

                if (value.resourceId != 0) {
                    // textColorPrimary is a COLOR or a ColorStateList, never an array. Reading it
                    // with obtainTypedArray() threw Resources$NotFoundException for every icon of
                    // every bind - 666 of the lines in the log report this build is fixing were that
                    // one mistake repeating.
                    android.content.res.ColorStateList list =
                            androidx.core.content.ContextCompat.getColorStateList(context, value.resourceId);
                    if (list != null)
                        return list.getDefaultColor();
                }
            }
        } catch (Throwable e) {
            // Once per session: the fallback below is a perfectly good colour, so a warning per icon
            // per bind only filled the log.
            if (!reportedThemeColour)
                Log.w(TAG, "Failed to resolve the theme text colour, Error=" + e);
            reportedThemeColour = true;
        }

        // the attribute did not resolve: fall back to the mode itself, white shape on dark, black on light
        boolean night = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return night ? Color.WHITE : Color.BLACK;
    }

    /**
     * The rounded container a group bar is drawn on, the way the DPM screen draws its rows.
     *
     * Built here rather than as a drawable resource on purpose: this project switches themes by
     * recreating the activity (AppThemeDark / AppThemeLight), it has no values-night set, and a card
     * that is one flat colour in both themes is the reason the last attempt looked nothing like the
     * reference. One helper, both themes, no second set of files.
     */
    public static void applyCard(android.view.View view) {
        if (view == null)
            return;

        try {
            boolean night = isNight(view.getContext());
            int fill = night ? 0xFF232323 : 0xFFFFFFFF;
            int stroke = night ? 0x26FFFFFF : 0x14000000;

            android.graphics.drawable.GradientDrawable card = new android.graphics.drawable.GradientDrawable();
            card.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            card.setCornerRadius(dp(view.getContext(), 16));
            card.setColor(fill);
            card.setStroke(Math.max(1, (int) dp(view.getContext(), 1)), stroke);
            view.setBackground(card);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to draw the group card, Error=" + e);
        }
    }

    /** dp -> px, so the helper does not need a Context wrapper for one multiplication. */
    private static float dp(Context context, int value) {
        return value * context.getResources().getDisplayMetrics().density;
    }

    private static boolean isNight(Context context) {
        return context != null && (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Sets the icon for a group and tints it for the theme that is active right now. */
    public static void apply(ImageView view, String groupName) {
        if (view == null)
            return;

        try {
            view.setImageResource(iconFor(groupName));
            view.setColorFilter(tint(view.getContext()), PorterDuff.Mode.SRC_IN);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to set the group icon, Group=" + groupName + " Error=" + e);
        }
    }
}
