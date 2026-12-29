package com.fongmi.android.tv.ui.dialog;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.provider.Settings;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.ui.CaptionStyleCompat;
import androidx.media3.ui.SubtitleView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogSubtitleSettingBinding;
import com.fongmi.android.tv.databinding.ViewSettingSliderBinding;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.subtitle.ExternalFont;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.ui.activity.PlaybackActivity;
import com.fongmi.android.tv.utils.SliderUtil;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.slider.Slider;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;

/**
 * Subtitle settings with separate pages for the primary and secondary subtitle,
 * so size/position/appearance/delay of each can be tuned independently.
 */
final class SubtitleSettingPanel {

    private static final float STEP_TEXT_SCALE = 0.05f;
    private static final float STEP_POSITION_PERCENT = 0.5f;
    private static final float STEP_OPACITY = 0.05f;
    private static final float STEP_EDGE = 0.5f;
    private static final float STEP_SECONDARY_SCALE = 0.05f;
    private static final float STEP_SECONDARY_POSITION = 0.01f;
    private static final float STEP_DELAY_MS = 100.0f;

    private final DialogSubtitleSettingBinding binding;
    private final SubtitleView subtitleView;
    private final PlayerManager player;
    private final ExternalFontSelector fontSelector;
    private final FragmentActivity activity;

    private int currentTab;

    SubtitleSettingPanel(DialogSubtitleSettingBinding binding, SubtitleView subtitleView, PlayerManager player, ExternalFontSelector fontSelector, FragmentActivity activity) {
        this.binding = binding;
        this.subtitleView = subtitleView;
        this.player = player;
        this.fontSelector = fontSelector;
        this.activity = activity;
    }

    void bind() {
        bindPrimary();
        bindSecondary();
        bindAdvanced();
        bindTabs();
        bindReset();
        showTab(0);
        binding.tabGroup.check(binding.tabPrimary.getId());
    }

    void refresh() {
        applyStyle();
    }

    void onFontSelected(@Nullable ExternalFont.Item font) {
        SubtitleSetting.putFont(font);
        applyStyle();
        if (activity instanceof PlaybackActivity playback) playback.reloadAssSubtitleFonts();
    }

    // ---------------------------------------------------------------- primary

    private void bindPrimary() {
        var primary = binding.primary;
        primary.systemSetting.setOnClickListener(this::openSystemCaptionSettings);
        setupChip(primary.styleGroup, SubtitleSetting.getStyleMode(), this::chipForStyle, this::styleForChip, SubtitleSetting::putStyleMode);
        fontSelector.bind(primary.fontGroup, SubtitleSetting.getFont());
        primary.fontImport.setOnClickListener(view -> fontSelector.importFont());
        setupChip(primary.textColorGroup, SubtitleSetting.getTextBaseColor(), this::chipForTextColor, this::textColorForChip, SubtitleSetting::putTextColor);
        setupTransparency(primary.textOpacity, R.string.subtitle_text_opacity, SubtitleSetting.getTextOpacity(), SubtitleSetting::putTextOpacity);
        setupChip(primary.edgeGroup, SubtitleSetting.getEdgeType(), this::chipForEdgeType, this::edgeTypeForChip, SubtitleSetting::putEdgeType);
        setupChip(primary.edgeColorGroup, SubtitleSetting.getEdgeBaseColor(), this::chipForEdgeColor, this::edgeColorForChip, SubtitleSetting::putEdgeColor);
        setupTransparency(primary.edgeOpacity, R.string.subtitle_edge_opacity, SubtitleSetting.getEdgeOpacity(), SubtitleSetting::putEdgeOpacity);
        setupSlider(primary.edgeWidth, R.string.subtitle_edge_width, SubtitleSetting.MIN_EDGE_WIDTH, SubtitleSetting.MAX_EDGE_WIDTH, STEP_EDGE, SubtitleSetting.getEdgeWidth(), this::formatDecimal, SubtitleSetting::putEdgeWidth);
        setupSlider(primary.shadow, R.string.subtitle_shadow_strength, SubtitleSetting.MIN_SHADOW, SubtitleSetting.MAX_SHADOW, STEP_EDGE, SubtitleSetting.getShadow(), this::formatDecimal, SubtitleSetting::putShadow);
        setupChip(primary.backgroundGroup, SubtitleSetting.getBackgroundBaseColor(), this::chipForBackgroundColor, this::backgroundColorForChip, SubtitleSetting::putBackgroundColor);
        setupTransparency(primary.backgroundOpacity, R.string.subtitle_background_opacity, SubtitleSetting.getBackgroundOpacity(), SubtitleSetting::putBackgroundOpacity);
        setupSlider(primary.size, R.string.subtitle_size, SubtitleSetting.MIN_SCALE, SubtitleSetting.MAX_SCALE, STEP_TEXT_SCALE, SubtitleSetting.getScale(), this::formatSize, SubtitleSetting::putScale);
        setupSlider(primary.position, R.string.subtitle_position, SubtitleSetting.MIN_POSITION, SubtitleSetting.MAX_POSITION, STEP_POSITION_PERCENT, SubtitleSetting.getPosition(), this::formatPosition, SubtitleSetting::putPosition);
        setupSlider(primary.timeOffset, R.string.subtitle_offset, SubtitleSetting.MIN_DELAY_MS, SubtitleSetting.MAX_DELAY_MS, STEP_DELAY_MS, getTextOffsetMs(), this::formatOffset, this::setTextOffsetMs, false);
        updateStyleEnabled();
    }

