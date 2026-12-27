package eu.faircode.xlua.x.xlua.settings.data;

import android.util.Log;

import eu.faircode.xlua.x.xlua.PacketBase;
import eu.faircode.xlua.x.xlua.database.A_CODE;
import eu.faircode.xlua.x.xlua.database.DatabaseHelpEx;
import eu.faircode.xlua.x.xlua.database.sql.SQLDatabase;

public class SettingsApiUtils {
    private static final String TAG = "XLua.SettingsApiUtils";

    public static final String THEME_DARK = "dark";
    public static final String THEME_LIGHT = "light";

    /**
     * Canonical theme name. Whatever gets stored ("Light", " WHITE ", a stale label) resolves to
     * "light" or "dark" here, because the screens only ever compare against the exact lowercase
     * constant - a mismatched spelling used to fall through to the dark theme, which is what made
     * white mode render black.
     */
    public static String ensureIsTheme(String theme) {
        if (theme != null) {
            String value = theme.trim().toLowerCase(java.util.Locale.ROOT);
            if (THEME_LIGHT.equals(value) || "white".equals(value) || "0".equals(value))
                return THEME_LIGHT;
            if (THEME_DARK.equals(value) || "black".equals(value) || "night".equals(value) || "1".equals(value))
                return THEME_DARK;
        }
        return THEME_DARK;
    }

    public static A_CODE resultToCode(boolean result) {
        return result ? A_CODE.SUCCESS : A_CODE.GENERIC_DB_ERROR_M;
    }

    public static A_CODE ensureRead(SQLDatabase db, SettingPacket packet) {
        A_CODE code = PacketBase.ensurePacket(packet);
        if(code != A_CODE.NONE) {
            Log.e(TAG, "Failed to ensure Setting Packet is valid!");
            return code;
        }

        if(db == null) {
            Log.e(TAG, "Database input for setting action is null! [0x1] ");
            return A_CODE.GENERIC_DB_ERROR_X;
        }

        boolean ret = DatabaseHelpEx.prepareDatabase(db, SettingsApi.DATABASE_TABLE_NAME, SettingPacket.COLUMNS);
        if(!ret) {
            Log.e(TAG, "Failed to Prepare Settings Database / Table! ");
            return A_CODE.GENERIC_DB_ERROR_X;
        }

        return A_CODE.NONE;
    }
}
