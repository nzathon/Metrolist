package com.metrolist.tvreceiver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class ReceiverService : Service() {
    private val running = AtomicBoolean(false)
    private val workers = Executors.newCachedThreadPool()
    private var tcpServer: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startAsForeground()
        if (running.compareAndSet(false, true)) {
            workers.execute(::runTcpControlServer)
            workers.execute(::runUdpDiscoveryResponder)
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        startAsForeground()
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        runCatching { tcpServer?.close() }
        runCatching { udpSocket?.close() }
        workers.shutdownNow()
        super.onDestroy()
    }

    private fun startAsForeground() {
        ensureNotificationChannel()
        val builder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }
        val notification =
            builder
                .setContentTitle(getString(R.string.receiver_notification_title))
                .setContentText(getString(R.string.receiver_notification_text))
                .setSmallIcon(R.drawable.ic_tv_receiver)
                .setOngoing(true)
                .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.receiver_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
        manager.createNotificationChannel(channel)
    }

    private fun runTcpControlServer() {
        try {
            val server =
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(PORT))
                }
            tcpServer = server
            while (running.get() && !server.isClosed) {
                val client = server.accept()
                workers.execute { handleTcpClient(client) }
            }
        } catch (_: Throwable) {
            // Stopped on service destroy or port conflict.
        }
    }

    private fun handleTcpClient(socket: Socket) {
        socket.use { client ->
            runCatching {
                client.soTimeout = 5_000
                val input = BufferedInputStream(client.getInputStream())
                val requestLine = readLineAscii(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeJsonResponse(client, 400, """{"ok":false,"error":"bad_request"}""")
                    return
                }
                val method = parts[0].uppercase()
                val rawTarget = parts[1]
                var contentLength = 0
                while (true) {
                    val header = readLineAscii(input) ?: break
                    if (header.isEmpty()) break
                    val colon = header.indexOf(':')
                    if (colon > 0 && header.substring(0, colon).trim().equals("Content-Length", ignoreCase = true)) {
                        contentLength = header.substring(colon + 1).trim().toIntOrNull()?.coerceIn(0, 16_384) ?: 0
                    }
                }
                val body =
                    if (method == "POST" && contentLength > 0) {
                        val buf = ByteArray(contentLength)
                        var readTotal = 0
                        while (readTotal < contentLength) {
                            val count = input.read(buf, readTotal, contentLength - readTotal)
                            if (count < 0) break
                            readTotal += count
                        }
                        String(buf, 0, readTotal, StandardCharsets.UTF_8)
                    } else {
                        ""
                    }

                val path = rawTarget.substringBefore('?')
                val query = rawTarget.substringAfter('?', "")
                when (path) {
                    "/ping" -> {
                        writeJsonResponse(client, 200, buildPingJson())
                    }
                    "/open" -> {
                        val targetUrl =
                            extractUrlParam(query)
                                ?: extractUrlParam(body)
                                ?: body.trim().takeIf(ReceiverActivity::isValidHttpUrl)
                        if (targetUrl == null || !ReceiverActivity.isValidHttpUrl(targetUrl)) {
                            writeJsonResponse(client, 400, """{"ok":false,"error":"invalid_url"}""")
                        } else {
                            openReceiverUrl(targetUrl)
                            writeJsonResponse(client, 200, """{"ok":true}""")
                        }
                    }
                    "/close" -> {
                        closeReceiverActivity()
                        writeJsonResponse(client, 200, """{"ok":true}""")
                    }
                    "/volume" -> {
                        val levelParam = extractParam(query, "level") ?: extractParam(body, "level")
                        val current =
                            if (levelParam != null) {
                                val parsed = levelParam.toFloatOrNull()
                                if (parsed == null || parsed.isNaN()) {
                                    writeJsonResponse(client, 400, """{"ok":false,"error":"invalid_level"}""")
                                    return
                                }
                                setMusicVolumeNormalized(parsed)
                            } else {
                                currentMusicVolumeNormalized()
                            }
                        val formatted = String.format(Locale.US, "%.4f", current)
                        writeJsonResponse(client, 200, """{"ok":true,"level":$formatted,"volume":$formatted}""")
                    }
                    else -> {
                        writeJsonResponse(client, 404, """{"ok":false,"error":"not_found"}""")
                    }
                }
            }
        }
    }

    private fun runUdpDiscoveryResponder() {
        try {
            val socket =
                DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(PORT))
                }
            udpSocket = socket
            val buffer = ByteArray(512)
            while (running.get() && !socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val message = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8).trim()
                if (message.startsWith(DISCOVERY_QUERY)) {
                    val replyBytes = buildPingJson().toByteArray(StandardCharsets.UTF_8)
                    val reply = DatagramPacket(replyBytes, replyBytes.size, packet.address, packet.port)
                    socket.send(reply)
                }
            }
        } catch (_: Throwable) {
            // Stopped on service destroy.
        }
    }

    private fun openReceiverUrl(url: String) {
        val epoch = ReceiverActivity.beginOpenSession(url)
        val intent =
            Intent(this, ReceiverActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
                putExtra(ReceiverActivity.EXTRA_URL, url)
                putExtra(ReceiverActivity.EXTRA_EPOCH, epoch)
            }
        startActivity(intent)
    }

    private fun closeReceiverActivity() {
        val epoch = ReceiverActivity.markSessionClosed()
        val closeBroadcast =
            Intent(ReceiverActivity.ACTION_CLOSE_RECEIVER).apply {
                setPackage(packageName)
                putExtra(ReceiverActivity.EXTRA_EPOCH, epoch)
            }
        sendBroadcast(closeBroadcast)
    }

    private fun resolveDeviceId(): String =
        runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: packageName

    private fun currentMusicVolumeNormalized(): Float {
        val audioManager = getSystemService(AudioManager::class.java) ?: return 1f
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return 1f
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (current.toFloat() / max.toFloat()).coerceIn(0f, 1f)
    }

    private fun setMusicVolumeNormalized(level: Float): Float {
        val audioManager = getSystemService(AudioManager::class.java) ?: return 1f
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return 1f
        val targetIndex = (level.coerceIn(0f, 1f) * max).roundToInt().coerceIn(0, max)
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, AudioManager.FLAG_SHOW_UI)
        } catch (_: SecurityException) {
            runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, 0) }
        }
        return currentMusicVolumeNormalized()
    }

    private fun buildPingJson(): String {
        val model = Build.MODEL.orEmpty().ifBlank { "Android TV" }
        val overlayAllowed = Settings.canDrawOverlays(this)
        val deviceId = resolveDeviceId()
        val volume = String.format(Locale.US, "%.4f", currentMusicVolumeNormalized())
        return """{"name":"${escapeJson(model)}","deviceId":"${escapeJson(deviceId)}","package":"$packageName","port":$PORT,"version":3,"overlayAllowed":$overlayAllowed,"volumeControl":true,"volume":$volume}"""
    }

    companion object {
        const val PORT = 57644
        const val DISCOVERY_QUERY = "METROLIST_TV_DISCOVER"
        private const val CHANNEL_ID = "metrolist_tv_receiver"
        private const val NOTIFICATION_ID = 57644

        fun start(context: Context) {
            val intent = Intent(context, ReceiverService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        private fun readLineAscii(input: BufferedInputStream): String? {
            val out = ByteArrayOutputStream()
            while (out.size() < 8_192) {
                val b = input.read()
                if (b < 0) return if (out.size() == 0) null else out.toString("US-ASCII")
                if (b == '\n'.code) {
                    val bytes = out.toByteArray()
                    val len = if (bytes.isNotEmpty() && bytes[bytes.lastIndex] == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, StandardCharsets.US_ASCII)
                }
                out.write(b)
            }
            return out.toString("US-ASCII")
        }

        private fun extractUrlParam(encodedPairs: String): String? = extractParam(encodedPairs, "url")

        private fun extractParam(
            encodedPairs: String,
            targetKey: String,
        ): String? {
            if (encodedPairs.isBlank()) return null
            return encodedPairs
                .split('&')
                .firstNotNullOfOrNull { pair ->
                    val idx = pair.indexOf('=')
                    if (idx <= 0) return@firstNotNullOfOrNull null
                    val key = pair.substring(0, idx).trim()
                    if (key != targetKey) return@firstNotNullOfOrNull null
                    runCatching {
                        URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name()).trim()
                    }.getOrNull()
                }
        }

        private fun writeJsonResponse(
            socket: Socket,
            statusCode: Int,
            json: String,
        ) {
            val statusText =
                when (statusCode) {
                    200 -> "OK"
                    400 -> "Bad Request"
                    404 -> "Not Found"
                    else -> "Error"
                }
            val body = json.toByteArray(StandardCharsets.UTF_8)
            val headers =
                "HTTP/1.1 $statusCode $statusText\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${body.size}\r\n" +
                    "Connection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(headers.toByteArray(StandardCharsets.US_ASCII))
                write(body)
                flush()
            }
        }

        private fun escapeJson(value: String): String =
            buildString(value.length) {
                for (ch in value) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> append(ch)
                    }
                }
            }
    }
}
