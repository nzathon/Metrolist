package com.metrolist.shared.cast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal interface WebLyricsCastSession : CastSession {
    fun setTheme(theme: CastWebLyricsTheme)

    fun setFontScale(fontScale: CastWebLyricsFontScale)

    fun updateUpNext(
        title: String?,
        artist: String?,
    )

    fun updateLyrics(
        expectedMediaGeneration: Long,
        lyrics: CastWebLyricsPayload,
    )
}

internal class LocalWebCastSession(
    private val scope: CoroutineScope,
    private val proxy: CastProxyServer,
    initialTheme: CastWebLyricsTheme = CastWebLyricsTheme.SPLIT,
    initialFontScale: CastWebLyricsFontScale = CastWebLyricsFontScale.NORMAL,
    private val useExternalHardwareVolume: Boolean = false,
) : WebLyricsCastSession {
    private val _state = MutableStateFlow(CastSessionState())
    override val state: StateFlow<CastSessionState> = _state.asStateFlow()
    override val remoteActions: Flow<CastRemoteAction>
        get() = proxy.remoteActions
    private val stateLock = Any()

    private var reportJob: Job? = null
    private var positionTickerJob: Job? = null
    private var positionUpdatedAt = TimeSource.Monotonic.markNow()

    @Volatile
    private var observingStarted = false

    @Volatile
    private var currentTheme = initialTheme

    @Volatile
    private var currentFontScale = initialFontScale

    @Volatile
    private var mediaGeneration = 0L

    @Volatile
    private var closed = false

    override suspend fun load(
        mediaUrl: String,
        media: CastMedia,
        positionMs: Long,
        autoplay: Boolean,
        volume: Float,
        mediaGeneration: Long,
    ) = withContext(Dispatchers.IO) {
        check(!closed)
        val clampedPos = positionMs.coerceAtLeast(0L)
        val clampedVol = volume.coerceIn(0f, 1f)
        this@LocalWebCastSession.mediaGeneration = mediaGeneration
        proxy.updateWebReceiverMedia(
            audioUrl = mediaUrl,
            media = media,
            positionMs = clampedPos,
            autoplay = autoplay,
            mediaGeneration = mediaGeneration,
            theme = currentTheme,
            fontScale = currentFontScale,
            volume = if (useExternalHardwareVolume) 1f else clampedVol,
        )
        synchronized(stateLock) {
            check(!closed)
            _state.value =
                CastSessionState(
                    connected = true,
                    isPlaying = autoplay,
                    isBuffering = false,
                    positionMs = clampedPos,
                    durationMs = media.durationMs.coerceAtLeast(0L),
                    volume = clampedVol,
                    hasEnded = false,
                    mediaGeneration = mediaGeneration,
                    webLyricsUrl = proxy.shortWebPlayerUrl(),
                )
            positionUpdatedAt = TimeSource.Monotonic.markNow()
        }
        if (!observingStarted) {
            observingStarted = true
            startObservingReports()
        }
    }

    override fun setTheme(theme: CastWebLyricsTheme) {
        currentTheme = theme
        if (!closed) {
            proxy.updateWebReceiverTheme(theme)
        }
    }

    override fun setFontScale(fontScale: CastWebLyricsFontScale) {
        currentFontScale = fontScale
        if (!closed) {
            proxy.updateWebReceiverFontScale(fontScale)
        }
    }

    override fun updateUpNext(
        title: String?,
        artist: String?,
    ) {
        if (!closed) {
            proxy.updateWebReceiverUpNext(title, artist)
        }
    }

    fun setHardwareVolumeState(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(stateLock) {
            if (!closed) {
                _state.value = _state.value.copy(volume = clamped)
            }
        }
    }

    override fun updateLyrics(
        expectedMediaGeneration: Long,
        lyrics: CastWebLyricsPayload,
    ) {
        if (!closed && mediaGeneration == expectedMediaGeneration) {
            proxy.updateWebReceiverLyrics(expectedMediaGeneration, lyrics)
        }
    }

    private fun startObservingReports() {
        reportJob =
            scope.launch(Dispatchers.IO) {
                proxy.webReceiverReports.filterNotNull().collect { report ->
                    synchronized(stateLock) {
                        if (!closed && report.mediaGeneration == mediaGeneration) {
                            val current = _state.value
                            _state.value =
                                current.copy(
                                    isPlaying = report.isPlaying,
                                    isBuffering = report.isBuffering,
                                    positionMs = report.positionMs.coerceAtLeast(0L),
                                    durationMs = report.durationMs.takeIf { it > 0L } ?: current.durationMs,
                                    hasEnded = report.hasEnded,
                                    mediaGeneration = report.mediaGeneration,
                                )
                            positionUpdatedAt = TimeSource.Monotonic.markNow()
                        }
                    }
                }
            }
        positionTickerJob =
            scope.launch(Dispatchers.IO) {
                while (isActive && !closed) {
                    delay(POSITION_INTERVAL_MS.milliseconds)
                    if (!proxy.webReceiverAttached.value) {
                        synchronized(stateLock) {
                            positionUpdatedAt = TimeSource.Monotonic.markNow()
                        }
                        continue
                    }
                    if (proxy.lastWebActivityAgeMs() > RECEIVER_STALE_TIMEOUT_MS) {
                        synchronized(stateLock) {
                            if (!closed && _state.value.connected) {
                                _state.value = CastSessionState(connected = false, mediaGeneration = mediaGeneration)
                            }
                        }
                        break
                    }
                    synchronized(stateLock) {
                        if (closed) return@synchronized
                        val current = _state.value
                        if (current.connected && current.isPlaying && !current.isBuffering && !current.hasEnded) {
                            val elapsed = positionUpdatedAt.elapsedNow().inWholeMilliseconds
                            val nextPos =
                                (current.positionMs + elapsed)
                                    .coerceAtMost(current.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)
                            _state.value = current.copy(positionMs = nextPos)
                        }
                        positionUpdatedAt = TimeSource.Monotonic.markNow()
                    }
                }
            }
    }

    override suspend fun play() =
        withContext(Dispatchers.IO) {
            proxy.issueWebReceiverCommand("PLAY")
            synchronized(stateLock) {
                if (!closed) {
                    _state.value = _state.value.copy(isPlaying = true, hasEnded = false)
                    positionUpdatedAt = TimeSource.Monotonic.markNow()
                }
            }
        }

    override suspend fun pause() =
        withContext(Dispatchers.IO) {
            proxy.issueWebReceiverCommand("PAUSE")
            synchronized(stateLock) {
                if (!closed) {
                    _state.value = _state.value.copy(isPlaying = false, isBuffering = false)
                    positionUpdatedAt = TimeSource.Monotonic.markNow()
                }
            }
        }

    override suspend fun seekTo(positionMs: Long) =
        withContext(Dispatchers.IO) {
            val clamped = positionMs.coerceAtLeast(0L)
            proxy.issueWebReceiverCommand("SEEK", clamped)
            synchronized(stateLock) {
                if (!closed) {
                    _state.value = _state.value.copy(positionMs = clamped, hasEnded = false)
                    positionUpdatedAt = TimeSource.Monotonic.markNow()
                }
            }
        }

    override suspend fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        if (!closed && !useExternalHardwareVolume) {
            withContext(Dispatchers.IO) {
                proxy.updateWebReceiverVolume(clamped)
            }
        }
        synchronized(stateLock) {
            if (!closed) {
                _state.value = _state.value.copy(volume = clamped)
            }
        }
    }

    override suspend fun stop() =
        withContext(Dispatchers.IO) {
            proxy.issueWebReceiverCommand("PAUSE")
        }

    override fun close() =
        synchronized(stateLock) {
            if (closed) return@synchronized
            closed = true
            positionTickerJob?.cancel()
            reportJob?.cancel()
            _state.value = CastSessionState(mediaGeneration = mediaGeneration)
        }

    private companion object {
        const val POSITION_INTERVAL_MS = 1_000L
        const val RECEIVER_STALE_TIMEOUT_MS = 12_000L
    }
}
