package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.view.LayoutInflater;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogPartyMixBinding;
import com.fongmi.android.tv.watchparty.WatchPartyManager;
import com.fongmi.android.tv.watchparty.WatchPartyMix;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * The voice/video balance dialog shared by the player's party panel and the party room dialog.
 * Dragging the slider applies the new mix immediately so the listener can hear the change.
 */
public final class PartyMixDialog {

    public static void show(Context context) {
        DialogPartyMixBinding binding = DialogPartyMixBinding.inflate(LayoutInflater.from(context));
        int percent = WatchPartyManager.get().getMix();
        binding.mix.setValue(percent);
        render(binding, percent);
        binding.mix.addOnChangeListener((slider, value, fromUser) -> {
            int current = Math.round(value);
            render(binding, current);
            if (fromUser) WatchPartyManager.get().setMix(current);
        });
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.party_mix_title)
                .setView(binding.getRoot())
                .setNegativeButton(R.string.party_mix_reset, (dialog, which) -> WatchPartyManager.get().setMix(WatchPartyMix.NEUTRAL))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private static void render(DialogPartyMixBinding binding, int percent) {
        binding.mixValue.setText(binding.getRoot().getContext().getString(R.string.party_mix_value, WatchPartyMix.voicePercent(percent), WatchPartyMix.videoPercent(percent)));
    }

    private PartyMixDialog() {
    }
}
