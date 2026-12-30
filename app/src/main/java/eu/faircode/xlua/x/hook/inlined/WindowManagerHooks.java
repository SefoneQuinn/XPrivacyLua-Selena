/*
    Overlay restriction - the executor.

    A definition in assets/overlay/hooks.json declares what the user can toggle; this class is what
    actually enforces it. It lives in the inlined lane (next to HashMapHooks and UpTimeHooks) because the
    work needs three things Lua cannot do here:

      * a typed cast of the second argument to WindowManager.LayoutParams and a read of its "type"
      * a decision on an int constant (TYPE_SYSTEM_ALERT / TYPE_SYSTEM_OVERLAY / TYPE_APPLICATION_OVERLAY)
      * blocking a void method: MethodHookParam.setResult(null) sets returnEarly directly, while the Lua
        path goes through XParam.setResult, which drops a null result for a primitive return type - and
        void is a primitive. Any definition that declared "returnType": "void" would silently do nothing.

    Ported from M66B's XPrivacy XWindowManager (restriction cOverlay), with two deliberate changes:

      * TYPE_APPLICATION_OVERLAY (2038) is included. It arrived with Android 8 and it is the type every
        current overlay app actually uses; the original only knew the two pre-O constants.
      * TYPE_PHONE (2002) and TYPE_PRIORITY_PHONE (2007) are included as well. They are what pre-O
        overlay apps - chat heads especially - actually used, and an app targeting below 26 can still use
        them on Android 8 to 10. Without them the restriction is complete on a modern device and porous
        on an old one, which is not the same feature.
      * removeView and updateViewLayout are not gated on "was addView restricted". Here the unit is the
        per-hook assignment, not a shared restriction flag, and neither method creates a window. What
        updateViewLayout does do is retype one, so it is blocked when the *new* type is an overlay -
        otherwise an app could add an ordinary window and retype it afterwards.

    A normal window (TYPE_APPLICATION, TYPE_BASE_APPLICATION, a dialog, a popup) is never touched:
    blocking those would break the app's own UI, which is not what this restriction means.
*/

package eu.faircode.xlua.x.hook.inlined;

import android.util.Log;
import android.view.View;
import android.view.WindowManager;

import java.lang.reflect.Member;
import java.util.Arrays;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.TypeMap;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHook;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.hook.PackageHookContext;

public class WindowManagerHooks {
    private static final String TAG = LibUtil.generateTag(WindowManagerHooks.class);

    /** Object ids of the definitions in assets/overlay/hooks.json: collection "PrivacyEx" + "." + name. */
    private static final List<String> IDS = Arrays.asList(
            "PrivacyEx.Overlay/WindowManagerImpl/addView",
            "PrivacyEx.Overlay/WindowManagerImpl/removeView",
            "PrivacyEx.Overlay/WindowManagerImpl/updateViewLayout");

    private static final String CLASS = "android.view.WindowManagerImpl";

    private static final TypeMap TYPE_MAP = TypeMap.create()
            .add(CLASS, "addView", "removeView", "updateViewLayout");

    @SuppressWarnings("deprecation")
    private static boolean isOverlay(int type) {
        return type == WindowManager.LayoutParams.TYPE_PHONE                // 2002, pre-O chat heads
                || type == WindowManager.LayoutParams.TYPE_SYSTEM_ALERT     // 2003, pre-O
                || type == WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY   // 2006, pre-O
                || type == WindowManager.LayoutParams.TYPE_PRIORITY_PHONE   // 2007, pre-O
                || type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY; // 2038, O and later
    }

    // Qualified on purpose: this is a static helper of the outer class, so unlike the hook body below
    // it does not inherit the nested MethodHookParam name from XC_MethodHook.
    private static WindowManager.LayoutParams params(XC_MethodHook.MethodHookParam param) {
        if (param.args == null || param.args.length < 2)
            return null;

        Object candidate = param.args[1];
        return candidate instanceof WindowManager.LayoutParams ? (WindowManager.LayoutParams) candidate : null;
    }

    public static boolean attach(XHook hook, Member member, PackageHookContext app) {
        if (hook == null || member == null)
            return false;

        try {
            if (!TYPE_MAP.hasDefinition(hook))
                return false;

            final String id = hook.getObjectId();
            if (Str.isEmpty(id) || !IDS.contains(id))
                return false;

            if (DebugUtil.isDebug())
                Log.d(TAG, "Deploying [" + id + "] as a fast inlined Java hook, ignoring the Lua script");

            XposedBridge.hookMethod(member, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        String name = param.method == null ? null : param.method.getName();
                        WindowManager.LayoutParams lp = params(param);
                        if (lp == null)
                            return;

                        // removeView never creates or retypes a window: leave it alone
                        if ("addView".equals(name) || "updateViewLayout".equals(name)) {
                            if (!isOverlay(lp.type))
                                return;

                            View view = param.args[0] instanceof View ? (View) param.args[0] : null;
                            if (DebugUtil.isDebug())
                                Log.i(TAG, Str.fm("Overlay blocked, Method=%s Type=%s Pkg=%s View=%s",
                                        name, lp.type, app == null ? "?" : app.packageName, view));

                            param.setResult(null);
                        }
                    } catch (Throwable e) {
                        Log.w(TAG, "Failed to inspect a window: " + e);
                    }
                }
            });

            return true;
        } catch (Throwable e) {
            Log.e(TAG, "Failed to deploy the overlay hook: " + e);
            return false;
        }
    }
}
