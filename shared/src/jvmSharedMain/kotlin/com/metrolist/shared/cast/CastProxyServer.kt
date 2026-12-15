package com.metrolist.shared.cast

import com.metrolist.shared.network.PublicArtworkDns
import com.metrolist.shared.network.hasHttpTransportFailureInCauseChain
import com.metrolist.shared.network.sharedHttpTransportHandlesFailures
import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.playback.ffmpeg.DirectMediaRedirectInterceptor
import com.metrolist.shared.playback.ffmpeg.isTrustedDirectMediaEndpoint
import com.metrolist.shared.ui.components.QrCodeEncoder
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okio.BufferedSink
import okio.buffer
import okio.sink
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds

internal fun runCastProxyWorker(
    isClosed: () -> Boolean = { false },
    block: () -> Unit,
) {
    try {
        block()
    } catch (error: Exception) {
        val kind = error.javaClass.simpleName
        val transportFailureLogged = sharedHttpTransportHandlesFailures && error.hasHttpTransportFailureInCauseChain()
        if (
            isClosed() ||
            error is SocketException ||
            error is SocketTimeoutException ||
            error is InterruptedException ||
            transportFailureLogged
        ) {
            Logger.d("CastProxy", "Client worker stopped ($kind)")
        } else {
            // Exception messages can contain signed upstream URLs or the proxy token.
            PlaybackEventLog.error(
                PlaybackEventKind.NETWORK,
                "CastProxy",
                "Client worker failed ($kind)",
                error,
            )
            Logger.w("CastProxy", "Client worker failed ($kind)")
        }
    }
}

