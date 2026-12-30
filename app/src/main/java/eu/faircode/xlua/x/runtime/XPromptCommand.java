/*
    Runtime Selection - the bridge endpoint.

    Registered next to the other xlua call commands. It is a thin doorway only: everything it does is
    hand the request to XAndroidPrompt, because the class that holds the logic has to stay the only
    place where a decision is made.

    Called over the existing provider call channel, so a hooked app process and the manager share the
    same answer store:
        XProxyContent.luaCall(context, "promptAsk", extras)
 */

package eu.faircode.xlua.x.runtime;

import android.os.Bundle;
import android.util.Log;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.commands.CallCommandHandlerEx;
import eu.faircode.xlua.x.xlua.commands.packet.CallPacket;

public class XPromptCommand extends CallCommandHandlerEx {
    private static final String TAG = LibUtil.generateTag(XPromptCommand.class);

    public XPromptCommand() {
        name = XAndroidPrompt.METHOD;
        requiresPermissionCheck = false;
    }

    @Override
    public Bundle handle(CallPacket commandData) throws Throwable {
        try {
            String mode = commandData.getExtraString(XAndroidPrompt.EXTRA_MODE);
            String packageName = commandData.getExtraString(XAndroidPrompt.EXTRA_PACKAGE);
            String hookId = commandData.getExtraString(XAndroidPrompt.EXTRA_HOOK);
            String group = commandData.getExtraString(XAndroidPrompt.EXTRA_GROUP);

            if (DebugUtil.isDebug())
                Log.d(TAG, Str.fm("Bridge request, Mode=%s Pkg=%s Group=%s Hook=%s",
                        mode, packageName, group, hookId));

            // writes and answers need the whole bundle; state and ask keep the fixed shape
            return XAndroidPrompt.serve(commandData.getContext(), commandData.extras);
        } catch (Throwable e) {
            Log.e(TAG, "Bridge request failed, Error=" + e);
            Bundle reply = new Bundle();
            reply.putBoolean(XAndroidPrompt.RESULT_OK, false);
            return reply;
        }
    }
}
