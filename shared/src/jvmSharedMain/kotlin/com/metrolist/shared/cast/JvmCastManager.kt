package com.metrolist.shared.cast

import androidx.compose.runtime.snapshotFlow
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import com.metrolist.shared.youtube.playback.StreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds

internal class CastOperationLock {
    private val mutex = Mutex()

    @Volatile
    var remoteStopRequested = false
        private set

    suspend fun <T> withLock(block: suspend CastOperationLock.() -> T): T = mutex.withLock { block() }

    suspend fun <T> withStopMarker(block: suspend () -> T): T =
        mutex.withLock {
            remoteStopRequested = true
            block()
        }

    fun markMediaActive() {
        remoteStopRequested = false
    }
}

class JvmCastManager(
    private val scope: CoroutineScope,
    private val discoveryFactory: () -> MdnsCastDiscovery,
    private val localAddresses: () -> List<InetAddress>,
    private val appVersion: String,
    private val settings: Settings = Settings.shared,
    private val streamPort: Int = 57643,
    private val streamRequestTimeoutMs: Long = 15_000L,
    private val streamResolver: () -> StreamResolver? = { GlobalYouTubeRepository.streamResolver },
    private val onOpenTvReceiverUrl: (suspend (device: CastDevice, url: String) -> Boolean)? = null,
    private val onCloseTvReceiver: (suspend (device: CastDevice) -> Unit)? = null,
    private val onGetTvReceiverVolume: (suspend (device: CastDevice) -> Float?)? = null,
    private val onSetTvReceiverVolume: (suspend (device: CastDevice, volume: Float) -> Boolean)? = null,
    private val fallbackTvReceiverDevices: (() -> List<CastDevice>)? = null,
) {
    private var mdnsDiscovery: MdnsCastDiscovery? = null
    private val devicesById = linkedMapOf<String, CastDevice>()
    private val devicesLock = Any()
    private val operationLock = CastOperationLock()
    private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())
    val devices: StateFlow<List<CastDevice>> = _devices.asStateFlow()
    private val _state = MutableStateFlow(CastState())
    val state: StateFlow<CastState> = _state.asStateFlow()
    private val _remoteActions = MutableSharedFlow<CastRemoteAction>(extraBufferCapacity = 32)
    val remoteActions: SharedFlow<CastRemoteAction> = _remoteActions.asSharedFlow()
    private val discovering = AtomicBoolean(false)
    private val discoveryGeneration = AtomicLong()
    private var discoveryJob: Job? = null
    private var sessionStateJob: Job? = null
    private var remoteActionsJob: Job? = null
    private var tvReceiverOpenJob: Job? = null
    private var streamRequestJob: Job? = null
    @Volatile private var session: CastSession? = null
    private var proxy: CastProxyServer? = null
    private var mediaGeneration = 0L

    @Volatile var lastFailureDetail: String? = null
        private set

    val isWebLyricsSessionActive: Boolean
        get() = session is WebLyricsCastSession

    fun updateWebLyrics(
        songId: String,
        mediaGeneration: Long? = null,
        lyrics: CastWebLyricsPayload,
    ) {
        val currentState = _state.value
        if (!currentState.isConnected || currentState.queueEntry?.song?.id != songId) return
        val targetGeneration = mediaGeneration ?: currentState.mediaGeneration
        (session as? WebLyricsCastSession)?.updateLyrics(targetGeneration, lyrics)
    }

    private val enabledJob =
        scope.launch {
            snapshotFlow { settings.castEnabled }.collect { enabled ->
                if (!enabled) {
                    stopDiscovery()
                    discoveryJob?.join()
                    operationLock.withLock {
                        disconnectLocked(stopRemote = true, finalState = _state.value.afterDisconnect())
                    }
                }
            }
        }

    private val webThemeJob =
        scope.launch {
            snapshotFlow { settings.castWebLyricsTheme }.collect { theme ->
                (session as? WebLyricsCastSession)?.setTheme(theme)
            }
        }

    private val webFontScaleJob =
        scope.launch {
            snapshotFlow { settings.castWebLyricsFontScale }.collect { scale ->
                (session as? WebLyricsCastSession)?.setFontScale(scale)
            }
        }

    fun updateWebUpNext(
        title: String?,
        artist: String?,
    ) {
        if (!_state.value.isConnected) return
        (session as? WebLyricsCastSession)?.updateUpNext(title, artist)
    }

    fun startDiscovery() {
        if (!settings.castEnabled || !discovering.compareAndSet(false, true)) return
        val generation = discoveryGeneration.incrementAndGet()
        val previousDiscovery = discoveryJob
        discoveryJob =
            scope.launch(Dispatchers.IO) {
                previousDiscovery?.join()
                try {
                    if (!settings.castEnabled || !discovering.get()) return@launch
                    val discovery = mdnsDiscovery ?: discoveryFactory().also { mdnsDiscovery = it }
                    discovery.start(
                        { addDevice(it, generation) },
                        { removeDevice(it, generation) },
                    ) { error ->
                        PlaybackEventLog.error(
                            PlaybackEventKind.NETWORK,
                            "CastDiscovery",
                            "mDNS discovery failed: ${error.name}",
                            IllegalStateException("mDNS discovery failed: ${error.name}"),
                        )
                        if (discovering.get()) showError(error)
                    }
                    var dlnaFailureLogged = false
                    while (discovering.get() && settings.castEnabled) {
                        val discoveryAddresses = (localAddresses() + systemCastNetworkAddresses()).distinct()
                        runCatching { discoverTvReceivers(discoveryAddresses, generation) }
                        val result = runCatching { discoverDlna(discoveryAddresses, generation) }
                        if (result.isSuccess) {
                            dlnaFailureLogged = false
                        } else {
                            val error = result.exceptionOrNull()
                            if (error != null && error !is CancellationException && !dlnaFailureLogged) {
                                dlnaFailureLogged = true
                                PlaybackEventLog.error(
                                    PlaybackEventKind.NETWORK,
                                    "CastDiscovery",
                                    "DLNA discovery failed",
                                    error,
                                )
                            }
                        }
                        delay(DISCOVERY_INTERVAL_MS.milliseconds)
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { mdnsDiscovery?.stop() }
                }
            }
    }

    fun stopDiscovery() {
        discovering.set(false)
        discoveryGeneration.incrementAndGet()
        discoveryJob?.cancel()
        synchronized(devicesLock) {
            devicesById.clear()
            publishDevices()
        }
    }

    fun showError(error: CastError) {
        if (settings.castEnabled) _state.value = _state.value.copy(error = error)
    }

    fun markConnecting(device: CastDevice) {
        if (!settings.castEnabled) return
        _state.value =
            CastState(
                status = CastConnectionStatus.CONNECTING,
                device = device,
                error = null,
                mediaGeneration = mediaGeneration,
            )
    }

    fun failConnecting(error: CastError? = null) {
        val current = _state.value
        if (current.status == CastConnectionStatus.CONNECTING) {
            _state.value = CastState(error = error, mediaGeneration = mediaGeneration)
        } else if (error != null) {
            showError(error)
        }
    }

    suspend fun cast(
        device: CastDevice,
        media: CastMedia,
        positionMs: Long,
        autoplay: Boolean,
        volume: Float,
        shouldCommit: () -> Boolean = { true },
        reportFailureError: Boolean = true,
    ): Boolean {
        var proxyOwnsMedia = false
        lastFailureDetail = null
        try {
            return operationLock.withLock {
                if (!settings.castEnabled || !shouldCommit()) return@withLock false
                disconnectLocked(stopRemote = true)
                markMediaActive()
                val nextMediaGeneration = ++mediaGeneration
                _state.value =
                    CastState(
                        status = CastConnectionStatus.CONNECTING,
                        device = device,
                        volume = volume.coerceIn(0f, 1f),
                        mediaGeneration = nextMediaGeneration,
                        queueEntry = media.queueEntry,
                        mediaVideoId = media.resource.musicVideoId ?: media.resource.videoId,
                    )
                if (!media.resource.isCastStream(device.protocol)) {
                    _state.value = CastState(error = CastError.UNSUPPORTED_STREAM, mediaGeneration = nextMediaGeneration)
                    return@withLock false
                }
                var stage = "resolve_receiver"
                try {
                    val (nextProxy, nextSession, initialTvVolume) =
                        withContext(Dispatchers.IO) {
                            val localAddress: InetAddress
                            val receiverAddress: InetAddress
                            if (device.protocol == CastProtocol.LOCAL_WEB && !device.isTvReceiver) {
                                stage = "select_route"
                                localAddress = localLanAddress()
                                receiverAddress = localAddress
                            } else {
                                receiverAddress = resolveReceiverAddress(device.host)
                                stage = "select_route"
                                localAddress = localAddressFor(receiverAddress)
                            }
                            stage = "start_proxy"
                            val nextProxy =
                                CastProxyServer(
                                    receiverAddress,
                                    localAddress,
                                    media,
                                    streamPort = streamPort,
                                    refreshResource = { current ->
                                        runBlocking { refreshCastResource(current, device.protocol, streamResolver()) }
                                    },
                                    bindWildcard = device.protocol == CastProtocol.LOCAL_WEB,
                                ).also {
                                    proxy = it
                                    proxyOwnsMedia = true
                                }
                            stage = "create_session"
                            val initialTvVolume =
                                if (device.isTvReceiver) {
                                    runCatching { onGetTvReceiverVolume?.invoke(device) }.getOrNull()
                                } else {
                                    null
                                }
                            val nextSession: CastSession =
                                when (device.protocol) {
                                    CastProtocol.FCAST -> FcastSession(scope, receiverAddress, device.port, appVersion)
                                    CastProtocol.GOOGLE_CAST ->
                                        if (media.webLyrics != null) {
                                            val customAppId = settings.castWebReceiverAppId.trim()
                                            GoogleCastWebLyricsSession(
                                                scope = scope,
                                                host = requireNotNull(receiverAddress.hostAddress),
                                                port = device.port,
                                                proxy = nextProxy,
                                                appId = customAppId.ifBlank { GoogleCastWebLyricsSession.DEFAULT_DASHCAST_APP_ID },
                                                initialTheme = settings.castWebLyricsTheme,
                                                initialFontScale = settings.castWebLyricsFontScale,
                                            )
                                        } else {
                                            GoogleCastSession(scope, receiverAddress, device.port)
                                        }
                                    CastProtocol.DLNA, CastProtocol.SONOS -> DlnaSession(scope, requireNotNull(device.endpoint))
                                    CastProtocol.LOCAL_WEB ->
                                        LocalWebCastSession(
                                            scope = scope,
                                            proxy = nextProxy,
                                            initialTheme = settings.castWebLyricsTheme,
                                            initialFontScale = settings.castWebLyricsFontScale,
                                            useExternalHardwareVolume = initialTvVolume != null,
                                        )
                                }
                            session = nextSession
                            Triple(nextProxy, nextSession, initialTvVolume)
                        }
                    if (!settings.castEnabled || !shouldCommit()) {
                        disconnectLocked(stopRemote = false)
                        return@withLock false
                    }
                    stage = "load_session"
                    nextSession.load(
                        mediaUrl = nextProxy.mediaUrl(),
                        media = media,
                        positionMs = positionMs.coerceAtLeast(0L),
                        autoplay = autoplay,
                        volume = initialTvVolume ?: volume.coerceIn(0f, 1f),
                        mediaGeneration = nextMediaGeneration,
                    )
                    if (!settings.castEnabled || !shouldCommit()) {
                        disconnectLocked(stopRemote = true)
                        return@withLock false
                    }
                    _state.value =
                        _state.value.copy(
                            status = CastConnectionStatus.CONNECTED,
                            device = device,
                            isPlaying = autoplay,
                            isBuffering = nextSession.state.value.isBuffering,
                            positionMs = positionMs.coerceAtLeast(0L),
                            durationMs = media.durationMs,
                            volume = nextSession.state.value.volume,
                            hasEnded = false,
                            error = null,
                            webLyricsUrl = nextSession.state.value.webLyricsUrl,
                        )
                    observeSessionState(nextSession, device, nextMediaGeneration)
                    if (autoplay && device.protocol != CastProtocol.LOCAL_WEB) watchStreamRequest(nextProxy, nextMediaGeneration)
                    if (device.isTvReceiver) {
                        val openUrl = nextProxy.shortWebPlayerUrl()
                        tvReceiverOpenJob?.cancel()
                        tvReceiverOpenJob =
                            scope.launch(Dispatchers.IO) {
                                runCatching { onOpenTvReceiverUrl?.invoke(device, openUrl) }
                            }
                    }
                    true
                } catch (e: CancellationException) {
                    disconnectLocked(stopRemote = false)
                    throw e
                } catch (error: Exception) {
                    lastFailureDetail = session?.lastFailureReason ?: error.message ?: error::class.simpleName
                    PlaybackEventLog.error(
                        PlaybackEventKind.NETWORK,
                        "Cast",
                        "Connection failed during $stage (${device.protocol})",
                        error,
                    )
                    Logger.w(
                        TAG,
                        "connection failed protocol=${device.protocol} stage=$stage type=${error::class.simpleName ?: "unknown"}",
                    )
                    disconnectLocked(
                        stopRemote = false,
                        finalState =
                            CastState(
                                error =
                                    (
                                        if (stage == "start_proxy" &&
                                            error is BindException
                                        ) {
                                            CastError.STREAM_PORT_UNAVAILABLE
                                        } else {
                                            CastError.CONNECTION_FAILED
                                        }
                                    ).takeIf { reportFailureError && shouldCommit() },
                                mediaGeneration = nextMediaGeneration,
                            ),
                    )
                    false
                }
            }
        } finally {
            if (!proxyOwnsMedia) media.resource.discardCastTemporaryFile()
        }
    }

    suspend fun replaceMedia(
        media: CastMedia,
        positionMs: Long,
        autoplay: Boolean,
        volume: Float,
        shouldCommit: () -> Boolean = { true },
    ): Boolean {
        var proxyOwnsMedia = false
        try {
            return operationLock.withLock {
                val activeSession = session
                val device = _state.value.device
                val activeProxy = proxy
                if (!settings.castEnabled || !shouldCommit() || activeSession == null || device == null || activeProxy == null) {
                    return@withLock false
                }
                if (!media.resource.isCastStream(device.protocol)) {
                    showError(CastError.UNSUPPORTED_STREAM)
                    return@withLock false
                }
                var stagedUrl: String? = null
                var loadStarted = false
                val nextMediaGeneration = mediaGeneration + 1L
                try {
                    val replacementUrl =
                        activeProxy.stageMedia(media).also {
                            stagedUrl = it
                            proxyOwnsMedia = true
                        }
                    sessionStateJob?.cancelAndJoin()
                    sessionStateJob = null
                    if (!shouldCommit()) {
                        activeProxy.discardMedia(replacementUrl)
                        stagedUrl = null
                        observeSessionState(activeSession, device, mediaGeneration)
                        return@withLock false
                    }

                    suspend fun load() {
                        loadStarted = true
                        // Session observation is suspended until the replacement finishes.
                        _state.value = _state.value.copy(isBuffering = true)
                        activeSession.load(
                            mediaUrl = replacementUrl,
                            media = media,
                            positionMs = positionMs.coerceAtLeast(0L),
                            autoplay = autoplay,
                            volume = volume.coerceIn(0f, 1f),
                            mediaGeneration = nextMediaGeneration,
                        )
                    }
                    try {
                        load()
                        check(activeSession.state.value.connected) { "Cast receiver disconnected during media load" }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        // A receiver that is still connected often accepts the same track after a transient load failure.
                        if (!activeSession.state.value.connected || !shouldCommit()) throw error
                        Logger.w(TAG, "media replacement retry protocol=${device.protocol} type=${error::class.simpleName ?: "unknown"}")
                        delay(REPLACE_RETRY_DELAY_MS.milliseconds)
                        if (!settings.castEnabled) {
                            activeProxy.discardMedia(replacementUrl)
                            stagedUrl = null
                            disconnectLocked(
                                stopRemote = true,
                                finalState = _state.value.afterDisconnect(error = null, mediaGeneration = mediaGeneration),
                            )
                            return@withLock false
                        }
                        if (!activeSession.state.value.connected) throw error
                        if (!shouldCommit()) {
                            activeProxy.discardMedia(replacementUrl)
                            stagedUrl = null
                            resumeAbandonedReplacementLocked(
                                activeSession = activeSession,
                                device = device,
                                loadStarted = loadStarted,
                                nextMediaGeneration = nextMediaGeneration,
                                stopRemote = false,
                            )
                            return@withLock false
                        }
                        load()
                        check(activeSession.state.value.connected) { "Cast receiver disconnected during media load" }
                    }
                    if (!settings.castEnabled || !shouldCommit()) {
                        activeProxy.discardMedia(replacementUrl)
                        stagedUrl = null
                        if (!settings.castEnabled) {
                            disconnectLocked(
                                stopRemote = true,
                                finalState = _state.value.afterDisconnect(error = null, mediaGeneration = mediaGeneration),
                            )
                        } else {
                            resumeAbandonedReplacementLocked(
                                activeSession = activeSession,
                                device = device,
                                loadStarted = loadStarted,
                                nextMediaGeneration = nextMediaGeneration,
                                stopRemote = true,
                            )
                        }
                        return@withLock false
                    }
                    withContext(NonCancellable) {
                        markMediaActive()
                        mediaGeneration = nextMediaGeneration
                        activeProxy.commitMedia(replacementUrl)
                        stagedUrl = null
                        _state.value =
                            _state.value.copy(
                                status = CastConnectionStatus.CONNECTED,
                                isPlaying = autoplay,
                                isBuffering = activeSession.state.value.isBuffering,
                                positionMs = positionMs.coerceAtLeast(0L),
                                durationMs = media.durationMs,
                                volume = activeSession.state.value.volume,
                                hasEnded = false,
                                error = null,
                                mediaGeneration = nextMediaGeneration,
                                queueEntry = media.queueEntry,
                                mediaVideoId = media.resource.musicVideoId ?: media.resource.videoId,
                                webLyricsUrl = activeSession.state.value.webLyricsUrl,
                            )
                        observeSessionState(activeSession, device, nextMediaGeneration)
                        if (autoplay && device.protocol != CastProtocol.LOCAL_WEB) watchStreamRequest(activeProxy, nextMediaGeneration)
                    }
                    true
                } catch (e: CancellationException) {
                    stagedUrl?.let(activeProxy::discardMedia)
                    resumeAbandonedReplacementLocked(
                        activeSession = activeSession,
                        device = device,
                        loadStarted = loadStarted,
                        nextMediaGeneration = nextMediaGeneration,
                        stopRemote = false,
                    )
                    throw e
                } catch (error: Exception) {
                    PlaybackEventLog.error(
                        PlaybackEventKind.NETWORK,
                        "Cast",
                        "Media replacement failed (${device.protocol})",
                        error,
                    )
                    Logger.w(
                        TAG,
                        "media replacement failed protocol=${device.protocol} type=${error::class.simpleName ?: "unknown"}",
                    )
                    stagedUrl?.let(activeProxy::discardMedia)
                    val lastState = _state.value
                    disconnectLocked(
                        stopRemote = false,
                        finalState = lastState.afterDisconnect(CastError.PLAYBACK_FAILED, mediaGeneration),
                    )
                    false
                }
            }
        } finally {
            if (!proxyOwnsMedia) media.resource.discardCastTemporaryFile()
        }
    }

    suspend fun play() =
        control {
            it.play()
            operationLock.markMediaActive()
            proxy?.let { activeProxy -> watchStreamRequest(activeProxy, mediaGeneration) }
        }

    suspend fun pause() =
        control {
            streamRequestJob?.cancel()
            it.pause()
        }

    suspend fun stop() {
        operationLock.withStopMarker {
            streamRequestJob?.cancel()
            controlLocked { it.stop() }
            _state.value = _state.value.copy(isPlaying = false, isBuffering = false, hasEnded = false)
        }
    }

    suspend fun seekTo(positionMs: Long) =
        control {
            val targetMs = positionMs.coerceAtLeast(0L)
            it.seekTo(targetMs)
            _state.value = _state.value.copy(positionMs = targetMs, seekGeneration = _state.value.seekGeneration + 1L)
        }

    suspend fun setVolume(volume: Float) =
        control { activeSession ->
            val clamped = volume.coerceIn(0f, 1f)
            val device = _state.value.device
            if (device?.isTvReceiver == true && onSetTvReceiverVolume != null) {
                val handled = withContext(Dispatchers.IO) { runCatching { onSetTvReceiverVolume.invoke(device, clamped) }.getOrDefault(false) }
                if (handled) {
                    (activeSession as? LocalWebCastSession)?.setHardwareVolumeState(clamped)
                    return@control
                }
            }
            activeSession.setVolume(clamped)
        }

    suspend fun disconnect(stopRemote: Boolean = true) {
        operationLock.withLock { disconnectLocked(stopRemote) }
    }

    suspend fun release() {
        enabledJob.cancelAndJoin()
        webThemeJob.cancelAndJoin()
        webFontScaleJob.cancelAndJoin()
        stopDiscovery()
        discoveryJob?.join()
        disconnect()
        mdnsDiscovery?.close()
    }

    fun closeImmediately() {
        enabledJob.cancel()
        webThemeJob.cancel()
        webFontScaleJob.cancel()
        stopDiscovery()
        streamRequestJob?.cancel()
        streamRequestJob = null
        sessionStateJob?.cancel()
        sessionStateJob = null
        remoteActionsJob?.cancel()
        remoteActionsJob = null
        val oldSession = session
        val oldProxy = proxy
        session = null
        proxy = null
        thread(name = "cast-close", isDaemon = true) {
            val _ = runCatching { oldSession?.close() }
            val _ = runCatching { oldProxy?.close() }
        }
        mdnsDiscovery?.close()
        _state.value = CastState()
    }

    private fun watchStreamRequest(
        activeProxy: CastProxyServer,
        generation: Long,
    ) {
        streamRequestJob?.cancel()
        streamRequestJob =
            scope.launch {
                delay(streamRequestTimeoutMs)
                val current = _state.value
                if (proxy === activeProxy && current.isConnected && current.mediaGeneration == generation &&
                    !activeProxy.hasMediaRequest
                ) {
                    showError(CastError.STREAM_UNREACHABLE)
                }
            }
    }

    private suspend fun resumeAbandonedReplacementLocked(
        activeSession: CastSession,
        device: CastDevice,
        loadStarted: Boolean,
        nextMediaGeneration: Long,
        stopRemote: Boolean,
    ) {
        withContext(NonCancellable) {
            if (stopRemote) {
                val _ = runCatching { activeSession.stop() }
            }
            if (session !== activeSession || !activeSession.state.value.connected) {
                disconnectLocked(
                    stopRemote = false,
                    finalState = _state.value.afterDisconnect(error = null, mediaGeneration = mediaGeneration),
                )
                return@withContext
            }
            val observedGeneration = if (loadStarted) nextMediaGeneration else mediaGeneration
            if (observedGeneration != mediaGeneration) {
                mediaGeneration = observedGeneration
                _state.value =
                    _state.value.copy(
                        isPlaying = false,
                        isBuffering = false,
                        hasEnded = false,
                        mediaGeneration = observedGeneration,
                    )
            }
            observeSessionState(activeSession, device, observedGeneration)
        }
    }

    private fun observeSessionState(
        activeSession: CastSession,
        device: CastDevice,
        expectedMediaGeneration: Long,
    ) {
        remoteActionsJob?.cancel()
        remoteActionsJob =
            scope.launch {
                activeSession.remoteActions.collect { action ->
                    if (session === activeSession) {
                        _remoteActions.emit(action)
                    }
                }
            }
        sessionStateJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                activeSession.state.collect { playback ->
                    if (
                        session !== activeSession ||
                        _state.value.mediaGeneration != expectedMediaGeneration ||
                        playback.mediaGeneration != expectedMediaGeneration
                    ) {
                        return@collect
                    }
                    if (!playback.connected) {
                        val lastState = _state.value
                        scope.launch {
                            operationLock.withLock {
                                if (
                                    session !== activeSession ||
                                    _state.value.mediaGeneration != expectedMediaGeneration
                                ) {
                                    return@withLock
                                }
                                disconnectLocked(
                                    stopRemote = false,
                                    finalState = lastState.afterDisconnect(CastError.PLAYBACK_FAILED),
                                )
                            }
                        }
                        return@collect
                    }
                    _state.value =
                        _state.value.copy(
                            status = CastConnectionStatus.CONNECTED,
                            device = device,
                            isPlaying = playback.isPlaying,
                            isBuffering = playback.isBuffering,
                            positionMs = playback.positionMs,
                            durationMs = playback.durationMs,
                            volume = playback.volume,
                            hasEnded = acceptedCastPlaybackEnd(playback.hasEnded, operationLock.remoteStopRequested),
                            error = _state.value.error.takeUnless { it == CastError.STREAM_UNREACHABLE && proxy?.hasMediaRequest == true },
                            mediaGeneration = expectedMediaGeneration,
                            webLyricsUrl = playback.webLyricsUrl,
                        )
                }
            }
    }

    private suspend fun control(block: suspend (CastSession) -> Unit) {
        operationLock.withLock { controlLocked(block) }
    }

    private suspend fun controlLocked(block: suspend (CastSession) -> Unit) {
        if (!settings.castEnabled) return
        val activeSession = session ?: return
        try {
            block(activeSession)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            PlaybackEventLog.error(PlaybackEventKind.NETWORK, "Cast", "Receiver control request failed", error)
            val lastState = _state.value
            disconnectLocked(
                stopRemote = false,
                finalState = lastState.afterDisconnect(CastError.PLAYBACK_FAILED),
            )
        }
    }

    private suspend fun disconnectLocked(
        stopRemote: Boolean,
        finalState: CastState = CastState(error = _state.value.error, mediaGeneration = _state.value.mediaGeneration),
    ) {
        withContext(NonCancellable) {
            operationLock.markMediaActive()
            val oldDevice = _state.value.device
            val oldSession = session
            val oldProxy = proxy
            session = null
            proxy = null
            streamRequestJob?.cancel()
            streamRequestJob = null
            sessionStateJob?.cancel()
            sessionStateJob = null
            remoteActionsJob?.cancel()
            remoteActionsJob = null
            tvReceiverOpenJob?.cancel()
            tvReceiverOpenJob = null
            completeCastDisconnect(
                finalState = finalState,
                closeResources = {
                    withContext(Dispatchers.IO) {
                        if (oldSession != null && stopRemote) {
                            val _ = runCatching { oldSession.stop() }
                        }
                        val _ = runCatching { oldSession?.close() }
                        val _ = runCatching { oldProxy?.close() }
                        if (stopRemote && oldDevice?.isTvReceiver == true) {
                            val _ = runCatching { onCloseTvReceiver?.invoke(oldDevice) }
                        }
                    }
                },
                publish = { _state.value = it },
            )
        }
    }

    private fun resolveReceiverAddress(host: String): InetAddress {
        val addresses =
            runCatching { InetAddress.getAllByName(host) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: InetAddress.getAllByName(host.substringBefore('%'))
        return addresses
            .filter { !it.isAnyLocalAddress && !it.isMulticastAddress }
            .minByOrNull { if (it is Inet4Address) 0 else 1 }
            ?: error("Cast receiver address unavailable for host=$host")
    }

    private fun localLanAddress(): InetAddress {
        val candidates = (localAddresses() + systemCastNetworkAddresses()).distinct()
        return candidates
            .filter { isLocalNetworkAddress(it) && !it.isLoopbackAddress && !it.isAnyLocalAddress }
            .minByOrNull { address ->
                when {
                    address is Inet4Address && address.isSiteLocalAddress -> 0
                    address is Inet4Address -> 1
                    address.isSiteLocalAddress -> 2
                    else -> 3
                }
            }
            ?: throw IllegalStateException("No local Wi-Fi or LAN address available")
    }

    private fun localAddressFor(receiverAddress: InetAddress): InetAddress {
        val candidates = (localAddresses() + systemCastNetworkAddresses()).distinct()
        val sameFamily = candidates.filter { it.javaClass == receiverAddress.javaClass }
        val receiverBytes = receiverAddress.address
        val subnet24Match =
            if (receiverAddress is Inet4Address) {
                sameFamily.firstOrNull { candidate ->
                    val candBytes = candidate.address
                    candBytes.size == 4 &&
                        candBytes[0] == receiverBytes[0] &&
                        candBytes[1] == receiverBytes[1] &&
                        candBytes[2] == receiverBytes[2]
                }
            } else {
                null
            }
        val subnet16Match =
            sameFamily.firstOrNull { candidate ->
                val candBytes = candidate.address
                candBytes.size == receiverBytes.size &&
                    candBytes.size >= 2 &&
                    candBytes[0] == receiverBytes[0] &&
                    candBytes[1] == receiverBytes[1]
            }
        var routeProbeFailure: Throwable? = null
        val connectedAddress =
            runCatching {
                DatagramSocket().use { socket ->
                    socket.connect(receiverAddress, 9)
                    socket.localAddress.takeUnless { it.isAnyLocalAddress || it.isLoopbackAddress }
                }
            }.onFailure { routeProbeFailure = it }.getOrNull()
        if (connectedAddress != null) {
            val matchesSubnet =
                subnet24Match == null ||
                    (
                        connectedAddress is Inet4Address &&
                            connectedAddress.address.let { bytes ->
                                bytes.size == 4 &&
                                    bytes[0] == receiverBytes[0] &&
                                    bytes[1] == receiverBytes[1] &&
                                    bytes[2] == receiverBytes[2]
                            }
                    )
            if (matchesSubnet) return connectedAddress
        }

        if (subnet24Match != null) return subnet24Match
        if (subnet16Match != null) return subnet16Match
        if (connectedAddress != null) return connectedAddress

        sameFamily.firstOrNull()?.let { return it }
        candidates.firstOrNull { isLocalNetworkAddress(it) && !it.isLoopbackAddress }?.let { return it }

        val failure = IllegalStateException("No route to Cast receiver ($receiverAddress)", routeProbeFailure)
        PlaybackEventLog.error(
            PlaybackEventKind.NETWORK,
            "CastDiscovery",
            "Could not determine the local route to the receiver",
            failure,
        )
        throw failure
    }

    private fun addDevice(
        device: CastDevice,
        generation: Long,
    ) {
        synchronized(devicesLock) {
            if (!settings.castEnabled || !discovering.get() || generation != discoveryGeneration.get()) return
            devicesById[device.id] = device
            publishDevices()
        }
    }

    private fun removeDevice(
        id: String,
        generation: Long,
    ) {
        synchronized(devicesLock) {
            if (generation != discoveryGeneration.get()) return
            devicesById.remove(id)
            publishDevices()
        }
    }

    private fun publishDevices() {
        _devices.value =
            devicesById.values.sortedWith(compareBy<CastDevice> { it.name.lowercase() }.thenBy { it.protocol.ordinal })
    }

    // Logs each unreadable device once per session, since discovery repeats every few seconds.
    private val failedDlnaLocations = ConcurrentHashMap.newKeySet<String>()

    private suspend fun discoverDlna(
        addresses: List<InetAddress>,
        generation: Long,
    ) {
        val locations =
            withContext(Dispatchers.IO) {
                addresses
                    .filterIsInstance<Inet4Address>()
                    .flatMap(::searchSsdp)
                    .distinct()
                    .take(MAX_DLNA_DEVICES)
            }
        val discovered =
            coroutineScope {
                locations
                    .map { location ->
                        async(Dispatchers.IO) {
                            runCatching {
                                val descriptor = fetchDlnaDescriptor(location)
                                val uri = URI(location)
                                CastDevice(
                                    id = "dlna:${descriptor.id}",
                                    name = descriptor.name,
                                    protocol = if (descriptor.isSonos) CastProtocol.SONOS else CastProtocol.DLNA,
                                    host = uri.host,
                                    port = uri.port.takeIf { it >= 0 } ?: 80,
                                    endpoint = location,
                                )
                            }.onFailure { error ->
                                if (error is CancellationException) throw error
                                if (failedDlnaLocations.add(location)) {
                                    PlaybackEventLog.error(
                                        PlaybackEventKind.NETWORK,
                                        "CastDiscovery",
                                        "DLNA device description failed",
                                        error,
                                    )
                                }
                            }.getOrNull()
                        }
                    }.awaitAll()
                    .filterNotNull()
            }
        val sonos = discovered.filter { it.protocol == CastProtocol.SONOS }
        val visible =
            sonos
                .takeIf { it.isNotEmpty() }
                ?.let { sonosGroupDevices(it) }
                ?.let { groups -> discovered.filterNot { it.protocol == CastProtocol.SONOS } + groups }
                ?: discovered
        synchronized(devicesLock) {
            if (!settings.castEnabled || !discovering.get() || generation != discoveryGeneration.get()) return
            devicesById.replaceDlnaDevices(visible)
            publishDevices()
        }
    }

    private suspend fun discoverTvReceivers(
        addresses: List<InetAddress>,
        generation: Long,
    ) {
        val discovered =
            withContext(Dispatchers.IO) {
                data class TvCandidate(
                    val device: CastDevice,
                    val reportedDeviceId: String?,
                    val fromUdp: Boolean,
                )
                val candidates = mutableListOf<TvCandidate>()
                val query = "METROLIST_TV_DISCOVER".toByteArray(Charsets.UTF_8)
                val localIpv4 = addresses.filterIsInstance<Inet4Address>().distinct()
                localIpv4.forEach { localAddress ->
                    runCatching {
                        DatagramSocket(null).use { socket ->
                            socket.reuseAddress = true
                            socket.broadcast = true
                            socket.bind(InetSocketAddress(localAddress, 0))
                            socket.soTimeout = TV_RECEIVER_DISCOVERY_TIMEOUT_MS
                            val targets =
                                buildList {
                                    add(InetAddress.getByName("255.255.255.255"))
                                    val bytes = localAddress.address
                                    if (bytes.size == 4) {
                                        add(
                                            InetAddress.getByAddress(
                                                byteArrayOf(bytes[0], bytes[1], bytes[2], 255.toByte()),
                                            ),
                                        )
                                    }
                                }.distinct()
                            targets.forEach { targetHost ->
                                runCatching {
                                    socket.send(
                                        DatagramPacket(
                                            query,
                                            query.size,
                                            InetSocketAddress(targetHost, TV_RECEIVER_CONTROL_PORT),
                                        ),
                                    )
                                }
                            }
                            while (true) {
                                val buffer = ByteArray(1024)
                                val packet = DatagramPacket(buffer, buffer.size)
                                try {
                                    socket.receive(packet)
                                } catch (_: java.net.SocketTimeoutException) {
                                    break
                                }
                                val host = packet.address?.hostAddress ?: continue
                                val payload = packet.data.copyOf(packet.length).toString(Charsets.UTF_8).trim()
                                val json = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull()
                                val name = json?.get("name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Android TV"
                                val port = json?.get("port")?.jsonPrimitive?.intOrNull ?: TV_RECEIVER_CONTROL_PORT
                                val reportedDeviceId = json?.get("deviceId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                                val deviceId = "$TV_RECEIVER_DEVICE_ID_PREFIX$host"
                                candidates +=
                                    TvCandidate(
                                        device =
                                            CastDevice(
                                                id = deviceId,
                                                name = name,
                                                protocol = CastProtocol.LOCAL_WEB,
                                                host = host,
                                                port = port,
                                                endpoint = "$TV_RECEIVER_ENDPOINT_PREFIX$host:$port",
                                            ),
                                        reportedDeviceId = reportedDeviceId,
                                        fromUdp = true,
                                    )
                            }
                        }
                    }
                }
                val deduped = linkedMapOf<String, TvCandidate>()
                for (candidate in candidates) {
                    val key = candidate.reportedDeviceId?.let { "id:$it" } ?: "name:${candidate.device.name.trim().lowercase()}:${candidate.device.port}"
                    val existing = deduped[key]
                    if (existing == null || tvCandidateRank(candidate.device, candidate.fromUdp) < tvCandidateRank(existing.device, existing.fromUdp)) {
                        deduped[key] = candidate
                    }
                }
                fallbackTvReceiverDevices?.invoke().orEmpty().forEach { fallback ->
                    val nameKey = "name:${fallback.name.trim().lowercase()}:${fallback.port}"
                    val matchingKey =
                        deduped.entries.firstOrNull { (_, existing) ->
                            existing.device.id == fallback.id ||
                                (existing.device.name.trim().lowercase() == fallback.name.trim().lowercase() &&
                                    existing.device.port == fallback.port)
                        }?.key ?: nameKey
                    val existing = deduped[matchingKey]
                    if (existing == null || tvCandidateRank(fallback, fromUdp = false) < tvCandidateRank(existing.device, existing.fromUdp)) {
                        deduped[matchingKey] = TvCandidate(fallback, reportedDeviceId = existing?.reportedDeviceId, fromUdp = false)
                    }
                }
                deduped.values.map { it.device }
            }
        synchronized(devicesLock) {
            if (!settings.castEnabled || !discovering.get() || generation != discoveryGeneration.get()) return
            devicesById.replaceTvReceiverDevices(discovered)
            publishDevices()
        }
    }

    private fun searchSsdp(localAddress: Inet4Address): List<String> {
        val requests =
            SSDP_SEARCH_TARGETS.map { searchTarget ->
                (
                    "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 2\r\n" +
                        "ST: $searchTarget\r\n\r\n"
                ).toByteArray(Charsets.US_ASCII)
            }
        val target = InetSocketAddress("239.255.255.250", 1900)
        val locations = linkedSetOf<String>()
        DatagramSocket(null).use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(localAddress, 0))
            socket.soTimeout = SSDP_TIMEOUT_MS
            repeat(2) { requests.forEach { bytes -> socket.send(DatagramPacket(bytes, bytes.size, target)) } }
            while (true) {
                val buffer = ByteArray(65_507)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: java.net.SocketTimeoutException) {
                    break
                }
                if (!isLocalNetworkAddress(packet.address)) continue
                parseSsdpLocation(packet.data.copyOf(packet.length).toString(Charsets.UTF_8))?.let(locations::add)
            }
        }
        return locations.toList()
    }

    private companion object {
        const val TAG = "JvmCastManager"
        const val DISCOVERY_INTERVAL_MS = 15_000L
        const val SSDP_TIMEOUT_MS = 3_000
        const val MAX_DLNA_DEVICES = 32
        const val REPLACE_RETRY_DELAY_MS = 1_000L
        const val TV_RECEIVER_CONTROL_PORT = 57644
        const val TV_RECEIVER_DISCOVERY_TIMEOUT_MS = 700

        // Sonos players answer ZonePlayer searches reliably; generic renderers answer MediaRenderer.
        val SSDP_SEARCH_TARGETS =
            listOf(
                "urn:schemas-upnp-org:device:MediaRenderer:1",
                "urn:schemas-upnp-org:device:ZonePlayer:1",
            )
    }
}