internal class CastProxyServer(
    private val receiverAddress: InetAddress,
    private val localAddress: InetAddress,
    media: CastMedia,
    private val writeTimeoutMillis: Long = 30_000L,
    streamPort: Int = 0,
    /** Returns a fresh resource for the same media after googlevideo rejects an expired or edge-bound URL. */
    private val refreshResource: (CastMedia) -> PlaybackResource? = { null },
    private val retryDelayMillis: Long = 500L,
    bindWildcard: Boolean = false,
) : Closeable {
    private data class UpstreamEndpoint(
        val url: String,
        val headers: Map<String, String>,
    )

    private class Stream(
        val media: CastMedia,
    ) {
        val localFile: File? = media.resource.castLocalFile()

        @Volatile var upstream: UpstreamEndpoint? =
            if (localFile == null) UpstreamEndpoint(validatedGoogleVideoUrl(media.resource.url), media.resource.headers) else null

        @Volatile var refreshCount = 0
        val contentLength =
            requireNotNull(media.resource.contentLengthBytes).also {
                require(it > 0L)
                require(localFile == null || localFile.length() == it)
            }
        val contentType = requireNotNull(media.resource.mimeType).substringBefore(';').trim()
        val chunkSize = media.resource.rangeChunkSizeBytes.takeIf { media.resource.useRangeChunks && it > 0L }
        val token = ByteArray(24).also(SecureRandom()::nextBytes).let(Base64.getUrlEncoder().withoutPadding()::encodeToString)
        val deletesFile = media.resource.profileId == CAST_TEMPORARY_FILE_PROFILE

        val sockets = ConcurrentHashMap.newKeySet<Socket>()
        val calls = ConcurrentHashMap.newKeySet<Call>()

        @Volatile var active = true

        @Volatile var requested = false
    }

    data class WebReceiverReport(
        val mediaGeneration: Long,
        val positionMs: Long,
        val durationMs: Long,
        val isPlaying: Boolean,
        val isBuffering: Boolean,
        val hasEnded: Boolean,
        val error: String?,
        val reportedAtMs: Long,
    )

    private data class WebReceiverSnapshot(
        val gen: Long = 0L,
        val mediaGeneration: Long = 0L,
        val cmdSeq: Long = 0L,
        val themeSeq: Long = 0L,
        val lyricsSeq: Long = 0L,
        val volumeSeq: Long = 0L,
        val volume: Float = 1f,
        val theme: String = CastWebLyricsTheme.SPLIT.storageValue,
        val fontScale: String = CastWebLyricsFontScale.NORMAL.storageValue,
        val command: String? = null,
        val seekPositionMs: Long = 0L,
        val autoplay: Boolean = false,
        val positionMs: Long = 0L,
        val audioUrl: String = "",
        val title: String = "",
        val artist: String? = null,
        val album: String? = null,
        val upNextTitle: String? = null,
        val upNextArtist: String? = null,
        val artworkUrl: String? = null,
        val localArtworkFile: File? = null,
        val durationMs: Long = 0L,
        val lyrics: CastWebLyricsPayload = CastWebLyricsPayload(),
    )

    private val webReceiverToken = ByteArray(24).also(SecureRandom()::nextBytes).let(Base64.getUrlEncoder().withoutPadding()::encodeToString)
    private val webStateLock = Any()
    private var webSnapshot = WebReceiverSnapshot()
    private val _webReceiverAttached = MutableStateFlow(false)
    val webReceiverAttached: StateFlow<Boolean> = _webReceiverAttached.asStateFlow()
    private val _webReceiverReports = MutableStateFlow<WebReceiverReport?>(null)
    val webReceiverReports: StateFlow<WebReceiverReport?> = _webReceiverReports.asStateFlow()
    private val _remoteActions = MutableSharedFlow<CastRemoteAction>(extraBufferCapacity = 32)
    val remoteActions: SharedFlow<CastRemoteAction> = _remoteActions.asSharedFlow()
    @Volatile private var lastWebReportAtMs = 0L
    @Volatile private var lastWebActivityAtMs = 0L
    @Volatile private var lastWebReport: WebReceiverReport? = null
    private val renderedIndexHtmlBytes: ByteArray by lazy {
        CastWebLyricsReceiverHtml.render(webReceiverToken).toByteArray(Charsets.UTF_8)
    }
    @Volatile private var cachedSnapshotJson: CachedSnapshotJson? = null
    @Volatile private var cachedArtwork: CachedArtwork? = null

    private class CachedSnapshotJson(
        val gen: Long,
        val cmdSeq: Long,
        val themeSeq: Long,
        val lyricsSeq: Long,
        val volumeSeq: Long,
        val bytes: ByteArray,
    )

    private class CachedArtwork(
        val path: String,
        val length: Long,
        val lastModified: Long,
        val mime: String,
        val bytes: ByteArray,
    )

    @Volatile private var currentStream = Stream(media)
    private val streams = ConcurrentHashMap<String, Stream>().apply { put(currentStream.token, currentStream) }
    private val server =
        ServerSocket().apply {
            try {
                reuseAddress = true
                val bindAddress = if (bindWildcard) InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0)) else localAddress
                bind(InetSocketAddress(bindAddress, streamPort), PROXY_BACKLOG)
            } catch (error: Exception) {
                close()
                throw error
            }
        }

    // Receivers probe with HEAD and parallel range reads while an earlier read is still streaming.
    private val workers =
        ThreadPoolExecutor(
            PROXY_WORKERS,
            PROXY_WORKERS,
            0L,
            TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(PROXY_BACKLOG),
            { runnable -> Thread(runnable, "cast-media-proxy").apply { isDaemon = true } },
        )
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    private val client = castMediaHttpClient

    @Volatile
    private var closed = false

    val port: Int
        get() = server.localPort

    private val acceptThread =
        thread(name = "cast-media-accept", isDaemon = true) {
            while (!closed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                if (!isAllowedClient(socket.inetAddress)) {
                    val _ = runCatching { socket.close() }
                    continue
                }
                sockets.add(socket)
                if (closed) {
                    closeClient(socket)
                    break
                }
                try {
                    workers.execute {
                        try {
                            runCastProxyWorker(isClosed = { closed }) { handle(socket) }
                        } finally {
                            closeClient(socket)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    closeClient(socket)
                }
            }
        }

    fun mediaUrl(): String = mediaUrl(currentStream)

    fun webReceiverUrl(): String {
        val rawHost = requireNotNull(localAddress.hostAddress).substringBefore('%')
        val host = if (rawHost.contains(':')) "[$rawHost]" else rawHost
        return "http://$host:$port/receiver/$webReceiverToken/index.html"
    }

    fun shortWebPlayerUrl(): String {
        val rawHost = requireNotNull(localAddress.hostAddress).substringBefore('%')
        val host = if (rawHost.contains(':')) "[$rawHost]" else rawHost
        return "http://$host:$port"
    }

    fun companionLyricsUrl(): String = "${webReceiverUrl()}?readonly=1"

    fun updateWebReceiverMedia(
        audioUrl: String,
        media: CastMedia,
        positionMs: Long,
        autoplay: Boolean,
        mediaGeneration: Long,
        theme: CastWebLyricsTheme = CastWebLyricsTheme.SPLIT,
        fontScale: CastWebLyricsFontScale = CastWebLyricsFontScale.NORMAL,
        volume: Float = webSnapshot.volume,
    ) {
        val relativeAudio = runCatching { URI(audioUrl).rawPath }.getOrNull()?.takeIf { it.isNotBlank() } ?: audioUrl
        val clampedVol = volume.coerceIn(0f, 1f)
        synchronized(webStateLock) {
            webSnapshot =
                webSnapshot.copy(
                    gen = webSnapshot.gen + 1L,
                    mediaGeneration = mediaGeneration,
                    themeSeq = webSnapshot.themeSeq + 1L,
                    lyricsSeq = webSnapshot.lyricsSeq + 1L,
                    volumeSeq = webSnapshot.volumeSeq + 1L,
                    volume = clampedVol,
                    theme = theme.storageValue,
                    fontScale = fontScale.storageValue,
                    command = null,
                    seekPositionMs = 0L,
                    autoplay = autoplay,
                    positionMs = positionMs.coerceAtLeast(0L),
                    audioUrl = relativeAudio,
                    title = media.title,
                    artist = media.artist,
                    album = media.album,
                    upNextTitle = media.upNextTitle,
                    upNextArtist = media.upNextArtist,
                    artworkUrl = media.artworkUrl,
                    localArtworkFile = media.localArtworkPath?.let(::File)?.takeIf { it.isFile && it.canRead() },
                    durationMs = media.durationMs.coerceAtLeast(0L),
                    lyrics = media.webLyrics ?: CastWebLyricsPayload(),
                )
        }
    }

    fun updateWebReceiverTheme(theme: CastWebLyricsTheme) {
        synchronized(webStateLock) {
            if (webSnapshot.theme == theme.storageValue) return
            webSnapshot =
                webSnapshot.copy(
                    theme = theme.storageValue,
                    themeSeq = webSnapshot.themeSeq + 1L,
                )
        }
    }

    fun updateWebReceiverFontScale(fontScale: CastWebLyricsFontScale) {
        synchronized(webStateLock) {
            if (webSnapshot.fontScale == fontScale.storageValue) return
            webSnapshot =
                webSnapshot.copy(
                    fontScale = fontScale.storageValue,
                    themeSeq = webSnapshot.themeSeq + 1L,
                )
        }
    }

    fun updateWebReceiverVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(webStateLock) {
            webSnapshot =
                webSnapshot.copy(
                    volume = clamped,
                    volumeSeq = webSnapshot.volumeSeq + 1L,
                )
        }
    }

    fun updateWebReceiverUpNext(
        title: String?,
        artist: String?,
    ) {
        synchronized(webStateLock) {
            if (webSnapshot.upNextTitle == title && webSnapshot.upNextArtist == artist) return
            webSnapshot =
                webSnapshot.copy(
                    upNextTitle = title,
                    upNextArtist = artist,
                    themeSeq = webSnapshot.themeSeq + 1L,
                )
        }
    }

    fun updateWebReceiverLyrics(
        mediaGeneration: Long,
        lyrics: CastWebLyricsPayload,
    ) {
        synchronized(webStateLock) {
            if (webSnapshot.mediaGeneration != mediaGeneration) return
            if (webSnapshot.lyrics == lyrics) return
            webSnapshot =
                webSnapshot.copy(
                    lyrics = lyrics,
                    lyricsSeq = webSnapshot.lyricsSeq + 1L,
                )
        }
    }

    fun issueWebReceiverCommand(
        command: String,
        seekPositionMs: Long = 0L,
    ) {
        synchronized(webStateLock) {
            webSnapshot =
                webSnapshot.copy(
                    cmdSeq = webSnapshot.cmdSeq + 1L,
                    command = command,
                    seekPositionMs = seekPositionMs.coerceAtLeast(0L),
                    autoplay =
                        when (command) {
                            "PLAY" -> true
                            "PAUSE" -> false
                            else -> webSnapshot.autoplay
                        },
                )
        }
    }

    fun lastWebReportAgeMs(): Long {
        val last = lastWebReportAtMs
        return if (last <= 0L) Long.MAX_VALUE else (System.currentTimeMillis() - last).coerceAtLeast(0L)
    }

    fun lastWebActivityAgeMs(): Long {
        val last = lastWebActivityAtMs
        return if (last <= 0L) Long.MAX_VALUE else (System.currentTimeMillis() - last).coerceAtLeast(0L)
    }

    fun stageMedia(media: CastMedia): String {
        val stream = Stream(media)
        streams[stream.token] = stream
        return mediaUrl(stream)
    }

    fun commitMedia(url: String) {
        val token = mediaToken(url)
        currentStream = requireNotNull(streams[token])
        streams.keys.filter { it != token }.forEach { oldToken -> streams.remove(oldToken)?.let(::closeStream) }
    }

    fun discardMedia(url: String) {
        streams.remove(mediaToken(url))?.let(::closeStream)
    }

    val hasMediaRequest: Boolean
        get() = currentStream.requested

    private fun mediaUrl(stream: Stream): String {
        val rawHost = requireNotNull(localAddress.hostAddress).substringBefore('%')
        val host = if (rawHost.contains(':')) "[$rawHost]" else rawHost
        // DLNA TVs and older Sonos players pick a decoder from the extension as well as the Content-Type.
        return "http://$host:$port/media/${stream.token}${castFileExtension(stream.contentType)}"
    }

    private fun mediaToken(url: String): String = URI(url).rawPath.substringAfterLast('/').substringBefore('.')

    private fun isAllowedClient(clientAddress: InetAddress): Boolean {
        if (clientAddress == receiverAddress) return true
        if (clientAddress.hostAddress?.substringBefore('%') == receiverAddress.hostAddress?.substringBefore('%')) return true
        return isLocalNetworkAddress(clientAddress)
    }

    private fun handle(socket: Socket) {
        socket.use {
            if (!isAllowedClient(it.inetAddress)) {
                writeError(it, 403, "Forbidden")
                return
            }
            it.soTimeout = 15_000
            val input = BufferedInputStream(it.getInputStream())
            val requestLine = readAsciiLine(input, 8_192) ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0)
            val rawTarget = parts.getOrNull(1)
            val path = rawTarget?.substringBefore('?')
            val query = rawTarget?.substringAfter('?', missingDelimiterValue = "")
            if ((method == "GET" || method == "HEAD") && (path == "/" || path == "/tv")) {
                val params = parseQueryParams(query.orEmpty())
                val suffix = if (params["readonly"] == "1" || params["mode"] == "view") "?readonly=1" else ""
                val location = "/receiver/$webReceiverToken/index.html$suffix"
                val output = downstreamSink(it)
                output.write(
                    (
                        "HTTP/1.1 302 Found\r\n" +
                            "Location: $location\r\n" +
                            "Cache-Control: no-store\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII),
                )
                output.flush()
                return
            }
            if ((method == "POST" || method == "GET") && path == "/disconnect") {
                _remoteActions.tryEmit(CastRemoteAction(CastRemoteActionType.DISCONNECT, 0L))
                val output = downstreamSink(it)
                output.write(
                    "HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII),
                )
                output.flush()
                return
            }
            val receiverPrefix = "/receiver/$webReceiverToken/"
            if (path != null && path.startsWith(receiverPrefix)) {
                val subPath = path.removePrefix(receiverPrefix)
                if (method == "OPTIONS") {
                    writeCorsPreflight(it)
                    return
                }
                val headers = readRequestHeaders(input, requestLine.length) ?: run {
                    writeError(it, 431, "Request Header Fields Too Large")
                    return
                }
                handleWebReceiverRequest(it, input, method, subPath, query.orEmpty(), headers)
                return
            }
            val stream =
                path
                    ?.takeIf { it.startsWith("/media/") }
                    ?.removePrefix("/media/")
                    ?.substringBefore('.')
                    ?.let(streams::get)
            if (method == "OPTIONS" && stream != null) {
                writeCorsPreflight(it)
                return
            }
            if ((method != "GET" && method != "HEAD") || stream == null) {
                writeError(it, 404, "Not Found")
                return
            }
            stream.sockets.add(it)
            try {
                if (!stream.active) return
                val headers = linkedMapOf<String, String>()
                var totalHeaderBytes = requestLine.length
                while (true) {
                    val line = readAsciiLine(input, 8_192) ?: return
                    totalHeaderBytes += line.length
                    if (totalHeaderBytes > 32_768) {
                        writeError(it, 431, "Request Header Fields Too Large")
                        return
                    }
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0) headers[line.substring(0, separator).trim().lowercase()] = line.substring(separator + 1).trim()
                }

                stream.requested = true
                val contentLength = stream.contentLength
                val requestedRange = headers["range"]
                val range = if (requestedRange == null) ByteRange(0L, contentLength - 1L) else parseByteRange(requestedRange, contentLength)
                if (range == null) {
                    writeRangeNotSatisfiable(it, stream.contentLength)
                    return
                }
                if (method == "HEAD") {
                    writeHeaders(downstreamSink(it), if (requestedRange == null) 200 else 206, range, requestedRange != null, stream)
                    return
                }
                val file = stream.localFile
                if (file != null) {
                    serveFile(it, file, range, requestedRange != null, stream)
                } else {
                    proxyRange(it, range, requestedRange != null, stream)
                }
            } finally {
                stream.sockets.remove(it)
            }
        }
    }

    private fun serveFile(
        socket: Socket,
        file: File,
        range: ByteRange,
        partialResponse: Boolean,
        stream: Stream,
    ) {
        RandomAccessFile(file, "r").use { source ->
            source.seek(range.start)
            socket.soTimeout = 0
            val output = downstreamSink(socket)
            writeHeaders(output, if (partialResponse) 206 else 200, range, partialResponse, stream)
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var remaining = range.length
            while (remaining > 0L && stream.active) {
                val count = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count < 0) break
                output.write(buffer, 0, count)
                remaining -= count
            }
            output.flush()
        }
    }

    private fun proxyRange(
        socket: Socket,
        range: ByteRange,
        partialResponse: Boolean,
        stream: Stream,
    ) {
        var output: BufferedSink? = null
        var position = range.start
        var failures = 0
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (position <= range.endInclusive) {
            if (closed || !stream.active) return
            val requestEnd = stream.chunkSize?.let { minOf(range.endInclusive, position + it - 1L) } ?: range.endInclusive
            val upstream = requireNotNull(stream.upstream)
            val builder =
                Request
                    .Builder()
                    .url(upstream.url)
                    .get()
                    .header("Range", "bytes=$position-$requestEnd")
            upstream.headers.forEach { (name, value) ->
                if (!name.equals("Range", ignoreCase = true)) builder.header(name, value)
            }
            val call = client.newCall(builder.build())
            calls.add(call)
            stream.calls.add(call)
            var copied = 0L
            var status: Int? = null
            try {
                if (closed || !stream.active) {
                    call.cancel()
                    return
                }
                val response =
                    try {
                        call.execute()
                    } catch (_: IOException) {
                        if (closed || !stream.active) return
                        null
                    }
                response?.use { upstreamResponse ->
                    status = upstreamResponse.code
                    val bodyLength = upstreamResponse.body.contentLength()
                    val available =
                        upstreamRangeLength(
                            upstreamResponse.code,
                            upstreamResponse.header("Content-Range"),
                            position,
                            requestEnd,
                            stream.contentLength,
                            bodyLength,
                        )
                    if (available == null) {
                        logRejectedRange(
                            upstreamResponse.code,
                            upstreamResponse.header("Content-Range"),
                            bodyLength,
                            position,
                            requestEnd,
                        )
                        return@use
                    }
                    val source = upstreamResponse.body.byteStream()
                    while (copied < available) {
                        // Upstream read failures resume from the copied position; receiver write failures end the request.
                        val count =
                            try {
                                source.read(buffer, 0, minOf(buffer.size.toLong(), available - copied).toInt())
                            } catch (_: IOException) {
                                if (closed || !stream.active) return
                                -1
                            }
                        if (count < 0) break
                        if (count == 0) continue
                        val sink =
                            output ?: downstreamSink(socket).also { sink ->
                                socket.soTimeout = 0
                                writeHeaders(sink, if (partialResponse) 206 else 200, range, partialResponse, stream)
                                output = sink
                            }
                        sink.write(buffer, 0, count)
                        copied += count
                    }
                    if (copied == 0L) {
                        logRejectedRange(
                            upstreamResponse.code,
                            upstreamResponse.header("Content-Range"),
                            bodyLength,
                            position,
                            requestEnd,
                        )
                    }
                }
            } finally {
                calls.remove(call)
                stream.calls.remove(call)
            }
            position += copied
            if (copied > 0L) {
                failures = 0
                continue
            }
            failures++
            if (failures > MAX_UPSTREAM_RETRIES) break
            if (status == 401 || status == 403 || status == 410) refreshUpstream(stream, upstream.url)
            if (retryDelayMillis > 0L) Thread.sleep(retryDelayMillis * failures)
        }
        val sink = output
        when {
            sink != null -> sink.flush()
            position > range.endInclusive -> Unit
            else -> writeError(socket, 502, "Bad Gateway")
        }
    }

    private fun refreshUpstream(
        stream: Stream,
        failedUrl: String,
    ) {
        synchronized(stream) {
            // Another worker already replaced the URL that failed.
            if (stream.upstream?.url != failedUrl || stream.refreshCount >= MAX_UPSTREAM_REFRESHES) return
            stream.refreshCount++
            val refreshed =
                try {
                    refreshResource(stream.media)
                } catch (error: Exception) {
                    if (error is InterruptedException) throw error
                    Logger.w("CastProxy", "Stream refresh failed (${error.javaClass.simpleName})")
                    null
                } ?: return
            if (refreshed.contentLengthBytes != stream.contentLength || refreshed.isSabr) {
                Logger.w("CastProxy", "Stream refresh returned a different rendition")
                return
            }
            val url = runCatching { validatedGoogleVideoUrl(refreshed.url) }.getOrNull() ?: return
            stream.upstream = UpstreamEndpoint(url, refreshed.headers)
            Logger.d("CastProxy", "Stream URL refreshed after an upstream rejection")
        }
    }

    private fun logRejectedRange(
        status: Int,
        contentRange: String?,
        bodyLength: Long,
        start: Long,
        end: Long,
    ) {
        PlaybackEventLog.error(
            kind = PlaybackEventKind.NETWORK,
            message = "[CastProxy] Upstream rejected range request",
            details =
                buildMap {
                    put("upstreamHttpStatus", status.toString())
                    put("requestedRange", "bytes=$start-$end")
                    contentRange?.let { put("upstreamContentRange", it) }
                    put("upstreamContentLength", bodyLength.toString())
                },
            error = IllegalStateException("HTTP $status"),
        )
        Logger.w("CastProxy", "Upstream rejected range request (HTTP $status)")
    }

    private fun downstreamSink(socket: Socket): BufferedSink =
        socket.sink().apply { timeout().timeout(writeTimeoutMillis, TimeUnit.MILLISECONDS) }.buffer()

    private fun writeHeaders(
        output: BufferedSink,
        status: Int,
        range: ByteRange,
        partial: Boolean,
        stream: Stream,
    ) {
        val contentLength = stream.contentLength
        val reason = if (status == 206) "Partial Content" else "OK"
        val headers =
            buildString {
                append("HTTP/1.1 $status $reason\r\n")
                append("Content-Type: ${stream.contentType}\r\n")
                append("Content-Length: ${range.length}\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Headers: Range\r\n")
                append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
                append("Connection: close\r\n")
                append("transferMode.dlna.org: Streaming\r\n")
                append("contentFeatures.dlna.org: $DLNA_CONTENT_FEATURES\r\n")
                if (partial) append("Content-Range: bytes ${range.start}-${range.endInclusive}/$contentLength\r\n")
                append("\r\n")
            }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun writeRangeNotSatisfiable(
        socket: Socket,
        contentLength: Long,
    ) {
        val output = downstreamSink(socket)
        output.write(
            "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$contentLength\r\nConnection: close\r\n\r\n"
                .toByteArray(Charsets.US_ASCII),
        )
        output.flush()
    }

    private fun writeCorsPreflight(socket: Socket) {
        val output = downstreamSink(socket)
        val headers =
            buildString {
                append("HTTP/1.1 204 No Content\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Methods: GET, POST, HEAD, OPTIONS\r\n")
                append("Access-Control-Allow-Headers: Range, Content-Type\r\n")
                append("Access-Control-Max-Age: 86400\r\n")
                append("Content-Length: 0\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun readRequestHeaders(
        input: BufferedInputStream,
        initialLength: Int,
    ): Map<String, String>? {
        val headers = linkedMapOf<String, String>()
        var totalHeaderBytes = initialLength
        while (true) {
            val line = readAsciiLine(input, 8_192) ?: return null
            totalHeaderBytes += line.length
            if (totalHeaderBytes > 32_768) return null
            if (line.isEmpty()) break
            val separator = line.indexOf(':')
            if (separator > 0) headers[line.substring(0, separator).trim().lowercase()] = line.substring(separator + 1).trim()
        }
        return headers
    }

    private fun handleWebReceiverRequest(
        socket: Socket,
        input: BufferedInputStream,
        method: String?,
        subPath: String,
        query: String,
        headers: Map<String, String>,
    ) {
        when {
            (method == "GET" || method == "HEAD") && subPath == "index.html" -> {
                val params = parseQueryParams(query)
                val isReadOnly = params["readonly"] == "1" || params["mode"] == "view"
                if (!isReadOnly) {
                    lastWebActivityAtMs = System.currentTimeMillis()
                    _webReceiverAttached.value = true
                }
                writeBytesResponse(socket, "text/html; charset=utf-8", renderedIndexHtmlBytes, sendBody = method == "GET")
            }
            (method == "GET" || method == "HEAD") && subPath == "qr.svg" -> {
                val svg = buildQrSvg(companionLyricsUrl()).toByteArray(Charsets.UTF_8)
                writeBytesResponse(socket, "image/svg+xml; charset=utf-8", svg, sendBody = method == "GET")
            }
            (method == "GET" || method == "HEAD") && subPath == "artwork" -> {
                val file = synchronized(webStateLock) { webSnapshot.localArtworkFile }
                val validFile = file?.takeIf { it.isFile && it.canRead() && it.length() in 1L..8_388_608L }
                if (validFile == null) {
                    writeError(socket, 404, "Not Found")
                    return
                }
                val filePath = validFile.absolutePath
                val fileLen = validFile.length()
                val fileMtime = validFile.lastModified()
                val cached =
                    cachedArtwork?.takeIf {
                        it.path == filePath && it.length == fileLen && it.lastModified == fileMtime
                    }
                val resolved =
                    cached ?: run {
                        val bytes = runCatching { validFile.readBytes() }.getOrNull() ?: run {
                            writeError(socket, 404, "Not Found")
                            return
                        }
                        val mime =
                            when {
                                bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
                                bytes.size >= 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "image/webp"
                                else -> "image/png"
                            }
                        CachedArtwork(filePath, fileLen, fileMtime, mime, bytes).also { cachedArtwork = it }
                    }
                writeBytesResponse(socket, resolved.mime, resolved.bytes, sendBody = method == "GET")
            }
            (method == "GET" || method == "HEAD") && subPath == "state" -> {
                val params = parseQueryParams(query)
                val isReadOnly = params["readonly"] == "1" || params["mode"] == "view"
                if (!isReadOnly) {
                    lastWebActivityAtMs = System.currentTimeMillis()
                    _webReceiverAttached.value = true
                }
                val clientGen = params["gen"]?.toLongOrNull()
                val clientCmd = params["cmd"]?.toLongOrNull()
                val clientTheme = params["theme"]?.toLongOrNull()
                val clientLyrics = params["lyrics"]?.toLongOrNull()
                val clientVol = params["vol"]?.toLongOrNull()
                val snapshot = synchronized(webStateLock) { webSnapshot }
                val jsonBytes =
                    when {
                        isReadOnly &&
                            clientGen != null &&
                            clientGen == snapshot.gen &&
                            clientLyrics != null &&
                            clientLyrics == snapshot.lyricsSeq ->
                            serializeCompanionPlaybackState(snapshot).toByteArray(Charsets.UTF_8)
                        !isReadOnly &&
                            clientGen != null &&
                            clientCmd != null &&
                            clientTheme != null &&
                            clientLyrics != null &&
                            clientVol != null &&
                            clientGen == snapshot.gen &&
                            clientCmd == snapshot.cmdSeq &&
                            clientTheme == snapshot.themeSeq &&
                            clientLyrics == snapshot.lyricsSeq &&
                            clientVol == snapshot.volumeSeq ->
                            UNCHANGED_JSON_BYTES
                        else -> {
                            val cached =
                                cachedSnapshotJson?.takeIf {
                                    it.gen == snapshot.gen &&
                                        it.cmdSeq == snapshot.cmdSeq &&
                                        it.themeSeq == snapshot.themeSeq &&
                                        it.lyricsSeq == snapshot.lyricsSeq &&
                                        it.volumeSeq == snapshot.volumeSeq
                                }
                            if (cached != null) {
                                cached.bytes
                            } else {
                                val bytes = serializeWebSnapshot(snapshot).toByteArray(Charsets.UTF_8)
                                cachedSnapshotJson =
                                    CachedSnapshotJson(
                                        gen = snapshot.gen,
                                        cmdSeq = snapshot.cmdSeq,
                                        themeSeq = snapshot.themeSeq,
                                        lyricsSeq = snapshot.lyricsSeq,
                                        volumeSeq = snapshot.volumeSeq,
                                        bytes = bytes,
                                    )
                                bytes
                            }
                        }
                    }
                writeBytesResponse(
                    socket,
                    "application/json; charset=utf-8",
                    jsonBytes,
                    sendBody = method == "GET",
                )
            }
            method == "POST" && subPath == "report" -> {
                val contentLength = headers["content-length"]?.toIntOrNull()
                if (contentLength == null || contentLength !in 1..8_192) {
                    writeError(socket, 400, "Bad Request")
                    return
                }
                val bodyBytes = readFixedBody(input, contentLength) ?: run {
                    writeError(socket, 400, "Bad Request")
                    return
                }
                val parsed = runCatching { Json.parseToJsonElement(bodyBytes.toString(Charsets.UTF_8)).jsonObject }.getOrNull()
                if (parsed != null) {
                    val now = System.currentTimeMillis()
                    lastWebReportAtMs = now
                    lastWebActivityAtMs = now
                    val report =
                        WebReceiverReport(
                            mediaGeneration = parsed["mediaGeneration"]?.jsonPrimitive?.longOrNull ?: 0L,
                            positionMs = parsed["positionMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                            durationMs = parsed["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                            isPlaying = parsed["isPlaying"]?.jsonPrimitive?.booleanOrNull ?: false,
                            isBuffering = parsed["isBuffering"]?.jsonPrimitive?.booleanOrNull ?: false,
                            hasEnded = parsed["hasEnded"]?.jsonPrimitive?.booleanOrNull ?: false,
                            error = parsed["error"]?.jsonPrimitive?.contentOrNull,
                            reportedAtMs = now,
                        )
                    lastWebReport = report
                    _webReceiverReports.value = report
                }
                val output = downstreamSink(socket)
                output.write("HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }
            method == "POST" && subPath == "control" -> {
                val params = parseQueryParams(query)
                val isReadOnly = params["readonly"] == "1" || params["mode"] == "view"
                if (isReadOnly) {
                    writeError(socket, 403, "Forbidden")
                    return
                }
                val contentLength = headers["content-length"]?.toIntOrNull()
                if (contentLength == null || contentLength !in 1..2_048) {
                    writeError(socket, 400, "Bad Request")
                    return
                }
                val bodyBytes = readFixedBody(input, contentLength) ?: run {
                    writeError(socket, 400, "Bad Request")
                    return
                }
                val parsed = runCatching { Json.parseToJsonElement(bodyBytes.toString(Charsets.UTF_8)).jsonObject }.getOrNull()
                val actionName = parsed?.get("action")?.jsonPrimitive?.contentOrNull
                val actionType = actionName?.let { runCatching { CastRemoteActionType.valueOf(it) }.getOrNull() }
                if (actionType != null) {
                    val positionMs = parsed["positionMs"]?.jsonPrimitive?.longOrNull ?: 0L
                    lastWebActivityAtMs = System.currentTimeMillis()
                    _remoteActions.tryEmit(CastRemoteAction(actionType, positionMs))
                }
                val output = downstreamSink(socket)
                output.write("HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }
            else -> {
                writeError(socket, 404, "Not Found")
            }
        }
    }

    private fun readFixedBody(
        input: BufferedInputStream,
        length: Int,
    ): ByteArray? {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(out, offset, length - offset)
            if (read < 0) return null
            offset += read
        }
        return out
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query
            .split('&')
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null else pair.substring(0, idx) to pair.substring(idx + 1)
            }.toMap()
    }

    private fun buildPlaybackJson(snapshot: WebReceiverSnapshot): JsonObject {
        val report = lastWebReport?.takeIf { it.mediaGeneration == snapshot.mediaGeneration }
        val durationMs = report?.durationMs?.takeIf { it > 0L } ?: snapshot.durationMs
        val isPlaying = report?.isPlaying ?: snapshot.autoplay
        val isBuffering = report?.isBuffering ?: false
        val hasEnded = report?.hasEnded ?: false
        val rawPositionMs =
            if (report != null) {
                val basePos = report.positionMs.coerceAtLeast(0L)
                if (isPlaying && !isBuffering && !hasEnded) {
                    val elapsed = (System.currentTimeMillis() - report.reportedAtMs).coerceIn(0L, 5_000L)
                    basePos + elapsed
                } else {
                    basePos
                }
            } else {
                snapshot.positionMs.coerceAtLeast(0L)
            }
        val clampedPosMs = if (durationMs > 0L) rawPositionMs.coerceIn(0L, durationMs) else rawPositionMs
        return buildJsonObject {
            put("positionMs", clampedPosMs)
            put("durationMs", durationMs)
            put("isPlaying", isPlaying)
            put("isBuffering", isBuffering)
            put("hasEnded", hasEnded)
        }
    }

    private fun serializeCompanionPlaybackState(snapshot: WebReceiverSnapshot): String =
        buildJsonObject {
            put("gen", snapshot.gen)
            put("themeSeq", snapshot.themeSeq)
            put("theme", snapshot.theme)
            put("fontScale", snapshot.fontScale)
            snapshot.upNextTitle?.let { put("upNextTitle", it) }
            snapshot.upNextArtist?.let { put("upNextArtist", it) }
            put("playback", buildPlaybackJson(snapshot))
        }.toString()

    private fun serializeWebSnapshot(snapshot: WebReceiverSnapshot): String =
        buildJsonObject {
            put("gen", snapshot.gen)
            put("mediaGeneration", snapshot.mediaGeneration)
            put("cmdSeq", snapshot.cmdSeq)
            put("themeSeq", snapshot.themeSeq)
            put("lyricsSeq", snapshot.lyricsSeq)
            put("volumeSeq", snapshot.volumeSeq)
            put("volume", snapshot.volume)
            put("theme", snapshot.theme)
            put("fontScale", snapshot.fontScale)
            snapshot.upNextTitle?.let { put("upNextTitle", it) }
            snapshot.upNextArtist?.let { put("upNextArtist", it) }
            put("playback", buildPlaybackJson(snapshot))
            snapshot.command?.let { put("command", it) }
            put("seekPositionMs", snapshot.seekPositionMs)
            put("autoplay", snapshot.autoplay)
            put("positionMs", snapshot.positionMs)
            put("audioUrl", snapshot.audioUrl)
            put("title", snapshot.title)
            snapshot.artist?.let { put("artist", it) }
            snapshot.album?.let { put("album", it) }
            val resolvedArtworkUrl =
                if (snapshot.localArtworkFile != null) {
                    "/receiver/$webReceiverToken/artwork?gen=${snapshot.gen}"
                } else {
                    snapshot.artworkUrl
                }
            resolvedArtworkUrl?.let { put("artworkUrl", it) }
            put("durationMs", snapshot.durationMs)
            put(
                "lyrics",
                buildJsonObject {
                    put("offsetMs", snapshot.lyrics.offsetMs)
                    put("hasSyncedLyrics", snapshot.lyrics.hasSyncedLyrics)
                    put("hasWordSync", snapshot.lyrics.hasWordSync)
                    put(
                        "lines",
                        buildJsonArray {
                            for (line in snapshot.lyrics.lines) {
                                add(
                                    buildJsonObject {
                                        put("startMs", line.startMs)
                                        line.endMs?.let { put("endMs", it) }
                                        put("text", line.text)
                                        line.romanizedText?.let { put("romanizedText", it) }
                                        line.translatedText?.let { put("translatedText", it) }
                                        line.backgroundText?.let { put("backgroundText", it) }
                                        put("isBackground", line.isBackground)
                                        put(
                                            "words",
                                            JsonArray(
                                                line.words.map { w ->
                                                    buildJsonObject {
                                                        put("text", w.text)
                                                        put("startMs", w.startMs)
                                                        put("endMs", w.endMs)
                                                        put("hasTrailingSpace", w.hasTrailingSpace)
                                                        put("isBackground", w.isBackground)
                                                    }
                                                },
                                            ),
                                        )
                                    },
                                )
                            }
                        },
                    )
                },
            )
        }.toString()

    private fun buildQrSvg(content: String): String {
        val matrix = QrCodeEncoder.encode(content) ?: return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\"/>"
        val margin = 2
        val total = matrix.size + margin * 2
        val pathData =
            buildString {
                for (y in 0 until matrix.size) {
                    for (x in 0 until matrix.size) {
                        if (matrix[x, y]) {
                            append('M').append(x + margin).append(',').append(y + margin).append("h1v1h-1z")
                        }
                    }
                }
            }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $total $total\" shape-rendering=\"crispEdges\">" +
            "<rect width=\"$total\" height=\"$total\" fill=\"#ffffff\" rx=\"1.5\" ry=\"1.5\"/>" +
            "<path d=\"$pathData\" fill=\"#0b0d12\"/></svg>"
    }

    private fun writeBytesResponse(
        socket: Socket,
        contentType: String,
        body: ByteArray,
        sendBody: Boolean,
    ) {
        val output = downstreamSink(socket)
        val headers =
            buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: $contentType\r\n")
                append("Content-Length: ${body.size}\r\n")
                append("Cache-Control: no-store\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Connection: close\r\n\r\n")
            }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (sendBody) output.write(body)
        output.flush()
    }

    private fun writeError(
        socket: Socket,
        status: Int,
        reason: String,
    ) {
        val output = downstreamSink(socket)
        output.write("HTTP/1.1 $status $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun closeStream(stream: Stream) {
        stream.active = false
        stream.sockets.forEach(::closeClient)
        stream.calls.forEach(Call::cancel)
        if (stream.deletesFile) deleteCastTemporaryFile(stream.localFile)
    }

    private fun closeClient(socket: Socket) {
        val _ = runCatching { socket.close() }
        sockets.remove(socket)
    }

    override fun close() {
        closed = true
        val _ =
            runCatching {
                server.close()
                // The JDK can defer closing the listener until the blocked accept call exits.
                if (Thread.currentThread() !== acceptThread) acceptThread.join(ACCEPT_THREAD_JOIN_TIMEOUT_MS)
            }
        workers.shutdownNow()
        sockets.forEach(::closeClient)
        calls.forEach(Call::cancel)
        streams.values.forEach(::closeStream)
    }
}

private const val PROXY_WORKERS = 16
private val UNCHANGED_JSON_BYTES = """{"unchanged":true}""".toByteArray(Charsets.UTF_8)
private const val PROXY_BACKLOG = 32
private const val ACCEPT_THREAD_JOIN_TIMEOUT_MS = 2_000L
private const val MAX_UPSTREAM_RETRIES = 3
private const val MAX_UPSTREAM_REFRESHES = 2

private val castMediaHttpClient by lazy {
    sharedOkHttpClient
        .newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        // Uncached tracks redirect to another googlevideo edge; follow only trusted media endpoints.
        .addInterceptor(DirectMediaRedirectInterceptor)
        .dns(PublicArtworkDns)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}

/** Reads the byte size of a direct stream that the extractor returned without one. */
internal fun probeCastContentLength(resource: PlaybackResource): Long? {
    val url = validatedGoogleVideoUrl(resource.url)
    url
        .toHttpUrlOrNull()
        ?.queryParameter("clen")
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?.let { return it }
    val builder = Request.Builder().url(url).head()
    resource.headers.forEach { (name, value) -> if (!name.equals("Range", ignoreCase = true)) builder.header(name, value) }
    return castMediaHttpClient.newCall(builder.build()).execute().use { response ->
        response.header("Content-Length")?.toLongOrNull()?.takeIf { response.code == 200 && it > 0L }
    }
}

suspend fun downloadCastStreamToFile(
    resource: PlaybackResource,
    outputFile: File,
    maxBytes: Long,
): Boolean =
    withContext(Dispatchers.IO) {
        val local = resource.castLocalFile()
        if (local != null) {
            if (local.length() <= 0L || local.length() > maxBytes) return@withContext false
            local.inputStream().use { input ->
                outputFile.outputStream().use { output -> input.copyTo(output) }
            }
            return@withContext outputFile.length() > 0L
        }
        val url = runCatching { validatedGoogleVideoUrl(resource.url) }.getOrNull() ?: return@withContext false
        val totalLength = resource.contentLengthBytes?.takeIf { it > 0L }
        if (totalLength != null && totalLength > maxBytes) return@withContext false

        if (totalLength == null) {
            val builder = Request.Builder().url(url).get()
            resource.headers.forEach { (name, value) ->
                if (!name.equals("Range", ignoreCase = true)) builder.header(name, value)
            }
            val call = castMediaHttpClient.newCall(builder.build())
            return@withContext try {
                call.execute().use { res ->
                    if (!res.isSuccessful) return@use false
                    val len = res.body.contentLength()
                    if (len > maxBytes) return@use false
                    res.body.byteStream().use { input ->
                        FileOutputStream(outputFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var total = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > maxBytes) return@use false
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    outputFile.length() > 0L
                }
            } catch (e: CancellationException) {
                call.cancel()
                throw e
            } catch (_: IOException) {
                false
            }
        }

        val chunkSize = resource.rangeChunkSizeBytes.takeIf { it > 0L } ?: 1_048_576L
        FileOutputStream(outputFile).use { output ->
            val buffer = ByteArray(16 * 1024)
            var position = 0L
            var failures = 0
            while (position < totalLength) {
                currentCoroutineContext().ensureActive()
                val requestEnd = minOf(totalLength - 1L, position + chunkSize - 1L)
                val builder =
                    Request
                        .Builder()
                        .url(url)
                        .get()
                        .header("Range", "bytes=$position-$requestEnd")
                resource.headers.forEach { (name, value) ->
                    if (!name.equals("Range", ignoreCase = true)) builder.header(name, value)
                }
                val call = castMediaHttpClient.newCall(builder.build())
                val copied =
                    try {
                        call.execute().use { res ->
                            val bodyLength = res.body.contentLength()
                            val available =
                                upstreamRangeLength(
                                    res.code,
                                    res.header("Content-Range"),
                                    position,
                                    requestEnd,
                                    totalLength,
                                    bodyLength,
                                ) ?: return@use 0L
                            val source = res.body.byteStream()
                            var written = 0L
                            while (written < available) {
                                currentCoroutineContext().ensureActive()
                                val count = source.read(buffer, 0, minOf(buffer.size.toLong(), available - written).toInt())
                                if (count < 0) break
                                if (count == 0) continue
                                output.write(buffer, 0, count)
                                written += count
                            }
                            written
                        }
                    } catch (e: CancellationException) {
                        call.cancel()
                        throw e
                    } catch (_: IOException) {
                        0L
                    }
                if (copied > 0L) {
                    position += copied
                    failures = 0
                } else {
                    failures++
                    if (failures > MAX_UPSTREAM_RETRIES) return@withContext false
                    delay((500L * failures).milliseconds)
                }
            }
        }
        outputFile.length() == totalLength
    }

internal fun validatedGoogleVideoUrl(value: String): String {
    val uri = URI(value)
    require(uri.scheme.equals("https", true))
    require(uri.userInfo == null && uri.fragment == null)
    require(uri.port == -1 || uri.port == 443)
    val url = requireNotNull(uri.toString().toHttpUrlOrNull())
    require(isTrustedDirectMediaEndpoint(url))
    return uri.toString()
}

private fun readAsciiLine(
    input: BufferedInputStream,
    maxLength: Int,
): String? {
    val bytes = ArrayList<Byte>()
    while (bytes.size <= maxLength) {
        val value = input.read()
        if (value < 0) return null
        if (value == '\n'.code) {
            if (bytes.lastOrNull() == '\r'.code.toByte()) bytes.removeAt(bytes.lastIndex)
            return bytes.toByteArray().toString(Charsets.US_ASCII)
        }
        bytes += value.toByte()
    }
    return null
}