    // -------------------------------------------------------------- secondary

    private void bindSecondary() {
        var secondary = binding.secondary;
        secondary.secondaryEnable.setChecked(SubtitleSetting.isSecondaryEnabled());
        secondary.secondaryEnable.setOnCheckedChangeListener((view, checked) -> {
            SubtitleSetting.putSecondaryEnabled(checked);
            if (activity instanceof PlaybackActivity playback) {
                if (checked) playback.refreshSubtitleOverlays();
                else playback.disableSecondaryAssSubtitle();
            }
            updateSecondaryControls();
        });
        secondary.secondaryEmbedded.setChecked(SubtitleSetting.isEmbeddedSecondaryEnabled());
        secondary.secondaryEmbedded.setOnCheckedChangeListener((view, checked) -> {
            SubtitleSetting.putEmbeddedSecondaryEnabled(checked);
            if (activity instanceof PlaybackActivity playback) playback.refreshEmbeddedSecondary();
            updateSecondaryControls();
        });
        setupSlider(secondary.secondaryScale, R.string.subtitle_secondary_scale, SubtitleSetting.MIN_SECONDARY_SCALE, SubtitleSetting.MAX_SECONDARY_SCALE, STEP_SECONDARY_SCALE, SubtitleSetting.getSecondaryScale(), this::formatScale, SubtitleSetting::putSecondaryScale);
        setupSlider(secondary.secondaryPosition, R.string.subtitle_secondary_position, SubtitleSetting.MIN_SECONDARY_POSITION, SubtitleSetting.MAX_SECONDARY_POSITION, STEP_SECONDARY_POSITION, SubtitleSetting.getSecondaryPosition(), this::formatSecondaryPosition, SubtitleSetting::putSecondaryPosition);
        setupSlider(secondary.secondaryAlpha, R.string.subtitle_secondary_alpha, SubtitleSetting.MIN_OPACITY, SubtitleSetting.MAX_OPACITY, STEP_OPACITY, SubtitleSetting.getSecondaryAlpha(), this::formatPercent, SubtitleSetting::putSecondaryAlpha);
        setupSlider(secondary.secondaryDelay, R.string.subtitle_secondary_delay, SubtitleSetting.MIN_DELAY_MS, SubtitleSetting.MAX_DELAY_MS, STEP_DELAY_MS, SubtitleSetting.getSecondaryDelayMs(), this::formatOffset, this::setSecondaryDelayMs, false);
        updateSecondaryControls();
    }

    // --------------------------------------------------------------- advanced

    private void bindAdvanced() {
        var advanced = binding.advanced;
        advanced.media3Renderer.setChecked(SubtitleSetting.isMedia3RendererEnabled());
        advanced.media3Renderer.setOnCheckedChangeListener((view, checked) -> {
            SubtitleSetting.putMedia3Renderer(checked);
            if (activity instanceof PlaybackActivity playback) playback.refreshSubtitleRenderer();
        });
    }

    // ------------------------------------------------------------------ tabs

