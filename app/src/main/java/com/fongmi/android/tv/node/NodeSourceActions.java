package com.fongmi.android.tv.node;

import android.content.Context;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.ui.dialog.NodeWebsiteDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public final class NodeSourceActions {
    private NodeSourceActions() {}

    public static void show(Context context) {
        NodeSourceStatus status = AndroidNodeSourceManager.get().getStatus();
        String detail = context.getString(R.string.node_source_status_detail,
                status.runtimeVersion, status.state.name(), status.stage,
                status.error.isEmpty() ? context.getString(R.string.node_source_status_ok) : status.error);
        new MaterialAlertDialogBuilder(context)
                .setCustomTitle(createTitle(context, detail))
                .setItems(R.array.node_source_actions, (dialog, which) -> run(context, which))
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private static LinearLayout createTitle(Context context, String detail) {
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(ResUtil.dp2px(24), ResUtil.dp2px(20), ResUtil.dp2px(24), ResUtil.dp2px(8));
        TextView title = new TextView(context);
        title.setText(R.string.node_source_runtime);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTextColor(resolveTextColor(context, android.R.attr.textColorPrimary));
        TextView status = new TextView(context);
        status.setText(detail);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        status.setTextColor(resolveTextColor(context, android.R.attr.textColorSecondary));
        status.setPadding(0, ResUtil.dp2px(12), 0, 0);
        container.addView(title);
        container.addView(status);
        return container;
    }

    private static int resolveTextColor(Context context, int attribute) {
        TypedValue value = new TypedValue();
        context.getTheme().resolveAttribute(attribute, value, true);
        return value.resourceId == 0 ? value.data : context.getColor(value.resourceId);
    }

    private static void run(Context context, int action) {
        if (action == 0) { openWebsite(context); return; }
        Notify.progress(context);
        Task.execute(() -> {
            try {
                if (action == 1) AndroidNodeSourceManager.get().checkForUpdate();
                else if (action == 2) AndroidNodeSourceManager.get().restart();
                else AndroidNodeSourceManager.get().clearCurrentCache();
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(R.string.node_source_action_done);
                });
            } catch (Throwable error) {
                App.post(() -> {
                    Notify.dismiss();
                    Notify.show(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
                });
            }
        });
    }

    private static void openWebsite(Context context) {
        Notify.progress(context);
        Task.execute(() -> {
            try {
                AndroidNodeSourceManager manager = AndroidNodeSourceManager.get();
                String manifest = com.fongmi.android.tv.api.config.VodConfig.getUrl();
                if (!AndroidNodeSourceManager.supports(manifest)) throw new NodeSourceException("配置中心", "当前点播配置不是 Node 源");
                manager.ensureRunning(manifest);
                String url = manager.getWebsiteUrl();
                App.post(() -> { Notify.dismiss(); NodeWebsiteDialog.show(context, url); });
            } catch (Throwable error) {
                App.post(() -> { Notify.dismiss(); Notify.show(error.getMessage() == null ? "配置中心打开失败" : error.getMessage()); });
            }
        });
    }
}
