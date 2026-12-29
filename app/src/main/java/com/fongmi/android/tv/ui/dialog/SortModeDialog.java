package com.fongmi.android.tv.ui.dialog;

import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.model.ResultScore;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * The single place a result list's ordering is chosen, shared by the search screen and the player's
 * 站源 alternatives so both offer the same three options with the same wording.
 */
public final class SortModeDialog {

    public interface Listener {

        void onSelected(ResultScore.Mode mode);
    }

    private SortModeDialog() {
    }

    public static void show(FragmentActivity activity, ResultScore.Mode current, Listener listener) {
        String[] labels = {
                ResUtil.getString(R.string.search_sort_quality),
                ResUtil.getString(R.string.search_sort_speed),
                ResUtil.getString(R.string.search_sort_composite)
        };
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.search_sort_title)
                .setNegativeButton(R.string.dialog_negative, null)
                .setSingleChoiceItems(labels, current.ordinal(), (dialog, which) -> {
                    dialog.dismiss();
                    listener.onSelected(ResultScore.Mode.of(which));
                })
                .show();
    }

    /** The mode's short name ("画质" / "速度" / "综合"), for buttons that show the current order. */
    public static int labelRes(ResultScore.Mode mode) {
        return switch (mode) {
            case QUALITY -> R.string.search_sort_quality;
            case SPEED -> R.string.search_sort_speed;
            default -> R.string.search_sort_composite;
        };
    }

    public static String label(ResultScore.Mode mode) {
        return ResUtil.getString(labelRes(mode));
    }
}
