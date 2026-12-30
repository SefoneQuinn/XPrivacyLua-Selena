package eu.faircode.xlua.x.xlua.hook;

import android.content.Context;

import eu.faircode.xlua.AdapterApp;

public interface IAssignListener {
    /** Told whether the store actually took the assignment. */
    interface Done {
        void done(boolean assigned);
    }

    void setAssigned(Context context, String group, boolean assign);

    /**
     * Assign, and say whether it worked. Runtime Selection hangs off this: its flags may not be
     * written for hooks that were never assigned, and until this existed the flag was written
     * immediately while the assignment was still in flight.
     */
    default void setAssigned(Context context, String group, boolean assign, Done done) {
        setAssigned(context, group, assign);
        if (done != null)
            done.done(true);
    }
   /* void updateAssigned(
            Context context,
            String groupName,
            boolean assign,
            boolean notifyChangeMain,
            AdapterApp.IOnAssignmentFinished onFinish);*/
}
