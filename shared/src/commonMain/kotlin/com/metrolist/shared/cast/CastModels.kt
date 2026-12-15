package com.metrolist.shared.cast

import com.metrolist.shared.playback.MusicQueueEntry
import com.metrolist.shared.playback.MusicQueueState

const val LOCAL_WEB_CAST_DEVICE_ID = "local-web-player"
const val TV_RECEIVER_DEVICE_ID_PREFIX = "tv-receiver:"
const val TV_RECEIVER_ENDPOINT_PREFIX = "tv-receiver://"

enum class CastProtocol {
    FCAST,
    GOOGLE_CAST,
    DLNA,
    SONOS,
    LOCAL_WEB,
}

enum class GoogleCastMode(
    val storageValue: String,
) {
    AUDIO_ONLY("audio_only"),
    LYRICS_VIDEO("lyrics_video"),
    WEB_LYRICS("web_lyrics"),
    ;

    companion object {
        fun fromStorage(value: String?): GoogleCastMode? = entries.firstOrNull { it.storageValue == value }
    }
}

enum class CastWebLyricsTheme(
    val storageValue: String,
) {
    SPLIT("split"),
    FULL_LYRICS("full_lyrics"),
    MINIMAL("minimal"),
    VINYL("vinyl"),
    PURE_BLACK("pure_black"),
    ;

    companion object {
        fun fromStorage(value: String?): CastWebLyricsTheme = entries.firstOrNull { it.storageValue == value } ?: SPLIT
    }
}

enum class CastWebLyricsFontScale(
    val storageValue: String,
) {
    SMALL("small"),
    NORMAL("normal"),
    LARGE("large"),
    EXTRA_LARGE("extra_large"),
    ;

    companion object {
        fun fromStorage(value: String?): CastWebLyricsFontScale = entries.firstOrNull { it.storageValue == value } ?: NORMAL
    }
}

enum class CastRemoteActionType {
    PLAY,
    PAUSE,
    TOGGLE_PLAY_PAUSE,
    NEXT,
    PREVIOUS,
    SEEK_TO,
    SEEK_BY,
    DISCONNECT,
}

data class CastRemoteAction(
    val type: CastRemoteActionType,
    val positionMs: Long = 0L,
)

data class CastDevice(
    val id: String,
    val name: String,
    val protocol: CastProtocol,
    val host: String,
    val port: Int,
    val endpoint: String? = null,
)

val CastDevice.isTvReceiver: Boolean
    get() = id.startsWith(TV_RECEIVER_DEVICE_ID_PREFIX) || endpoint?.startsWith(TV_RECEIVER_ENDPOINT_PREFIX) == true

enum class CastConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
}

enum class CastError {
    DISCOVERY_FAILED,
    NO_MEDIA,
    UNSUPPORTED_STREAM,
    CONNECTION_FAILED,
    PLAYBACK_FAILED,
    STREAM_PORT_UNAVAILABLE,
    STREAM_UNREACHABLE,
    BACKGROUND_EXPIRED,
    LISTEN_TOGETHER_ACTIVE,
}

data class CastState(
    val status: CastConnectionStatus = CastConnectionStatus.DISCONNECTED,
    val device: CastDevice? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 1f,
    val hasEnded: Boolean = false,
    val error: CastError? = null,
    val mediaGeneration: Long = 0L,
    val queueEntry: MusicQueueEntry? = null,
    val mediaVideoId: String? = null,
    val seekGeneration: Long = 0L,
    val webLyricsUrl: String? = null,
) {
    val isConnected: Boolean
        get() = status == CastConnectionStatus.CONNECTED && device != null

    // Receivers report playing while they load or rebuffer.
    val isActivelyPlaying: Boolean
        get() = isPlaying && !isBuffering
}

fun castVolumePercent(volume: Float): Int {
    val normalized = volume.coerceIn(0f, 1f)
    val truncated = (normalized * 100).toInt()
    // Recover an integer percentage converted to Float without rounding genuinely fractional levels.
    val nextPercent = truncated + 1
    return if (normalized == nextPercent / 100f) nextPercent else truncated
}

fun dlnaVolumePercent(volume: Float): Int = castVolumePercent(volume)

internal fun acceptedCastPlaybackEnd(
    receiverHasEnded: Boolean,
    remoteStopRequested: Boolean,
): Boolean = receiverHasEnded && !remoteStopRequested

fun shouldHandleCastPlaybackEnd(
    state: CastState,
    handledGeneration: Long?,
): Boolean = state.isConnected && state.hasEnded && state.mediaGeneration != handledGeneration

internal fun castPlaybackEndedNearDuration(
    wasPlaying: Boolean,
    isStopped: Boolean,
    positionMs: Long,
    durationMs: Long,
    lastPlayingPositionMs: Long = positionMs,
    pollIntervalMs: Long = 0L,
): Boolean =
    wasPlaying && isStopped && durationMs > 0L &&
        maxOf(positionMs, lastPlayingPositionMs) >= durationMs - 1_500L - pollIntervalMs.coerceAtLeast(0L)

internal fun castPlaybackRestartedNearDuration(
    wasPlaying: Boolean,
    isPlaying: Boolean,
    sameMedia: Boolean,
    positionMs: Long,
    durationMs: Long,
    lastPlayingPositionMs: Long,
    pollIntervalMs: Long = 0L,
): Boolean {
    val pollToleranceMs = pollIntervalMs.coerceAtLeast(0L)
    return wasPlaying && isPlaying && sameMedia && durationMs > 0L &&
        lastPlayingPositionMs >= durationMs - 1_500L - pollToleranceMs &&
        positionMs <= maxOf(1_500L, pollToleranceMs * 2L) &&
        lastPlayingPositionMs - positionMs >= durationMs / 2L
}

fun CastState.forQueueEntry(queue: MusicQueueState): CastState? {
    val current = queue.entries.getOrNull(queue.currentIndex) ?: return null
    val remote = queueEntry ?: return null
    return takeIf { isConnected && remote.key == current.key && remote.song.id == current.song.id }
}
