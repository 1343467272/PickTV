package com.fongmi.android.tv.ui.dialog;

import android.content.Intent;
import android.net.Uri;
import android.view.LayoutInflater;
import android.view.View;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.player.subtitle.ExternalFont;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import java.util.List;

/** Font picker for the subtitle appearance panel. */
final class ExternalFontSelector {

    interface Listener {

        void onFontSelected(@Nullable ExternalFont.Item font);
    }

    private final Listener listener;
    private final ActivityResultLauncher<Intent> launcher;
    @Nullable
    private ChipGroup group;

    ExternalFontSelector(Fragment fragment, Listener listener) {
        this.listener = listener;
        this.launcher = fragment.registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::onResult);
    }

    void bind(ChipGroup group, @Nullable ExternalFont.Item selected) {
        this.group = group;
        rebuild(selected);
    }

    void importFont() {
        FileChooser.from(launcher).show(new String[]{"font/*", "application/x-font-ttf", "application/octet-stream"});
    }

    void release() {
        group = null;
    }

    private void rebuild(@Nullable ExternalFont.Item selected) {
        ChipGroup target = group;
        if (target == null) return;
        target.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(target.getContext());
        String selectedName = selected == null ? "" : selected.fileName();
        List<ExternalFont.Item> fonts = ExternalFont.getAll();
        addChip(target, inflater, null, selectedName.isEmpty());
        for (ExternalFont.Item font : fonts) addChip(target, inflater, font, font.fileName().equals(selectedName));
    }

    private void addChip(ChipGroup target, LayoutInflater inflater, @Nullable ExternalFont.Item font, boolean checked) {
        Chip chip = (Chip) inflater.inflate(R.layout.view_filter_chip, target, false);
        chip.setId(View.generateViewId());
        chip.setTag(font);
        chip.setText(font == null ? chip.getContext().getString(R.string.subtitle_font_default) : font.displayName());
        chip.setChecked(checked);
        chip.setOnClickListener(view -> onChipClick(chip, font));
        target.addView(chip);
    }

    private void onChipClick(Chip chip, @Nullable ExternalFont.Item font) {
        if (group == null) return;
        onSelected(font);
    }

    private void onSelected(@Nullable ExternalFont.Item font) {
        listener.onFontSelected(font);
        rebuild(font);
    }

    private void onResult(ActivityResult result) {
        FileChooser.getUri(result, this::importFrom);
    }

    private void importFrom(@Nullable Uri uri) {
        if (uri == null) return;
        Task.execute(() -> {
            try {
                ExternalFont.Item item = ExternalFont.importFrom(uri);
                App.post(() -> onSelected(item));
            } catch (Exception e) {
                App.post(() -> Notify.show(R.string.subtitle_font_import_failed));
            }
        });
    }
}
