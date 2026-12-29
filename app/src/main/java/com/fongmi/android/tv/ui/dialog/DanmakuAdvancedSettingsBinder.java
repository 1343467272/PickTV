package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Wires the advanced danmaku options on the app-level danmaku settings screens (mobile fragment and
 * TV activity). The two screens inflate different bindings but share the same view ids, so the rows
 * are resolved from the root view instead of duplicating the logic twice.
 */
public final class DanmakuAdvancedSettingsBinder {

    private static final long[] MERGE_TOLERANCES = {0, 500, 1000, 2000};

    private DanmakuAdvancedSettingsBinder() {
    }

    public static void bind(Context context, View root) {
        if (root == null) return;
        TextView convertText = root.findViewById(R.id.danmakuConvertText);
        TextView smartColorText = root.findViewById(R.id.danmakuSmartColorText);
        TextView mergeText = root.findViewById(R.id.danmakuMergeText);
        TextView associateText = root.findViewById(R.id.danmakuAssociateText);
        TextView fallbackText = root.findViewById(R.id.danmakuFallbackText);
        TextView tmdbText = root.findViewById(R.id.danmakuTmdbText);

        String[] convert = {
                context.getString(R.string.danmaku_ch_convert_off),
                context.getString(R.string.danmaku_ch_convert_simple),
                context.getString(R.string.danmaku_ch_convert_traditional)};
        String[] merge = {
                context.getString(R.string.danmaku_merge_off), "0.5s", "1.0s", "2.0s"};

        if (convertText != null) convertText.setText(convert[clamp(DanmakuSetting.getChConvert(), convert.length)]);
        if (smartColorText != null) smartColorText.setText(onOff(context, DanmakuSetting.isSmartColor()));
        if (mergeText != null) mergeText.setText(merge[mergeIndex(DanmakuSetting.getMergeToleranceMs())]);
        if (associateText != null) associateText.setText(onOff(context, DanmakuSetting.isAutoSearchAssociate()));
        if (fallbackText != null) fallbackText.setText(display(context, DanmakuSetting.getFallbackServer(), false));
        if (tmdbText != null) tmdbText.setText(display(context, DanmakuSetting.getTmdbApiKey(), true));

        click(root, R.id.danmakuConvert, v -> choice(context, R.string.danmaku_ch_convert, convert,
                clamp(DanmakuSetting.getChConvert(), convert.length), which -> {
                    DanmakuSetting.putChConvert(which);
                    convertText.setText(convert[which]);
                }));
        click(root, R.id.danmakuSmartColor, v -> {
            DanmakuSetting.putSmartColor(!DanmakuSetting.isSmartColor());
            smartColorText.setText(onOff(context, DanmakuSetting.isSmartColor()));
        });
        click(root, R.id.danmakuMerge, v -> choice(context, R.string.danmaku_merge, merge,
                mergeIndex(DanmakuSetting.getMergeToleranceMs()), which -> {
                    DanmakuSetting.putMergeToleranceMs(MERGE_TOLERANCES[which]);
                    mergeText.setText(merge[which]);
                }));
        click(root, R.id.danmakuAssociate, v -> {
            DanmakuSetting.putAutoSearchAssociate(!DanmakuSetting.isAutoSearchAssociate());
            associateText.setText(onOff(context, DanmakuSetting.isAutoSearchAssociate()));
        });
        click(root, R.id.danmakuFallback, v -> input(context, R.string.danmaku_fallback, R.string.danmaku_fallback_hint,
                DanmakuSetting.getFallbackServerForEdit(), false, true, DanmakuSetting::putFallbackServer, fallbackText));
        click(root, R.id.danmakuTmdb, v -> input(context, R.string.danmaku_tmdb_key, 0,
                DanmakuSetting.getTmdbApiKey(), true, false, DanmakuSetting::putTmdbApiKey, tmdbText));
    }

    private static void click(View root, int id, View.OnClickListener listener) {
        View view = root.findViewById(id);
        if (view != null) view.setOnClickListener(listener);
    }

    private static void choice(Context context, int title, String[] labels, int checked, IntConsumer onPick) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setNegativeButton(R.string.dialog_negative, null)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    onPick.accept(which);
                    dialog.dismiss();
                })
                .show();
    }

    private static void input(Context context, int title, int hint, String initial, boolean secret, boolean multiline, Consumer<String> setter, TextView target) {
        EditText edit = new EditText(context);
        if (multiline) {
            // Match the search-API dialog: one node per line, so several URLs can be entered
            // without an undocumented separator (the parser already splits on newlines/commas).
            edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            edit.setSingleLine(false);
            edit.setMinLines(3);
            edit.setMaxLines(6);
            edit.setGravity(Gravity.TOP | Gravity.START);
        } else {
            edit.setSingleLine(true);
        }
        if (hint != 0) edit.setHint(hint);
        edit.setText(initial);
        new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setView(edit)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    String value = edit.getText().toString().trim();
                    setter.accept(value);
                    if (target != null) target.setText(display(context, value, secret));
                })
                .show();
    }

    private static String display(Context context, String value, boolean secret) {
        if (value == null || value.isEmpty()) return context.getString(R.string.none);
        return secret ? "***" : value;
    }

    private static String onOff(Context context, boolean value) {
        return context.getString(value ? R.string.setting_on : R.string.setting_off);
    }

    private static int clamp(int value, int size) {
        return value < 0 || value >= size ? 0 : value;
    }

    private static int mergeIndex(long toleranceMs) {
        for (int i = 0; i < MERGE_TOLERANCES.length; i++) if (MERGE_TOLERANCES[i] == toleranceMs) return i;
        return 0;
    }
}