    private void bindTabs() {
        MaterialButton[] tabs = getTabs();
        for (MaterialButton tab : tabs) {
            tab.setOnFocusChangeListener((view, focused) -> {
                if (focused) binding.tabGroup.check(tab.getId());
            });
        }
        binding.tabGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            for (int i = 0; i < tabs.length; i++) if (checkedId == tabs[i].getId()) showTab(i);
        });
    }

    private void bindReset() {
        binding.reset.setOnClickListener(this::onReset);
        binding.reset.setOnLongClickListener(view -> {
            SubtitleSetting.reset();
            setTextOffsetMs(0);
            bindPrimary();
            bindSecondary();
            bindAdvanced();
            applyStyle();
            return true;
        });
    }

    private void onReset(View view) {
        switch (currentTab) {
            case 0 -> { SubtitleSetting.resetStyle(); SubtitleSetting.resetAdjust(); bindPrimary(); applyStyle(); }
            case 1 -> { SubtitleSetting.resetAdvanced(); bindSecondary(); applyStyle(); }
            default -> { SubtitleSetting.putMedia3Renderer(false); bindAdvanced(); }
        }
    }

    private void showTab(int index) {
        View[] roots = {binding.primary.getRoot(), binding.secondary.getRoot(), binding.advanced.getRoot()};
        for (int i = 0; i < roots.length; i++) roots[i].setVisibility(index == i ? VISIBLE : GONE);
        currentTab = index;
    }

    private MaterialButton[] getTabs() {
        return new MaterialButton[]{binding.tabPrimary, binding.tabSecondary, binding.tabAdvanced};
    }

    // --------------------------------------------------------------- helpers

    private void setupSlider(ViewSettingSliderBinding item, int titleRes, float from, float to, float step, float initial, ValueFormatter formatter, Consumer<Float> setter) {
        setupSlider(item, titleRes, from, to, step, initial, formatter, setter, true);
    }

    private void setupSlider(ViewSettingSliderBinding item, int titleRes, float from, float to, float step, float initial, ValueFormatter formatter, Consumer<Float> setter, boolean applyStyle) {
        item.title.setText(titleRes);
        Slider slider = item.slider;
        float clamped = SliderUtil.snap(initial, from, to, step);
        slider.clearOnChangeListeners();
        slider.setValueFrom(from);
        slider.setValueTo(to);
        slider.setStepSize(step);
        slider.setLabelFormatter(formatter::format);
        slider.setValue(clamped);
        item.value.setText(formatter.format(clamped));
        slider.addOnChangeListener((source, value, fromUser) -> {
            if (!fromUser) return;
            float snapped = SliderUtil.snap(source, value);
            setter.accept(snapped);
            item.value.setText(formatter.format(snapped));
            if (applyStyle) applyStyle();
        });
    }

    private void setupTransparency(ViewSettingSliderBinding item, int titleRes, float opacity, Consumer<Float> setter) {
        setupSlider(item, titleRes, SubtitleSetting.MIN_OPACITY, SubtitleSetting.MAX_OPACITY, STEP_OPACITY, 1.0f - opacity, this::formatPercent, value -> setter.accept(1.0f - value));
    }

    private void setupChip(ChipGroup group, int initialValue, IntUnaryOperator chipForValue, IntUnaryOperator valueForChip, IntConsumer setter) {
        group.setOnCheckedStateChangeListener(null);
        group.clearCheck();
        int chip = chipForValue.applyAsInt(initialValue);
        if (chip != View.NO_ID) group.check(chip);
        group.setOnCheckedStateChangeListener((source, checkedIds) -> {
            if (checkedIds.isEmpty()) return;
            setter.accept(valueForChip.applyAsInt(checkedIds.get(0)));
            updateStyleEnabled();
            applyStyle();
        });
    }

    private void updateStyleEnabled() {
        boolean custom = SubtitleSetting.isCustomStyle();
        binding.primary.textSection.setVisibility(custom ? VISIBLE : GONE);
        binding.primary.edgeSection.setVisibility(custom ? VISIBLE : GONE);
        binding.primary.backgroundSection.setVisibility(custom ? VISIBLE : GONE);
        binding.primary.systemSetting.setVisibility(SubtitleSetting.isSystemStyle() && hasSystemCaptionSettings() ? VISIBLE : GONE);
        updateEdgeControls();
        updateBackgroundControls();
    }

    private void updateEdgeControls() {
        boolean custom = SubtitleSetting.isCustomStyle();
        int edgeType = SubtitleSetting.getEdgeType();
        boolean hasEdge = edgeType != CaptionStyleCompat.EDGE_TYPE_NONE;
        binding.primary.edgeColorSection.setVisibility(custom && hasEdge ? VISIBLE : GONE);
        binding.primary.edgeWidth.getRoot().setVisibility(custom && edgeType == CaptionStyleCompat.EDGE_TYPE_OUTLINE ? VISIBLE : GONE);
        binding.primary.shadow.getRoot().setVisibility(custom && edgeType == CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW ? VISIBLE : GONE);
    }

    private void updateBackgroundControls() {
        boolean custom = SubtitleSetting.isCustomStyle();
        int color = SubtitleSetting.getBackgroundBaseColor();
        binding.primary.backgroundOpacity.getRoot().setVisibility(custom && Color.alpha(color) > 0 ? VISIBLE : GONE);
    }

    /** Secondary controls stay usable as long as either secondary source is active. */
    private void updateSecondaryControls() {
        boolean enabled = SubtitleSetting.isSecondaryEnabled() || SubtitleSetting.isEmbeddedSecondaryEnabled();
        setEnabled(binding.secondary.secondaryScale.getRoot(), enabled);
        setEnabled(binding.secondary.secondaryPosition.getRoot(), enabled);
        setEnabled(binding.secondary.secondaryAlpha.getRoot(), enabled);
        setEnabled(binding.secondary.secondaryDelay.getRoot(), enabled);
    }

    private void setEnabled(View view, boolean enabled) {
        view.setAlpha(enabled ? 1f : 0.38f);
        setEnabledRecursive(view, enabled);
    }

    private void setEnabledRecursive(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof android.view.ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) setEnabledRecursive(group.getChildAt(i), enabled);
    }

    private boolean hasSystemCaptionSettings() {
        Context context = binding.getRoot().getContext();
        return new Intent(Settings.ACTION_CAPTIONING_SETTINGS).resolveActivity(context.getPackageManager()) != null;
    }

    private void openSystemCaptionSettings(View view) {
        view.getContext().startActivity(new Intent(Settings.ACTION_CAPTIONING_SETTINGS));
    }

    private void applyStyle() {
        SubtitleSetting.applyStyle(subtitleView);
        if (activity instanceof PlaybackActivity playback) playback.refreshSubtitleOverlays();
    }

    private long getTextOffsetMs() {
        return player == null ? 0L : player.getTextOffsetMs();
    }

    private void setTextOffsetMs(float offsetMs) {
        if (player != null) player.setTextOffsetMs(Math.round(offsetMs));
        if (activity instanceof PlaybackActivity playback) playback.refreshSubtitleOverlays();
    }

    private void setSecondaryDelayMs(float delayMs) {
        SubtitleSetting.putSecondaryDelayMs(delayMs);
        if (activity instanceof PlaybackActivity playback) playback.refreshSubtitleOverlays();
    }

    // ------------------------------------------------------------ chip maps

    private int chipForStyle(int style) {
        var primary = binding.primary;
        int chip = primary.styleOriginal.getId();
        if (style == SubtitleSetting.STYLE_SYSTEM) chip = primary.styleSystem.getId();
        else if (style == SubtitleSetting.STYLE_CUSTOM) chip = primary.styleCustom.getId();
        return chip;
    }

    private int styleForChip(int chipId) {
        var primary = binding.primary;
        if (chipId == primary.styleSystem.getId()) return SubtitleSetting.STYLE_SYSTEM;
        if (chipId == primary.styleCustom.getId()) return SubtitleSetting.STYLE_CUSTOM;
        return SubtitleSetting.STYLE_ORIGINAL;
    }

    private int chipForTextColor(int color) {
        var primary = binding.primary;
        if (color == SubtitleSetting.SUBTITLE_COLOR_YELLOW) return primary.textYellow.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_CYAN) return primary.textCyan.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_GREEN) return primary.textGreen.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_ORANGE) return primary.textOrange.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_PINK) return primary.textPink.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_RED) return primary.textRed.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_BLUE) return primary.textBlue.getId();
        return primary.textWhite.getId();
    }

    private int textColorForChip(int chipId) {
        var primary = binding.primary;
        if (chipId == primary.textYellow.getId()) return SubtitleSetting.SUBTITLE_COLOR_YELLOW;
        if (chipId == primary.textCyan.getId()) return SubtitleSetting.SUBTITLE_COLOR_CYAN;
        if (chipId == primary.textGreen.getId()) return SubtitleSetting.SUBTITLE_COLOR_GREEN;
        if (chipId == primary.textOrange.getId()) return SubtitleSetting.SUBTITLE_COLOR_ORANGE;
        if (chipId == primary.textPink.getId()) return SubtitleSetting.SUBTITLE_COLOR_PINK;
        if (chipId == primary.textRed.getId()) return SubtitleSetting.SUBTITLE_COLOR_RED;
        if (chipId == primary.textBlue.getId()) return SubtitleSetting.SUBTITLE_COLOR_BLUE;
        return SubtitleSetting.SUBTITLE_COLOR_WHITE;
    }

    private int chipForEdgeType(int edgeType) {
        var primary = binding.primary;
        if (edgeType == CaptionStyleCompat.EDGE_TYPE_NONE) return primary.edgeNone.getId();
        if (edgeType == CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW) return primary.edgeShadow.getId();
        return primary.edgeOutline.getId();
    }

    private int edgeTypeForChip(int chipId) {
        var primary = binding.primary;
        if (chipId == primary.edgeNone.getId()) return CaptionStyleCompat.EDGE_TYPE_NONE;
        if (chipId == primary.edgeShadow.getId()) return CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW;
        return CaptionStyleCompat.EDGE_TYPE_OUTLINE;
    }

    private int chipForEdgeColor(int color) {
        var primary = binding.primary;
        if (color == SubtitleSetting.SUBTITLE_COLOR_WHITE) return primary.edgeWhite.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_GRAY) return primary.edgeGray.getId();
        if (color == SubtitleSetting.SUBTITLE_COLOR_YELLOW) return primary.edgeYellow.getId();
        return primary.edgeBlack.getId();
    }

    private int edgeColorForChip(int chipId) {
        var primary = binding.primary;
        if (chipId == primary.edgeWhite.getId()) return SubtitleSetting.SUBTITLE_COLOR_WHITE;
        if (chipId == primary.edgeGray.getId()) return SubtitleSetting.SUBTITLE_COLOR_GRAY;
        if (chipId == primary.edgeYellow.getId()) return SubtitleSetting.SUBTITLE_COLOR_YELLOW;
        return SubtitleSetting.SUBTITLE_COLOR_BLACK;
    }

    private int chipForBackgroundColor(int color) {
        var primary = binding.primary;
        if (color == SubtitleSetting.SUBTITLE_BACKGROUND_DIM) return primary.backgroundDim.getId();
        if (color == SubtitleSetting.SUBTITLE_BACKGROUND_BLACK) return primary.backgroundBlack.getId();
        if (color == SubtitleSetting.SUBTITLE_BACKGROUND_GRAY) return primary.backgroundGray.getId();
        return primary.backgroundTransparent.getId();
    }

    private int backgroundColorForChip(int chipId) {
        var primary = binding.primary;
        if (chipId == primary.backgroundDim.getId()) return SubtitleSetting.SUBTITLE_BACKGROUND_DIM;
        if (chipId == primary.backgroundBlack.getId()) return SubtitleSetting.SUBTITLE_BACKGROUND_BLACK;
        if (chipId == primary.backgroundGray.getId()) return SubtitleSetting.SUBTITLE_BACKGROUND_GRAY;
        return Color.TRANSPARENT;
    }

    // ----------------------------------------------------------- formatters

    private String formatSize(float value) {
        return String.format(Locale.getDefault(), "%.0f%%", value * 100.0f);
    }

    private String formatPosition(float value) {
        return String.format(Locale.getDefault(), "%+.1f%%", value);
    }

    private String formatOffset(float offsetMs) {
        return String.format(Locale.getDefault(), "%+.1fs", offsetMs / 1000.0f);
    }

    private String formatPercent(float value) {
        return String.format(Locale.getDefault(), "%.0f%%", value * 100.0f);
    }

    private String formatSecondaryPosition(float value) {
        return String.format(Locale.getDefault(), "%.0f%%", value * 100.0f);
    }

    private String formatScale(float value) {
        return String.format(Locale.getDefault(), "%.2fx", value);
    }

    private String formatDecimal(float value) {
        return String.format(Locale.getDefault(), "%.1f", value);
    }

    private interface ValueFormatter {
        String format(float value);
    }
}
