package com.fongmi.android.tv.ui.dialog;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.method.DigitsKeyListener;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.databinding.DialogPartyVolumeBinding;
import com.fongmi.android.tv.databinding.DialogWatchPartyBinding;
import com.fongmi.android.tv.ui.activity.PlaybackActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.setting.WindowsFetchSetting;
import com.fongmi.android.tv.utils.Util;
import com.fongmi.android.tv.watchparty.InviteCode;
import com.fongmi.android.tv.watchparty.AudioRouteManager;
import com.fongmi.android.tv.watchparty.WatchPartyManager;
import com.fongmi.android.tv.watchparty.WatchPartyModels;
import com.fongmi.android.tv.watchparty.WatchPartySetting;
import com.fongmi.android.tv.watchparty.WatchPartySourceUrls;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class WatchPartyDialog extends BaseAlertDialog implements WatchPartyManager.Listener {

    private static final String MEDIA = "media";
    private static final String SERVER = "server";
    private static final String ROOM = "room";

    private final WatchPartyManager party = WatchPartyManager.get();
    private final Set<String> speakers = new HashSet<>();
    private DialogWatchPartyBinding binding;
    private WatchPartyModels.MediaDescriptor media;

    private final ActivityResultLauncher<Intent> scanInvite = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() != android.app.Activity.RESULT_OK || result.getData() == null) return;
        Uri uri = Uri.parse(result.getData().getStringExtra("address"));
        if (!"picktv".equalsIgnoreCase(uri.getScheme())) return;
        if (!"party".equalsIgnoreCase(uri.getHost())) return;
        binding.server.setText(uri.getQueryParameter("server"));
        binding.roomCode.setText(uri.getQueryParameter("room"));
    });

    private final ActivityResultLauncher<String> microphonePermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
        if (granted) party.setMicrophoneEnabled(true);
        else Notify.show(R.string.party_mic_off);
    });

    private final ActivityResultLauncher<String> bluetoothPermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
        if (granted) chooseAudioRoute();
    });

    public static WatchPartyDialog create(WatchPartyModels.MediaDescriptor media) {
        WatchPartyDialog dialog = new WatchPartyDialog();
        Bundle args = new Bundle();
        if (media != null) args.putString(MEDIA, App.gson().toJson(media));
        dialog.setArguments(args);
        return dialog;
    }

    public static WatchPartyDialog fromInvite(Uri uri) {
        WatchPartyDialog dialog = create(null);
        if (uri != null) {
            dialog.requireArguments().putString(SERVER, uri.getQueryParameter("server"));
            dialog.requireArguments().putString(ROOM, uri.getQueryParameter("room"));
        }
        return dialog;
    }

    public void show(FragmentActivity activity) {
        show(activity.getSupportFragmentManager(), "watch-party");
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogWatchPartyBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setView(getBinding().getRoot());
    }

    @Override
    protected void initView() {
        Bundle args = getArguments() == null ? Bundle.EMPTY : getArguments();
        if (args.containsKey(MEDIA)) media = App.gson().fromJson(args.getString(MEDIA), WatchPartyModels.MediaDescriptor.class);
        binding.server.setText(TextUtils.isEmpty(args.getString(SERVER)) ? WatchPartySetting.getServer() : args.getString(SERVER));
        binding.nickname.setText(WatchPartySetting.getNickname());
        binding.createKey.setText(WatchPartySetting.getCreateKey(requireContext()));
        binding.roomCode.setKeyListener(DigitsKeyListener.getInstance(WatchPartyModels.ROOM_CODE_ALPHABET));
        binding.roomCode.setText(args.getString(ROOM, ""));
        binding.create.setVisibility(media == null ? View.GONE : View.VISIBLE);
        // Quick join: a freshly copied invite is picked up when the join-only panel
        // opens. The create panel is left untouched so a pending invite never
        // hijacks room creation.
        if (media == null && !party.isJoined() && !args.containsKey(SERVER) && !args.containsKey(ROOM)) readClipboardInvite();
        binding.shareSources.setVisibility(media == null ? View.GONE : View.VISIBLE);
        binding.shareSources.setChecked(WatchPartySetting.isSourceSharingEnabled());
        binding.scan.setVisibility(Util.isLeanback() ? View.GONE : View.VISIBLE);
        binding.duck.setChecked(WatchPartySetting.isDuckingEnabled());
        binding.chatPopups.setChecked(WatchPartySetting.isChatPopupsEnabled());
        render();
    }

    @Override
    protected void initEvent() {
        binding.save.setOnClickListener(v -> saveSettings());
        binding.create.setOnClickListener(v -> createRoom());
        binding.join.setOnClickListener(v -> joinRoom());
        binding.scan.setOnClickListener(v -> scanInvite.launch(new Intent().setClassName(requireContext(), "com.fongmi.android.tv.ui.activity.ScanActivity")));
        binding.send.setOnClickListener(v -> sendChat());
        binding.messages.setOnClickListener(v -> { party.markChatRead(); render(); });
        binding.mic.setOnClickListener(v -> toggleMicrophone());
        binding.audioRoute.setOnClickListener(v -> requestAudioRoute());
        binding.duck.setOnCheckedChangeListener((button, checked) -> WatchPartySetting.setDuckingEnabled(checked));
        binding.chatPopups.setOnCheckedChangeListener((button, checked) -> party.setChatPopupsEnabled(checked));
        binding.shareSources.setOnCheckedChangeListener((button, checked) -> WatchPartySetting.setSourceSharingEnabled(checked));
        binding.requestControl.setOnClickListener(v -> party.requestControl());
        binding.manage.setOnClickListener(v -> hostActions());
        binding.mix.setOnClickListener(v -> PartyMixDialog.show(requireContext()));
        binding.share.setOnClickListener(v -> share());
        binding.leave.setOnClickListener(v -> { party.leave(); dismiss(); });
        binding.close.setOnClickListener(v -> party.closeRoom(done -> { if (done) dismiss(); }));
        party.addListener(this);
    }

    private boolean saveSettings() {
        String nickname = text(binding.nickname);
        String server = WatchPartySetting.normalizeServer(text(binding.server));
        if (server.isEmpty()) {
            Notify.show(R.string.party_invalid_server);
            return false;
        }
        if (nickname.isEmpty()) {
            Notify.show(R.string.party_invalid_nickname);
            return false;
        }
        binding.server.setText(server);
        WatchPartySetting.setServer(server);
        WatchPartySetting.setNickname(nickname);
        WatchPartySetting.setCreateKey(requireContext(), text(binding.createKey));
        Notify.show(R.string.party_config_saved);
        return true;
    }

    private void createRoom() {
        if (blockedByWindowsFetch()) return;
        if (!saveSettings() || media == null) return;
        String code = WatchPartyModels.normalizeRoomCode(text(binding.roomCode));
        if (!code.isEmpty() && !WatchPartyModels.isValidRoomCode(code)) { Notify.show(R.string.party_code); return; }
        if (!(getActivity() instanceof PlaybackActivity playbackActivity)) return;
        WatchPartyModels.PlaybackState playback = playbackActivity.captureWatchPartyState();
        if (playback == null) return;
        boolean shareSources = binding.shareSources.isChecked();
        if (shareSources && hasUnshareableSource()) Notify.show(R.string.party_source_not_shareable);
        setBusy(true);
        party.create(code, media, playback, shareSources, success -> {
            if (!isAdded()) return;
            setBusy(false);
            if (success) copyInvite();
        });
    }

    /** Reads a shared invite from the clipboard and joins immediately when possible. */
    private void readClipboardInvite() {
        InviteCode.Invite invite;
        try {
            CharSequence clip = Util.getClipText();
            invite = InviteCode.parse(clip == null ? null : clip.toString());
        } catch (Exception e) {
            return;
        }
        if (invite == null) return;
        binding.server.setText(invite.server);
        binding.roomCode.setText(invite.room);
        if (WatchPartySetting.isValidServer(invite.server) && !text(binding.nickname).isEmpty() && !party.isJoined()) {
            Notify.show(R.string.party_invite_joining);
            joinRoom();
        } else {
            Notify.show(R.string.party_invite_found);
        }
    }

    /** After a room is created, its invite string is put on the clipboard for sharing. */
    private void copyInvite() {
        String room = party.getRoomCode();
        if (TextUtils.isEmpty(room)) return;
        Util.copy(InviteCode.uri(WatchPartySetting.getServer(), room));
    }

    private void joinRoom() {
        if (blockedByWindowsFetch()) return;
        if (!saveSettings()) return;
        String code = WatchPartyModels.normalizeRoomCode(text(binding.roomCode));
        if (!WatchPartyModels.isValidRoomCode(code)) { Notify.show(R.string.party_code); return; }
        setBusy(true);
        party.join(code, success -> {
            if (!isAdded()) return;
            setBusy(false);
            if (success && media == null) launchRoomMedia();
        });
    }

    /** Windows-fetch mode plays a locally transcoded stream, which cannot stay in sync with a room. */
    private boolean blockedByWindowsFetch() {
        if (!WindowsFetchSetting.isEnabled()) return false;
        Notify.show(R.string.party_windows_fetch_blocked);
        return true;
    }

    private void launchRoomMedia() {
        if (!isAdded() || getActivity() == null) return;
        WatchPartyModels.Snapshot snapshot = party.getSnapshot();
        if (snapshot == null || snapshot.room.playback == null) return;
        WatchPartyModels.MediaDescriptor item = snapshot.room.playback.media;
        if (!VodConfig.get().getSite(item.siteKey).isEmpty()) {
            VideoActivity.start(requireActivity(), item.siteKey, item.vodId, item.vodName, item.vodPic, item.episodeName);
            return;
        }
        setBusy(true);
        party.ensureMediaSource(item, success -> {
            setBusy(false);
            if (success && isAdded()) VideoActivity.start(requireActivity(), item.siteKey, item.vodId, item.vodName, item.vodPic, item.episodeName);
        });
    }

    private boolean hasUnshareableSource() {
        String vod = VodConfig.getUrl();
        String live = LiveConfig.getUrl();
        return !vod.isEmpty() && WatchPartySourceUrls.normalize(vod).isEmpty() || !live.isEmpty() && WatchPartySourceUrls.normalize(live).isEmpty();
    }

    private void setBusy(boolean busy) {
        if (binding == null) return;
        binding.create.setEnabled(!busy);
        binding.join.setEnabled(!busy);
        binding.save.setEnabled(!busy);
        binding.shareSources.setEnabled(!busy);
    }

    private void sendChat() {
        String message = text(binding.chat);
        if (message.isEmpty()) return;
        binding.send.setEnabled(false);
        party.sendChat(message, success -> {
            binding.send.setEnabled(true);
            if (success) binding.chat.setText("");
        });
    }

    private void toggleMicrophone() {
        if (party.isMicrophoneEnabled()) { party.setMicrophoneEnabled(false); return; }
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) party.setMicrophoneEnabled(true);
        else microphonePermission.launch(Manifest.permission.RECORD_AUDIO);
    }

    private void requestAudioRoute() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            chooseAudioRoute();
        }
    }

    private void chooseAudioRoute() {
        List<AudioRouteManager.Route> routes = AudioRouteManager.routes(requireContext());
        String[] labels = routes.stream().map(AudioRouteManager.Route::name).toArray(String[]::new);
        new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.party_audio_route).setItems(labels, (dialog, which) -> {
            if (!AudioRouteManager.select(requireContext(), routes.get(which))) Notify.show(R.string.party_route_failed);
        }).show();
    }

    private void hostActions() {
        List<String> actions = new ArrayList<>();
        if (!party.isActiveController()) actions.add(getString(R.string.party_reclaim_control));
        actions.add(getString(R.string.party_mute_all));
        actions.add(getString(R.string.party_manage_member));
        new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.party_manage).setItems(actions.toArray(new String[0]), (dialog, which) -> {
            String action = actions.get(which);
            if (action.equals(getString(R.string.party_reclaim_control))) party.transferControl(party.getParticipantId());
            else if (action.equals(getString(R.string.party_mute_all))) party.moderate("", "mute_all");
            else selectParticipant();
        }).show();
    }

    private void selectParticipant() {
        List<WatchPartyModels.Participant> participants = new ArrayList<>();
        for (WatchPartyModels.Participant p : party.participants()) if (!p.id.equals(party.getParticipantId())) participants.add(p);
        if (participants.isEmpty()) return;
        String[] names = participants.stream().map(p -> p.nickname).toArray(String[]::new);
        new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.party_members).setItems(names, (dialog, which) -> manage(participants.get(which))).show();
    }

    private void manage(WatchPartyModels.Participant participant) {
        String[] actions = {getString(participant.canControl ? R.string.party_revoke_control : R.string.party_grant_control), getString(participant.micBlocked ? R.string.party_allow_mic : R.string.party_block_mic), getString(R.string.party_kick)};
        new MaterialAlertDialogBuilder(requireContext()).setTitle(participant.nickname).setItems(actions, (dialog, which) -> {
            if (which == 0) party.setPlaybackControl(participant.id, !participant.canControl);
            else if (which == 1) party.moderate(participant.id, participant.micBlocked ? "allow_mic" : "block_mic");
            else party.moderate(participant.id, "kick");
        }).show();
    }

    private void share() {
        String invite = InviteCode.uri(WatchPartySetting.getServer(), party.getRoomCode());
        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, invite);
        startActivity(Intent.createChooser(intent, getString(R.string.party_share)));
    }

    private void render() {
        if (!isAdded()) return;
        WatchPartyModels.Snapshot snapshot = party.getSnapshot();
        boolean joined = snapshot != null;
        binding.configGroup.setVisibility(joined ? View.GONE : View.VISIBLE);
        binding.roomGroup.setVisibility(joined ? View.VISIBLE : View.GONE);
        if (!joined) return;
        binding.title.setText(getString(R.string.party_room, snapshot.room.code));
        String controller = participantName(snapshot.room.controllerId);
        binding.status.setText(party.isActiveController() ? getString(R.string.party_controller) : party.canControl() ? getString(R.string.party_can_control, controller) : getString(R.string.party_following, controller));
        String invite = InviteCode.uri(WatchPartySetting.getServer(), snapshot.room.code);
        if (!invite.equals(binding.qr.getTag())) {
            binding.qr.setTag(invite);
            binding.qr.setImageBitmap(InviteCode.bitmap(invite, 360));
        }
        binding.qr.setVisibility(View.VISIBLE);
        binding.mic.setText(party.isMicrophoneEnabled() ? R.string.party_mute : R.string.party_unmute);
        binding.requestControl.setVisibility(party.canControl() ? View.GONE : View.VISIBLE);
        binding.manage.setVisibility(party.isHost() ? View.VISIBLE : View.GONE);
        binding.mix.setVisibility(View.VISIBLE);
        binding.close.setVisibility(party.isHost() ? View.VISIBLE : View.GONE);
        binding.share.setVisibility(View.VISIBLE);

        renderMembers(snapshot);
        renderMessages(snapshot.messages);
        binding.unread.setText(party.getUnreadCount() == 0 ? getString(R.string.party_unread_zero) : getString(R.string.party_unread, party.getUnreadCount()));
    }

    private void renderMembers(WatchPartyModels.Snapshot snapshot) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        text.append(getString(R.string.party_members)).append(" (").append(String.valueOf(snapshot.participants.size())).append(")  ·  ").append(getString(R.string.party_members_hint)).append('\n');
        String self = party.getParticipantId();
        for (WatchPartyModels.Participant p : snapshot.participants) {
            text.append(speakers.contains(p.id) ? "> " : "- ");
            int start = text.length();
            text.append(p.nickname);
            int end = text.length();
            // The local user has no remote voice track, so only other members are clickable.
            if (!p.id.equals(self)) text.setSpan(clickableParticipant(p), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (p.id.equals(snapshot.room.hostId)) text.append(' ').append(getString(R.string.party_badge_host));
            if (p.canControl && !p.id.equals(snapshot.room.hostId)) text.append(' ').append(getString(R.string.party_badge_control));
            if (p.id.equals(snapshot.room.controllerId)) text.append(' ').append(getString(R.string.party_badge_syncing));
            if (p.micBlocked) text.append(' ').append(getString(R.string.party_badge_muted));
            text.append('\n');
        }
        binding.members.setText(text);
        binding.members.setMovementMethod(LinkMovementMethod.getInstance());
        binding.members.setHighlightColor(Color.TRANSPARENT);
    }

    private ClickableSpan clickableParticipant(WatchPartyModels.Participant participant) {
        return new ClickableSpan() {
            @Override
            public void onClick(@NonNull View widget) {
                showRemoteVolume(participant);
            }

            @Override
            public void updateDrawState(@NonNull TextPaint ds) {
                super.updateDrawState(ds);
                ds.setColor(ds.linkColor);
                ds.setUnderlineText(true);
            }
        };
    }

    /** Opens the per-participant remote voice volume slider. */
    private void showRemoteVolume(WatchPartyModels.Participant participant) {
        DialogPartyVolumeBinding volume = DialogPartyVolumeBinding.inflate(getLayoutInflater());
        int percent = Math.round(party.getRemoteVolume(participant.id) * 100f);
        volume.volume.setValue(percent);
        volume.volumeValue.setText(getString(R.string.party_remote_volume_value, percent));
        volume.volume.addOnChangeListener((slider, value, fromUser) -> {
            int current = Math.round(value);
            volume.volumeValue.setText(getString(R.string.party_remote_volume_value, current));
            if (fromUser) party.setRemoteVolume(participant.id, value / 100f);
        });
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.party_remote_volume, participant.nickname))
                .setView(volume.getRoot())
                .setNegativeButton(R.string.party_remote_volume_reset, (dialog, which) -> party.setRemoteVolume(participant.id, 1f))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void renderMessages(List<WatchPartyModels.ChatMessage> messages) {
        StringBuilder text = new StringBuilder();
        if (messages == null) messages = List.of();
        int start = Math.max(0, messages.size() - 8);
        DateFormat format = android.text.format.DateFormat.getTimeFormat(requireContext());
        for (int i = start; i < messages.size(); i++) {
            WatchPartyModels.ChatMessage message = messages.get(i);
            text.append(format.format(new Date(message.createdAt))).append(' ').append(message.nickname).append(": ").append(message.text).append('\n');
        }
        binding.messages.setText(text.toString().trim());
    }

    private String participantName(String id) {
        for (WatchPartyModels.Participant p : party.participants()) if (p.id.equals(id)) return p.nickname;
        return id;
    }

    private String text(android.widget.TextView view) {
        return view.getText() == null ? "" : view.getText().toString().trim();
    }

    @Override public void onSessionChanged(WatchPartyModels.Snapshot snapshot) { render(); }
    @Override public void onControllerChanged() { render(); }
    @Override public void onChat(WatchPartyModels.ChatMessage message) { render(); }
    @Override public void onMicrophoneChanged(boolean enabled) { render(); }
    @Override public void onActiveSpeakers(List<String> participantIds) { speakers.clear(); speakers.addAll(participantIds); render(); }

    @Override
    public void onStart() {
        super.onStart();
        party.setChatPanelVisible(true);
    }

    @Override
    public void onStop() {
        party.setChatPanelVisible(false);
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        party.setChatPanelVisible(false);
        party.removeListener(this);
        super.onDestroyView();
    }
}
