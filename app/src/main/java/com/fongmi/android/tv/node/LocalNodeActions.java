package com.fongmi.android.tv.node;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.ui.dialog.LocalNodeDialog;
import com.fongmi.android.tv.ui.dialog.NodeWebsiteDialog;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Task;

import java.util.List;

/**
 * Entry points for the local Node service feature. All runtime work happens on
 * {@link Task} workers; dialogs are always shown back on the main thread.
 *
 * <p>Local file import needs a launcher registered by the hosting activity or
 * fragment (see {@code SettingActivity} / {@code SettingFragment}). When it is
 * {@code null} only URL and sample import are offered.</p>
 */
public final class LocalNodeActions {
    private LocalNodeActions() {
    }

    public static void show(Context context, ActivityResultLauncher<Intent> fileLauncher) {
        Task.execute(() -> {
            try {
                LocalNodeServiceManager.get().refresh();
            } catch (Throwable ignored) {
            }
            List<LocalNodeProject> projects = LocalNodeProjectStore.get().list();
            App.post(() -> LocalNodeDialog.show(context, projects, fileLauncher));
        });
    }

    /** Opens the system (or in-app) picker for a .zip / .js project file. */
    public static void pickLocalFile(ActivityResultLauncher<Intent> fileLauncher) {
        if (fileLauncher == null) return;
        FileChooser.from(fileLauncher).show();
    }

