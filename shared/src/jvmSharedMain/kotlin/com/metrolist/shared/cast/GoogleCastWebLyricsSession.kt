package com.metrolist.shared.cast

import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal class GoogleCastWebLyricsSession(
    private val scope: CoroutineScope,
    private val host: String,
    private val port: Int,
    private val proxy: CastProxyServer,
    private val appId: String = DEFAULT_DASHCAST_APP_ID,
    initialTheme: CastWebLyricsTheme = CastWebLyricsTheme.SPLIT,
    initialFontScale: CastWebLyricsFontScale = CastWebLyricsFontScale.NORMAL,
) : WebLyricsCastSession {
    private val json = Json { ignoreUnknownKeys = true }
    private val sourceId = "sender-${Random.nextInt().toUInt()}"
    private val requestIds = AtomicInteger(0)
    private val receiverAuthenticated = AtomicBoolean(false)
    private val messageSequences = AtomicLong(0L)
    private val messages = MutableSharedFlow<Pair<Long, CastWireMessage>>(replay = 16, extraBufferCapacity = 32)
    private val _state = MutableStateFlow(CastSessionState())
    override val state: StateFlow<CastSessionState> = _state.asStateFlow()
    override val remoteActions: Flow<CastRemoteAction>
        get() = proxy.remoteActions
    private val writeLock = Any()
    private val stateLock = Any()

    private lateinit var socket: CastSocket
    private lateinit var input: CastSocket
    private lateinit var output: CastSocket
    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null
    private var reportJob: Job? = null
    private var positionTickerJob: Job? = null
    private var exitCheckJob: Job? = null

    private var positionUpdatedAt = TimeSource.Monotonic.markNow()
    private var transportId: String? = null
    private var receiverSessionId: String? = null

    @Volatile
    private var receiverLaunched = false

    @Volatile
    private var currentTheme = initialTheme

    @Volatile
    private var currentFontScale = initialFontScale

    @Volatile
    private var mediaGeneration = 0L

    @Volatile
    private var closed = false

    private val closedState = MutableStateFlow(false)

    @Volatile
    override var lastFailureReason: String? = null
        private set

    override suspend fun load(
        mediaUrl: String,
        media: CastMedia,
        positionMs: Long,
        autoplay: Boolean,
        volume: Float,
        mediaGeneration: Long,
    ) = withContext(Dispatchers.IO) {
        check(!closed)
        this@GoogleCastWebLyricsSession.mediaGeneration = mediaGeneration
        proxy.updateWebReceiverMedia(
            audioUrl = mediaUrl,
            media = media,
            positionMs = positionMs,
            autoplay = autoplay,
            mediaGeneration = mediaGeneration,
            theme = currentTheme,
            fontScale = currentFontScale,
        )
        synchronized(stateLock) {
            check(!closed)
            _state.value =
                _state.value
                    .copy(
                        mediaGeneration = mediaGeneration,
                        webLyricsUrl = proxy.companionLyricsUrl(),
                    ).withGoogleCastMedia(media.durationMs, positionMs, autoplay)
            positionUpdatedAt = TimeSource.Monotonic.markNow()
        }
        if (!receiverLaunched) {
            connectSocket()
            readerJob = scope.launch(Dispatchers.IO) { readLoop() }
            sendConnection(RECEIVER_ID)
            heartbeatJob =
                scope.launch(Dispatchers.IO) {
                    while (isActive && !closed) {
                        delay(HEARTBEAT_INTERVAL_MS.milliseconds)
                        val _ = runCatching { send(HEARTBEAT_NAMESPACE, RECEIVER_ID, buildJsonObject { put("type", "PING") }.toString()) }
                    }
                }
            launchWebReceiver()
            startObservingReports()
            receiverLaunched = true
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

    override fun updateLyrics(
        expectedMediaGeneration: Long,
        lyrics: CastWebLyricsPayload,
    ) {
        if (!closed && mediaGeneration == expectedMediaGeneration) {
            proxy.updateWebReceiverLyrics(expectedMediaGeneration, lyrics)
        }
    }

    private suspend fun launchWebReceiver() {
        val (_, statusResponse) = requestWithSeq(RECEIVER_NAMESPACE, RECEIVER_ID, "GET_STATUS")
        val existingSessionId = findApp(statusResponse)?.get("sessionId")?.jsonPrimitive?.contentOrNull
        if (existingSessionId != null) {
            val _ =
                runCatching {
                    requestWithSeq(RECEIVER_NAMESPACE, RECEIVER_ID, "STOP") {
                        put("sessionId", existingSessionId)
                    }
                }
            delay(300.milliseconds)
        }
        val launchStartSeq = messageSequences.get()
        val (_, launchResponse) =
            requestWithSeq(RECEIVER_NAMESPACE, RECEIVER_ID, "LAUNCH", LAUNCH_TIMEOUT_MS) {
                put("appId", appId)
            }
        var application = findApp(launchResponse)
        if (application == null) {
            application =
                withTimeoutOrNull(LAUNCH_TIMEOUT_MS.milliseconds) {
                    messages
                        .mapNotNull { (seq, message) ->
                            if (seq <= launchStartSeq) return@mapNotNull null
                            message
                                .payloadObject()
                                ?.takeIf { it.type() == "RECEIVER_STATUS" }
                                ?.let(::findApp)
                        }.first()
                } ?: run {
                    lastFailureReason = "LAUNCH_TIMEOUT"
                    throw IllegalStateException("Cast Web Receiver LAUNCH timed out after ${LAUNCH_TIMEOUT_MS}ms")
                }
        }
        val nextTransportId = application["transportId"]?.jsonPrimitive?.contentOrNull ?: error("Missing Cast transport")
        val nextSessionId = application["sessionId"]?.jsonPrimitive?.contentOrNull
        synchronized(stateLock) {
            check(!closed)
            receiverSessionId = nextSessionId
            transportId = nextTransportId
        }
        sendConnection(nextTransportId)
        val payload =
            buildJsonObject {
                put("url", proxy.webReceiverUrl())
                put("force", true)
                put("reload", false)
                put("reload_time", 0)
            }.toString()
        send(DASHCAST_NAMESPACE, nextTransportId, payload)

        val attached =
            withTimeoutOrNull(ATTACH_TIMEOUT_MS.milliseconds) {
                merge(
                    proxy.webReceiverAttached.filter { it }.map { true },
                    closedState.filter { it }.map { false },
                ).first()
            } ?: false
        if (!attached || closed) {
            if (lastFailureReason == null) lastFailureReason = "WEB_RECEIVER_TIMEOUT"
            throw IllegalStateException("Web receiver did not connect to ${proxy.webReceiverUrl()}")
        }
    }

    private fun startObservingReports() {
        reportJob =
            scope.launch(Dispatchers.IO) {
                proxy.webReceiverReports.filterNotNull().collect { report ->
                    synchronized(stateLock) {
                        if (!closed && report.mediaGeneration == mediaGeneration) {
                            if (report.error != null) {
                                lastFailureReason = "WEB_MEDIA_${report.error}"
                            }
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

    override suspend fun setVolume(volume: Float) =
        withContext(Dispatchers.IO) {
            if (!::output.isInitialized) return@withContext
            send(
                RECEIVER_NAMESPACE,
                RECEIVER_ID,
                buildJsonObject {
                    put("type", "SET_VOLUME")
                    put("requestId", requestIds.incrementAndGet())
                    put("volume", buildJsonObject { put("level", volume.toDouble().coerceIn(0.0, 1.0)) })
                }.toString(),
            )
        }

    override suspend fun stop() =
        withContext(Dispatchers.IO) {
            if (!::output.isInitialized) return@withContext
            val sessionId = synchronized(stateLock) { receiverSessionId } ?: return@withContext
            val _ =
                runCatching {
                    send(
                        RECEIVER_NAMESPACE,
                        RECEIVER_ID,
                        buildJsonObject {
                            put("type", "STOP")
                            put("requestId", requestIds.incrementAndGet())
                            put("sessionId", sessionId)
                        }.toString(),
                    )
                }
        }

    private suspend fun connectSocket() {
        val connected = openCastSocket(host, port, tls = true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                continuation.invokeOnCancellation { val _ = runCatching { connected.close() } }
                continuation.resumeWith(
                    runCatching {
                        continuation.context.ensureActive()
                        synchronized(stateLock) {
                            check(!closed) { "Cast session closed during connection" }
                            socket = connected
                            input = connected
                            output = connected
                        }
                        authenticateCastReceiver(connected)
                        continuation.context.ensureActive()
                        synchronized(stateLock) {
                            check(!closed)
                            receiverAuthenticated.set(true)
                        }
                    },
                )
            }
        } catch (error: Throwable) {
            val _ = runCatching { connected.close() }
            close()
            throw error
        }
    }

    private suspend fun requestWithSeq(
        namespace: String,
        destinationId: String,
        type: String,
        timeoutMs: Long = COMMAND_TIMEOUT_MS,
        content: JsonObjectBuilder.() -> Unit = {},
    ): Pair<Long, JsonObject> {
        val requestId = requestIds.incrementAndGet()
        val payload =
            buildJsonObject {
                put("type", type)
                put("requestId", requestId)
                content()
            }
        send(namespace, destinationId, payload.toString())
        val outcome =
            withTimeoutOrNull(timeoutMs.milliseconds) {
                merge(
                    messages.mapNotNull { (seq, message) ->
                        message
                            .payloadObject()
                            ?.takeIf { it["requestId"]?.jsonPrimitive?.intOrNull == requestId }
                            ?.let { Result.success(seq to it) }
                    },
                    closedState
                        .filter { it }
                        .map {
                            Result.failure<Pair<Long, JsonObject>>(
                                IllegalStateException(lastFailureReason ?: "Cast $type connection closed"),
                            )
                        },
                ).first()
            } ?: run {
                if (lastFailureReason == null) lastFailureReason = "${type}_TIMEOUT"
                throw IllegalStateException("Cast $type timed out after ${timeoutMs}ms")
            }
        return outcome.getOrThrow()
    }

    private fun sendConnection(destinationId: String) {
        send(
            CONNECTION_NAMESPACE,
            destinationId,
            buildJsonObject {
                put("type", "CONNECT")
                put("origin", buildJsonObject {})
            }.toString(),
        )
    }

    private fun send(
        namespace: String,
        destinationId: String,
        payload: String,
    ) {
        if (closed) return
        check(receiverAuthenticated.get())
        val bytes = encodeCastWireMessage(CastWireMessage(sourceId, destinationId, namespace, payload))
        require(bytes.size <= MAX_CAST_MESSAGE_SIZE)
        synchronized(writeLock) {
            output.write(castFrameHeader(bytes.size, littleEndian = false) + bytes)
        }
    }

    private fun readLoop() {
        try {
            while (!closed) {
                val size = readCastFrameSize(input, littleEndian = false) ?: break
                require(size in 1..MAX_CAST_MESSAGE_SIZE)
                val message = decodeCastWireMessage(input.readUpTo(size).also { require(it.size == size) })
                val payload = message.payloadObject()
                if (message.namespace == HEARTBEAT_NAMESPACE && payload?.type() == "PING") {
                    send(HEARTBEAT_NAMESPACE, message.sourceId, buildJsonObject { put("type", "PONG") }.toString())
                }
                val seq = messageSequences.incrementAndGet()
                if (payload?.type() == "RECEIVER_STATUS") {
                    handleReceiverStatus(payload)
                }
                messages.tryEmit(seq to message)
            }
        } catch (error: Exception) {
            if (!closed) {
                PlaybackEventLog.error(
                    PlaybackEventKind.NETWORK,
                    "GoogleCastWebLyrics",
                    "Read loop failed",
                    error,
                )
            }
        } finally {
            close()
        }
    }

    private fun handleReceiverStatus(payload: JsonObject) =
        synchronized(stateLock) {
            if (closed) return@synchronized
            val level =
                payload["status"]
                    ?.jsonObject
                    ?.get("volume")
                    ?.jsonObject
                    ?.get("level")
                    ?.jsonPrimitive
                    ?.doubleOrNull
            if (level != null) {
                _state.value = _state.value.copy(volume = level.toFloat().coerceIn(0f, 1f))
            }
            val sessionId = receiverSessionId ?: return@synchronized
            val status = payload["status"]?.jsonObject ?: return@synchronized
            if (receiverApplicationRunning(status, sessionId)) {
                exitCheckJob?.cancel()
                exitCheckJob = null
                return@synchronized
            }
            if (!receiverLaunched) return@synchronized
            if (exitCheckJob == null) {
                exitCheckJob =
                    scope.launch(Dispatchers.IO) {
                        delay(6_000.milliseconds)
                        if (!closed && proxy.lastWebReportAgeMs() > 5_000L) {
                            close()
                        }
                    }
            }
        }

    private fun findApp(payload: JsonObject): JsonObject? =
        payload["status"]
            ?.jsonObject
            ?.get("applications")
            ?.jsonArray
            ?.firstOrNull { application ->
                application.jsonObject["appId"]?.jsonPrimitive?.contentOrNull == appId
            }?.jsonObject

    private fun CastWireMessage.payloadObject(): JsonObject? =
        if (binaryPayload == null) runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() else null

    private fun JsonObject.type(): String? = this["type"]?.jsonPrimitive?.contentOrNull

    override fun close() =
        synchronized(stateLock) {
            if (closed) return@synchronized
            closed = true
            closedState.value = true
            receiverAuthenticated.set(false)
            exitCheckJob?.cancel()
            reportJob?.cancel()
            positionTickerJob?.cancel()
            heartbeatJob?.cancel()
            readerJob?.cancel()
            if (::socket.isInitialized) {
                val _ = runCatching { socket.close() }
            }
            _state.value = CastSessionState(mediaGeneration = mediaGeneration)
        }

    companion object {
        const val DEFAULT_DASHCAST_APP_ID = "84912283"
        private const val DASHCAST_NAMESPACE = "urn:x-cast:com.madmod.dashcast"
        private const val RECEIVER_ID = "receiver-0"
        private const val CONNECTION_NAMESPACE = "urn:x-cast:com.google.cast.tp.connection"
        private const val HEARTBEAT_NAMESPACE = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val RECEIVER_NAMESPACE = "urn:x-cast:com.google.cast.receiver"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 65_000
        private const val COMMAND_TIMEOUT_MS = 10_000L
        private const val LAUNCH_TIMEOUT_MS = 18_000L
        private const val ATTACH_TIMEOUT_MS = 15_000L
        private const val HEARTBEAT_INTERVAL_MS = 5_000L
        private const val POSITION_INTERVAL_MS = 1_000L
    }
}
