package eu.faircode.xlua.x.ui.dialogs;


import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDialogFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

import eu.faircode.xlua.DebugUtil;
import eu.faircode.xlua.R;
import eu.faircode.xlua.api.hook.XLuaHook;
import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.data.utils.ListUtil;
import eu.faircode.xlua.x.data.utils.random.RandomGenerator;
import eu.faircode.xlua.x.ui.adapters.LogAdapter;
import eu.faircode.xlua.x.ui.core.UserClientAppContext;
import eu.faircode.xlua.x.xlua.LibUtil;
import eu.faircode.xlua.x.xlua.commands.query.GetAssignedHooksExCommand;
import eu.faircode.xlua.x.xlua.commands.query.GetAssignmentsCommand;
import eu.faircode.xlua.x.xlua.hook.AssignmentPacket;
import eu.faircode.xlua.x.xlua.log.LogPacket;

public class LogDialog extends AppCompatDialogFragment {
    private static final String TAG = LibUtil.generateTag(LogDialog.class);

    public static LogDialog create() { return new LogDialog(); }

    //public static LogDialog create(Context context) { return new LogDialog(context); }

    private String currentSearchQuery = ""; // To maintain search state


    public static final String SPECIAL_PREFIX  = "Setting:";

    /** What a row is: it decides the type column and the copy crash log selection. */
    private static final int TYPE_INSTALL = 0;
    private static final int TYPE_USAGE = 1;
    private static final int TYPE_CRASH = 2;

    private static final int FILTER_ALL = 0;
    private static final int FILTER_CRASH = 1;
    private static final int FILTER_USAGE = 2;
    private static final int FILTER_INSTALL = 3;

    private int filter = FILTER_ALL;

    /** The packets the list was built from, kept so a crash can be copied with its full text. */
    private final List<AssignmentPacket> assignments = new ArrayList<>();
    private Context context;
    private RecyclerView rvLogs;
    private EditText etSearchLogs;
    private CheckBox cbNewToOld, cbShowInstalled;
    private Spinner spLogType;
    private LogAdapter logAdapter;
    private final List<LogPacket> logs = new ArrayList<>();

    private UserClientAppContext app;
    public LogDialog setApp(UserClientAppContext app) {
        this.app = app;
        return this;
    }

    private boolean initialShowInstalled = true;

    public LogDialog setShowInstalled(boolean showInstalled) {
        this.initialShowInstalled = showInstalled;
        return this;
    }


    public LogDialog refresh(Context context) {
        // refresh() runs from the caller, BEFORE the dialog is shown, so this fragment is not
        // attached yet: getString() throws "Fragment LogDialog not attached to a context" and the
        // Logs button crashed the screen. Everything here has to come from the given context.
        if (context == null)
            context = getContext();

        if (this.context == null)
            this.context = context;

        if (context == null || app == null)
            return this;

        List<AssignmentPacket> assignments = GetAssignmentsCommand.get(context, true, app.appUid, app.appPackageName, 3);
        if(DebugUtil.isDebug())
            Log.d(TAG, "Got Assignments=" + ListUtil.size(assignments));

        this.logs.clear();
        this.assignments.clear();
        if(ListUtil.isValid(assignments)) {
            this.assignments.addAll(assignments);
            for(AssignmentPacket packet : assignments) {
                if(!Str.isEmpty(packet.getHookId())) {
                    LogPacket log = new LogPacket();

                    log.category = packet.getHookId();
                    if(!Str.isEmpty(log.category))
                        if(log.category.startsWith(SPECIAL_PREFIX) && log.category.length() > SPECIAL_PREFIX.length())
                            log.category = log.category.substring(SPECIAL_PREFIX.length());

                    // A row that has an exception is a crash, whatever else it carries: the hook threw
                    // while handling that call, and the exception is the only part worth reading.
                    if (!Str.isEmpty(packet.exception)) {
                        log.message = Str.combineEx(context.getString(R.string.log_crash_header), "\n\n", packet.exception);
                        log.type = TYPE_CRASH;
                    } else if (Str.isEmpty(packet.oldValue) && Str.isEmpty(packet.newValue)) {
                        log.message = context.getString(R.string.log_type_install);
                        log.type = TYPE_INSTALL;
                    } else {
                        log.message = Str.combineEx("New:\n", packet.newValue, "\n\nOld:\n", packet.oldValue);
                        log.type = TYPE_USAGE;
                    }
                    log.time = packet.used;
                    if(DebugUtil.isDebug())
                        Log.d(TAG, "Log Hook Id=" + packet.hook + " Data=" + Str.toStringOrNull(packet));

                    this.logs.add(log);
                }
            }
        }

        if(DebugUtil.isDebug())
            Log.d(TAG, "Total Logs in the Dialog=" + this.logs.size() + " From Command=" + ListUtil.size(assignments));

        return this;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        // the field is set in onAttach and by refresh(); neither has to have happened first, and a
        // null here is an NPE inside AlertDialog.Builder, so resolve the context once, safely
        Context context = this.context != null ? this.context : getContext();
        if (context == null)
            context = requireContext();

        this.context = context;

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        LayoutInflater inflater = LayoutInflater.from(context);
        View view = inflater.inflate(R.layout.log_dialog, null);

        initializeUI(view);
        setupRecyclerView();
        setupSearchFunctionality();

        // Apply initial filtering based on initialShowInstalled
        cbShowInstalled.setChecked(initialShowInstalled);
        filterLogs(Str.EMPTY);

        builder.setView(view)
                .setTitle(getString(R.string.title_logs))
                .setNeutralButton(getString(R.string.button_copy_crash_log), null)
                .setNegativeButton(getString(R.string.option_close), (dialog, which) -> dismiss());

        // A neutral button dismisses the dialog by itself, which is the opposite of what a button that
        // copies something should do: the click is taken over here so the list stays open.
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(shown -> {
            try {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> copyCrashLog());
            } catch (Throwable e) {
                Log.w(TAG, "Failed to attach the copy crash log button, Error=" + e);
            }
        });

