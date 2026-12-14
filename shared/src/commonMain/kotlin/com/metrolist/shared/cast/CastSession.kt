package com.metrolist.shared.cast

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.MusicQueueEntry
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.Serializable

@Serializable
data class CastWebLyricsWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val hasTrailingSpace: Boolean = true,
    val isBackground: Boolean = false,
)

@Serializable
data class CastWebLyricsLine(
    val startMs: Long,
    val endMs: Long? = null,
    val text: String,
    val words: List<CastWebLyricsWord> = emptyList(),
    val romanizedText: String? = null,
    val translatedText: String? = null,
    val backgroundText: String? = null,
    val isBackground: Boolean = false,
)

@Serializable
data class CastWebLyricsPayload(
    val offsetMs: Int = 0,
    val hasSyncedLyrics: Boolean = false,
    val hasWordSync: Boolean = false,
    val lines: List<CastWebLyricsLine> = emptyList(),
)

data class CastMedia(
    val title: String,
    val artworkUrl: String?,
    val resource: PlaybackResource,
    val durationMs: Long,
    val artist: String? = null,
    val album: String? = null,
    val queueEntry: MusicQueueEntry? = null,
    val webLyrics: CastWebLyricsPayload? = null,
    val localArtworkPath: String? = null,
    val upNextTitle: String? = null,
    val upNextArtist: String? = null,
) {
    constructor(
        song: SongItem,
        artworkUrl: String?,
        resource: PlaybackResource,
        durationMs: Long,
        queueEntry: MusicQueueEntry? = null,
        webLyrics: CastWebLyricsPayload? = null,
        localArtworkPath: String? = null,
        upNextTitle: String? = null,
        upNextArtist: String? = null,
    ) : this(
        song.title,
        artworkUrl,
        resource,
        // A song started while casting has no prepared local player, so the caller's duration can be 0.
        durationMs.takeIf { it > 0L }
            ?: resource.durationSeconds?.takeIf { it > 0L }?.times(1_000L)
            ?: song.duration?.takeIf { it > 0L }?.times(1_000L)
            ?: 0L,
        song.artists.joinToString(", ") { it.name }.takeIf(String::isNotBlank),
        song.album?.name,
        queueEntry,
        webLyrics,
        localArtworkPath,
        upNextTitle,
        upNextArtist,
    )
}

internal data class CastSessionState(
    val connected: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 1f,
    val hasEnded: Boolean = false,
    val mediaGeneration: Long = 0L,
    val webLyricsUrl: String? = null,
)

internal interface CastSession {
    fun close()

    val state: StateFlow<CastSessionState>
    val remoteActions: Flow<CastRemoteAction>
        get() = emptyFlow()
    val lastFailureReason: String?
        get() = null

    suspend fun load(
        mediaUrl: String,
        media: CastMedia,
        positionMs: Long,
        autoplay: Boolean,
        volume: Float,
        mediaGeneration: Long,
    )

    suspend fun play()

    suspend fun pause()

    suspend fun seekTo(positionMs: Long)

    suspend fun setVolume(volume: Float)

    suspend fun stop()
}
