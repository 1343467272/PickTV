package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;
import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.node.LocalNodeActions;
import com.fongmi.android.tv.node.LocalNodeProject;
import com.fongmi.android.tv.node.LocalNodeUpdater;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

/** Dialogs for the local Node service manager. */
public final class LocalNodeDialog {
    private static final int ACTION_START_STOP = 0;
    private static final int ACTION_OPEN = 1;
    private static final int ACTION_LOGS = 2;
    private static final int ACTION_UPDATE = 3;
    private static final int ACTION_AUTO_START = 4;
    private static final int ACTION_DELETE = 5;

    private LocalNodeDialog() {
    }

    public static void show(Context context, List<LocalNodeProject> projects, ActivityResultLauncher<Intent> fileLauncher) {
        String[] items = new String[Math.max(1, projects.size())];
        if (projects.isEmpty()) {
            items[0] = context.getString(R.string.local_node_empty);
        } else {
            for (int i = 0; i < projects.size(); i++) items[i] = itemLabel(context, projects.get(i));
        }
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.local_node_title)
                .setItems(items, (dialog, which) -> {
                    if (projects.isEmpty() || which < 0 || which >= projects.size()) return;
                    showProjectActions(context, projects.get(which), fileLauncher);
                })
                .setPositiveButton(R.string.local_node_add, (dialog, which) -> showAddMenu(context, fileLauncher))
                .setNeutralButton(R.string.local_node_sample, (dialog, which) -> LocalNodeActions.addSample(context, fileLauncher))
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    public static void showProjectActions(Context context, LocalNodeProject project, ActivityResultLauncher<Intent> fileLauncher) {
        boolean active = project.getState() == LocalNodeProject.State.RUNNING || project.getState() == LocalNodeProject.State.STARTING;
        List<String> labels = new ArrayList<>();
        List<Integer> codeList = new ArrayList<>();
        labels.add(context.getString(active ? R.string.local_node_stop : R.string.local_node_start));
        codeList.add(ACTION_START_STOP);
        labels.add(context.getString(R.string.local_node_open));
        codeList.add(ACTION_OPEN);
        labels.add(context.getString(R.string.local_node_logs));
        codeList.add(ACTION_LOGS);
        if (project.hasUpdateSource()) {
            labels.add(context.getString(R.string.local_node_update));
            codeList.add(ACTION_UPDATE);
        }
        labels.add(context.getString(project.isAutoStart() ? R.string.local_node_auto_start_off : R.string.local_node_auto_start));
        codeList.add(ACTION_AUTO_START);
        labels.add(context.getString(R.string.local_node_delete));
        codeList.add(ACTION_DELETE);
        int[] codes = new int[codeList.size()];
        for (int i = 0; i < codes.length; i++) codes[i] = codeList.get(i);
        new MaterialAlertDialogBuilder(context)
                .setTitle(project.getName())
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (which < 0 || which >= codes.length) return;
                    switch (codes[which]) {
                        case ACTION_START_STOP:
                            if (active) LocalNodeActions.stop(context, project, fileLauncher);
                            else LocalNodeActions.start(context, project, fileLauncher);
                            break;
                        case ACTION_OPEN:
                            LocalNodeActions.open(context, project);
                            break;
                        case ACTION_LOGS:
                            LocalNodeActions.logs(context, project);
                            break;
                        case ACTION_UPDATE:
                            LocalNodeActions.checkUpdate(context, project, fileLauncher);
                            break;
                        case ACTION_AUTO_START:
                            LocalNodeActions.toggleAutoStart(context, project, fileLauncher);
                            break;
                        case ACTION_DELETE:
                            confirmRemove(context, project, fileLauncher);
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    /** Confirms applying a checked update before the service is restarted. */
    public static void confirmUpdate(Context context, LocalNodeProject project, LocalNodeUpdater.Check check, ActivityResultLauncher<Intent> fileLauncher) {
        String message = check != null && check.isAvailable()
                ? context.getString(R.string.local_node_update_confirm, project.getName(), check.shortCommit())
                : context.getString(R.string.local_node_update_confirm_unknown, project.getName());
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.local_node_update)
                .setMessage(message)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> LocalNodeActions.applyUpdate(context, project, fileLauncher))
                .show();
    }

    /** Lets the user choose between a network URL and a local file. */
    public static void showAddMenu(Context context, ActivityResultLauncher<Intent> fileLauncher) {
        boolean hasFile = fileLauncher != null;
        String[] items = hasFile
                ? new String[]{context.getString(R.string.local_node_add_url), context.getString(R.string.local_node_add_file)}
                : new String[]{context.getString(R.string.local_node_add_url)};
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.local_node_add_title)
                .setItems(items, (dialog, which) -> {
                    if (which == 0) showAdd(context, fileLauncher);
                    else LocalNodeActions.pickLocalFile(fileLauncher);
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    public static void showAdd(Context context, ActivityResultLauncher<Intent> fileLauncher) {
        EditText name = new EditText(context);
        EditText url = new EditText(context);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout form = LocalNodeActions.createForm(context, name, url);
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.local_node_add_title)
                .setView(form)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = url.getText().toString().trim();
            if (value.isEmpty()) {
                Notify.show(R.string.local_node_url_required);
                return;
            }
            dialog.dismiss();
            LocalNodeActions.add(context, name.getText().toString().trim(), value, fileLauncher);
        }));
        dialog.show();
    }

    public static void showLogs(Context context, LocalNodeProject project, String logs) {
        String text = logs == null || logs.trim().isEmpty() ? context.getString(R.string.local_node_log_empty) : logs;
        new MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.local_node_logs_title, project.getName()))
                .setMessage(text)
                .setPositiveButton(R.string.dialog_positive, null)
                .show();
    }

    private static void confirmRemove(Context context, LocalNodeProject project, ActivityResultLauncher<Intent> fileLauncher) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.local_node_delete)
                .setMessage(context.getString(R.string.local_node_delete_confirm, project.getName()))
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> LocalNodeActions.remove(context, project, fileLauncher))
                .show();
    }

    private static String itemLabel(Context context, LocalNodeProject project) {
        String state = stateLabel(context, project.getState());
        String label = project.getPort() > 0
                ? context.getString(R.string.local_node_item, project.getName(), state, project.getPort())
                : context.getString(R.string.local_node_item_no_port, project.getName(), state);
        if (project.isAutoStart()) label = label + " · " + context.getString(R.string.local_node_auto_badge);
        return label;
    }

    private static String stateLabel(Context context, LocalNodeProject.State state) {
        switch (state) {
            case STARTING: return context.getString(R.string.local_node_state_starting);
            case RUNNING: return context.getString(R.string.local_node_state_running);
            case STOPPING: return context.getString(R.string.local_node_state_stopping);
            case FAILED: return context.getString(R.string.local_node_state_failed);
            default: return context.getString(R.string.local_node_state_stopped);
        }
    }
}