        return dialog;
    }

    private void initializeUI(View view) {
        etSearchLogs = view.findViewById(R.id.etSearchLogs);
        cbNewToOld = view.findViewById(R.id.cbNewToOld);
        cbShowInstalled = view.findViewById(R.id.cbShowInstalled); // Add this line
        spLogType = view.findViewById(R.id.spLogType);
        rvLogs = view.findViewById(R.id.rvLogs);


        // Set initial state and filter
        //cbShowInstalled.setChecked(initialShowInstalled);

        // The type spinner used to carry three labels and no listener, so picking one did nothing.
        final String[] types = new String[]{
                getString(R.string.log_type_all),
                getString(R.string.log_type_crash),
                getString(R.string.log_type_usage),
                getString(R.string.log_type_install)};
        spLogType.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, types));
        spLogType.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                filter = position;
                if (logAdapter != null)
                    filterLogs(currentSearchQuery);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });

        // Setup checkbox listener for sorting
        cbNewToOld.setOnCheckedChangeListener((buttonView, isChecked) -> sortLogsByDate(isChecked));
        cbShowInstalled.setOnCheckedChangeListener((buttonView, isChecked) -> filterLogs(currentSearchQuery));
        //filterLogs(Str.EMPTY);
    }

    private void setupRecyclerView() {
        LinearLayoutManager layoutManager = new LinearLayoutManager(context);
        rvLogs.setLayoutManager(layoutManager);

        // Create adapter with filtered list based on initialShowInstalled
        List<LogPacket> filteredLogs = new ArrayList<>();
        for (LogPacket log : logs) {
            if (initialShowInstalled || log.type != TYPE_INSTALL) {
                filteredLogs.add(log);
            }
        }

        logAdapter = new LogAdapter(context, filteredLogs, app);
        rvLogs.setAdapter(logAdapter);
    }

    private void setupSearchFunctionality() {
        etSearchLogs.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // No action needed
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // No action needed
            }

            @Override
            public void afterTextChanged(Editable s) {
                filterLogs(s.toString());
            }
        });
    }

    private void filterLogs(String query) {
        currentSearchQuery = query;
        List<LogPacket> filteredLogs = new ArrayList<>();
        boolean showInstalled = cbShowInstalled.isChecked();
        String needle = query == null ? Str.EMPTY : query.toLowerCase();

        for (LogPacket log : logs) {
            String message = log.message == null ? Str.EMPTY : log.message;
            String category = log.category == null ? Str.EMPTY : log.category;

            boolean matchesSearch = needle.isEmpty() ||
                    message.toLowerCase().contains(needle) ||
                    category.toLowerCase().contains(needle);
            boolean matchesInstalledFilter = showInstalled || log.type != TYPE_INSTALL;
            boolean matchesType = matchesType(log.type);

            if (matchesSearch && matchesInstalledFilter && matchesType) {
                filteredLogs.add(log);
            }
        }

        logAdapter = new LogAdapter(context, filteredLogs, app);
        rvLogs.setAdapter(logAdapter);
    }

    private boolean matchesType(long type) {
        switch (filter) {
            case FILTER_CRASH:
                return type == TYPE_CRASH;
            case FILTER_USAGE:
                return type == TYPE_USAGE;
            case FILTER_INSTALL:
                return type == TYPE_INSTALL;
            default:
                return true;
        }
    }

    /**
     * Copy crash log - the crash rows of this app as plain text, so the cause can be pasted somewhere
     * it can actually be read. The exception is the point: "Crash" on its own never told anyone which
     * hook threw or why.
     */
    private void copyCrashLog() {
        try {
            List<AssignmentPacket> crashes = crashes();

            if (crashes.isEmpty()) {
                Toast.makeText(context, R.string.msg_crash_log_empty, Toast.LENGTH_LONG).show();
                return;
            }

            StringBuilder sb = new StringBuilder();
            sb.append(getString(R.string.app_name)).append(" crash log");
            if (app != null)
                sb.append(" - ").append(app.appPackageName)
                        .append(" (uid ").append(app.appUid).append(")");
            sb.append("\n").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
            sb.append("\n");

            for (AssignmentPacket crash : crashes) {
                sb.append("\n---- ").append(Str.toStringOrNull(crash.getHookId()));
                if (crash.used > 0)
                    sb.append("  |  ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(crash.used)));
                sb.append("\n");
                sb.append(crash.exception).append("\n");
            }

            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null)
                return;

            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.title_crash_log), sb.toString()));
            Toast.makeText(context, getString(R.string.msg_crash_log_copied, crashes.size()), Toast.LENGTH_LONG).show();

            if (DebugUtil.isDebug())
                Log.d(TAG, "Copied crash log, entries=" + crashes.size() + " app=" + (app == null ? null : app.appPackageName));
        } catch (Throwable e) {
            Log.e(TAG, "Failed to copy the crash log, Error=" + e);
            Toast.makeText(context, R.string.msg_crash_log_empty, Toast.LENGTH_LONG).show();
        }
    }

    /** The rows that carry an exception, newest first. */
    private List<AssignmentPacket> crashes() {
        List<AssignmentPacket> crashes = new ArrayList<>();
        for (AssignmentPacket packet : assignments) {
            if (packet != null && !Str.isEmpty(packet.exception) && isThisApp(packet))
                crashes.add(packet);
        }

        // The list the rows were built from only covers what was asked for; when nothing there has an
        // exception text, ask the database once more - the dump reads every column, so a crash that
        // was stored cannot hide behind a narrower projection.
        if (crashes.isEmpty()) {
            try {
                for (AssignmentPacket packet : GetAssignmentsCommand.dump(context, true)) {
                    if (packet != null && !Str.isEmpty(packet.exception) && isThisApp(packet))
                        crashes.add(packet);
                }
            } catch (Throwable e) {
                Log.w(TAG, "Failed to dump the assignments for the crash log, Error=" + e);
            }
        }

        Collections.sort(crashes, new Comparator<AssignmentPacket>() {
            @Override
            public int compare(AssignmentPacket a, AssignmentPacket b) {
                return Long.compare(b.used, a.used);
            }
        });

        return crashes;
    }

    private boolean isThisApp(AssignmentPacket packet) {
        if (app == null)
            return true;

        if (!Str.isEmpty(app.appPackageName) && !Str.isEmpty(packet.getCategory()))
            return app.appPackageName.equalsIgnoreCase(packet.getCategory());

        return packet.getUid() == app.appUid;
    }

    private void sortLogsByDate(boolean newestToOldest) {
        if (newestToOldest) {
            Collections.sort(logs, new Comparator<LogPacket>() {
                @Override
                public int compare(LogPacket log1, LogPacket log2) {
                    return Long.compare(log2.time, log1.time);
                }
            });
        } else {
            Collections.sort(logs, new Comparator<LogPacket>() {
                @Override
                public int compare(LogPacket log1, LogPacket log2) {
                    return Long.compare(log1.time, log2.time);
                }
            });
        }
        logAdapter.notifyDataSetChanged();
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        this.context = context;
    }
}
