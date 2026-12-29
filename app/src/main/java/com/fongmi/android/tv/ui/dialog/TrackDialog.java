package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.view.Display;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Tracks;
import androidx.media3.ui.DefaultTrackNameProvider;
import androidx.media3.ui.TrackNameProvider;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.databinding.DialogTrackBinding;
import com.fongmi.android.tv.player.AudioProbe;
import com.fongmi.android.tv.player.DisplayHdr;
import com.fongmi.android.tv.player.PlayerHelper;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.StreamBitrate;
import com.fongmi.android.tv.player.VideoProbe;
import com.fongmi.android.tv.player.subtitle.DualTextTrackSelector;
import com.fongmi.android.tv.player.subtitle.LibassBridge;
import com.fongmi.android.tv.setting.SubtitleSetting;
import com.fongmi.android.tv.ui.activity.PlaybackActivity;
import com.fongmi.android.tv.ui.adapter.TrackAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.FileChooser;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class TrackDialog extends BaseBottomSheetDialog implements TrackAdapter.OnClickListener, TrackAdapter.OnLongClickListener {

    /** Transient markers for the rows that represent externally loaded subtitle files. */
    private static final String EXTERNAL_PRIMARY_KEY = "external-primary";
    private static final String EXTERNAL_SECONDARY_KEY = "external-secondary";

    private final TrackNameProvider provider;
    private final TrackAdapter adapter;
    private DialogTrackBinding binding;
    private PlayerManager player;
    private int type;

    public static TrackDialog create() {
        return new TrackDialog();
    }

    public TrackDialog() {
        this.adapter = new TrackAdapter(this).click(this::onItemLongClick);
        this.provider = new DefaultTrackNameProvider(App.get().getResources());
    }

    public TrackDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    public TrackDialog type(int type) {
        this.type = type;
        return this;
    }

    public void show(FragmentActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof TrackDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    private boolean hasChoose() {
        return type == C.TRACK_TYPE_TEXT && player.isVod();
    }

    private boolean hasText() {
        return type == C.TRACK_TYPE_TEXT && player.haveTrack(type);
    }

    private boolean hasAudio() {
        return type == C.TRACK_TYPE_AUDIO && player.haveTrack(type);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogTrackBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setAdapter(adapter.addAll(getTrack()));
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        binding.title.setText(ResUtil.getStringArray(R.array.select_track)[type - 1]);
        binding.recycler.post(() -> binding.recycler.scrollToPosition(adapter.getSelected()));
        binding.recycler.setVisibility(adapter.getItemCount() == 0 ? View.GONE : View.VISIBLE);
        boolean text = type == C.TRACK_TYPE_TEXT;
        boolean audio = type == C.TRACK_TYPE_AUDIO;
        boolean video = type == C.TRACK_TYPE_VIDEO;
        binding.offset.setVisibility(text || hasText() || hasAudio() ? View.VISIBLE : View.GONE);
        binding.choose.setVisibility(hasChoose() ? View.VISIBLE : View.GONE);
        binding.search.setVisibility(hasChoose() ? View.VISIBLE : View.GONE);
        // The subtitle settings entry is always available for the text dialog, even
        // when the current media carries no text track: size, position, font,
        // bilingual split and embedded-secondary options must stay reachable.
        // The secondary subtitle is configured from the same settings panel as the
        // primary one (size, position, alpha, on/off), so this dialog only offers
        // that single entry instead of its own duplicate buttons.
        binding.subtitle.setVisibility(text ? View.VISIBLE : View.GONE);
        binding.summary.setVisibility(text ? View.VISIBLE : View.GONE);
        if (text) binding.summary.setText(getSubtitleSummary());
        if (audio) showAudioInfo();
        if (video) showVideoInfo();
    }

    /**
     * The video dialog is where a user checks whether the site's "1080P" label is real, so the
     * summary reports the measured picture, whether the renderer outputs it unscaled, and what the
     * panel itself can do with HDR.
     */
    private void showVideoInfo() {
        Tracks tracks = player.getCurrentTracks();
        String info = VideoProbe.describe(tracks, player.getVideoWidth(), player.getVideoHeight());
        String panel = DisplayHdr.describe(display());
        if (!info.isEmpty() && !panel.isEmpty()) info = info + "\n" + ResUtil.getString(R.string.video_info_display, panel);
        binding.summary.setText(info);
        binding.summary.setVisibility(info.isEmpty() ? View.GONE : View.VISIBLE);
        if (!info.isEmpty() && !VideoProbe.hasBitrate(tracks)) estimateBitrate(info);
    }

    /** Cloud-drive streams declare no bitrate; report size ÷ duration instead of leaving a blank. */
    private void estimateBitrate(String info) {
        StreamBitrate.estimate(player.getUrl(), player.getHeaders(), player.getDuration(), text -> {
            if (text.isEmpty() || !isAdded() || binding == null) return;
            binding.summary.setText(info + "\n" + ResUtil.getString(R.string.video_info_bitrate_estimate, text));
        });
    }

    /** The display this dialog is drawn on; {@code getDisplay()} needs API 30, older use WindowManager. */
    @SuppressWarnings("deprecation")
    private Display display() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return requireActivity().getDisplay();
        return requireActivity().getWindowManager().getDefaultDisplay();
    }

    /**
     * The audio dialog is where a user wonders whether the track is worth a high-bitrate Bluetooth
     * codec, so the summary line reports the real source format and the link's upper bound.
     */
    private void showAudioInfo() {
        String info = AudioProbe.describe(player.getCurrentTracks());
        binding.summary.setText(info);
        binding.summary.setVisibility(info.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** "主：… 副：…" summary shown above the text track list. */
    private String getSubtitleSummary() {
        return ResUtil.getString(R.string.subtitle_summary, getPrimaryName(), getSecondaryName());
    }

    private String getPrimaryName() {
        if (requireActivity() instanceof PlaybackActivity activity && activity.isExternalPrimaryActive()) return activity.getExternalPrimaryName();
        for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
            if (group.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int i = 0; i < group.length; i++) if (group.isTrackSelected(i)) return provider.getTrackName(group.getTrackFormat(i));
        }
        return ResUtil.getString(R.string.subtitle_summary_off);
    }

    private String getSecondaryName() {
        if (SubtitleSetting.isSecondaryEnabled() && !SubtitleSetting.getSecondaryTrackId().isEmpty()) {
            String name = Uri.parse(SubtitleSetting.getSecondaryTrackId()).getLastPathSegment();
            return name == null || name.isEmpty() ? ResUtil.getString(R.string.subtitle_summary_off) : name;
        }
        if (SubtitleSetting.isEmbeddedSecondaryEnabled()) {
            Format format = DualTextTrackSelector.getSecondaryFormat();
            if (format != null) return provider.getTrackName(format);
        }
        return ResUtil.getString(R.string.subtitle_summary_off);
    }

    @Override
    protected void initEvent() {
        binding.offset.setOnClickListener(this::onOffset);
        binding.choose.setOnClickListener(this::onChoose);
        binding.search.setOnClickListener(this::onSearch);
        binding.subtitle.setOnClickListener(this::onSubtitle);

    }

    private void onOffset(View view) {
        OffsetDialog.create().player(player).type(type).show(requireActivity());
        dismiss();
    }

    private void onSearch(View view) {
        SubtitleSearchDialog.create().player(player).show(requireActivity());
        dismiss();
    }

    private void onChoose(View view) {
        FileChooser.from(launcher).show(new String[]{MimeTypes.APPLICATION_SUBRIP, MimeTypes.TEXT_SSA, MimeTypes.TEXT_VTT, MimeTypes.APPLICATION_TTML, "text/*", "application/octet-stream"});
        player.pause();
    }

    private void onSubtitle(View view) {
        Listener listener = (Listener) requireActivity();
        App.post(listener::onSubtitleClick, 100);
        dismiss();
    }


    private List<Track> getTrack() {
        List<Track> items = new ArrayList<>();
        addTrack(items);
        return items;
    }

    /** True when the embedded track is currently rendering as the secondary subtitle. */
    private boolean isSecondaryTrack(Format format) {
        if (!SubtitleSetting.isEmbeddedSecondaryEnabled()) return false;
        String explicit = SubtitleSetting.getEmbeddedSecondaryKey();
        if (!explicit.isEmpty()) return explicit.equals(DualTextTrackSelector.keyOf(format));
        Format secondary = DualTextTrackSelector.getSecondaryFormat();
        return secondary != null && secondary.equals(format);
    }

    /** Long pressing a text track pins it as the secondary subtitle (or unpins it). */
    public boolean onItemLongClick(Track item) {
        // Long pressing the loaded primary reuses that same file as the secondary.
        if (EXTERNAL_PRIMARY_KEY.equals(item.getFormatKey())) {
            if (!(requireActivity() instanceof PlaybackActivity activity)) return false;
            if (!activity.promoteExternalPrimaryToSecondary()) return false;
            Notify.show(R.string.subtitle_secondary_applied);
            dismiss();
            return true;
        }
        // The loaded secondary file has no embedded identity to pin.
        if (EXTERNAL_SECONDARY_KEY.equals(item.getFormatKey())) return false;
        if (type != C.TRACK_TYPE_TEXT || item.getFormatKey().isEmpty()) return false;
        if (!(requireActivity() instanceof PlaybackActivity playback)) return false;
        if (SubtitleSetting.getEmbeddedSecondaryKey().equals(item.getFormatKey())) {
            SubtitleSetting.putEmbeddedSecondaryKey("");
            Notify.show(R.string.subtitle_secondary_cleared);
        } else {
            // An explicitly pinned embedded track replaces any secondary file.
            SubtitleSetting.putSecondaryEnabled(false);
            SubtitleSetting.putSecondaryTrackId("");
            SubtitleSetting.putEmbeddedSecondaryKey(item.getFormatKey());
            SubtitleSetting.putEmbeddedSecondaryEnabled(true);
            Notify.show(R.string.subtitle_secondary_applied);
        }
        playback.refreshEmbeddedSecondary();
        dismiss();
        return true;
    }

    private void addTrack(List<Track> items) {
        addExternalPrimary(items);
        addExternalSecondary(items);
        List<Tracks.Group> groups = player.getCurrentTracks().getGroups();
        for (int i = 0; i < groups.size(); i++) {
            Tracks.Group trackGroup = groups.get(i);
            if (trackGroup.getType() != type) continue;
            for (int j = 0; j < trackGroup.length; j++) {
                Format format = trackGroup.getTrackFormat(j);
                String name = provider.getTrackName(format);
                // Video rows carry the measured resolution (plus codec/fps/bitrate/HDR) instead of
                // the provider's raw dump, so the dialog shows what the picture really is. The
                // persisted `format` string is left untouched: it is the identity used to restore
                // a saved selection.
                Track item = new Track(type, type == C.TRACK_TYPE_VIDEO ? VideoProbe.title(format, name) : name, PlayerHelper.describeFormat(format));
                if (type == C.TRACK_TYPE_VIDEO) item.setDetail(VideoProbe.detail(format));
                item.setSelected(trackGroup.isTrackSelected(j));
                item.setFormatKey(DualTextTrackSelector.keyOf(format));
                if (type == C.TRACK_TYPE_TEXT) {
                    if (item.isSelected()) item.setMark(ResUtil.getString(R.string.subtitle_mark_primary));
                    else if (isSecondaryTrack(format)) item.setMark(ResUtil.getString(R.string.subtitle_mark_secondary));
                }
                items.add(item);
            }
        }
    }

    /**
     * An externally loaded primary subtitle is not a Media3 track, so it would never be
     * listed even though it owns the overlay. Show it as the selected row instead of
     * leaving the list empty while a subtitle is clearly playing.
     */
    private void addExternalPrimary(List<Track> items) {
        if (type != C.TRACK_TYPE_TEXT) return;
        if (!(requireActivity() instanceof PlaybackActivity activity) || !activity.isExternalPrimaryActive()) return;
        String name = activity.getExternalPrimaryName();
        if (name == null || name.isEmpty()) return;
        Track item = new Track(type, name, "");
        item.setSelected(true);
        item.setMark(ResUtil.getString(R.string.subtitle_mark_primary));
        item.setFormatKey(EXTERNAL_PRIMARY_KEY);
        items.add(item);
    }

    /** The externally loaded secondary file is not a Media3 track either. */
    private void addExternalSecondary(List<Track> items) {
        if (type != C.TRACK_TYPE_TEXT) return;
        if (!(requireActivity() instanceof PlaybackActivity activity) || !activity.isSecondaryAssSubtitleEnabled()) return;
        String name = Uri.parse(SubtitleSetting.getSecondaryTrackId()).getLastPathSegment();
        if (name == null || name.isEmpty()) return;
        Track item = new Track(type, name, "");
        item.setSelected(true);
        item.setMark(ResUtil.getString(R.string.subtitle_mark_secondary));
        item.setFormatKey(EXTERNAL_SECONDARY_KEY);
        items.add(item);
    }

    @Override
    public void onItemClick(Track item) {
        PlaybackActivity activity = null;
        if (requireActivity() instanceof PlaybackActivity playback) activity = playback;
        // Tapping a loaded subtitle unloads exactly that one; the other track stays.
        if (EXTERNAL_SECONDARY_KEY.equals(item.getFormatKey())) {
            if (activity == null) return;
            activity.disableSecondaryAssSubtitle();
            Notify.show(R.string.subtitle_secondary_cleared);
            dismiss();
            return;
        }
        if (EXTERNAL_PRIMARY_KEY.equals(item.getFormatKey())) {
            if (activity == null) return;
            activity.clearPrimaryAssSubtitle();
            dismiss();
            return;
        }
        // Choosing an embedded track replaces an externally loaded primary subtitle;
        // tapping the row that is already selected clears the text track instead
        // (the adapter toggles the selection before this callback).
        if (activity != null) activity.clearPrimaryAssSubtitle();
        player.setTrack(Arrays.asList(item.key(player.getKey()).save()));
        dismiss();
    }

    private final ActivityResultLauncher<Intent> launcher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) return;
        Uri uri = result.getData().getData();
        try {
            requireActivity().getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (RuntimeException ignored) {
            // Some document providers grant only activity-lifetime access.
        }
        chooseSubtitleRole(uri);
    });

    /** A locally picked subtitle can be applied as either the primary or the secondary track. */
    private void chooseSubtitleRole(Uri uri) {
        String path = FileChooser.getPathFromUri(uri);
        boolean secondary = requireActivity() instanceof PlaybackActivity && LibassBridge.isAvailable();
        List<String> actions = new ArrayList<>();
        actions.add(ResUtil.getString(R.string.subtitle_apply_primary));
        if (secondary) actions.add(ResUtil.getString(R.string.subtitle_apply_secondary));
        new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(path == null ? FileUtil.getDisplayName(uri) : new File(path).getName())
                .setItems(actions.toArray(new String[0]), (dialog, which) -> applySubtitle(uri, path, which == 1))
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private void applySubtitle(Uri uri, String path, boolean secondary) {
        if (requireActivity() instanceof PlaybackActivity activity) {
            if (secondary) {
                activity.loadSecondaryAssSubtitle(uri);
                Notify.show(R.string.subtitle_secondary_applied);
            } else {
                // Straight into the primary libass overlay: no media reload.
                activity.applyPrimarySubtitle(uri, path, path == null ? FileUtil.getDisplayName(uri) : new File(path).getName(), "");
            }
        } else if (secondary) {
            return;
        } else if (path != null) {
            player.setSub(Sub.from(path));
        } else {
            player.setSub(Sub.create(FileUtil.getDisplayName(uri), uri.toString(), "", PlayerHelper.getSubtitleMimeType(uri.toString())));
        }
        dismiss();
    }

    public interface Listener {

        void onSubtitleClick();
    }
}
