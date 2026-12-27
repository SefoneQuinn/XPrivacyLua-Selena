package eu.faircode.xlua.x.data.utils;

import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Guarantees that anything handed to a hook for the Android ID settings is a well formed
 * Android ID: exactly 16 hexadecimal characters.
 *
 * Why this exists: the generators are hex by construction, but a value can still reach a
 * hook in the wrong format when the stored setting holds a concrete value that was produced
 * elsewhere (an older build, an imported settings file, a hand edited value). Nothing used
 * to validate it, so whatever was stored was returned verbatim. {@link #ensure(String, String)}
 * is applied on every read of an Android ID setting, so a malformed value can no longer
 * reach a hook.
 *
 * A malformed value is not rejected at random: it is hashed (FNV-1a 64) into 16 hex chars,
 * so it is stable for the lifetime of the value, identical across processes and consistent
 * between every hook that reads it.
 */
public final class AndroidIdFormat {
    private static final String TAG = "XL.AndroidIdFormat";

    public static final int LENGTH = 16;

    /** Legacy M66B name first, then the current XPL-EX name. */
    private static final String[] SETTING_NAMES = {
            "value.android_id",
            "unique.android.id"
    };

    private AndroidIdFormat() { }

    public static boolean isAndroidIdSetting(String name) {
        if (name == null)
            return false;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for (String setting : SETTING_NAMES) {
            if (setting.equals(lower))
                return true;
        }
        return false;
    }

    public static boolean isValid(String value) {
        if (value == null || value.length() != LENGTH)
            return false;
        for (int i = 0; i < LENGTH; i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex)
                return false;
        }
        return true;
    }

    /**
     * @return the value untouched when the setting is not an Android ID setting or the value
     *         is already well formed, otherwise a stable 16 hex character replacement.
     */
    public static String ensure(String settingName, String value) {
        if (value == null || isValid(value) || !isAndroidIdSetting(settingName))
            return value;

        String fixed = derive(value);
        Log.w(TAG, "Android ID setting [" + settingName + "] held a malformed value of "
                + value.length() + " chars, replaced with [" + fixed + "]");
        return fixed;
    }

    /** FNV-1a 64 bit, formatted as 16 lowercase hex characters. */
    public static String derive(String value) {
        long hash = 0xcbf29ce484222325L;
        if (value != null) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            for (byte b : bytes) {
                hash ^= (b & 0xff);
                hash *= 0x100000001b3L;
            }
        }

        // avalanche, so the raw FNV basis never shows up as an id (e.g. for an empty value)
        hash ^= hash >>> 33;
        hash *= 0xff51afd7ed558ccdL;
        hash ^= hash >>> 33;

        return String.format(Locale.ROOT, "%016x", hash);
    }
}