internal fun MutableMap<String, CastDevice>.replaceDlnaDevices(discovered: List<CastDevice>) {
    entries.removeAll { it.value.protocol == CastProtocol.DLNA || it.value.protocol == CastProtocol.SONOS }
    discovered.forEach { put(it.id, it) }
}

private fun tvCandidateRank(
    device: CastDevice,
    fromUdp: Boolean,
): Int {
    val cleanHost = device.host.substringBefore('%').trim()
    val addressRank =
        if (!cleanHost.contains(':')) {
            val addr = runCatching { InetAddress.getByName(cleanHost) }.getOrNull()
            if (addr is Inet4Address && addr.isSiteLocalAddress) 0 else 1
        } else {
            2
        }
    return addressRank * 2 + if (fromUdp) 0 else 1
}

internal fun MutableMap<String, CastDevice>.replaceTvReceiverDevices(discovered: List<CastDevice>) {
    entries.removeAll { it.value.isTvReceiver }
    discovered.forEach { put(it.id, it) }
}

internal suspend fun completeCastDisconnect(
    finalState: CastState,
    closeResources: suspend () -> Unit,
    publish: (CastState) -> Unit,
) {
    closeResources()
    publish(finalState)
}

internal fun CastState.afterDisconnect(
    error: CastError? = this.error,
    mediaGeneration: Long = this.mediaGeneration,
): CastState =
    copy(
        status = CastConnectionStatus.DISCONNECTED,
        device = null,
        isBuffering = false,
        error = error,
        mediaGeneration = mediaGeneration,
        webLyricsUrl = null,
    )