    /** Imports the file selected through the picker. */
    public static void addFromUri(Context context, Uri uri, ActivityResultLauncher<Intent> fileLauncher) {
        if (uri == null) return;
        Notify.progress(context);
        Task.execute(() -> {
            try {
                LocalNodeProjectStore.get().importUri(uri, "");
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(R.string.local_node_imported);
                    show(context, fileLauncher);
                });
            } catch (Throwable error) {
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(message(error));
                });
            }
        });
    }

    public static void start(Context context, LocalNodeProject project, ActivityResultLauncher<Intent> fileLauncher) {
        Notify.progress(context);
        Task.execute(() -> {
            try {
                LocalNodeServiceManager.get().start(project);
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(R.string.local_node_started);
                    show(context, fileLauncher);
                });
            } catch (Throwable error) {
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(message(error));
                    show(context, fileLauncher);
                });
            }
        });
    }

    public static void stop(Context context, LocalNodeProject project, ActivityResultLauncher<Intent> fileLauncher) {
        Notify.progress(context);
        Task.execute(() -> {
            try {
                LocalNodeServiceManager.get().stop(project);
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(R.string.local_node_stopped);
                    show(context, fileLauncher);
                });
            } catch (Throwable error) {
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(message(error));
                    show(context, fileLauncher);
                });
            }
        });
    }

    public static void open(Context context, LocalNodeProject project) {
        try {
            NodeWebsiteDialog.show(context, LocalNodeServiceManager.get().openUrl(project));
        } catch (Throwable error) {
            Notify.show(message(error));
        }
    }

    /** Toggles app-launch auto-start for a project. */
    public static void toggleAutoStart(Context context, LocalNodeProject project, ActivityResultLauncher<Intent> fileLauncher) {
        project.setAutoStart(!project.isAutoStart());
        LocalNodeProjectStore.get().persist();
        Notify.show(project.isAutoStart() ? R.string.local_node_auto_start_enabled : R.string.local_node_auto_start_disabled);
        LocalNodeDialog.showProjectActions(context, project, fileLauncher);
    }

    /**
     * Probes the project update source and, when something newer exists, asks
     * the user before downloading. Runs entirely off the main thread.
     */
    public static void checkUpdate(Context context, LocalNodeProject project, ActivityResultLauncher<Intent> fileLauncher) {
        Notify.progress(context);
        Task.execute(() -> {
            try {
                LocalNodeUpdater.Check check = LocalNodeUpdater.check(project);
                App.post(() -> {
                    Notify.dismiss();
                    if (check.isUpToDate()) {
                        Notify.show(R.string.local_node_update_up_to_date);
                    } else {
                        LocalNodeDialog.confirmUpdate(context, project, check, fileLauncher);
                    }
                });
            } catch (Throwable error) {
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(message(error));
                });
            }
        });
    }

    /**
     * Stops the service (when running), merges the latest upstream source over
     * the project directory and starts it again. Config, manifests and
     * {@code node_modules} are preserved by {@link LocalNodeUpdater}.
     */
    public static void applyUpdate(Context context, LocalNodeProject project, ActivityResultLauncher<Intent> fileLauncher) {
        Notify.progress(context);
        Task.execute(() -> {
            boolean wasRunning = project.getState() == LocalNodeProject.State.RUNNING
                    || project.getState() == LocalNodeProject.State.STARTING;
            try {
                LocalNodeServiceManager manager = LocalNodeServiceManager.get();
                if (wasRunning) manager.stop(project);
                LocalNodeUpdater.Result result = LocalNodeUpdater.update(project);
                if (wasRunning && result.updated) manager.start(project);
                App.post(() -> {
                    Notify.dismiss();
                    if (!result.updated) {
                        Notify.show(R.string.local_node_update_up_to_date);
                    } else if (result.shortCommit().isEmpty()) {
                        Notify.show(R.string.local_node_update_done);
                    } else {
                        Notify.show(context.getString(R.string.local_node_update_done_commit, result.shortCommit()));
                    }
                    show(context, fileLauncher);
                });
            } catch (Throwable error) {
                // Never leave a previously running service down after a failed update.
                if (wasRunning) {
                    try {
                        LocalNodeServiceManager.get().start(project);
                    } catch (Throwable ignored) {
                    }
                }
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(context.getString(R.string.local_node_update_failed, message(error)));
                    show(context, fileLauncher);
                });
            }
        });
    }

    public static void logs(Context context, LocalNodeProject project) {
        Task.execute(() -> {
            String logs = LocalNodeServiceManager.get().readLogs(project);
            App.post(() -> LocalNodeDialog.showLogs(context, project, logs));
        });
    }

    public static void remove(Context context, LocalNodeProject project, ActivityResultLauncher<Intent> fileLauncher) {
        Task.execute(() -> {
            try {
                if (project.getState() != LocalNodeProject.State.STOPPED) LocalNodeServiceManager.get().stop(project);
            } catch (Throwable ignored) {
            }
            try {
                LocalNodeProjectStore.get().remove(project);
            } catch (Throwable error) {
                App.post(() -> Notify.show(message(error)));
            }
            App.post(() -> show(context, fileLauncher));
        });
    }

    public static void add(Context context, String name, String url, ActivityResultLauncher<Intent> fileLauncher) {
        Notify.progress(context);
        Task.execute(() -> {
            try {
                LocalNodeProjectStore.get().importUrl(url, name);
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(R.string.local_node_imported);
                    show(context, fileLauncher);
                });
            } catch (Throwable error) {
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(message(error));
                });
            }
        });
    }

    public static void addSample(Context context, ActivityResultLauncher<Intent> fileLauncher) {
        Notify.progress(context);
        Task.execute(() -> {
            try {
                LocalNodeProjectStore.get().createSample();
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(R.string.local_node_sample_created);
                    show(context, fileLauncher);
                });
            } catch (Throwable error) {
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(message(error));
                });
            }
        });
    }

    public static LinearLayout createForm(Context context, EditText name, EditText url) {
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        int padding = ResUtil.dp2px(24);
        container.setPadding(padding, ResUtil.dp2px(8), padding, 0);
        name.setHint(R.string.local_node_name_hint);
        name.setSingleLine(true);
        url.setHint(R.string.local_node_url_hint);
        url.setSingleLine(true);
        container.addView(name, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        container.addView(url, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return container;
    }

    private static String message(Throwable error) {
        if (error == null) return "";
        String value = error.getMessage();
        return value == null || value.trim().isEmpty() ? error.getClass().getSimpleName() : value;
    }
}
