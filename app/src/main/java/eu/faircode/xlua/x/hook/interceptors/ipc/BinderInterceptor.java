package eu.faircode.xlua.x.hook.interceptors.ipc;

import android.util.Log;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.XParam;
import eu.faircode.xlua.utilities.ParcelUtil;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.hook.interceptors.ipc.bases.IBinderInterceptor;
import eu.faircode.xlua.x.hook.interceptors.ipc.holders.InterfaceBinderData;
import eu.faircode.xlua.x.runtime.RuntimeUtils;
import eu.faircode.xlua.x.xlua.LibUtil;

public class BinderInterceptor {
    private static final String TAG = LibUtil.generateTag(BinderInterceptor.class);

    //android.adservices.appsetid.AppSetId;
    //com.google.android.gms.appset.service.AppSetIdProviderService
    //com.google.android.gms.appset.internal.IAppSetService
    //com.google.android.gms.appset.internal.IAppSetIdCallback
    //com.google.android.gms.appset.service.START
    //com.google.android.gms.appset.internal.IAppSetIdCallback
    //com.google.android.gms.appset.internal.IAppSetService

    public static boolean intercept(XParam param, boolean getResult) {
        //data.enforceInterface(this.getInterfaceDescriptor());
        InterfaceBinderData helper = InterfaceBinderData.create(param, getResult);
        if(!helper.hasInterfaceName()) {
            if(DebugUtil.isDebug())
                Log.w(TAG, "Interface Name is NULL for IPC Call Returning...");

            return false;
        }

        if(!getResult) {
            if(!helper.hasData()) {
                if(DebugUtil.isDebug())
                    Log.d(TAG, "Empty data parcel, nothing to rewrite: Size=" + helper.getDataSize() + " Name=" + helper.interfaceName);
                return false;
            }

            if(!InterfacesGlobal.APPSET_INTERFACE.equalsIgnoreCase(helper.interfaceName)) {
                Log.w(TAG, "Black Listed Interface for an Before Hook: " + helper.interfaceName);
                return false;
            }
        } else {
            if(InterfacesGlobal.APPSET_INTERFACE.equalsIgnoreCase(helper.interfaceName)) {
                Log.w(TAG, "Black Listed Interface for an After Hook: " + helper.interfaceName);
                return false;
            }

            // A void IPC reply is 4 bytes and a small one is 8: that is a normal, successfully written
            // reply with nothing in it to rewrite, not a fault. Logging it at W made every process that
            // touches IContentProvider or IPackageManager print a warning per call - 89 + 31 of them in
            // one 3-minute capture - for the app behaving exactly as intended.
            if(!helper.hasReply()) {
                if(DebugUtil.isDebug())
                    Log.d(TAG, "Empty reply parcel, nothing to rewrite: Size=" + helper.getReplySize() + " Name=" + helper.interfaceName);
                return false;
            }
        }

        //
        if(DebugUtil.isDebug())
            Log.d(TAG, "Checking Interface IPC Call => " + helper.interfaceName);

        for(IBinderInterceptor i : InterfacesGlobal.INTERCEPTORS) {
            if(helper.isInterfaceName(i.getInterfaceName())) {
                if(DebugUtil.isDebug())
                    Log.d(TAG, "Found Interface => " + i.getInterfaceName());

                return i.intercept(param, helper);
            }
        }

        return false;
    }
}
