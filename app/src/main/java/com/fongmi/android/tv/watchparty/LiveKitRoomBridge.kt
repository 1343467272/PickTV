package com.fongmi.android.tv.watchparty

import android.content.Context
import io.livekit.android.AudioOptions
import io.livekit.android.AudioType
import io.livekit.android.ConnectOptions
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private const val DEFAULT_REMOTE_VOLUME = 1.0

class LiveKitRoomBridge(context: Context, private val listener: Listener) {
    interface Listener {
        fun onConnected(source: LiveKitRoomBridge)
        fun onDisconnected(source: LiveKitRoomBridge, error: String?)
        fun onData(source: LiveKitRoomBridge, data: ByteArray, topic: String?)
        fun onActiveSpeakers(source: LiveKitRoomBridge, participantIds: List<String>)
        fun onMicrophoneChanged(source: LiveKitRoomBridge, enabled: Boolean, error: String?)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val room: Room = LiveKit.create(
        context.applicationContext,
        // Keep the audio recording stack from being warmed up ahead of an actual publish.
        // MediaAudioType keeps the app in MODE_NORMAL/USAGE_MEDIA so movie audio follows A2DP
        // instead of the Bluetooth call (SCO) channel when headphones connect. LiveKit defaults
        // to CallAudioType (MODE_IN_COMMUNICATION), which reroutes all in-process playback.
        overrides = LiveKitOverrides(
            audioOptions = AudioOptions(
                audioOutputType = AudioType.MediaAudioType(),
                disableAudioPrewarming = true,
            ),
        ),
    )
    private var eventsJob: Job? = null
    @Volatile private var microphoneRequested = false
    private val remoteVolumes = ConcurrentHashMap<String, Double>()
    @Volatile private var mixPercent = WatchPartyMix.NEUTRAL

    fun connect(url: String, token: String) {
        if (url.isBlank() || token.isBlank()) return
        eventsJob?.cancel()
        eventsJob = scope.launch {
            room.events.events.collect { event ->
                when (event) {
                    is RoomEvent.Connected, is RoomEvent.Reconnected -> listener.onConnected(this@LiveKitRoomBridge)
                    is RoomEvent.Disconnected -> listener.onDisconnected(this@LiveKitRoomBridge, null)
                    is RoomEvent.DataReceived -> listener.onData(this@LiveKitRoomBridge, event.data, event.topic)
                    is RoomEvent.TrackSubscribed -> {
                        val identity = event.participant.identity?.value
                        if (identity != null) (event.track as? RemoteAudioTrack)?.setVolume(effectiveVolume(identity))
                    }
                    is RoomEvent.ActiveSpeakersChanged -> listener.onActiveSpeakers(this@LiveKitRoomBridge, event.speakers.mapNotNull { it.identity?.value })
                    else -> Unit
                }
            }
        }
        scope.launch {
            try {
                // Never let the SDK publish the microphone on connect: the local user owns the
                // microphone toggle, and an implicit publication would keep the mic busy.
                room.connect(url, token, ConnectOptions(audio = false))
                applyMicrophone(microphoneRequested)
                listener.onMicrophoneChanged(this@LiveKitRoomBridge, microphoneRequested, null)
            } catch (error: Throwable) {
                listener.onDisconnected(this@LiveKitRoomBridge, error.message)
            }
        }
    }

    fun setMicrophoneEnabled(enabled: Boolean) {
        microphoneRequested = enabled
        scope.launch {
            try {
                applyMicrophone(enabled)
                listener.onMicrophoneChanged(this@LiveKitRoomBridge, enabled, null)
            } catch (error: Throwable) {
                microphoneRequested = false
                listener.onMicrophoneChanged(this@LiveKitRoomBridge, false, error.message)
            }
        }
    }

    /** The member's own slider value (0.0-2.0), before the room-wide mix is applied. */
    fun getRemoteVolume(identity: String): Double = remoteVolumes[identity] ?: DEFAULT_REMOTE_VOLUME

    fun setRemoteVolume(identity: String, volume: Double) {
        remoteVolumes[identity] = volume.coerceIn(0.0, WatchPartyRemoteVolume.MAX.toDouble())
        applyVolume(identity)
    }

    /**
     * The voice end of the room-wide voice/video mix. It multiplies every member's own slider
     * value, and the product stays inside the same 0.0-2.0 cap.
     */
    fun setMixPercent(percent: Int) {
        mixPercent = WatchPartyMix.clamp(percent)
        for (participant in room.remoteParticipants.values) {
            val identity = participant.identity?.value ?: continue
            applyVolume(identity)
        }
    }

    private fun effectiveVolume(identity: String): Double =
        WatchPartyMix.effectiveRemoteGain((remoteVolumes[identity] ?: DEFAULT_REMOTE_VOLUME).toFloat(), mixPercent).toDouble()

    private fun applyVolume(identity: String) {
        for (participant in room.remoteParticipants.values) {
            if (participant.identity?.value != identity) continue
            for ((_, track) in participant.audioTrackPublications) (track as? RemoteAudioTrack)?.setVolume(effectiveVolume(identity))
        }
    }

    /**
     * Muting a microphone publication does not release the device microphone: LiveKit only
     * disables the media track locally and keeps the AudioRecord open, so the OS still reports
     * the mic as in use and other apps (voice input methods, SpeechRecognizer) cannot record.
     *
     * Unpublishing with stopOnUnpublish = true stops the track and hands the microphone back.
     */
    private suspend fun applyMicrophone(enabled: Boolean) {
        val participant = room.localParticipant
        if (enabled) {
            participant.setMicrophoneEnabled(true)
            return
        }
        val track = participant.getTrackPublication(Track.Source.MICROPHONE)?.track
        if (track != null) participant.unpublishTrack(track, true)
        else participant.setMicrophoneEnabled(false)
    }

    fun disconnect() {
        // Stop our coroutines before tearing the room down so nothing touches released resources.
        eventsJob?.cancel()
        scope.cancel()
        room.disconnect()
        room.release()
    }
}