private fun castNetworkInterfaceRank(name: String): Int {
    val lower = name.lowercase()
    return when {
        lower.startsWith("wlan") ||
            lower.startsWith("ap") ||
            lower.startsWith("swlan") ||
            lower.startsWith("softap") ||
            lower.startsWith("eth") ||
            lower.startsWith("en") ||
            lower.startsWith("wifi") -> 0
        lower.startsWith("rmnet") ||
            lower.startsWith("ccmni") ||
            lower.startsWith("pdp") ||
            lower.startsWith("wwan") ||
            lower.startsWith("tun") ||
            lower.startsWith("ppp") ||
            lower.startsWith("clat") ||
            lower.startsWith("v4-") ||
            lower.startsWith("dummy") -> 2
        else -> 1
    }
}

fun systemCastNetworkAddresses(): List<InetAddress> =
    runCatching {
        val ranked =
            NetworkInterface
                .getNetworkInterfaces()
                ?.toList()
                .orEmpty()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .sortedBy { castNetworkInterfaceRank(it.name.orEmpty()) }
        val nonCellular =
            ranked
                .filter { castNetworkInterfaceRank(it.name.orEmpty()) < 2 }
                .flatMap { it.inetAddresses.toList() }
                .filter { isLocalNetworkAddress(it) && !it.isLoopbackAddress }
        if (nonCellular.isNotEmpty()) {
            nonCellular
        } else {
            ranked
                .flatMap { it.inetAddresses.toList() }
                .filter { isLocalNetworkAddress(it) && !it.isLoopbackAddress }
        }
    }.getOrDefault(emptyList())

internal fun parseSsdpLocation(response: String): String? {
    if (response
            .lineSequence()
            .firstOrNull()
            ?.split(' ')
            ?.getOrNull(1) != "200"
    ) {
        return null
    }
    return response
        .lineSequence()
        .mapNotNull { line ->
            val separator = line.indexOf(':')
            if (separator <= 0 || !line.substring(0, separator).trim().equals("location", true)) return@mapNotNull null
            line.substring(separator + 1).trim().takeIf(String::isNotEmpty)
        }.firstOrNull()
}
