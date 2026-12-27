package eu.faircode.xlua.hooks;

import android.content.Context;
import android.util.Log;

import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaClosure;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Prototype;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.jse.CoerceJavaToLua;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import eu.faircode.xlua.api.hook.XLuaHook;
import eu.faircode.xlua.XParam;
import eu.faircode.xlua.x.ui.adapters.hooks.elements.XHook;

public class LuaHookWrapper {
    private static final String TAG = "XL.LuaHookWrapper";

    /** Hooks already reported as unrunnable, so a hot method cannot flood the log. */
    private static final Set<String> WARNED = Collections.synchronizedSet(new HashSet<String>());

    /**
     * A hook whose Lua script is missing or fails to compile has a null Prototype.
     * {@code new LuaClosure(null, globals)} throws a NullPointerException inside luaj
     * (LuaClosure.initupvalue1 reading Prototype.upvalues), and an exception thrown from an
     * Xposed callback is rethrown into the hooked app - which is what crashed the apps
     * calling NetworkInfo.toString(). Report it once and behave as a hook that does nothing.
     */
    private static void warnUnrunnable(XHook hook, String function) {
        String id = hook == null ? "?" : hook.getObjectId();
        if (WARNED.add(id + "#" + function))
            Log.e(TAG, "Lua script for hook [" + id + "] function [" + function
                    + "] is missing or failed to compile; the hook will not run");
    }

    public final Globals globals;
    public final LuaClosure closure;
    public final LuaValue func;
    public final LuaValue[] args;
    public final boolean isMemberOrMethod;

    public LuaHookWrapper(
            Context context,
            XHook hook,
            Map<String, String> settings,
            Map<String, Integer> propSettings,
            Map<String, String> propMaps,
            Prototype compiledScript,
            String function,
            XC_MethodHook.MethodHookParam param,
            Globals globals,
            String key,
            boolean useDefault,
            String packageName) {
        isMemberOrMethod = true;
        this.globals = globals;
        if (compiledScript == null) {
            closure = null;
            func = null;
            args = null;
            warnUnrunnable(hook, function);
            return;
        }
        closure = new LuaClosure(compiledScript, globals);
        closure.call();
        func = globals.get(function);
        args = new LuaValue[]{
                CoerceJavaToLua.coerce(hook),
                CoerceJavaToLua.coerce(new XParam(context, param, settings, propSettings, propMaps, key, useDefault, packageName))
        };
    }

    public LuaHookWrapper(
            Context context,
            XHook hook,
            Map<String, String> settings,
            Map<String, Integer> propSettings,
            Map<String, String> propMaps,
            Prototype compiledScript,
            Field field,
            String key,
            boolean useDefault,
            String packageName) {
        isMemberOrMethod = false;
        globals = XHookUtil.getHookGlobals(context, hook, settings, propSettings, propMaps, key, useDefault, packageName);
        if (compiledScript == null) {
            closure = null;
            func = null;
            args = null;
            warnUnrunnable(hook, "after");
            return;
        }
        closure = new LuaClosure(compiledScript, globals);
        closure.call();
        func = globals.get("after");
        args = new LuaValue[]{
                CoerceJavaToLua.coerce(hook),
                CoerceJavaToLua.coerce(new XParam(context, field, settings, propSettings, propMaps, key, useDefault, packageName))
        };
    }

    public boolean isValid() { return func != null && !func.isnil(); }
    public Varargs invoke() {
        if(!isValid()) return null;
        return func.invoke(args);
    }

    public static LuaHookWrapper createMember(
            Context context,
            XHook hook,
            Map<String, String> settings,
            Map<String, Integer> propSettings,
            Map<String, String> propMaps,
            Prototype compiledScript,
            String function,
            XC_MethodHook.MethodHookParam param,
            Globals globals,
            String key,
            boolean useDefault,
            String packageName) {
        return new LuaHookWrapper(context, hook, settings, propSettings, propMaps, compiledScript, function, param, globals, key, useDefault, packageName);
    }

    public static LuaHookWrapper createField(
            Context context,
            XHook hook,
            Map<String, String> settings,
            Map<String, Integer> propSettings,
            Map<String, String> propMaps, Prototype compiledScript,
            Field field,
            String key,
            boolean useDefault,
            String packageName) {
        return new LuaHookWrapper(context, hook, settings, propSettings, propMaps, compiledScript, field, key, useDefault, packageName);
    }
}
